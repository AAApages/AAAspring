package com.open.spring.mvc.aiconnections;

import java.net.URI;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Night grading and house model settings. The model server comes only from the environment
 * (.env or the container's variables): AI_HOUSE_URL, AI_HOUSE_MODELS and AI_HOUSE_API_KEY, so a
 * key never passes through the page or the database. The schedule (on or off, window, time zone)
 * and the request timeout can be changed on the AI queue page; a saved value wins over its .env
 * default (NIGHT_GRADING_ENABLED, NIGHT_GRADING_START, NIGHT_GRADING_END, NIGHT_GRADING_ZONE,
 * AI_HOUSE_TIMEOUT_SECONDS). Rows are name/value pairs in ai_house_settings. Also answers whether
 * the night window is open, since both the grader and the night run need that.
 */
@Repository
public class AiHouseSettingsRepository implements ApplicationRunner {
    private static final Logger logger = LoggerFactory.getLogger(AiHouseSettingsRepository.class);
    private static final String TABLE = "ai_house_settings";
    /** Rows older versions saved from the page; the environment now owns these. */
    private static final List<String> RETIRED_ROWS = List.of("preset", "base_url", "primary_model", "backup_model",
            "api_key");

    /** The effective settings; {@code sources} says per editable field whether it was "saved" or ".env". */
    public record HouseSettings(boolean enabled, String windowStart, String windowEnd, String zone,
            String baseUrl, String primaryModel, String backupModel, int timeoutSeconds,
            boolean apiKeySet, String apiKeyHint, Map<String, String> sources, String updatedBy, String updatedAt) {
        public List<String> models() {
            return backupModel == null || backupModel.isBlank() || backupModel.equals(primaryModel)
                    ? List.of(primaryModel) : List.of(primaryModel, backupModel);
        }
        public boolean modelConfigured() {
            return isHttpUrl(baseUrl) && primaryModel != null && !primaryModel.isBlank();
        }
    }

    /**
     * One environment variable the house model reads, for the page's checklist. {@code problem} is
     * null when it is fine; {@code example} is a placeholder, never the value.
     */
    public record EnvVariable(String name, boolean required, boolean set, String problem, String purpose,
            String example) {
    }

    /** What an admin may change on the page. The model server is not here: it comes from .env. */
    public record Changes(boolean enabled, String windowStart, String windowEnd, String zone,
            Integer timeoutSeconds) {
    }

    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    private final Map<String, String> defaults = new HashMap<>();
    private final String baseUrl;
    private final String primaryModel;
    private final String backupModel;
    private final String apiKey;
    private Clock clock = Clock.systemUTC();
    private volatile boolean available;
    private volatile Stored cache;

    private record Stored(Map<String, String> values, String updatedBy, String updatedAt) {
    }

    public AiHouseSettingsRepository(JdbcTemplate jdbc, DataSource dataSource,
            @Value("${assignments.night-grading.enabled:${NIGHT_GRADING_ENABLED:true}}") String enabled,
            @Value("${assignments.night-grading.start:${NIGHT_GRADING_START:22:00}}") String windowStart,
            @Value("${assignments.night-grading.end:${NIGHT_GRADING_END:06:00}}") String windowEnd,
            @Value("${assignments.night-grading.zone:${NIGHT_GRADING_ZONE:America/Los_Angeles}}") String zone,
            @Value("${ai.house.url:${AI_HOUSE_URL:}}") String url,
            @Value("${ai.house.models:${AI_HOUSE_MODELS:}}") String models,
            @Value("${ai.house.timeout-seconds:${AI_HOUSE_TIMEOUT_SECONDS:900}}") String timeoutSeconds,
            @Value("${ai.house.api-key:${AI_HOUSE_API_KEY:}}") String apiKey) {
        this.jdbc = jdbc; this.dataSource = dataSource;
        this.baseUrl = trimSlash(url);
        String[] modelList = models == null ? new String[0] : models.split(",");
        this.primaryModel = modelList.length > 0 ? modelList[0].trim() : "";
        this.backupModel = modelList.length > 1 ? modelList[1].trim() : "";
        this.apiKey = blankToEmpty(apiKey);
        defaults.put("enabled", enabled);
        defaults.put("window_start", windowStart);
        defaults.put("window_end", windowEnd);
        defaults.put("zone", zone);
        defaults.put("timeout_seconds", timeoutSeconds);
    }

    @Override
    public void run(ApplicationArguments args) {
        try (Connection connection = dataSource.getConnection()) {
            String quote = connection.getMetaData().getDatabaseProductName().equalsIgnoreCase("MySQL") ? "`" : "\"";
            jdbc.execute("CREATE TABLE IF NOT EXISTS " + quote + TABLE + quote
                    + " (name varchar(64) NOT NULL PRIMARY KEY, setting_value text,"
                    + " updated_by varchar(255), updated_at varchar(40))");
            available = true;
            cache = null;
            int retired = jdbc.update("DELETE FROM " + TABLE + " WHERE name IN ('"
                    + String.join("', '", RETIRED_ROWS) + "')");
            if (retired > 0) {
                logger.warn("Night grading: removed {} model server setting(s) saved on the page; the server, models"
                        + " and API key now come only from AI_HOUSE_URL, AI_HOUSE_MODELS and AI_HOUSE_API_KEY.", retired);
            }
        } catch (SQLException | DataAccessException e) {
            logger.error("Night grading settings storage unavailable; .env defaults are used.");
        }
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    public boolean isStorageAvailable() {
        return available;
    }

    public HouseSettings current() {
        Stored stored = load();
        Map<String, String> sources = new LinkedHashMap<>();
        java.util.function.Function<String, String> value = name -> {
            String saved = stored.values().get(name);
            sources.put(name, saved != null ? "saved" : ".env");
            return saved != null ? saved : defaults.get(name);
        };
        int timeout;
        try { timeout = Integer.parseInt(value.apply("timeout_seconds").trim()); }
        catch (NumberFormatException | NullPointerException e) { timeout = 900; }
        return new HouseSettings(!"false".equalsIgnoreCase(String.valueOf(value.apply("enabled")).trim()),
                value.apply("window_start"), value.apply("window_end"), value.apply("zone"),
                baseUrl, primaryModel, backupModel, timeout, !apiKey.isEmpty(), keyHint(apiKey),
                sources, stored.updatedBy(), stored.updatedAt());
    }

    /** The house server's API key from the environment, or "" when none is set. Never log or return it. */
    String apiKey() {
        return apiKey;
    }

    /** "set, ends in ab12" for a long key, "set" for a short one, so the page never shows enough to use it. */
    static String keyHint(String key) {
        if (key == null || key.isEmpty()) {
            return "";
        }
        return key.length() >= 16 ? "set, ends in " + key.substring(key.length() - 4) : "set";
    }

    /** The environment variables the house model reads and whether each is usable, for the page's warning. */
    public List<EnvVariable> environment() {
        String urlProblem = baseUrl.isEmpty() ? "Not set."
                : isHttpUrl(baseUrl) ? null : "Must start with http:// or https:// and name a host.";
        return List.of(
                new EnvVariable("AI_HOUSE_URL", true, !baseUrl.isEmpty(), urlProblem,
                        "OpenAI-compatible address of the model server, ending in /v1.",
                        "https://ai.opencodingsociety.com/v1"),
                new EnvVariable("AI_HOUSE_MODELS", true, !primaryModel.isEmpty(),
                        primaryModel.isEmpty() ? "Not set." : null,
                        "The primary model, then an optional backup, separated by a comma. Only the first two are used.",
                        "qwen3.6:35b-a3b,qwen3.8:27b"),
                new EnvVariable("AI_HOUSE_API_KEY", false, !apiKey.isEmpty(),
                        apiKey.isEmpty() ? "Not set. The school's server needs one; a plain Ollama on your own network doesn't." : null,
                        "Key the model server expects as a Bearer token.",
                        "<key from whoever runs the model server>"));
    }

    /** True while the night grading window is open (and night grading is enabled). */
    public boolean isNightWindowOpen() {
        HouseSettings settings = current();
        return settings.enabled() && isInWindow(settings, clock.instant());
    }

    /** When the current or next window ends, for queue ETAs. */
    public Instant nightWindowEnd() {
        HouseSettings settings = current();
        try {
            ZoneId zone = ZoneId.of(settings.zone());
            LocalTime end = LocalTime.parse(settings.windowEnd());
            var now = clock.instant().atZone(zone);
            var candidate = now.with(end);
            return (candidate.isAfter(now) ? candidate : candidate.plusDays(1)).toInstant();
        } catch (DateTimeException e) {
            return clock.instant();
        }
    }

    static boolean isInWindow(HouseSettings settings, Instant instant) {
        try {
            LocalTime start = LocalTime.parse(settings.windowStart());
            LocalTime end = LocalTime.parse(settings.windowEnd());
            LocalTime now = instant.atZone(ZoneId.of(settings.zone())).toLocalTime();
            if (start.equals(end)) {
                return false;
            }
            return start.isBefore(end)
                    ? !now.isBefore(start) && now.isBefore(end)
                    : !now.isBefore(start) || now.isBefore(end); // Crosses midnight.
        } catch (DateTimeException e) {
            return false;
        }
    }

    /** Null when the changes are valid, otherwise a message for the admin. */
    public static String validate(Changes changes) {
        if (changes == null) {
            return "Settings are required.";
        }
        try {
            if (LocalTime.parse(changes.windowStart()).equals(LocalTime.parse(changes.windowEnd()))) {
                return "The window start and end must differ.";
            }
        } catch (DateTimeParseException | NullPointerException e) {
            return "Window times must look like 22:00.";
        }
        try {
            ZoneId.of(changes.zone());
        } catch (DateTimeException | NullPointerException e) {
            return "Unknown time zone.";
        }
        if (changes.timeoutSeconds() == null || changes.timeoutSeconds() < 30 || changes.timeoutSeconds() > 3600) {
            return "Timeout must be between 30 and 3600 seconds.";
        }
        return null;
    }

    static boolean isHttpUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(url.trim());
            return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && !uri.getHost().isBlank();
        } catch (IllegalArgumentException | NullPointerException e) {
            return false;
        }
    }

    /** Saves validated changes to the schedule and timeout. */
    @Transactional
    public void save(Changes changes, String updatedBy) {
        String error = validate(changes);
        if (error != null) {
            throw new AiConnectionException(400, "NIGHT_SETTINGS_INVALID", error);
        }
        requireAvailable();
        Map<String, String> values = new LinkedHashMap<>();
        values.put("enabled", String.valueOf(changes.enabled()));
        values.put("window_start", LocalTime.parse(changes.windowStart()).toString());
        values.put("window_end", LocalTime.parse(changes.windowEnd()).toString());
        values.put("zone", changes.zone().trim());
        values.put("timeout_seconds", String.valueOf(changes.timeoutSeconds()));
        try {
            values.forEach((name, value) -> upsert(name, value, updatedBy));
        } catch (DataAccessException e) {
            throw unavailable();
        } finally {
            cache = null;
        }
        logger.info("Night grading settings saved by {}: enabled={} window={}-{} {} timeout={}s",
                updatedBy, changes.enabled(), changes.windowStart(), changes.windowEnd(), changes.zone(),
                changes.timeoutSeconds());
    }

    /** Removes every saved value, so the .env defaults apply again. */
    public void reset(String updatedBy) {
        requireAvailable();
        try {
            jdbc.update("DELETE FROM " + TABLE);
        } catch (DataAccessException e) {
            throw unavailable();
        } finally {
            cache = null;
        }
        logger.info("Night grading settings reset to defaults by {}", updatedBy);
    }

    private void upsert(String name, String value, String updatedBy) {
        String time = Instant.now().toString();
        if (jdbc.update("UPDATE " + TABLE + " SET setting_value = ?, updated_by = ?, updated_at = ? WHERE name = ?",
                value, updatedBy, time, name) == 0) {
            jdbc.update("INSERT INTO " + TABLE + " (name, setting_value, updated_by, updated_at) VALUES (?, ?, ?, ?)",
                    name, value, updatedBy, time);
        }
    }

    private Stored load() {
        Stored stored = cache;
        if (stored != null) {
            return stored;
        }
        if (!available) {
            return new Stored(Map.of(), null, null);
        }
        Map<String, String> values = new HashMap<>();
        String[] latest = new String[2];
        try {
            jdbc.query("SELECT name, setting_value, updated_by, updated_at FROM " + TABLE, rs -> {
                values.put(rs.getString(1), rs.getString(2));
                String at = rs.getString(4);
                if (at != null && (latest[1] == null || at.compareTo(latest[1]) > 0)) {
                    latest[0] = rs.getString(3);
                    latest[1] = at;
                }
            });
        } catch (DataAccessException e) {
            logger.warn("Night grading settings could not be read; using .env defaults.");
            return new Stored(Map.of(), null, null);
        }
        stored = new Stored(Map.copyOf(values), latest[0], latest[1]);
        cache = stored;
        return stored;
    }

    private void requireAvailable() {
        if (!available) {
            throw unavailable();
        }
    }

    private static AiConnectionException unavailable() {
        return new AiConnectionException(503, "NIGHT_SETTINGS_UNAVAILABLE",
                "Night grading settings storage is unavailable; the .env defaults are in use.");
    }

    private static String trimSlash(String url) {
        String value = blankToEmpty(url);
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private static String blankToEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
