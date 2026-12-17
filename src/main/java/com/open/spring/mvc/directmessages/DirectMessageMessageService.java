package com.open.spring.mvc.directmessages;

import java.util.List;
import java.util.NoSuchElementException;

import org.springframework.dao.DataAccessException;

import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.reactions.ChatType;
import com.open.spring.mvc.reactions.MessageReactionService;

import lombok.extern.slf4j.Slf4j;

/**
 * Message read/write operations for direct messages: history, sending, call records,
 * editing, and soft deletion. Transactions live on the public facade that calls this
 * class, so validation and realtime side effects run in the caller's transaction.
 */
@Slf4j
final class DirectMessageMessageService {

    private final DirectMessageJpaRepository messageRepository;
    private final DirectMessageConversationService conversationService;
    private final MessageReactionService reactionService;
    private final DirectMessageEvents events;
    private final DirectMessageReadTracker readTracker;
    private final DirectMessageTypingService typingService;

    DirectMessageMessageService(DirectMessageJpaRepository messageRepository,
            DirectMessageConversationService conversationService,
            MessageReactionService reactionService,
            DirectMessageEvents events,
            DirectMessageReadTracker readTracker,
            DirectMessageTypingService typingService) {
        this.messageRepository = messageRepository;
        this.conversationService = conversationService;
        this.reactionService = reactionService;
        this.events = events;
        this.readTracker = readTracker;
        this.typingService = typingService;
    }

    List<DirectMessage> getMessages(DirectMessageConversation conversation) {
        return messageRepository.findByConversationOrderBySentAtAsc(conversation);
    }

    DirectMessageEvent postMessage(DirectMessageConversation conversation, Person sender, String body, String image) {
        String text = DirectMessageRules.validNewMessage(body, image);
        DirectMessageEvent event = save(conversation, sender, text, image);

        // Posting in a conversation means the sender has caught up on it.
        readTracker.advanceReadMarker(conversation, sender, event.getId());
        // And that they stopped typing: pages drop the sender's "typing" when the message arrives.
        typingService.forget(conversation, sender);

        events.sendMessage(event);
        events.notifyOthers(conversation, sender, body);
        return event;
    }

    DirectMessageEvent postRecord(Long conversationId, Person author, String record, boolean notify) {
        DirectMessageConversation conversation = conversationService.findById(conversationId)
                .orElseThrow(() -> new NoSuchElementException("Conversation not found"));
        String text = DirectMessageRules.validTextBody(record);
        DirectMessageEvent event = save(conversation, author, text, null);
        events.sendMessage(event);
        if (notify) {
            events.notifyOthers(conversation, author, record);
        }
        return event;
    }

    // Saves the message and builds the frame that tells the conversation's topic about it.
    private DirectMessageEvent save(DirectMessageConversation conversation, Person sender, String text, String image) {
        DirectMessage message = messageRepository.save(new DirectMessage(conversation, sender, text, image));
        return DirectMessageEvent.builder()
                .id(message.getId())
                .conversationId(conversation.getId())
                .type("message")
                .senderUid(sender.getUid())
                .senderName(sender.getName())
                .senderPfp(sender.getPfp())
                .body(text)
                .image(image)
                .sentAt(message.getSentAt().toString())
                .build();
    }

    DirectMessage editMessage(DirectMessageConversation conversation, Person requester,
            Long messageId, String newBody) {
        DirectMessageRules.rejectCallRecord(newBody);
        DirectMessage message = messageRepository.findByIdAndConversation(messageId, conversation)
                .orElseThrow(() -> new NoSuchElementException("Message not found"));
        DirectMessageRules.requireSender(message, requester);
        DirectMessageRules.requireNotCallRecord(message, "changed");
        DirectMessageRules.requireNotDeleted(message);
        String text = DirectMessageRules.validTextBody(newBody);

        message.setBody(text);
        message.setEdited(true);
        messageRepository.save(message);

        DirectMessageEvent event = DirectMessageEvent.builder()
                .id(message.getId())
                .conversationId(conversation.getId())
                .senderUid(requester.getUid())
                .senderName(requester.getName())
                .body(text)
                .sentAt(message.getSentAt().toString())
                .type("edited")
                .edited(true)
                .build();
        events.sendMessage(event);
        return message;
    }

    void deleteMessage(DirectMessageConversation conversation, Person requester, Long messageId) {
        DirectMessage message = messageRepository.findByIdAndConversation(messageId, conversation)
                .orElseThrow(() -> new NoSuchElementException("Message not found"));
        DirectMessageRules.requireSender(message, requester);
        DirectMessageRules.requireNotCallRecord(message, "deleted");
        if (message.isDeleted()) {
            return;
        }

        message.setDeleted(true);
        message.setBody("");
        messageRepository.save(message);
        // A tombstone shows no reactions, so remove them after the delete commits; a reaction-table
        // failure must never undo the delete itself.
        Long conversationId = conversation.getId();
        DirectMessageEvents.afterCommit(() -> removeReactions(conversationId, messageId));

        DirectMessageEvent event = DirectMessageEvent.builder()
                .id(message.getId())
                .conversationId(conversation.getId())
                .senderUid(requester.getUid())
                .senderName(requester.getName())
                .sentAt(message.getSentAt().toString())
                .type("deleted")
                .deleted(true)
                .build();
        events.sendMessage(event);
    }

    /** Removes a deleted message's reactions. The delete is already done, so a failure is only logged. */
    private void removeReactions(Long conversationId, Long messageId) {
        try {
            reactionService.removeAllFor(ChatType.DM, conversationId, String.valueOf(messageId));
        } catch (DataAccessException e) {
            log.warn("Could not remove the reactions of deleted message {} in conversation {}",
                    messageId, conversationId, e);
        }
    }
}
