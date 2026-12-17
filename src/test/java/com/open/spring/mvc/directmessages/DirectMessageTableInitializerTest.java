package com.open.spring.mvc.directmessages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Runs the direct-message index initializer twice against a real in-memory SQLite database. */
class DirectMessageTableInitializerTest {

    private SingleConnectionDataSource dataSource;
    private JdbcTemplate jdbc;
    private DirectMessageTableInitializer initializer;

    @BeforeEach
    void setUp() {
        dataSource = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE direct_message (id INTEGER PRIMARY KEY, conversation_id BIGINT, "
                + "sender_id BIGINT, sent_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE direct_message_participants (conversation_id BIGINT, person_id BIGINT)");
        initializer = new DirectMessageTableInitializer(jdbc);
    }

    @AfterEach
    void tearDown() {
        dataSource.destroy();
    }

    private List<String> indexNames(String table) {
        return jdbc.queryForList("SELECT name FROM pragma_index_list('" + table + "')", String.class);
    }

    @Test
    void createsTheDirectMessageHotPathIndexesIdempotently() {
        initializer.initialize();
        // A second startup must tolerate the indexes already being present.
        initializer.initialize();

        List<String> messageIndexes = indexNames("direct_message");
        assertTrue(messageIndexes.contains("dm_direct_message_conv_sent_idx"));
        assertTrue(messageIndexes.contains("dm_direct_message_conv_id_idx"));
        assertTrue(messageIndexes.contains("dm_direct_message_sender_idx"));

        List<String> participantIndexes = indexNames("direct_message_participants");
        assertEquals(2, participantIndexes.size());
        assertTrue(participantIndexes.contains("dm_direct_message_participants_person_idx"));
        assertTrue(participantIndexes.contains("dm_direct_message_participants_conversation_idx"));
    }

    @Test
    void aMissingTableDoesNotStopStartup() {
        jdbc.execute("DROP TABLE direct_message_participants");

        initializer.initialize();

        assertTrue(indexNames("direct_message").contains("dm_direct_message_conv_sent_idx"));
    }
}
