package com.weeklyroster.rosterimport;

import com.weeklyroster.entity.*;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.repository.*;
import com.weeklyroster.rosterimport.dto.*;
import com.weeklyroster.rosterimport.dto.HistoricalImportDraftUpdateRequest.DraftCellCorrection;
import com.weeklyroster.rosterimport.dto.HistoricalImportDraftUpdateRequest.DraftRowCorrection;
import com.weeklyroster.rosterimport.entity.HistoricalImportBatch;
import com.weeklyroster.rosterimport.entity.ImportBatchStatus;
import com.weeklyroster.rosterimport.repository.HistoricalImportRepository;
import com.weeklyroster.rosterimport.service.HistoricalImportConflictValidationService;
import com.weeklyroster.rosterimport.service.HistoricalImportDraftService;
import com.weeklyroster.rosterimport.service.HistoricalImportStagingService;
import com.weeklyroster.rosterimport.validation.EmployeeMatchStatus;
import com.weeklyroster.rosterimport.validation.ImportIssueCode;
import com.weeklyroster.rosterimport.validation.ImportIssueSeverity;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:sqlite:target/test-wrms-p3-draft.db?busy_timeout=30000&journal_mode=WAL",
        "wrms.dev.credential-mirror.enabled=false"
})
class HistoricalImportDraftAndConflictTest {

    @Autowired
    private HistoricalImportStagingService stagingService;

    @Autowired
    private HistoricalImportDraftService draftService;

    @Autowired
    private HistoricalImportConflictValidationService conflictValidationService;

    @Autowired
    private HistoricalImportRepository historicalImportRepository;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private ShiftRepository shiftRepository;

    @Autowired
    private RosterCycleRepository cycleRepository;

    @Autowired
    private RosterAssignmentRepository assignmentRepository;

    @Autowired
    private HolidayRepository holidayRepository;

    @Autowired
    private LeaveRequestRepository leaveRequestRepository;

    @Test
    @DisplayName("Allows Admin draft edits with original provenance preservation, rejects invalid IDs, enforces status & optimistic version")
    void draftEditingLifecycleAndConcurrency() {
        Employee emp = employeeRepository.findByActiveTrueOrderByIdAsc().stream().findFirst().orElseThrow();
        String csv = "Emp Code,Employee Name,2024-04-01,2024-04-02\n"
                + "UNKNOWN_CODE,Unknown Alias Person,CUSTOM_SHIFT,L\n";

        HistoricalImportBatchDTO staged = stagingService.stageImportBytes(
                csv.getBytes(StandardCharsets.UTF_8), "draft_edit.csv", "text/csv", "admin", null);
        assertEquals(0, staged.version());

        int rowNum = staged.extractedRoster().rows().get(0).rowNumber();

        // Reject non-existent employee ID
        assertThrows(BusinessException.class, () -> draftService.updateDraft(
                staged.id(),
                new HistoricalImportDraftUpdateRequest(
                        0L, null,
                        List.of(new DraftRowCorrection("CSV", rowNum, 999999L, null, null, List.of()))),
                "admin"));

        // Valid draft correction: map employee + correct shift + mark second day weeklyOff
        HistoricalImportDraftUpdateRequest validUpdate = new HistoricalImportDraftUpdateRequest(
                0L,
                "Resolved during review",
                List.of(new DraftRowCorrection(
                        "CSV",
                        rowNum,
                        emp.getId(),
                        null,
                        null,
                        List.of(
                                new DraftCellCorrection(LocalDate.of(2024, 4, 1), null, null, "MORNING", false),
                                new DraftCellCorrection(LocalDate.of(2024, 4, 2), null, null, null, true)
                        )
                ))
        );

        HistoricalImportBatchDTO updated = draftService.updateDraft(staged.id(), validUpdate, "admin");
        assertTrue(updated.version() > 0L, "JPA @Version must increment on draft update");
        NormalizedRosterRowDTO updatedRow = updated.extractedRoster().rows().get(0);
        assertEquals(emp.getId(), updatedRow.employeeMatch().matchedEmployeeId());
        assertEquals("Unknown Alias Person", updatedRow.originalEmployeeLabel());
        assertTrue(updatedRow.manuallyMapped());
        assertEquals(ShiftType.MORNING, updatedRow.cells().get(0).normalizedShift());
        assertEquals("CUSTOM_SHIFT", updatedRow.cells().get(0).originalRawValue());
        assertTrue(updatedRow.cells().get(0).manuallyEdited());
        assertEquals(ShiftType.OFF, updatedRow.cells().get(1).normalizedShift());
        assertEquals("L", updatedRow.cells().get(1).originalRawValue());

        HistoricalImportConflictReportDTO report = conflictValidationService.validateBatch(updated.id());
        assertTrue(report.canConfirm());
        assertEquals(0, report.errorCount());

        // Stale expectedVersion rejected (concurrent draft protection)
        assertThrows(BusinessException.class, () -> draftService.updateDraft(
                staged.id(),
                new HistoricalImportDraftUpdateRequest(0L, "Stale overwrite", List.of()),
                "admin"));

        // Editing rejected once status is IMPORTED or ROLLED_BACK
        HistoricalImportBatch batchEntity = historicalImportRepository.findById(staged.id()).orElseThrow();
        batchEntity.setStatus(ImportBatchStatus.IMPORTED);
        historicalImportRepository.saveAndFlush(batchEntity);
        assertThrows(BusinessException.class, () -> draftService.updateDraft(
                staged.id(),
                new HistoricalImportDraftUpdateRequest(null, "Post-import edit", List.of()),
                "admin"));

        batchEntity.setStatus(ImportBatchStatus.ROLLED_BACK);
        historicalImportRepository.saveAndFlush(batchEntity);
        assertThrows(BusinessException.class, () -> draftService.updateDraft(
                staged.id(),
                new HistoricalImportDraftUpdateRequest(null, "Post-rollback edit", List.of()),
                "admin"));
    }

