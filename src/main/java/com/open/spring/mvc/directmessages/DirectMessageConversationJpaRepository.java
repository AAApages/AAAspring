package com.open.spring.mvc.directmessages;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.open.spring.mvc.person.Person;

public interface DirectMessageConversationJpaRepository extends JpaRepository<DirectMessageConversation, Long> {

    /**
     * Every conversation {@code person} is a participant of, with participants loaded
     * up front so listing conversations avoids N+1 queries. The join drives from the
     * person's participant rows; DISTINCT collapses the joined participant rows.
     */
    @Query("""
            SELECT DISTINCT c FROM DirectMessageConversation c JOIN c.participants p
            WHERE p = :person
            """)
    @EntityGraph(attributePaths = "participants")
    List<DirectMessageConversation> findByParticipantsContaining(@Param("person") Person person);

    @Override
    @EntityGraph(attributePaths = "participants")
    Optional<DirectMessageConversation> findById(Long id);

    /**
     * The reusable 1:1 conversation between two people, if one exists. Starts from the
     * requester's participant rows rather than scanning every conversation, and loads
     * no collection so the query stays a single database round-trip.
     */
    @Query("""
            SELECT c FROM DirectMessageConversation c JOIN c.participants p
            WHERE p = :requester
              AND SIZE(c.participants) = 2
              AND :other MEMBER OF c.participants
            ORDER BY c.id ASC
            """)
    List<DirectMessageConversation> findOneToOne(
            @Param("requester") Person requester, @Param("other") Person other);

    /**
     * Whether the person with {@code uid} is a participant of conversation {@code id}. One
     * query, no lazy loading, so the chat socket's {@code DirectMessageTopicGuard} can ask it
     * outside a transaction.
     */
    boolean existsByIdAndParticipantsUid(Long id, String uid);
}
