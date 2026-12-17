package com.open.spring.mvc.directmessages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/**
 * The real DM repository queries against SQLite with Hibernate-generated tables: entity graphs
 * are checked by reading associations after the repository call (no open transaction), and the
 * 1:1 reuse and unread queries are executed rather than stubbed.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(DirectMessageTableInitializer.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class DirectMessagePersistenceTest {

    private static final Path DATABASE = createDatabaseFile();

    @DynamicPropertySource
    static void sqlite(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE + "?journal_mode=WAL&busy_timeout=5000");
        registry.add("spring.datasource.driver-class-name", () -> "org.sqlite.JDBC");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create");
    }

    private static Path createDatabaseFile() {
        try {
            return Files.createTempFile("direct-messages-test", ".db");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void deleteDatabase() throws IOException {
        Files.deleteIfExists(DATABASE);
        Files.deleteIfExists(Path.of(DATABASE + "-wal"));
        Files.deleteIfExists(Path.of(DATABASE + "-shm"));
    }

    @Autowired private PersonJpaRepository people;
    @Autowired private DirectMessageConversationJpaRepository conversations;
    @Autowired private DirectMessageJpaRepository messages;
    @Autowired private DirectMessageReadStateJpaRepository readStates;
    @Autowired private DirectMessageTableInitializer initializer;
    @Autowired private JdbcTemplate jdbc;

    private Person alice;
    private Person bob;
    private Person carol;

    private Person account(String uid) {
        String unique = uid + UUID.randomUUID().toString().replace("-", "").substring(0, 6);
        return people.save(new Person(unique + "@example.com", unique, "password", "sid-" + unique,
                unique + " Name", null, false, "ROLE_STUDENT"));
    }

    @BeforeEach
    void setUp() {
        initializer.initialize();
        jdbc.execute("DELETE FROM direct_message_read_state");
        jdbc.execute("DELETE FROM direct_message");
        jdbc.execute("DELETE FROM direct_message_participants");
        jdbc.execute("DELETE FROM direct_message_conversation");
        alice = account("alice");
        bob = account("bob");
        carol = account("carol");
    }

    private DirectMessageConversation conversation(Person... participants) {
        return conversations.save(new DirectMessageConversation(new ArrayList<>(List.of(participants))));
    }

    private DirectMessage message(DirectMessageConversation conversation, Person sender, String body) {
        return messages.save(new DirectMessage(conversation, sender, body));
    }

    @Test
    void conversationListingAndFindByIdLoadParticipantsOnceAndWithoutDuplicates() {
        DirectMessageConversation withBob = conversation(alice, bob);
        DirectMessageConversation withCarol = conversation(alice, carol);

        List<DirectMessageConversation> listed = conversations.findByParticipantsContaining(alice);
        assertEquals(2, listed.size());
        assertTrue(listed.stream().anyMatch(c -> c.getId().equals(withBob.getId())));
        assertTrue(listed.stream().anyMatch(c -> c.getId().equals(withCarol.getId())));
        assertTrue(listed.stream().allMatch(c -> c.getParticipants().size() == 2));

        DirectMessageConversation loaded = conversations.findById(withBob.getId()).orElseThrow();
        assertEquals(2, loaded.getParticipants().size());
    }

    @Test
    void oneToOneLookupReusesOnlyTheDirectThreadInEitherDirection() {
        DirectMessageConversation direct = conversation(alice, bob);
        conversation(alice, bob, carol);

        assertEquals(List.of(direct.getId()),
                conversations.findOneToOne(alice, bob).stream().map(DirectMessageConversation::getId).toList());
        assertEquals(List.of(direct.getId()),
                conversations.findOneToOne(bob, alice).stream().map(DirectMessageConversation::getId).toList());
        assertTrue(conversations.findOneToOne(alice, carol).isEmpty());
    }

    @Test
    void unreadCountsStopAtTheCallersReadMarkerAndIgnoreTheCallersOwnMessages() {
        DirectMessageConversation conversation = conversation(alice, bob);
        DirectMessage first = message(conversation, bob, "one");
        message(conversation, bob, "two");
        message(conversation, bob, "three");
        message(conversation, alice, "mine");

        List<UnreadMessageCount> before = messages.countUnreadBySender(alice);
        assertEquals(1, before.size());
        assertEquals(conversation.getId(), before.get(0).conversationId());
        assertEquals(bob.getUid(), before.get(0).senderUid());
        assertEquals(3L, before.get(0).unreadCount());

        DirectMessageReadState state = new DirectMessageReadState(conversation, alice);
        state.setLastReadMessageId(first.getId());
        readStates.save(state);

        List<UnreadMessageCount> after = messages.countUnreadBySender(alice);
        assertEquals(1, after.size());
        assertEquals(2L, after.get(0).unreadCount());
    }

    @Test
    void historySearchAndReadStateQueriesFetchTheirEntitiesForDetachedUse() {
        DirectMessageConversation conversation = conversation(alice, bob);
        message(conversation, bob, "<strong>Lunch</strong> at noon");

        List<DirectMessage> history = messages.findByConversationOrderBySentAtAsc(conversation);
        assertEquals(1, history.size());
        assertEquals(bob.getUid(), history.get(0).getSender().getUid());

        List<DirectMessage> found = messages.findSearchCandidates(alice, "%lunch%", PageRequest.of(0, 10));
        assertEquals(1, found.size());
        assertEquals(conversation.getId(), found.get(0).getConversation().getId());
        assertEquals(bob.getUid(), found.get(0).getSender().getUid());

        DirectMessageReadState state = new DirectMessageReadState(conversation, bob);
        state.setLastReadMessageId(found.get(0).getId());
        readStates.save(state);
        List<DirectMessageReadState> markers = readStates.findByConversation(conversation);
        assertEquals(1, markers.size());
        assertEquals(bob.getUid(), markers.get(0).getPerson().getUid());
    }
}
