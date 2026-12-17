package com.open.spring.mvc.directmessages;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import com.open.spring.mvc.person.Person;

public interface DirectMessageReadStateJpaRepository extends JpaRepository<DirectMessageReadState, Long> {

    Optional<DirectMessageReadState> findByConversationAndPerson(DirectMessageConversation conversation, Person person);

    /** Read markers are rendered with each reader's uid and name, so load the person with the row. */
    @EntityGraph(attributePaths = "person")
    List<DirectMessageReadState> findByConversation(DirectMessageConversation conversation);
}
