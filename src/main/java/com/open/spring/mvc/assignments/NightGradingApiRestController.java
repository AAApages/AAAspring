package com.open.spring.mvc.assignments;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.open.spring.mvc.aiconnections.AiHouseModelClient;
import com.open.spring.mvc.aiconnections.AiHouseSettingsRepository;
import com.open.spring.mvc.aiconnections.AiProviderFailure;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/**
 * Night grading status, a manual start, and the settings for the self-hosted model. Anyone signed
 * in sees the status; teachers and admins can start a run and read the settings; only admins change
 * the schedule and timeout or test the server. The server, models and API key come only from the
 * environment (AI_HOUSE_URL, AI_HOUSE_MODELS, AI_HOUSE_API_KEY); the settings list which of those
 * are missing. The API key is never returned, only whether it is set and its last four characters.
 */
@RestController
@RequestMapping("/api/night-grading")
public class NightGradingApiRestController {

    private final AssignmentNightGradingService nightGrading;
    private final AiHouseSettingsRepository settings;
    private final AiHouseModelClient house;
    private final AssignmentAuthorizationService authorization;
    private final PersonJpaRepository personRepo;

    public NightGradingApiRestController(AssignmentNightGradingService nightGrading,
            AiHouseSettingsRepository settings, AiHouseModelClient house,
            AssignmentAuthorizationService authorization, PersonJpaRepository personRepo) {
        this.nightGrading = nightGrading;
        this.settings = settings;
        this.house = house;
        this.authorization = authorization;
        this.personRepo = personRepo;
    }

    @GetMapping("/status")
    public ResponseEntity<?> status(@AuthenticationPrincipal UserDetails userDetails) {
        return GradingResponse.signedIn(personRepo, userDetails,
                person -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(nightGrading.status()));
    }

    @PostMapping("/run-now")
    public ResponseEntity<?> runNow(@AuthenticationPrincipal UserDetails userDetails) {
        return GradingResponse.signedIn(personRepo, userDetails, person -> {
            if (!authorization.isTeacherOrAdmin(person)) {
                return forbidden("Only teachers and admins can start night grading.");
            }
            AssignmentNightGradingService.StartResult result = nightGrading.startNow();
            HttpStatus status = switch (result.status()) {
                case "started" -> HttpStatus.ACCEPTED;
                case "busy" -> HttpStatus.CONFLICT;
                default -> HttpStatus.OK; // Other informational outcomes.
            };
            return ResponseEntity.status(status).body(result);
        });
    }

    @GetMapping("/settings")
    public ResponseEntity<?> getSettings(@AuthenticationPrincipal UserDetails userDetails) {
        return GradingResponse.signedIn(personRepo, userDetails, person -> {
            if (!authorization.isTeacherOrAdmin(person)) {
                return forbidden("Only teachers and admins can view night grading settings.");
            }
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settingsBody(person));
        });
    }

    @PutMapping("/settings")
    public ResponseEntity<?> saveSettings(@RequestBody AiHouseSettingsRepository.Changes changes,
            @AuthenticationPrincipal UserDetails userDetails) {
        return GradingResponse.signedIn(personRepo, userDetails, person -> {
            if (!isAdmin(person)) {
                return forbidden("Only admins can change night grading settings.");
            }
            settings.save(changes, person.getUid());
            house.resetBreaker();
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settingsBody(person));
        });
    }

    @DeleteMapping("/settings")
    public ResponseEntity<?> resetSettings(@AuthenticationPrincipal UserDetails userDetails) {
        return GradingResponse.signedIn(personRepo, userDetails, person -> {
            if (!isAdmin(person)) {
                return forbidden("Only admins can change night grading settings.");
            }
            settings.reset(person.getUid());
            house.resetBreaker();
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settingsBody(person));
        });
    }

    /** Lists the models the AI_HOUSE_URL server offers, so the admin can check AI_HOUSE_MODELS. */
    @PostMapping("/settings/test-connection")
    public ResponseEntity<?> testConnection(@AuthenticationPrincipal UserDetails userDetails) {
        return GradingResponse.signedIn(personRepo, userDetails, person -> {
            if (!isAdmin(person)) {
                return forbidden("Only admins can test a model server.");
            }
            try {
                return ResponseEntity.ok(house.listModels());
            } catch (AiProviderFailure e) {
                return unreachable(e);
            }
        });
    }

    /** Sends a tiny prompt to the saved model and reports how long it took. */
    @PostMapping("/settings/test-prompt")
    public ResponseEntity<?> testPrompt(@AuthenticationPrincipal UserDetails userDetails) {
        return GradingResponse.signedIn(personRepo, userDetails, person -> {
            if (!isAdmin(person)) {
                return forbidden("Only admins can test a model server.");
            }
            house.resetBreaker();
            long started = System.nanoTime();
            try {
                AiHouseModelClient.Reply reply = house.generate("Reply with only this JSON object: {\"ok\": true}");
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("ok", reply.text().contains("ok"));
                body.put("model", reply.model());
                body.put("elapsedMs", (System.nanoTime() - started) / 1_000_000);
                return ResponseEntity.ok(body);
            } catch (AiProviderFailure e) {
                return unreachable(e);
            }
        });
    }

    private Map<String, Object> settingsBody(Person person) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("settings", settings.current());
        body.put("environment", settings.environment());
        body.put("canEdit", isAdmin(person));
        body.put("storageAvailable", settings.isStorageAvailable());
        return body;
    }

    private static boolean isAdmin(Person person) {
        return person.hasRole(AssignmentAuthorizationService.ROLE_ADMIN);
    }

    private static ResponseEntity<?> forbidden(String message) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("code", "NOT_PERMITTED", "error", message));
    }

    private static ResponseEntity<?> unreachable(AiProviderFailure e) {
        // Application-owned message only; never the provider's body.
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(Map.of("code", "HOUSE_MODEL_FAILED", "error", e.getMessage()));
    }
}
