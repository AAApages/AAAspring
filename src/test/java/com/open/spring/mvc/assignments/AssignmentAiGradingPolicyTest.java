package com.open.spring.mvc.assignments;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.S3uploads.FileHandler;
import com.open.spring.mvc.aiconnections.AiGradingRouter;

/** Final score bands with provider responses stubbed rather than live AI calls. */
class AssignmentAiGradingPolicyTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AiGradingRouter router = mock(AiGradingRouter.class);
    private final AssignmentAiGradingService grader = new AssignmentAiGradingService(
            mapper, mock(FileHandler.class), router, "https://api.github.com", "", "");

    @ParameterizedTest
    @CsvSource({"0, .55", ".55, .55", ".649999, .55", ".65, .75", ".650001, .75",
            ".75, .75", ".799999, .75", ".8, .85", ".800001, .85", ".81, .85", ".85, .85",
            ".874999, .85", ".875, .9", ".875001, .9", ".9, .9"})
    void selectsOnlyFourBandsWithUpwardTiesOnBothRubricScales(double fraction, double band) throws Exception {
        for (double points : new double[] {1, 10, 100}) {
            for (boolean fallback : List.of(false, true)) {
                reply((fallback ? 1 : points) * fraction, 4, null);
                var result = grader.grade(submission(points, fallback, false));
                assertEquals("graded", result.status());
                assertEquals(points * band, result.grade(), 1e-9);
                assertEquals(fallback, result.usedDefaultRubric());
            }
        }
    }

    @Test
    void instructionsAllowSmallMistakesWithoutInventingRequirements() throws Exception {
        reply(0.9, 4, null);
        assertEquals(0.9, grader.grade(submission(1, true, false)).grade());
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(router).generate(prompt.capture(), isNull(), eq(0));
        String text = prompt.getValue();
        assertTrue(text.contains(AssignmentRubricService.gradingPolicy(1)));
        assertTrue(text.contains("including small mistakes or imperfections"));
        assertTrue(text.contains("Do not require extra depth"));
        assertTrue(text.contains("do not invent implied requirements"));
        assertTrue(text.contains("do not deduct repeatedly"));
        assertTrue(text.contains("only four final AI scores"));
        assertTrue(text.contains("a 5 is reserved for a separate batch-review pass"));
    }

    @ParameterizedTest
    @ValueSource(doubles = {1, 10, 100})
    void rejectsInvalidScoresInsteadOfInventingTheMinimum(double points) throws Exception {
        for (boolean fallback : List.of(false, true)) {
            for (double fraction : new double[] {-0.01, 0.900001, 0.93}) {
                reply((fallback ? 1 : points) * fraction, 4, null);
                assertEquals("failed", grader.grade(submission(points, fallback, false)).status());
            }
            reply(0, 4, null);
            when(router.generate(anyString(), isNull(), anyInt())).thenReturn("not JSON");
            assertEquals("failed", grader.grade(submission(points, fallback, false)).status());
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {1, 10, 100})
    void weightsProportionalHacksBeforeSelectingTheFinalBand(double points) throws Exception {
        for (boolean fallback : List.of(false, true)) {
            double scale = fallback ? 1 : points;
            var work = submission(points, fallback, true);
            // Raw total 0.856 maps to 0.85. Rounding hacks first would incorrectly give 0.90.
            reply(0, 4, List.of(hack("Hack #1", scale * 0.9), hack("Hack #2", scale * 0.79)));
            assertEquals(points * 0.85, grader.grade(work).grade(), 1e-9);
            // A weighted 0.81 also becomes 0.85 rather than being saved as an intermediate grade.
            reply(0, 4, List.of(hack("Hack #1", scale * 0.9), hack("Hack #2", scale * 0.675)));
            assertEquals(points * 0.85, grader.grade(work).grade(), 1e-9);
            reply(0, 2, List.of(hack("Hack #1", 0), hack("Hack #2", 0)));
            assertEquals(points * 0.55, grader.grade(work).grade(), 1e-9);
            reply(0, 4, List.of(hack("Hack #1", scale * 0.91), hack("Hack #2", 0)));
            assertEquals("failed", grader.grade(work).status());
            reply(0, 4, List.of(hack("Hack #1", 0)));
            assertEquals("failed", grader.grade(work).status());
        }
    }

    @ParameterizedTest
    @CsvSource({".649999, .55", ".65, .75", ".650001, .75", ".799999, .75", ".8, .85",
            ".800001, .85", ".874999, .85", ".875, .9", ".875001, .9"})
    void weightedBoundariesAlsoRoundTiesUp(double fraction, double band) throws Exception {
        for (double points : new double[] {1, 10, 100}) {
            reply(0, 4, List.of(hack("Hack #1", points * fraction), hack("Hack #2", points * fraction)));
            assertEquals(points * band, grader.grade(submission(points, false, true)).grade(), 1e-9);
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {1, 10, 100})
    void oldNinetyPercentRubricFallsBackUntilRefreshed(double points) throws Exception {
        var work = submission(points, false, false);
        work.getAssignment().setAiRubric("Score " + points * 0.9 + " — Strong\nScore 0 — Missing");
        reply(0.9, 4, null);
        var result = grader.grade(work);
        assertTrue(result.usedDefaultRubric());
        assertEquals(points * 0.9, result.grade(), 1e-9);
        verify(router).generate(contains(Assignment.DEFAULT_AI_RUBRIC), isNull(), eq(0));
    }

    @Test
    void fractionalWeightsDoNotPushAnExactTieIntoTheLowerBand() throws Exception {
        var work = submission(1, false, true);
        work.getAssignment().setHackWeights("[{\"hack\":\"Hack #1\",\"weight\":0.1},"
                + "{\"hack\":\"Hack #2\",\"weight\":0.2}]");
        reply(0, 4, List.of(hack("Hack #1", 0.875), hack("Hack #2", 0.875)));
        assertEquals(0.9, grader.grade(work).grade());
    }

    @Test
    void readableStarterOrIncorrectWorkGetsMinimumButInaccessibleWorkDoesNot() throws Exception {
        for (String answer : List.of("Unchanged starter code", "Entirely incorrect answer")) {
            var work = submission(1, true, false);
            work.setContent(Map.of("type", "text", "text", answer));
            reply(0, 2, null);
            assertEquals(0.55, grader.grade(work).grade());
        }
        var work = submission(1, true, false);
        work.setContent(Map.of("type", "file", "url", "https://example.test/unavailable.pdf"));
        assertEquals("not_gradeable", grader.grade(work).status());
    }

    @ParameterizedTest
    @ValueSource(doubles = {1, 10, 100, 0.25, 0.5})
    void rubricReadinessRequiresCurrentPolicyAndAllFourScaledTiers(double points) {
        String rubric = currentRubric(points);
        assertTrue(AssignmentRubricService.isAiRubricReady(rubric, points));
        assertFalse(AssignmentRubricService.isAiRubricReady(
                rubric.replace(AssignmentRubricService.SCORING_POLICY_VERSION, ""), points));
        assertFalse(AssignmentRubricService.isAiRubricReady(
                AssignmentRubricService.SCORING_POLICY_VERSION + "\nScore " + points * 0.93
                        + " — Exceptional\nScore 0 — Missing", points));
        assertFalse(AssignmentRubricService.isAiRubricReady(rubric + "\nScore 0 — Missing", points));
    }

    private String currentRubric(double points) {
        StringBuilder text = new StringBuilder(AssignmentRubricService.SCORING_POLICY_VERSION);
        for (double fraction : new double[] {0.9, 0.85, 0.75, 0.55}) {
            text.append("\nScore ").append(Math.round(points * fraction * 100) / 100.0).append(" — Assignment criteria");
        }
        return text.toString();
    }

    private void reply(double score, int quality, List<Map<String, Object>> hacks) throws Exception {
        var response = new java.util.LinkedHashMap<String, Object>();
        response.put("score", score);
        response.put("quality", quality);
        response.put("feedback", "Assessment of the stated requirements.");
        if (hacks != null) response.put("hacks", hacks);
        when(router.generate(anyString(), isNull(), anyInt())).thenReturn(mapper.writeValueAsString(response));
    }

    private Map<String, Object> hack(String name, double score) {
        return Map.of("hack", name, "score", score);
    }

    private AssignmentSubmission submission(double points, boolean fallback, boolean weighted) {
        Assignment assignment = new Assignment();
        assignment.setPoints(points);
        if (!fallback) assignment.setAiRubric(currentRubric(points));
        if (weighted) {
            assignment.setHackWeights("[{\"hack\":\"Hack #1\",\"weight\":60,\"instructions\":\"Add lives\"},"
                    + "{\"hack\":\"Hack #2\",\"weight\":40,\"instructions\":\"Add a button\"}]");
        }
        AssignmentSubmission work = new AssignmentSubmission();
        work.setAssignment(assignment);
        work.setContent(Map.of("type", "text", "text", "Student work"));
        return work;
    }
}
