package com.open.spring.mvc.directmessages;

import java.util.List;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.push.PushNotificationService;
import com.open.spring.mvc.reactions.MessageReactionService;

/**
 * The outbound side of direct messages: STOMP frames, after-commit delivery, and phone
 * push notifications. Keeping this behind one class leaves the service free to focus on
 * persistence rules and gives every frame builder a single place to change.
 */
final class DirectMessageEvents {

    private final SimpMessagingTemplate messagingTemplate;
    private final PushNotificationService pushNotificationService;

    DirectMessageEvents(SimpMessagingTemplate messagingTemplate,
            PushNotificationService pushNotificationService) {
        this.messagingTemplate = messagingTemplate;
        this.pushNotificationService = pushNotificationService;
    }

    void sendMessage(DirectMessageEvent event) {
        messagingTemplate.convertAndSend(
                DirectMessageService.DM_TOPIC_PREFIX + event.getConversationId(), event);
    }

    void sendStatus(Long conversationId, DirectMessageStatusEvent event) {
        messagingTemplate.convertAndSend(
                DirectMessageService.DM_TOPIC_PREFIX + conversationId + DirectMessageService.STATUS_TOPIC_SUFFIX,
                event);
    }

    void sendReactions(Long conversationId, Long messageId,
            List<MessageReactionService.ReactionSummary> reactions) {
        messagingTemplate.convertAndSend(DirectMessageService.DM_TOPIC_PREFIX + conversationId,
                DirectMessageEvent.builder()
                        .id(messageId)
                        .conversationId(conversationId)
                        .type("reactions")
                        .reactions(reactions)
                        .build());
    }

    /**
     * Everyone else in the conversation gets a phone notification once this commits.
     * The socket topic only reaches tabs that are open; push reaches a locked phone.
     * Tapping it opens the conversation; one tag per conversation so a burst of
     * messages collapses into the newest instead of stacking up.
     */
    void notifyOthers(DirectMessageConversation conversation, Person sender, String body) {
        String url = "/dm?dm=" + conversation.getId();
        String tag = "dm-" + conversation.getId();
        for (Person participant : conversation.getParticipants()) {
            if (participant != null && participant.getId() != null
                    && !participant.getId().equals(sender.getId())) {
                pushNotificationService.notifyPerson(participant, sender.getName(), body, url, tag);
            }
        }
    }

    /** Runs once the current transaction commits, or right away outside one. */
    static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
