package com.open.spring.mvc.directmessages;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.open.spring.mvc.person.Person;

/**
 * Read-state bookkeeping for direct messages: moving markers forward, unread summaries,
 * and the "Seen" markers shown for other participants. It shares its clock with the
 * service so tests can control both typing and read timestamps.
 */
final class DirectMessageReadTracker {

    private final DirectMessageReadStateJpaRepository readStateRepository;
    private final DirectMessageJpaRepository messageRepository;
    private final DirectMessageEvents events;
    private Clock clock = Clock.systemUTC();

    DirectMessageReadTracker(DirectMessageReadStateJpaRepository readStateRepository,
            DirectMessageJpaRepository messageRepository, DirectMessageEvents events) {
        this.readStateRepository = readStateRepository;
        this.messageRepository = messageRepository;
        this.events = events;
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** Marks everything currently in the conversation as read for {@code person}. */
    void markRead(DirectMessageConversation conversation, Person person) {
        messageRepository.findTopByConversationOrderByIdDesc(conversation)
                .ifPresent(latest -> advanceReadMarker(conversation, person, latest.getId()));
    }

    /** Moves the marker forward, never backward; only a move is broadcast, after commit. */
    void advanceReadMarker(DirectMessageConversation conversation, Person person, Long messageId) {
        DirectMessageReadState state = readStateRepository.findByConversationAndPerson(conversation, person)
                .orElseGet(() -> new DirectMessageReadState(conversation, person));
        Long current = state.getLastReadMessageId();
        if (current == null || current < messageId) {
            Instant readAt = clock.instant();
            state.setLastReadMessageId(messageId);
            state.setLastReadAt(readAt);
            readStateRepository.save(state);
            // Only a marker that moved is news; re-reading the same message tells nobody anything.
            // It goes out once saved, so nobody sees "Seen" for a read that rolled back.
            DirectMessageStatusEvent event = DirectMessageStatusEvent.read(
                    conversation.getId(), person.getUid(), person.getName(), messageId, readAt.toString());
            events.afterCommit(() -> events.sendStatus(conversation.getId(), event));
        }
    }

    DirectMessageService.UnreadSummary unreadSummary(Person person) {
        Map<String, DirectMessageService.UnreadSender> people = new LinkedHashMap<>();
        Map<Long, Long> unreadByConversation = new LinkedHashMap<>();
        for (UnreadMessageCount row : messageRepository.countUnreadBySender(person)) {
            people.putIfAbsent(row.senderUid(),
                    new DirectMessageService.UnreadSender(row.senderUid(), row.senderName()));
            unreadByConversation.merge(row.conversationId(), row.unreadCount(), Long::sum);
        }
        return new DirectMessageService.UnreadSummary(List.copyOf(people.values()), unreadByConversation);
    }

    /** What everyone except {@code viewer} has read in the conversation. */
    List<DirectMessageService.ReadMarker> readMarkers(DirectMessageConversation conversation, Person viewer) {
        Map<Long, DirectMessageReadState> statesByPerson = new LinkedHashMap<>();
        for (DirectMessageReadState state : readStateRepository.findByConversation(conversation)) {
            statesByPerson.put(state.getPerson().getId(), state);
        }
        List<DirectMessageService.ReadMarker> markers = new ArrayList<>();
        for (Person participant : conversation.getParticipants()) {
            if (participant.getId().equals(viewer.getId())) {
                continue;
            }
            DirectMessageReadState state = statesByPerson.get(participant.getId());
            markers.add(new DirectMessageService.ReadMarker(
                    participant.getUid(),
                    participant.getName(),
                    state == null ? null : state.getLastReadMessageId(),
                    state == null || state.getLastReadAt() == null ? null : state.getLastReadAt().toString()));
        }
        return markers;
    }
}
