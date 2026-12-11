package com.open.spring.mvc.assignments;

import static com.open.spring.mvc.assignments.AssignmentCreatorFixtures.admin;
import static com.open.spring.mvc.assignments.AssignmentCreatorFixtures.assignment;
import static com.open.spring.mvc.assignments.AssignmentCreatorFixtures.student;
import static com.open.spring.mvc.assignments.AssignmentCreatorFixtures.teacher;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.open.spring.mvc.aiconnections.AiConnectionService;
import com.open.spring.mvc.aiconnections.AiProvider;
import com.open.spring.mvc.person.Person;

/** Who may scan, the key requirement and one scan per assignment. */
class SimilarityScanServiceTest {

    private final SimilarityScanJpaRepository scans = mock(SimilarityScanJpaRepository.class);
    private final SimilarityFlagJpaRepository flags = mock(SimilarityFlagJpaRepository.class);
    private final AssignmentJpaRepository assignments = mock(AssignmentJpaRepository.class);
    private final AiConnectionService connections = mock(AiConnectionService.class);
    private final SimilarityScanRunner runner = new SimilarityScanRunner(mock(SimilarityScanJob.class), scans);
    private final SimilarityScanService service = new SimilarityScanService(scans, flags, assignments,
            new AssignmentAuthorizationService(), connections, runner);
    private final Person niko = teacher(3L, "niko");

    @BeforeEach
    void setUp() {
        when(assignments.existsById(7L)).thenReturn(true);
        when(connections.credential(anyLong(), any())).thenReturn(Optional.empty());
        when(connections.credential(3L, AiProvider.ocs)).thenReturn(Optional.of("teacher-key"));
        when(scans.save(any())).thenAnswer(invocation -> {
            SimilarityScanEntity scan = invocation.getArgument(0);
            if (scan.getId() == null) {
                scan.setId(30L);
            }
            return scan;
        });
    }

    @Test
    void aTeacherWithAKeyStartsAScan() {
        SimilarityScanService.ScanResult result = service.start(7L, niko);
        assertEquals(SimilarityScanService.Outcome.SCAN_STARTED, result.outcome());
        assertEquals(SimilarityScanEntity.Status.RUNNING, result.scan().getStatus());
        assertEquals(3L, result.scan().getStartedById());
    }

    @Test
    void noOcsKeyMeansAiKeyRequired() {
        Person ada = admin(4L, "ada");
        when(connections.credential(4L, AiProvider.groq)).thenReturn(Optional.of("groq-key"));
        assertEquals(SimilarityScanService.Outcome.AI_KEY_REQUIRED, service.start(7L, ada).outcome());
        verify(scans, never()).save(any());
    }

    @Test
    void aSecondScanWhileOneRunsIsRefused() {
        assertEquals(true, runner.claim(7L));
        SimilarityScanEntity running = new SimilarityScanEntity();
        running.setId(29L);
        when(scans.findFirstByAssignmentIdAndStatusOrderByIdDesc(7L, SimilarityScanEntity.Status.RUNNING))
                .thenReturn(Optional.of(running));
        SimilarityScanService.ScanResult result = service.start(7L, niko);
        assertEquals(SimilarityScanService.Outcome.SCAN_RUNNING, result.outcome());
        assertEquals(29L, result.scan().getId());
    }

    @Test
    void aRunningRowFromAnotherServerAlsoRefusesAndReleasesTheClaim() {
        when(scans.findFirstByAssignmentIdAndStatusOrderByIdDesc(7L, SimilarityScanEntity.Status.RUNNING))
                .thenReturn(Optional.of(new SimilarityScanEntity()));
        assertEquals(SimilarityScanService.Outcome.SCAN_RUNNING, service.start(7L, niko).outcome());
        assertEquals(true, runner.claim(7L));
    }

    @Test
    void studentsCreatorsAndGradersAreNotPermitted() {
        Person hop = student(5L, "hop");
        Assignment owned = assignment(7L, "frq-1", hop);
        owned.setAssignedGraders(new java.util.ArrayList<>(List.of(hop)));
        when(connections.credential(5L, AiProvider.ocs)).thenReturn(Optional.of("student-key"));
        assertEquals(SimilarityScanService.Outcome.NOT_PERMITTED, service.start(7L, hop).outcome());
        assertEquals(SimilarityScanService.Outcome.NOT_PERMITTED, service.latest(7L, hop).outcome());
        assertEquals(SimilarityScanService.Outcome.NOT_PERMITTED, service.pair(7L, 1L, hop).outcome());
        assertEquals(SimilarityScanService.Outcome.NOT_PERMITTED, service.start(7L, null).outcome());
    }

    @Test
    void latestScanAndPairsBelongToTheAssignment() {
        assertEquals(SimilarityScanService.Outcome.ASSIGNMENT_NOT_FOUND, service.latest(8L, niko).outcome());
        assertEquals(SimilarityScanService.Outcome.NO_SCAN, service.latest(7L, niko).outcome());

        SimilarityScanEntity otherAssignment = new SimilarityScanEntity();
        otherAssignment.setId(12L);
        otherAssignment.setAssignmentId(99L);
        SimilarityFlagEntity flag = new SimilarityFlagEntity();
        flag.setId(1L);
        flag.setScanId(12L);
        when(flags.findById(1L)).thenReturn(Optional.of(flag));
        when(scans.findById(12L)).thenReturn(Optional.of(otherAssignment));
        assertEquals(SimilarityScanService.Outcome.FLAG_NOT_FOUND, service.pair(7L, 1L, niko).outcome());

        otherAssignment.setAssignmentId(7L);
        assertEquals(SimilarityScanService.Outcome.PAIR_FOUND, service.pair(7L, 1L, niko).outcome());
    }
}
