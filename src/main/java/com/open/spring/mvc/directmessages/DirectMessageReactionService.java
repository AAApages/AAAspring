package com.open.spring.mvc.directmessages;

import java.util.List;
import java.util.NoSuchElementException;

import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.reactions.ChatType;
import com.open.spring.mvc.reactions.MessageReactionService;
import com.open.spring.mvc.reactions.Reaction;

/**
 * Reactions on direct messages. A reaction is not a message: it sends no push,
 * changes no unread state, and its frame is emitted after the transaction commits
 * with the reaction list read fresh at that moment.
 */
final class DirectMessageReactionService {

    private final DirectMessageJpaRepository messageRepository;
    private final MessageReactionService reactionService;
    private final DirectMessageEvents events;

    DirectMessageReactionService(DirectMessageJpaRepository messageRepository,
            MessageReactionService reactionService, DirectMessageEvents events) {
        this.messageRepository = messageRepository;
        this.reactionService = reactionService;
        this.events = events;
    }

    List<MessageReactionService.ReactionSummary> setReaction(DirectMessageConversation conversation,
            Person person, Long messageId, Reaction reaction, boolean on) {
        DirectMessage message = messageRepository.findByIdAndConversation(messageId, conversation)
                .orElseThrow(() -> new NoSuchElementException("Message not found"));
        DirectMessageRules.requireNotDeleted(message);

        String key = String.valueOf(messageId);
        if (on) {
            reactionService.add(ChatType.DM, conversation.getId(), key, person, reaction);
        } else {
            reactionService.remove(ChatType.DM, conversation.getId(), key, person, reaction);
        }
        List<MessageReactionService.ReactionSummary> reactions =
                reactionService.forMessage(ChatType.DM, conversation.getId(), key);

        Long conversationId = conversation.getId();
        DirectMessageEvents.afterCommit(() -> events.sendReactions(conversationId, messageId,
                reactionService.forMessageNow(ChatType.DM, conversationId, key)));
        return reactions;
    }
}
