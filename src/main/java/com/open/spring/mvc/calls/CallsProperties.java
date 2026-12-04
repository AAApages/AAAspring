package com.open.spring.mvc.calls;

import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import lombok.Data;

/** The calls.* settings in application.properties; the safety rules' settings are in CallPolicySettings. */
@Component
@ConfigurationProperties(prefix = "calls")
@Data
public class CallsProperties {

    /** Off: every /api/calls route answers 404 calls_disabled and the call_room table isn't created. */
    private boolean enabled = false;

    /** The exact page origins that may call /api/calls (CallRequestGuard). */
    private List<String> allowedOrigins = new ArrayList<>();

    /** What a call can be for, by the names Pages uses; the first is used when a request names none. */
    private List<String> purposes = new ArrayList<>(List.of("meeting"));

    /**
     * How long a pass lasts. Galène can't take a pass back, so Spring sends out anyone who joins with
     * one it no longer stands behind; a short pass also lets Spring leave an empty room sooner.
     */
    private int tokenTtlSeconds = 60;

    /** Days attendance rows are kept before the nightly clean-up deletes them. */
    private int attendanceDays = 30;

    /** The Galène server that carries the video. */
    private Galene galene = new Galene();

    @Data
    public static class Galene {

        /** Where browsers reach Galène, like https://galene.opencodingsociety.com (served at the root of its host). */
        private String url = "";

        /** The group in groups/<group>.json, with "auto-subgroups": true; each call is the subgroup <group>/<room>. */
        private String group = "ocs";

        /**
         * The key Spring signs passes with: the base64url "k" of the HS256 key in that group's
         * authKeys, at least 32 bytes once decoded. The same value goes in both places.
         */
        private String key = "";

        public boolean isConfigured() {
            return isSet(url) && isSet(group) && isSet(key);
        }

        /** Galène's WebSocket, which browsers and Spring connect to: ws(s)://<host>/ws. */
        public String endpoint() {
            String base = base();
            if (base.startsWith("https://")) {
                return "wss://" + base.substring("https://".length()) + "/ws";
            }
            if (base.startsWith("http://")) {
                return "ws://" + base.substring("http://".length()) + "/ws";
            }
            return base + "/ws";
        }

        /** The name Galène knows a call's room by: <group>/<room>. */
        public String groupOf(String room) {
            return group.trim() + "/" + room;
        }

        /** A pass's aud: the room's URL, which Galène matches by its path /group/<group>/<room>/. */
        public String audience(String room) {
            return base() + "/group/" + groupOf(room) + "/";
        }

        private String base() {
            String base = url.trim();
            return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        }

        private static boolean isSet(String value) {
            return value != null && !value.isBlank();
        }
    }
}
