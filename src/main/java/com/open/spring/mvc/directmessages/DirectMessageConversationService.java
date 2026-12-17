package com.open.spring.mvc.directmessages;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.open.spring.mvc.person.Person;

/**
 * Conversation lookup, participant access, and 1:1 reuse. Kept separate from the
 * message service so controllers and other features can ask who may see a
 * conversation without going through message operations or repositories.
 */
@Service
public class DirectMessageConversationService {

    private final DirectMessageConversationJpaRepository conversationRepository;

    public DirectMessageConversationService(DirectMessageConversationJpaRepository conversationRepository) {
        this.conversationRepository = conversationRepository;
    }

    /** Every conversation the person participates in, with participants fetched. */
    @Transactional(readOnly = true)
    public List<DirectMessageConversation> conversationsFor(Person person) {
        return conversationRepository.findByParticipantsContaining(person);
    }

    @Transactional(readOnly = true)
    public Optional<DirectMessageConversation> findById(Long id) {
        return conversationRepository.findById(id);
    }

    /**
     * The access decision for a conversation-scoped route: allowed with the conversation,
     * or missing/forbidden. Compared by id because Person.equals() is unreliable across JPA loads.
     */
    public record Access(DirectMessageConversation conversation, Outcome outcome) {
        public enum Outcome {
            ALLOWED, NOT_FOUND, FORBIDDEN
        }

        static Access allowed(DirectMessageConversation conversation) {
            return new Access(conversation, Outcome.ALLOWED);
        }

        static Access notFound() {
            return new Access(null, Outcome.NOT_FOUND);
        }

        static Access forbidden() {
            return new Access(null, Outcome.FORBIDDEN);
        }

        public boolean allowed() {
            return outcome == Outcome.ALLOWED;
        }
    }

    /** Loads a conversation and checks the person is one of its participants. */
    @Transactional(readOnly = true)
    public Access access(Long id, Person person) {
        Optional<DirectMessageConversation> conversationOpt = conversationRepository.findById(id);
        if (conversationOpt.isEmpty()) {
            return Access.notFound();
        }
        DirectMessageConversation conversation = conversationOpt.get();
        return isParticipant(conversation, person) ? Access.allowed(conversation) : Access.forbidden();
    }

    /** The security boundary: only participants may read or post in a conversation. */
    @Transactional(readOnly = true)
    public boolean isParticipant(DirectMessageConversation conversation, Person person) {
        return DirectMessageRules.containsParticipant(conversation.getParticipants(), person);
    }

    /**
     * Finds or creates the conversation between {@code requester} and {@code others}.
     * A 1:1 conversation is reused through one indexed participant query; a group of
     * 3+ people always gets a brand-new conversation. A reused conversation's
     * participants load lazily, so callers outside the transaction should use its id
     * or reload it rather than reading {@code getParticipants()} on the returned copy.
     */
    @Transactional
    public DirectMessageConversation getOrCreateConversation(Person requester, List<Person> others) {
        if (requester == null) {
            throw new IllegalArgumentException("requester is required");
        }
        if (others == null || others.isEmpty()) {
            throw new IllegalArgumentException("at least one other participant is required");
        }

        List<Person> dedupedOthers = DirectMessageRules.dedupeParticipants(others, requester);
        if (dedupedOthers.size() == 1) {
            List<DirectMessageConversation> existing =
                    conversationRepository.findOneToOne(requester, dedupedOthers.get(0));
            if (!existing.isEmpty()) {
                return existing.get(0);
            }
        }

        List<Person> participants = new ArrayList<>();
        participants.add(requester);
        participants.addAll(dedupedOthers);
        return conversationRepository.save(new DirectMessageConversation(participants));
    }
}
