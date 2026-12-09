package com.open.spring.mvc.calls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * The room's people, which Spring hands every page through Galène: names, the roles the rules name,
 * and who a moderator paused. Galène names a person only by their identity.
 */
class CallDirectoryTest {

    private static final String ROOM = "room-1";

    private CallTestStore store;

    @BeforeEach
    void setUp() {
        store = new CallTestStore();
        store.person(1, "ada", "ROLE_USER", "ROLE_STUDENT").setName("Ada Lovelace");
        store.person(2, "niko", "ROLE_USER", "ROLE_STUDENT").setName("Niko");
        store.person(4, "mort", "ROLE_USER", "ROLE_TEACHER").setName("Mr. Mortensen");
    }

    private static CallParticipant participant(String uid, String... roles) {
        return new CallParticipant(CallTestStore.identityOf(uid), uid, Set.of(roles));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> published() {
        ArgumentCaptor<Map<String, Object>> people = ArgumentCaptor.forClass(Map.class);
        verify(store.galene, atLeastOnce()).publish(eq(ROOM), people.capture());
        return people.getValue();
    }

    @Test
    void everyoneConnectedIsListedOnceWithTheirNameAndTheRolesTheRulesName() {
        store.presence.joined(ROOM, "c1", participant("ada", "ROLE_USER", "ROLE_STUDENT"));
        store.presence.joined(ROOM, "c2", participant("ada", "ROLE_USER", "ROLE_STUDENT"));
        store.presence.joined(ROOM, "c3", participant("mort", "ROLE_USER", "ROLE_TEACHER"));

        store.directory.publish(ROOM);

        Map<String, Object> people = published();
        assertEquals(2, people.size());
        assertEquals(Map.of("name", "Ada Lovelace", "roles", List.of("ROLE_STUDENT"), "paused", false, "onDisplay", false),
                people.get(CallTestStore.identityOf("ada")));
        assertEquals(Map.of("name", "Mr. Mortensen", "roles", List.of("ROLE_TEACHER"), "paused", false, "onDisplay", false),
                people.get(CallTestStore.identityOf("mort")));
    }

    @Test
    void someoneAModeratorPausedStaysListedAsPaused() {
        store.presence.joined(ROOM, "c3", participant("mort", "ROLE_TEACHER"));
        store.supervisor.hold(ROOM, participant("niko", "ROLE_STUDENT"));

        store.directory.publish(ROOM);

        assertEquals(Map.of("name", "Niko", "roles", List.of("ROLE_STUDENT"), "paused", true, "onDisplay", false),
                published().get(CallTestStore.identityOf("niko")));
    }

    @Test
    void someoneSpringHasNoAccountForIsListedWithoutAName() {
        store.presence.joined(ROOM, "c9", participant("gone", "ROLE_STUDENT"));

        store.directory.publish(ROOM);

        assertEquals("", ((Map<?, ?>) published().get(CallTestStore.identityOf("gone"))).get("name"));
    }

    @Test
    void uidsStayInSpring() {
        store.presence.joined(ROOM, "c1", participant("ada", "ROLE_STUDENT"));

        store.directory.publish(ROOM);

        assertEquals(Set.of("name", "roles", "paused", "onDisplay"), ((Map<?, ?>) published().get(CallTestStore.identityOf("ada"))).keySet());
    }

    @Test
    void theShareAModeratorPutOnTheDisplayIsMarked() {
        store.presence.joined(ROOM, "c1", participant("ada", "ROLE_STUDENT"));
        store.presence.joined(ROOM, "c2", participant("niko", "ROLE_STUDENT"));
        store.presence.show(ROOM, CallTestStore.identityOf("niko"));

        store.directory.publish(ROOM);

        Map<String, Object> people = published();
        assertEquals(false, ((Map<?, ?>) people.get(CallTestStore.identityOf("ada"))).get("onDisplay"));
        assertEquals(true, ((Map<?, ?>) people.get(CallTestStore.identityOf("niko"))).get("onDisplay"));
    }
}
