package com.open.spring.mvc.directmessages;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;

import com.open.spring.mvc.person.Person;

/**
 * In-memory typing throttle for direct messages. A person's start signal is
 * broadcast at most once per conversation in the throttle window, and a stop
 * is sent only after a start that actually went out.
 */
final class DirectMessageTypingService {

    private static final long ENTRY_MAX_AGE_MILLIS = 60_000;
    private static final int PRUNE_THRESHOLD = 1000;

    private final DirectMessageEvents events;
    private final ConcurrentHashMap<TypingKey, Long> lastTypingSignal = new ConcurrentHashMap<>();
    private Clock clock = Clock.systemUTC();

    DirectMessageTypingService(DirectMessageEvents events) {
        this.events = events;
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** Tells the conversation {@code person} is typing; true when this signal was broadcast. */
    boolean typing(DirectMessageConversation conversation, Person person) {
        long now = clock.millis();
        boolean[] allowed = {false};
        lastTypingSignal.compute(typingKey(conversation, person), (key, last) -> {
            if (last == null || now - last >= DirectMessageService.TYPING_THROTTLE_MILLIS) {
                allowed[0] = true;
                return now;
            }
            return last;
        });
        if (!allowed[0]) {
            return false;
        }
        pruneTypingSignals(now);
        events.sendStatus(conversation.getId(), DirectMessageStatusEvent.typing(
                conversation.getId(), person.getUid(), person.getName()));
        return true;
    }

    /** Sends a stopped-typing frame only when a start signal was sent before it. */
    boolean stoppedTyping(DirectMessageConversation conversation, Person person) {
        if (lastTypingSignal.remove(typingKey(conversation, person)) == null) {
            return false;
        }
        events.sendStatus(conversation.getId(), DirectMessageStatusEvent.stoppedTyping(
                conversation.getId(), person.getUid(), person.getName()));
        return true;
    }

    /** Forgets a person's throttle entry without sending a frame (the message itself ends typing). */
    void forget(DirectMessageConversation conversation, Person person) {
        lastTypingSignal.remove(typingKey(conversation, person));
    }

    /** Keeps the throttle map from growing forever: drops stale entries once it is large. */
    private void pruneTypingSignals(long now) {
        if (lastTypingSignal.size() > PRUNE_THRESHOLD) {
            lastTypingSignal.values().removeIf(last -> now - last > ENTRY_MAX_AGE_MILLIS);
        }
    }

    int trackedEntries() {
        return lastTypingSignal.size();
    }

    private record TypingKey(Long conversationId, Long personId) {
    }

    private static TypingKey typingKey(DirectMessageConversation conversation, Person person) {
        return new TypingKey(conversation.getId(), person.getId());
    }
}
