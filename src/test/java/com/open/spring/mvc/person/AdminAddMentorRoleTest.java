package com.open.spring.mvc.person;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.test.util.ReflectionTestUtils;

/** An admin giving the Mentor role by hand, from the "Add Role to User" form. */
public class AdminAddMentorRoleTest {

    private static final String UID = "fake-test-mentor";

    @Mock private PersonJpaRepository personJpaRepository;
    @Mock private PersonRoleJpaRepository personRoleJpaRepository;

    private final List<PersonRole> catalogue = new ArrayList<>();
    private PersonViewController controller;
    private Person person;

    @BeforeEach
    public void setup() {
        MockitoAnnotations.openMocks(this);
        PersonDetailsService service = new PersonDetailsService();
        ReflectionTestUtils.setField(service, "personJpaRepository", personJpaRepository);
        ReflectionTestUtils.setField(service, "personRoleJpaRepository", personRoleJpaRepository);
        controller = new PersonViewController();
        ReflectionTestUtils.setField(controller, "repository", service);

        // A role table with no Mentor in it, as on a server where no mentor has signed in yet
        when(personRoleJpaRepository.findByName(any())).thenAnswer(call -> catalogue.stream()
                .filter(role -> role.getName().equals(call.getArgument(0))).findFirst().orElse(null));
        when(personRoleJpaRepository.save(any(PersonRole.class))).thenAnswer(call -> {
            catalogue.add(call.getArgument(0));
            return call.getArgument(0);
        });

        person = new Person();
        person.setUid(UID);
        person.setRoles(new ArrayList<>(List.of("ROLE_USER")));
        when(personJpaRepository.findByUid(UID)).thenReturn(person);
    }

    private static Authentication signedInAs(String role) {
        User user = new User("fake-test-actor", "unused", List.of(new SimpleGrantedAuthority(role)));
        return new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities());
    }

    private String add(String actorRole, String roleName) {
        return controller.personRoleUpdateSave(
                signedInAs(actorRole), new PersonViewController.PersonRoleDto(UID), roleName);
    }

    @Test
    public void anAdminGivesMentorEvenBeforeTheRoleExists() {
        assertEquals("redirect:/mvc/person/read", add("ROLE_ADMIN", "ROLE_MENTOR"));

        assertEquals(List.of("ROLE_USER", "ROLE_MENTOR"), person.getRoles());
        assertEquals(List.of("ROLE_MENTOR"), catalogue.stream().map(PersonRole::getName).toList());
        verify(personJpaRepository).save(person);
    }

    @Test
    public void someoneWhoIsNotAnAdminChangesNothing() {
        add("ROLE_TEACHER", "ROLE_MENTOR");

        assertEquals(List.of("ROLE_USER"), person.getRoles());
        assertTrue(catalogue.isEmpty());
        verify(personJpaRepository, never()).save(any(Person.class));
    }

    @Test
    public void noOtherRoleNameIsMadeByTheForm() {
        add("ROLE_ADMIN", "ROLE_FAKE_TEST");

        assertEquals(List.of("ROLE_USER"), person.getRoles());
        verify(personRoleJpaRepository, never()).save(any(PersonRole.class));
    }

    @Test
    public void theFormOffersMentor() throws IOException {
        try (InputStream form = getClass().getResourceAsStream("/templates/person/update-roles.html")) {
            String html = new String(form.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(html.contains("name=\"roleName\" value=\"ROLE_MENTOR\""));
        }
    }
}