    @Test
    @DisplayName("Detects cycle exact/partial overlaps, locked/published cycles, existing assignments, holidays, approved leaves, ambiguous & unmatched rows")
    void conflictDetectionCoversAllRules() {
        List<Employee> activeEmps = employeeRepository.findByActiveTrueOrderByIdAsc();
        assertTrue(activeEmps.size() >= 2);
        Employee emp1 = activeEmps.get(0);
        Employee emp2 = activeEmps.get(1);
        Shift morning = shiftRepository.findByShiftType(ShiftType.MORNING).orElseThrow();

        // Week A: 2024-05-06 (Mon) .. 2024-05-12 (Sun) -> Existing PUBLISHED cycle + existing assignment on 2024-05-06
        LocalDate weekAStart = LocalDate.of(2024, 5, 6);
        RosterCycle publishedCycle = new RosterCycle();
        publishedCycle.setStartDate(weekAStart);
        publishedCycle.setEndDate(weekAStart.plusDays(6));
        publishedCycle.setStatus(RosterStatus.PUBLISHED);
        publishedCycle.setGenerationMode(GenerationMode.MANUAL);
        publishedCycle.setGeneratedAt(LocalDateTime.now());
        publishedCycle = cycleRepository.saveAndFlush(publishedCycle);

        RosterAssignment existingAsg = new RosterAssignment();
        existingAsg.setCycle(publishedCycle);
        existingAsg.setEmployee(emp1);
        existingAsg.setShift(morning);
        existingAsg.setRosterDate(weekAStart);
        existingAsg.setWeeklyOff(false);
        existingAsg.setOnLeave(false);
        assignmentRepository.saveAndFlush(existingAsg);

        // Week B: 2024-05-13 (Mon) .. 2024-05-19 (Sun) -> Partial overlap LOCKED cycle on 2024-05-15..2024-05-21
        LocalDate partialLockedStart = LocalDate.of(2024, 5, 15);
        RosterCycle lockedCycle = new RosterCycle();
        lockedCycle.setStartDate(partialLockedStart);
        lockedCycle.setEndDate(partialLockedStart.plusDays(6));
        lockedCycle.setStatus(RosterStatus.LOCKED);
        lockedCycle.setGenerationMode(GenerationMode.MANUAL);
        lockedCycle.setGeneratedAt(LocalDateTime.now());
        cycleRepository.saveAndFlush(lockedCycle);

        // Holiday on 2024-05-14 + Approved Leave for emp2 on 2024-05-16
        holidayRepository.saveAndFlush(new Holiday("Test Historical Festival", LocalDate.of(2024, 5, 14), "Historical", true));
        LeaveRequest lr = new LeaveRequest();
        lr.setEmployee(emp2);
        lr.setStartDate(LocalDate.of(2024, 5, 16));
        lr.setEndDate(LocalDate.of(2024, 5, 16));
        lr.setReason("Historical approved leave");
        lr.setStatus(LeaveStatus.APPROVED);
        lr.setRequestedAt(LocalDateTime.now());
        leaveRequestRepository.saveAndFlush(lr);

        // Duplicate same-name employee to verify AMBIGUOUS detection
        Employee dupA = new Employee();
        dupA.setEmployeeCode("H3DUP1");
        dupA.setFirstName("SameName");
        dupA.setLastName("Worker");
        dupA.setEmail("h3dup1@example.com");
        dupA.setGender(Gender.MALE);
        dupA.setActive(true);
        employeeRepository.saveAndFlush(dupA);

        Employee dupB = new Employee();
        dupB.setEmployeeCode("H3DUP2");
        dupB.setFirstName("SameName");
        dupB.setLastName("Worker");
        dupB.setEmail("h3dup2@example.com");
        dupB.setGender(Gender.MALE);
        dupB.setActive(true);
        employeeRepository.saveAndFlush(dupB);

        String csv = "Emp Code,Employee Name,2024-05-06,2024-05-14,2024-05-16,2024-05-17\n"
                + emp1.getEmployeeCode() + "," + emp1.getFirstName() + " " + emp1.getLastName() + ",M,G,E,N\n"
                + emp1.getEmployeeCode() + "," + emp1.getFirstName() + " " + emp1.getLastName() + ",M,G,E,N\n"
                + emp2.getEmployeeCode() + "," + emp2.getFirstName() + " " + emp2.getLastName() + ",OFF,M,M,BADSHIFT\n"
                + ",SameName Worker,M,G,E,N\n"
                + ",Completely Missing Person,M,G,E,N\n";

        HistoricalImportBatchDTO staged = stagingService.stageImportBytes(
                csv.getBytes(StandardCharsets.UTF_8), "conflicts.csv", "text/csv", "admin", null);

        HistoricalImportConflictReportDTO report = conflictValidationService.validateBatch(staged.id());
        assertFalse(report.canConfirm());
        assertTrue(report.errorCount() > 0);
        assertFalse(report.cycleConflicts().isEmpty());
        assertTrue(report.cycleConflicts().stream().anyMatch(c -> "PUBLISHED".equals(c.existingStatus())));
        assertTrue(report.cycleConflicts().stream().anyMatch(c -> "LOCKED".equals(c.existingStatus())));
        assertFalse(report.assignmentConflicts().isEmpty());
        assertFalse(report.holidayConflicts().isEmpty());
        assertEquals(ImportIssueSeverity.WARNING, report.holidayConflicts().get(0).severity());
        assertFalse(report.leaveConflicts().isEmpty());
        assertEquals(ImportIssueSeverity.ERROR, report.leaveConflicts().get(0).severity());
        assertTrue(report.draftIssues().stream().anyMatch(i -> i.code() == ImportIssueCode.DUPLICATE_ROW));
        assertTrue(report.draftIssues().stream().anyMatch(i -> i.code() == ImportIssueCode.AMBIGUOUS_EMPLOYEE));
        assertTrue(report.draftIssues().stream().anyMatch(i -> i.code() == ImportIssueCode.UNKNOWN_EMPLOYEE));
        assertTrue(report.draftIssues().stream().anyMatch(i -> i.code() == ImportIssueCode.UNKNOWN_SHIFT));
    }
}
