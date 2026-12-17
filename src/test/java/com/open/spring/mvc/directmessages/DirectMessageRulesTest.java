package com.open.spring.mvc.directmessages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.open.spring.mvc.person.Person;

class DirectMessageRulesTest {

    private static Person person(long id, String uid) {
        Person person = new Person();
        ReflectionTestUtils.setField(person, "id", id);
        person.setUid(uid);
        person.setName(uid);
        return person;
    }

    @Test
    void newMessageAllowsAnImageWithoutText() {
        String text = DirectMessageRules.validNewMessage("   ", "data:image/png;base64,abc");

        assertEquals("", text);
    }

    @Test
    void newMessageTrimsTextAndRejectsBlankWithoutAnImage() {
        assertEquals("hello", DirectMessageRules.validNewMessage("  hello  ", null));
        assertThrows(IllegalArgumentException.class,
                () -> DirectMessageRules.validNewMessage("   ", null));
        assertThrows(IllegalArgumentException.class,
                () -> DirectMessageRules.validNewMessage("\u2003", null));
        assertThrows(IllegalArgumentException.class,
                () -> DirectMessageRules.validNewMessage(null, " "));
    }

    @Test
    void newMessageRejectsTooLongTextAndCallRecords() {
        assertThrows(IllegalArgumentException.class,
                () -> DirectMessageRules.validNewMessage("x".repeat(DirectMessageService.MAX_BODY_LENGTH + 1), null));
        assertThrows(IllegalArgumentException.class,
                () -> DirectMessageRules.validNewMessage("hi [[call:started|1|DM|2]]", null));
    }

    @Test
    void textBodyTrimsAndRejectsBlankOrTooLong() {
        assertEquals("record", DirectMessageRules.validTextBody("  record  "));
        assertThrows(IllegalArgumentException.class, () -> DirectMessageRules.validTextBody(null));
        assertThrows(IllegalArgumentException.class, () -> DirectMessageRules.validTextBody("   "));
        assertThrows(IllegalArgumentException.class,
                () -> DirectMessageRules.validTextBody("x".repeat(DirectMessageService.MAX_BODY_LENGTH + 1)));
    }

    @Test
    void participantMatchingUsesIdsNotObjectIdentity() {
        Person loadedCopy = person(1L, "different-uid");
        Person outsider = person(9L, "outsider");
        List<Person> participants = List.of(person(1L, "alice"), person(2L, "bob"));

        assertTrue(DirectMessageRules.containsParticipant(participants, loadedCopy));
        assertFalse(DirectMessageRules.containsParticipant(participants, outsider));
        assertFalse(DirectMessageRules.containsParticipant(participants, null));
    }

    @Test
    void dedupeDropsRequesterNullsAndRepeatedIds() {
        Person alice = person(1L, "alice");
        Person bob = person(2L, "bob");
        Person bobCopy = person(2L, "bob-copy");
        Person carol = person(3L, "carol");

        List<Person> deduped = DirectMessageRules.dedupeParticipants(
                Arrays.asList(bob, null, alice, bobCopy, carol), alice);

        assertEquals(List.of(bob, carol), deduped);
    }

    @Test
    void senderAndRecordRulesKeepOwnershipAndCallRecordsProtected() {
        Person alice = person(1L, "alice");
        Person bob = person(2L, "bob");
        DirectMessageConversation conversation = new DirectMessageConversation(new ArrayList<>(List.of(alice, bob)));

        DirectMessage message = new DirectMessage(conversation, alice, "hello");
        DirectMessageRules.requireSender(message, alice);
        assertThrows(SecurityException.class, () -> DirectMessageRules.requireSender(message, bob));

        message.setDeleted(true);
        assertThrows(IllegalStateException.class, () -> DirectMessageRules.requireNotDeleted(message));

        DirectMessage record = new DirectMessage(conversation, alice, "[[call:started|1|DM|2]]");
        assertThrows(SecurityException.class, () -> DirectMessageRules.requireNotCallRecord(record, "deleted"));
    }
}
