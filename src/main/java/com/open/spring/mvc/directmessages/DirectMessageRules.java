package com.open.spring.mvc.directmessages;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.open.spring.mvc.calls.CallRecord;
import com.open.spring.mvc.person.Person;

/**
 * Pure direct-message business rules shared by the HTTP controller and the service:
 * body/image validation, participant matching, and message ownership. Keeping these
 * here means the controller and service cannot drift into accepting different messages.
 */
final class DirectMessageRules {

    private DirectMessageRules() {
    }

    /**
     * Validates a new message and returns the trimmed text to store. An image on its
     * own is a valid message; text is only required when there is no image.
     */
    static String validNewMessage(String body, String image) {
        String text = body == null ? "" : body.trim();
        boolean hasImage = image != null && !image.isBlank();
        if ((body == null || body.isBlank()) && !hasImage) {
            throw new IllegalArgumentException("body is required");
        }
        if (text.length() > DirectMessageService.MAX_BODY_LENGTH) {
            throw new IllegalArgumentException("body is too long");
        }
        if (CallRecord.isIn(text)) {
            throw new IllegalArgumentException("A message can't hold a call's record");
        }
        return text;
    }

    /** Validates a text-only body (an edit or a call record) and returns its trimmed form. */
    static String validTextBody(String body) {
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("body is required");
        }
        String text = body.trim();
        if (text.length() > DirectMessageService.MAX_BODY_LENGTH) {
            throw new IllegalArgumentException("body is too long");
        }
        return text;
    }

    /** A person may not type a call's record into a chat; only Spring writes those. */
    static void rejectCallRecord(String body) {
        if (CallRecord.isIn(body)) {
            throw new IllegalArgumentException("A message can't hold a call's record");
        }
    }

    /** Whether {@code target} is one of {@code people}, compared by id so loaded copies still match. */
    static boolean containsParticipant(List<Person> people, Person target) {
        if (people == null || target == null || target.getId() == null) {
            return false;
        }
        return people.stream()
                .anyMatch(person -> person != null && target.getId().equals(person.getId()));
    }

    /** The other participants, without nulls, duplicates, or the requester. */
    static List<Person> dedupeParticipants(List<Person> others, Person requester) {
        Set<Long> seenIds = new LinkedHashSet<>();
        List<Person> deduped = new ArrayList<>();
        for (Person person : others) {
            if (person == null || person.getId() == null || person.getId().equals(requester.getId())) {
                continue;
            }
            if (seenIds.add(person.getId())) {
                deduped.add(person);
            }
        }
        return deduped;
    }

    static void requireSender(DirectMessage message, Person requester) {
        if (requester == null || message.getSender() == null || message.getSender().getId() == null
                || !message.getSender().getId().equals(requester.getId())) {
            throw new SecurityException("Not the message sender");
        }
    }

    static void requireNotCallRecord(DirectMessage message, String action) {
        if (CallRecord.isRecord(message.getBody())) {
            throw new SecurityException("A call's record can't be " + action);
        }
    }

    static void requireNotDeleted(DirectMessage message) {
        if (message.isDeleted()) {
            throw new IllegalStateException("Message was deleted");
        }
    }
}
