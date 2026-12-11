package com.open.spring.mvc.assignments;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.aiconnections.AiProvider;
import com.open.spring.mvc.aiconnections.AiProviderClient;

/** Reading OCS Intelligence's verdict defensively. The provider is mocked: no network. */
class SimilarityAiJudgeTest {

    private final AiProviderClient client = mock(AiProviderClient.class);
    private final SimilarityAiJudge judge = new SimilarityAiJudge(client, new ObjectMapper());

    @Test
    void readsTheVerdictWithTheTeachersKeyFromOcsIntelligence() {
        when(client.generate(eq(AiProvider.ocs), eq("teacher-key"), anyString()))
                .thenReturn("{\"similar\": true, \"score\": 87, \"reason\": \"Same helper and the same off-by-one.\"}");
        assertEquals(Optional.of(new SimilarityAiJudge.Verdict(true, 87, "Same helper and the same off-by-one.")),
                judge.judge("teacher-key", "code a", "code b"));
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(client).generate(eq(AiProvider.ocs), eq("teacher-key"), prompt.capture());
        assertTrue(prompt.getValue().contains("code a") && prompt.getValue().contains("code b"));
    }

    @Test
    void findsTheObjectInsideFencesOrProse() {
        assertEquals(Optional.of(new SimilarityAiJudge.Verdict(false, 10, "Different approaches.")),
                judge.parse("Sure!\n```json\n{\"similar\":false,\"score\":10.0,\"reason\":\"Different approaches.\"}\n```"));
        assertEquals(62, judge.parse("{\"similar\":true,\"score\":\"62\",\"reason\":\"x\"}").orElseThrow().score());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", "not json", "{", "{\"similar\":\"yes\",\"score\":50,\"reason\":\"x\"}",
        "{\"similar\":true,\"reason\":\"x\"}", "{\"similar\":true,\"score\":101,\"reason\":\"x\"}",
        "{\"similar\":true,\"score\":-1,\"reason\":\"x\"}", "{\"similar\":true,\"score\":50.5,\"reason\":\"x\"}",
        "{\"similar\":true,\"score\":50}", "{\"similar\":true,\"score\":50,\"reason\":7}", "[1,2]"
    })
    void malformedRepliesGiveNoVerdict(String reply) {
        assertTrue(judge.parse(reply).isEmpty());
    }

    @Test
    void longReasonsAreCut() {
        String reason = "x".repeat(1000);
        assertEquals(SimilarityAiJudge.MAX_REASON_CHARS,
                judge.parse("{\"similar\":true,\"score\":90,\"reason\":\"" + reason + "\"}").orElseThrow().reason().length());
    }

    @Test
    void longTextsAreCutInThePrompt() {
        String prompt = SimilarityAiJudge.prompt("a".repeat(20000), "b");
        assertFalse(prompt.contains("a".repeat(SimilarityAiJudge.MAX_PROMPT_CHARS + 1)));
        assertTrue(prompt.contains("[cut]"));
    }
}
