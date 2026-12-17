package com.open.spring.mvc.directmessages;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.push.PushNotificationService;
import com.open.spring.mvc.reactions.MessageReactionService;
import com.open.spring.mvc.reactions.Reaction;

/**
 * Public facade and transaction boundary for direct messages. Conversation access,
 * message operations, reactions, read tracking, search, typing, validation, and
 * real-time delivery each live in focused collaborators in this package; the facade
 * keeps the existing service API used by controllers and other features stable.
 */
@Service
public class DirectMessageService {

    public static final String DM_TOPIC_PREFIX = "/topic/dm/";
    /** Typing and read frames go to the conversation's topic plus this; DirectMessageTopicGuard allows it. */
    public static final String STATUS_TOPIC_SUFFIX = "/status";
    public static final int MAX_BODY_LENGTH = 2000; // matches @Column(length = 2000) on DirectMessage.body
    public static final int MIN_SEARCH_LENGTH = 2;
    public static final int MAX_SEARCH_LENGTH = 100;
    public static final int MAX_SEARCH_RESULTS = 50;
    /** Typing signals: at most one per person per conversation in this window. */
    public static final long TYPING_THROTTLE_MILLIS = 2000;

    private final DirectMessageConversationService conversationService;
    private final DirectMessageMessageService messageService;
    private final DirectMessageReactionService reactionOperations;
    private final DirectMessageReadTracker readTracker;
    private final DirectMessageSearchService searchService;
    private final DirectMessageTypingService typingService;

    @Autowired
    public DirectMessageService(DirectMessageConversationService conversationService,
            DirectMessageJpaRepository messageRepository,
            DirectMessageReadStateJpaRepository readStateRepository,
            SimpMessagingTemplate messagingTemplate,
            PushNotificationService pushNotificationService,
            MessageReactionService messageReactionService) {
        this.conversationService = conversationService;
        DirectMessageEvents events = new DirectMessageEvents(messagingTemplate, pushNotificationService);
        this.readTracker = new DirectMessageReadTracker(readStateRepository, messageRepository, events);
        this.searchService = new DirectMessageSearchService(messageRepository);
        this.typingService = new DirectMessageTypingService(events);
        this.messageService = new DirectMessageMessageService(messageRepository, conversationService,
                messageReactionService, events, readTracker, typingService);
        this.reactionOperations = new DirectMessageReactionService(messageRepository, messageReactionService, events);
    }

    // Compatibility constructor for existing unit tests/callers that wire repositories directly.
    public DirectMessageService(DirectMessageConversationJpaRepository conversationRepository,
            DirectMessageJpaRepository messageRepository,
            DirectMessageReadStateJpaRepository readStateRepository,
            SimpMessagingTemplate messagingTemplate,
            PushNotificationService pushNotificationService,
            MessageReactionService messageReactionService) {
        this(new DirectMessageConversationService(conversationRepository), messageRepository, readStateRepository,
                messagingTemplate, pushNotificationService, messageReactionService);
    }

    void setClock(Clock clock) {
        typingService.setClock(clock);
        readTracker.setClock(clock);
    }

    int typingSignalCount() {
        return typingService.trackedEntries();
    }

    /** What one other participant has read; the nulls mean they haven't read anything yet. */
    public record ReadMarker(String uid, String name, Long lastReadMessageId, String readAt) {
    }

    public record UnreadSender(String uid, String name) {
    }

    /**
     * {@code people} is every distinct person with at least one unread message for
     * the viewer (the notification badge counts people, not messages), most recent
     * first; {@code unreadByConversation} is the unread message count per conversation.
     */
    public record UnreadSummary(List<UnreadSender> people, Map<Long, Long> unreadByConversation) {
    }

    /**
     * One message a search found. {@code excerpt} is plain text around the match, never
     * HTML, so the page can show it without sanitising it.
     */
    public record SearchHit(Long id, Long conversationId, String senderUid, String senderName,
            String sentAt, String excerpt) {
    }

    /** Finds/reuses a 1:1 conversation, or creates a new group conversation (see conversation service). */
    @Transactional
    public DirectMessageConversation getOrCreateConversation(Person requester, List<Person> others) {
        return conversationService.getOrCreateConversation(requester, others);
    }

