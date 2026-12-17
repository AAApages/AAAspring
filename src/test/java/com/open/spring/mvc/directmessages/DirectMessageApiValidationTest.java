package com.open.spring.mvc.directmessages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.util.ReflectionTestUtils;

import com.open.spring.mvc.directmessages.DirectMessageApiController.SendMessageRequest;
import com.open.spring.mvc.directmessages.DirectMessageConversationService.Access;
import com.open.spring.mvc.directmessages.DirectMessageConversationService.Access.Outcome;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;
import com.open.spring.mvc.reactions.MessageReactionService;

/** HTTP validation edge cases for sending and editing direct messages. */
class DirectMessageApiValidationTest {

    private DirectMessageService service;
    private DirectMessageConversationService conversations;
    private PersonJpaRepository people;
    private DirectMessageApiController controller;
    private Person alice;
    private DirectMessageConversation conversation;

    private static Person person(Long id, String uid) {
        Person person = new Person();
        ReflectionTestUtils.setField(person, "id", id);
        person.setUid(uid);
        person.setName(uid);
        person.setRoles(new ArrayList<>(List.of("ROLE_STUDENT")));
        return person;
    }

    private static UserDetails signedIn(String uid) {
        return User.withUsername(uid).password("unused").build();
    }

    @BeforeEach
    void setUp() {
        service = mock(DirectMessageService.class);
        conversations = mock(DirectMessageConversationService.class);
        people = mock(PersonJpaRepository.class);
        controller = new DirectMessageApiController(service, conversations, people, mock(MessageReactionService.class));
        alice = person(1L, "alice");
        Person bob = person(2L, "bob");
        when(people.findByUid("alice")).thenReturn(alice);
        conversation = new DirectMessageConversation(new ArrayList<>(List.of(alice, bob)));
        ReflectionTestUtils.setField(conversation, "id", 7L);
        when(conversations.access(7L, alice)).thenReturn(new Access(conversation, Outcome.ALLOWED));
    }

    @Test
    void aWhitespaceOnlyMessageIs400EvenWhenTheWhitespaceIsUnicode() {
        ResponseEntity<Object> response = controller.postMessage(
                signedIn("alice"), 7L, new SendMessageRequest("\u2003", null));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("body is required", ((Map<?, ?>) response.getBody()).get("error"));
        verify(service, never()).postMessage(any(), any(), anyString(), any());
    }

    @Test
    void anImageWithBlankTextIsStillAValidMessage() {
        when(service.postMessage(any(), any(), anyString(), any()))
                .thenReturn(DirectMessageEvent.builder().id(1L).build());

        ResponseEntity<Object> response = controller.postMessage(
                signedIn("alice"), 7L, new SendMessageRequest("   ", "data:image/png;base64,abc"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(service).postMessage(conversation, alice, "", "data:image/png;base64,abc");
    }

    @Test
    void anEditThatIsTooLongIsMappedTo400() {
        when(service.editMessage(conversation, alice, 42L, "too long"))
                .thenThrow(new IllegalArgumentException("body is too long"));

        ResponseEntity<Object> response = controller.editMessage(
                signedIn("alice"), 7L, 42L, new SendMessageRequest("too long", null));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("body is too long", ((Map<?, ?>) response.getBody()).get("error"));
    }
}
