package com.open.spring.mvc.calls;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

/**
 * Who is connected to each room right now, and who was removed from it, in memory (like
 * GroupChatPresenceService), filled from what Spring's connection to each room hears
 * (CallConnectionService). Galène names each connection (one browser tab) by its client id, and
 * one person can have two, so people are counted once by identity. It also remembers who each pass
 * Spring gave out was made for, since Galène names a person only by their identity, which can't be
 * turned back into a uid.
 */
@Component
public class CallPresence {

    private final Map<String, Map<String, CallParticipant>> connections = new HashMap<>();
    private final Map<String, Set<String>> removedIdentities = new HashMap<>();
    private final Map<String, CallParticipant> passHolders = new HashMap<>();

    public synchronized void joined(String room, String connection, CallParticipant participant) {
        connections.computeIfAbsent(room, key -> new LinkedHashMap<>()).put(connection, participant);
    }

    /** True when the connection was counted; false for one Spring sent out on joining, or one already gone. */
    public synchronized boolean left(String room, String connection) {
        Map<String, CallParticipant> inRoom = connections.get(room);
        return inRoom != null && inRoom.remove(connection) != null;
    }

    /** Everyone connected to the room, once each however many connections they have. */
    public synchronized Collection<CallParticipant> present(String room) {
        Map<String, CallParticipant> byIdentity = new LinkedHashMap<>();
        connections.getOrDefault(room, Map.of()).values()
                .forEach(participant -> byIdentity.putIfAbsent(participant.identity(), participant));
        return List.copyOf(byIdentity.values());
    }

    public synchronized boolean isPresent(String room, String identity) {
        return connections.getOrDefault(room, Map.of()).values().stream()
                .anyMatch(participant -> participant.identity().equals(identity));
    }

    /** The room's connections, connection id to person, to compare with Galène's list when Spring catches up. */
    public synchronized Map<String, CallParticipant> connections(String room) {
        return Map.copyOf(connections.getOrDefault(room, Map.of()));
    }

    public synchronized void markRemoved(String room, String identity) {
        removedIdentities.computeIfAbsent(room, key -> new HashSet<>()).add(identity);
    }

    public synchronized Set<String> removed(String room) {
        return Set.copyOf(removedIdentities.getOrDefault(room, Set.of()));
    }

    /** Spring gave this person a pass: remember whose identity it is and the roles the rules name. */
    public synchronized void rememberPass(CallParticipant participant) {
        passHolders.put(participant.identity(), participant);
    }

    /** Who the latest pass with this identity was made for, or null if Spring restarted since. */
    public synchronized CallParticipant holderOf(String identity) {
        return passHolders.get(identity);
    }

    /** The call ended: its connections and removals end with it. */
    public synchronized void clear(String room) {
        connections.remove(room);
        removedIdentities.remove(room);
    }
}