    /** The security boundary: only participants may read or post in a conversation. */
    public boolean isParticipant(DirectMessageConversation conversation, Person person) {
        return conversationService.isParticipant(conversation, person);
    }

    @Transactional(readOnly = true)
    public List<DirectMessage> getMessages(DirectMessageConversation conversation) {
        return messageService.getMessages(conversation);
    }

    @Transactional
    public DirectMessageEvent postMessage(DirectMessageConversation conversation, Person sender, String body) {
        return postMessage(conversation, sender, body, null);
    }

    /** {@code image} is an optional data URL; a message may be an image with no text. */
    @Transactional
    public DirectMessageEvent postMessage(DirectMessageConversation conversation, Person sender,
            String body, String image) {
        return messageService.postMessage(conversation, sender, body, image);
    }

    /**
     * A call's start or end (CallRecords): saved and sent like a message, but it doesn't
     * mark the conversation read for the author, and only a call's start is pushed to others.
     */
    @Transactional
    public DirectMessageEvent postRecord(Long conversationId, Person author, String record, boolean notify) {
        return messageService.postRecord(conversationId, author, record, notify);
    }

    /**
     * Only the original sender may edit, and only while the message hasn't been deleted.
     * A call's record can't be edited or introduced by an edit.
     * {@code noRollbackFor}: these are expected caller-handled outcomes, not failures.
     */
    @Transactional(noRollbackFor = {NoSuchElementException.class, SecurityException.class, IllegalStateException.class,
            IllegalArgumentException.class})
    public DirectMessage editMessage(
            DirectMessageConversation conversation, Person requester, Long messageId, String newBody) {
        return messageService.editMessage(conversation, requester, messageId, newBody);
    }

    /**
     * Soft-delete: the row stays for history ordering and read markers, its body is cleared
     * and reactions are removed after commit. Same ownership and call-record rules as editing.
     */
    @Transactional(noRollbackFor = {NoSuchElementException.class, SecurityException.class})
    public void deleteMessage(DirectMessageConversation conversation, Person requester, Long messageId) {
        messageService.deleteMessage(conversation, requester, messageId);
    }

    /** Adds or removes a reaction and broadcasts the refreshed reaction list after commit. */
    @Transactional(noRollbackFor = {NoSuchElementException.class, IllegalStateException.class})
    public List<MessageReactionService.ReactionSummary> setReaction(DirectMessageConversation conversation,
            Person person, Long messageId, Reaction reaction, boolean on) {
        return reactionOperations.setReaction(conversation, person, messageId, reaction, on);
    }

    @Transactional(readOnly = true)
    public UnreadSummary getUnreadSummary(Person person) {
        return readTracker.unreadSummary(person);
    }

    /** Messages in the person's conversations matching the query, newest first. */
    @Transactional(readOnly = true, noRollbackFor = IllegalArgumentException.class)
    public List<SearchHit> searchMessages(Person person, String query) {
        return searchService.search(person, query, null);
    }

    /** Same as {@link #searchMessages(Person, String)}, limited to one conversation when given. */
    @Transactional(readOnly = true, noRollbackFor = IllegalArgumentException.class)
    public List<SearchHit> searchMessages(Person person, String query, Long conversationId) {
        return searchService.search(person, query, conversationId);
    }

    /** Marks everything currently in the conversation as read for the person. */
    @Transactional
    public void markRead(DirectMessageConversation conversation, Person person) {
        readTracker.markRead(conversation, person);
    }

    /** Tells others the person is typing, throttled per conversation/person; returns whether broadcast. */
    public boolean typing(DirectMessageConversation conversation, Person person) {
        return typingService.typing(conversation, person);
    }

    /** Tells others the person stopped typing only if a start signal went out first. */
    public boolean stoppedTyping(DirectMessageConversation conversation, Person person) {
        return typingService.stoppedTyping(conversation, person);
    }

    /** What everyone except the viewer has read in the conversation. */
    @Transactional(readOnly = true)
    public List<ReadMarker> readMarkers(DirectMessageConversation conversation, Person viewer) {
        return readTracker.readMarkers(conversation, viewer);
    }
}
