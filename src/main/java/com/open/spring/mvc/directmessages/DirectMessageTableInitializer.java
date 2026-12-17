package com.open.spring.mvc.directmessages;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Creates the direct-message hot-path indexes for databases managed with
 * ddl-auto=none. Runs on every boot like the other feature table initializers:
 * unquoted lowercase statements work on SQLite and MySQL, and an existing index
 * is an expected failure because MySQL has no CREATE INDEX IF NOT EXISTS.
 */
@Component
@RequiredArgsConstructor
public class DirectMessageTableInitializer {

    static final String MESSAGE_TABLE = "direct_message";
    static final String PARTICIPANT_TABLE = "direct_message_participants";

    private static final Logger logger = LoggerFactory.getLogger(DirectMessageTableInitializer.class);

    private final JdbcTemplate jdbcTemplate;

    @Bean
    public ApplicationRunner migrateDirectMessages() {
        return args -> initialize();
    }

    void initialize() {
        createIndex("dm_direct_message_conv_sent_idx", MESSAGE_TABLE, "conversation_id, sent_at");
        createIndex("dm_direct_message_conv_id_idx", MESSAGE_TABLE, "conversation_id, id");
        createIndex("dm_direct_message_sender_idx", MESSAGE_TABLE, "sender_id");
        createIndex("dm_direct_message_participants_person_idx", PARTICIPANT_TABLE, "person_id, conversation_id");
        createIndex("dm_direct_message_participants_conversation_idx", PARTICIPANT_TABLE,
                "conversation_id, person_id");
    }

    private void createIndex(String name, String table, String columns) {
        try {
            jdbcTemplate.execute("CREATE INDEX " + name + " ON " + table + " (" + columns + ")");
        } catch (DataAccessException e) {
            String reason = String.valueOf(e.getMessage()).toLowerCase();
            boolean alreadyExists = reason.contains("already exists")
                    || reason.contains("duplicate key name")
                    || reason.contains("already an index");
            if (alreadyExists) {
                logger.debug("Direct-message index {} is already present", name);
            } else {
                // A missing table or DDL failure leaves the rest of Spring running, but should be visible.
                logger.warn("Could not create direct-message index {} on {}: {}", name, table, e.getMessage());
            }
        }
    }
}
