package com.weeklyroster.rosterimport;

import com.weeklyroster.entity.*;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.repository.*;
import com.weeklyroster.rosterimport.dto.*;
import com.weeklyroster.rosterimport.entity.HistoricalImportBatch;
import com.weeklyroster.rosterimport.entity.ImportBatchStatus;
import com.weeklyroster.rosterimport.repository.HistoricalImportRepository;
import com.weeklyroster.rosterimport.service.*;
import com.weeklyroster.service.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringBootTest
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:sqlite:target/test-wrms-p3-tx.db?busy_timeout=30000&journal_mode=WAL",
        "wrms.dev.credential-mirror.enabled=false"
})
class HistoricalImportConfirmationAndRollbackIntegrationTest {

    @Autowired
    private HistoricalImportStagingService stagingService;

    @Autowired
    private HistoricalImportConfirmationService confirmationService;

    @Autowired
    private HistoricalImportRollbackService rollbackService;

    @Autowired
    private HistoricalImportConflictValidationService conflictValidationService;

    @Autowired
    private RosterFileValidationService fileValidationService;

    @Autowired
    private com.weeklyroster.config.DatabaseWriteCoordinator databaseWriteCoordinator;

    @Autowired
    private HistoricalImportRepository historicalImportRepository;

    @Autowired
    private RosterCycleRepository cycleRepository;

    @Autowired
    private RosterAssignmentRepository assignmentRepository;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private ShiftRepository shiftRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @SpyBean
    private RosterEmailService rosterEmailService;

    @SpyBean
    private NotificationService notificationService;

    @SpyBean
    private SseEmitterService sseEmitterService;

    @SpyBean
    private RosterSchedulerService rosterSchedulerService;

    @SpyBean
    private RosterService rosterService;

    @AfterEach
    void cleanupTestRecords() {
        assignmentRepository.deleteAll();
        cycleRepository.deleteAll();
        historicalImportRepository.deleteAll();
        auditLogRepository.deleteAll();
    }

    @Test
    @DisplayName("Confirms batch atomically into LOCKED historical cycles with timing snapshots, audit log, zero side effects, and safe scoped rollback")
    void confirmsAndRollsBackSafelyWithZeroSideEffects() {
        List<Employee> emps = employeeRepository.findByActiveTrueOrderByIdAsc();
        Employee emp1 = emps.get(0);
        Employee emp2 = emps.get(1);
        Shift morning = shiftRepository.findByShiftType(ShiftType.MORNING).orElseThrow();

        // Pre-existing normal assignment (NULL importBatchId) + separate imported batch B must survive Batch A rollback
        LocalDate preExistingMonday = LocalDate.of(2023, 3, 6);
        RosterCycle preCycle = new RosterCycle();
        preCycle.setStartDate(preExistingMonday);
        preCycle.setEndDate(preExistingMonday.plusDays(6));
        preCycle.setStatus(RosterStatus.PUBLISHED);
        preCycle.setGenerationMode(GenerationMode.MANUAL);
        preCycle.setGeneratedAt(LocalDateTime.now());
        preCycle = cycleRepository.saveAndFlush(preCycle);

        RosterAssignment preExistingAsg = new RosterAssignment();
        preExistingAsg.setCycle(preCycle);
        preExistingAsg.setEmployee(emp1);
        preExistingAsg.setShift(morning);
        preExistingAsg.setRosterDate(preExistingMonday);
        preExistingAsg.setWeeklyOff(false);
        preExistingAsg.setOnLeave(false);
        preExistingAsg = assignmentRepository.saveAndFlush(preExistingAsg);
        assertNull(preExistingAsg.getImportBatchId());

        // Stage & Confirm Batch B (separate week 2023-04-03)
        String csvB = "Emp Code,Employee Name,2023-04-03\n"
                + emp1.getEmployeeCode() + "," + emp1.getFirstName() + " " + emp1.getLastName() + ",GENERAL\n";
        HistoricalImportBatchDTO stagedB = stagingService.stageImportBytes(
                csvB.getBytes(StandardCharsets.UTF_8), "batch_b.csv", "text/csv", "admin", null);
        HistoricalImportBatchDTO confirmedB = confirmationService.confirmBatch(
                stagedB.id(), new HistoricalImportConfirmRequest(stagedB.version(), "Confirm B", true), "admin");
        assertEquals(ImportBatchStatus.IMPORTED, confirmedB.status());

        // Stage & Confirm Batch A (2023-05-01 and 2023-05-02)
        String csvA = "Emp Code,Employee Name,2023-05-01,2023-05-02\n"
                + emp1.getEmployeeCode() + "," + emp1.getFirstName() + " " + emp1.getLastName() + ",M,WO\n"
                + emp2.getEmployeeCode() + "," + emp2.getFirstName() + " " + emp2.getLastName() + ",E,NIGHT\n";
        HistoricalImportBatchDTO stagedA = stagingService.stageImportBytes(
                csvA.getBytes(StandardCharsets.UTF_8), "batch_a.csv", "text/csv", "admin", null);

        clearInvocations(rosterEmailService, notificationService, sseEmitterService, rosterSchedulerService, rosterService);

        HistoricalImportBatchDTO confirmedA = confirmationService.confirmBatch(
                stagedA.id(), new HistoricalImportConfirmRequest(stagedA.version(), "Verified historical week", true), "admin");

        assertEquals(ImportBatchStatus.IMPORTED, confirmedA.status());
        assertEquals("admin", confirmedA.confirmedBy());
        assertNotNull(confirmedA.confirmedAt());
        assertEquals(1, confirmedA.importedCyclesCount());
        assertEquals(4, confirmedA.importedAssignmentsCount());

        // Verify assignments & snapshot timings
        List<RosterAssignment> batchAAssignments = assignmentRepository.findByImportBatchIdOrderByRosterDateAscEmployeeIdAsc(confirmedA.id());
        assertEquals(4, batchAAssignments.size());
        for (RosterAssignment a : batchAAssignments) {
            assertEquals(confirmedA.id(), a.getImportBatchId());
            assertEquals("HISTORICAL_IMPORT", a.getAssignmentSource());
            assertTrue(a.isManualAssignment());
            assertEquals(RosterStatus.LOCKED, a.getCycle().getStatus());
            assertEquals(confirmedA.id(), a.getCycle().getImportBatchId());
            if (!a.isWeeklyOff()) {
                assertNotNull(a.getShiftStartTime(), "Historical shift start timing snapshot must be saved");
                assertNotNull(a.getShiftEndTime(), "Historical shift end timing snapshot must be saved");
                assertNotNull(a.getShiftOvernight());
            }
        }

        // Duplicate confirmation rejected
        assertThrows(BusinessException.class, () -> confirmationService.confirmBatch(
                confirmedA.id(), new HistoricalImportConfirmRequest(null, null, true), "admin"));

        // Verify RosterService cannot regenerate over the LOCKED historical cycle
        assertThrows(BusinessException.class, () ->
                rosterService.generateWeeklyRoster(LocalDate.of(2023, 5, 1), GenerationMode.MANUAL));

        // Verify audit entry recorded
        assertFalse(auditLogRepository.findByActionOrderByTimestampDesc(AuditAction.HISTORICAL_IMPORT_CONFIRMED).isEmpty());

        // Verify ZERO side effects on notifications, emails, SSE, scheduler, or normal roster generation
        verifyNoInteractions(rosterEmailService, notificationService, sseEmitterService, rosterSchedulerService);
        verify(rosterService, never()).publishRoster(any());
        verify(rosterService, never()).publishRoster(any(), any());

        // Rollback Batch A safely
        HistoricalImportBatchDTO rolledBackA = rollbackService.rollbackBatch(
                confirmedA.id(), new HistoricalImportRollbackRequest(null, "Test reversal"), "admin");
        assertEquals(ImportBatchStatus.ROLLED_BACK, rolledBackA.status());
        assertEquals("admin", rolledBackA.rolledBackBy());
        assertNotNull(rolledBackA.rolledBackAt());
        assertEquals("Test reversal", rolledBackA.rollbackReason());

        // Verify Batch A removed completely while Batch B + preExisting NULL row survive intact
        assertEquals(0, assignmentRepository.countByImportBatchId(confirmedA.id()));
        assertEquals(0, cycleRepository.countByImportBatchId(confirmedA.id()));
        assertEquals(1, assignmentRepository.countByImportBatchId(confirmedB.id()));
        assertEquals(1, cycleRepository.countByImportBatchId(confirmedB.id()));
        assertTrue(assignmentRepository.findById(preExistingAsg.getId()).isPresent());
        assertNull(assignmentRepository.findById(preExistingAsg.getId()).orElseThrow().getImportBatchId());

        // Verify rollback audit log & no side-effects on rollback
        assertFalse(auditLogRepository.findByActionOrderByTimestampDesc(AuditAction.HISTORICAL_IMPORT_ROLLED_BACK).isEmpty());
        verifyNoInteractions(rosterEmailService, notificationService, sseEmitterService, rosterSchedulerService);

        // Repeated rollback rejected
        assertThrows(BusinessException.class, () -> rollbackService.rollbackBatch(
                confirmedA.id(), new HistoricalImportRollbackRequest(null, "Second try"), "admin"));
    }

    @Test
    @DisplayName("Blocks stale confirmation when overlap is introduced after staging, and rolls back completely on mid-commit failure")
    void staleOverlapAndTransactionAtomicity() {
        Employee emp = employeeRepository.findByActiveTrueOrderByIdAsc().stream().findFirst().orElseThrow();
        Shift morning = shiftRepository.findByShiftType(ShiftType.MORNING).orElseThrow();

        LocalDate targetMonday = LocalDate.of(2023, 6, 5);
        String csv = "Emp Code,Employee Name," + targetMonday + "\n"
                + emp.getEmployeeCode() + "," + emp.getFirstName() + " " + emp.getLastName() + ",M\n";

        HistoricalImportBatchDTO staged = stagingService.stageImportBytes(
                csv.getBytes(StandardCharsets.UTF_8), "stale_check.csv", "text/csv", "admin", null);

        // Introduce conflicting cycle AFTER staging but BEFORE confirmation
        RosterCycle conflictCycle = new RosterCycle();
        conflictCycle.setStartDate(targetMonday);
        conflictCycle.setEndDate(targetMonday.plusDays(6));
        conflictCycle.setStatus(RosterStatus.PUBLISHED);
        conflictCycle.setGenerationMode(GenerationMode.MANUAL);
        conflictCycle.setGeneratedAt(LocalDateTime.now());
        cycleRepository.saveAndFlush(conflictCycle);

        long cyclesBefore = cycleRepository.count();
        long assignmentsBefore = assignmentRepository.count();

        assertThrows(BusinessException.class, () -> confirmationService.confirmBatch(
                staged.id(), new HistoricalImportConfirmRequest(staged.version(), null, true), "admin"));

        assertEquals(cyclesBefore, cycleRepository.count());
        assertEquals(assignmentsBefore, assignmentRepository.count());
        assertEquals(ImportBatchStatus.PENDING_REVIEW, historicalImportRepository.findById(staged.id()).orElseThrow().getStatus());

        // Now verify mid-transaction failure leaves zero partial cycles/assignments when audit persistence fails fatally
        LocalDate atomicMonday = LocalDate.of(2023, 7, 3);
        String atomicCsv = "Emp Code,Employee Name," + atomicMonday + "\n"
                + emp.getEmployeeCode() + "," + emp.getFirstName() + " " + emp.getLastName() + ",M\n";
        HistoricalImportBatchDTO atomicStaged = stagingService.stageImportBytes(
                atomicCsv.getBytes(StandardCharsets.UTF_8), "atomic_fail.csv", "text/csv", "admin", null);

        AuditService failingAudit = mock(AuditService.class);
        doThrow(new RuntimeException("Simulated mid-transaction audit failure")).when(failingAudit)
                .log(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
        HistoricalImportConfirmationService failingService = new HistoricalImportConfirmationService(
                historicalImportRepository, stagingService, conflictValidationService, fileValidationService,
                employeeRepository, shiftRepository, cycleRepository, assignmentRepository, failingAudit, databaseWriteCoordinator);

        assertThrows(RuntimeException.class, () -> failingService.confirmBatch(
                atomicStaged.id(), new HistoricalImportConfirmRequest(atomicStaged.version(), null, true), "admin"));

        assertEquals(0, assignmentRepository.countByImportBatchId(atomicStaged.id()),
                "Failed confirm transaction must leave zero partial assignments");
        assertEquals(0, cycleRepository.countByImportBatchId(atomicStaged.id()),
                "Failed confirm transaction must leave zero partial cycles");
        assertEquals(ImportBatchStatus.PENDING_REVIEW,
                historicalImportRepository.findById(atomicStaged.id()).orElseThrow().getStatus(),
                "Failed confirm transaction must keep batch in PENDING_REVIEW");
        assertNotNull(morning);

        // Also verify rollback transaction failure restores IMPORTED state and preserves all assignments/cycles
        HistoricalImportBatchDTO validForRollbackFail = confirmationService.confirmBatch(
                atomicStaged.id(), new HistoricalImportConfirmRequest(atomicStaged.version(), null, true), "admin");
        HistoricalImportRollbackService failingRollbackService = new HistoricalImportRollbackService(
                historicalImportRepository, stagingService, cycleRepository, assignmentRepository,
                failingAudit, databaseWriteCoordinator);

        assertThrows(RuntimeException.class, () -> failingRollbackService.rollbackBatch(
                validForRollbackFail.id(), new HistoricalImportRollbackRequest(null, "Simulated fail"), "admin"));
        assertEquals(ImportBatchStatus.IMPORTED,
                historicalImportRepository.findById(validForRollbackFail.id()).orElseThrow().getStatus(),
                "Failed rollback transaction must preserve IMPORTED batch status");
        assertEquals(1, assignmentRepository.countByImportBatchId(validForRollbackFail.id()),
                "Failed rollback transaction must restore deleted assignments");
        assertEquals(1, cycleRepository.countByImportBatchId(validForRollbackFail.id()),
                "Failed rollback transaction must restore deleted cycle");
    }

    @Test
    @DisplayName("Blocks unsafe rollback when an imported assignment or cycle was modified or reused post-import")
    void blocksUnsafeRollbackAfterPostImportModification() {
        List<Employee> emps = employeeRepository.findByActiveTrueOrderByIdAsc();
        Employee emp1 = emps.get(0);
        Employee emp2 = emps.get(1);
        Shift night = shiftRepository.findByShiftType(ShiftType.NIGHT).orElseThrow();

        // Case 1: Assignment manually modified after import -> rollback must block and restore untouched
        String csv1 = "Emp Code,Employee Name,2023-08-07\n"
                + emp1.getEmployeeCode() + "," + emp1.getFirstName() + " " + emp1.getLastName() + ",M\n";
        HistoricalImportBatchDTO s1 = stagingService.stageImportBytes(
                csv1.getBytes(StandardCharsets.UTF_8), "mod_asg.csv", "text/csv", "admin", null);
        HistoricalImportBatchDTO c1 = confirmationService.confirmBatch(
                s1.id(), new HistoricalImportConfirmRequest(s1.version(), null, true), "admin");

        RosterAssignment importedAsg = assignmentRepository.findByImportBatchIdOrderByRosterDateAscEmployeeIdAsc(c1.id()).get(0);
        importedAsg.setOverridden(true);
        importedAsg.setOverrideCreatedAt(LocalDateTime.now());
        assignmentRepository.saveAndFlush(importedAsg);

        assertThrows(BusinessException.class, () -> rollbackService.rollbackBatch(
                c1.id(), new HistoricalImportRollbackRequest(null, "Unsafe"), "admin"));
        assertEquals(ImportBatchStatus.IMPORTED, historicalImportRepository.findById(c1.id()).orElseThrow().getStatus());
        assertEquals(1, assignmentRepository.countByImportBatchId(c1.id()));

        // Case 2: Imported cycle unlocked OR reused by unrelated assignment -> rollback must block
        String csv2 = "Emp Code,Employee Name,2023-09-04\n"
                + emp1.getEmployeeCode() + "," + emp1.getFirstName() + " " + emp1.getLastName() + ",G\n";
        HistoricalImportBatchDTO s2 = stagingService.stageImportBytes(
                csv2.getBytes(StandardCharsets.UTF_8), "mod_cycle.csv", "text/csv", "admin", null);
        HistoricalImportBatchDTO c2 = confirmationService.confirmBatch(
                s2.id(), new HistoricalImportConfirmRequest(s2.version(), null, true), "admin");

        RosterCycle importedCycle = cycleRepository.findByImportBatchIdOrderByStartDateAsc(c2.id()).get(0);
        RosterAssignment foreignAssignment = new RosterAssignment();
        foreignAssignment.setCycle(importedCycle);
        foreignAssignment.setEmployee(emp2);
        foreignAssignment.setShift(night);
        foreignAssignment.setRosterDate(LocalDate.of(2023, 9, 5));
        foreignAssignment.setWeeklyOff(false);
        foreignAssignment.setOnLeave(false);
        // importBatchId intentionally NULL -> simulates unrelated assignment added to cycle
        assignmentRepository.saveAndFlush(foreignAssignment);

        assertThrows(BusinessException.class, () -> rollbackService.rollbackBatch(
                c2.id(), new HistoricalImportRollbackRequest(null, "Reused cycle"), "admin"));
        assertEquals(ImportBatchStatus.IMPORTED, historicalImportRepository.findById(c2.id()).orElseThrow().getStatus());
        assertEquals(1, assignmentRepository.countByImportBatchId(c2.id()));
        assertEquals(1, cycleRepository.countByImportBatchId(c2.id()));
    }

    @Test
    @DisplayName("Legacy SQLite system_audit_logs CHECK migration preserves existing rows and accepts HISTORICAL_IMPORT_* actions")
    void verifiesLegacySqliteAuditCheckMigration() throws Exception {
        Path legacyAuditDb = Path.of("target/test-wrms-p3-audit-upgrade.db");
        Files.deleteIfExists(legacyAuditDb);

        String url = "jdbc:sqlite:" + legacyAuditDb.toAbsolutePath().toString().replace('\\', '/');
        try (Connection conn = DriverManager.getConnection(url); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE system_audit_logs ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "log_type VARCHAR(30) NOT NULL,"
                    + "audit_action VARCHAR(50) check (audit_action in ('ROSTER_GENERATED','ADMIN_RECOVERY_REQUESTED')),"
                    + "actor VARCHAR(100))");
            st.execute("INSERT INTO system_audit_logs (log_type, audit_action, actor) VALUES ('AUDIT', 'ROSTER_GENERATED', 'admin')");

            // Direct SQLite CHECK prevents HISTORICAL_IMPORT_CONFIRMED before migration
            assertThrows(java.sql.SQLException.class, () -> st.execute(
                    "INSERT INTO system_audit_logs (log_type, audit_action, actor) VALUES ('AUDIT', 'HISTORICAL_IMPORT_CONFIRMED', 'admin')"));

            // Apply exact cleanDdl migration logic from DataInitializer
            ResultSet rs = st.executeQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='system_audit_logs'");
            assertTrue(rs.next());
            String ddl = rs.getString("sql");
            rs.close();
            String cleanDdl = ddl.replaceAll("(?is)\\s*check\\s*\\(\\s*audit_action\\s+in\\s*\\([^)]*\\)\\s*\\)", "");

            st.execute("CREATE TABLE system_audit_logs_backup AS SELECT * FROM system_audit_logs");
            st.execute("DROP TABLE system_audit_logs");
            st.execute(cleanDdl);
            st.execute("INSERT INTO system_audit_logs SELECT * FROM system_audit_logs_backup");
            st.execute("DROP TABLE system_audit_logs_backup");

            // Existing record intact + new Phase 3 actions succeed cleanly
            ResultSet countRs = st.executeQuery("SELECT COUNT(*) FROM system_audit_logs");
            assertTrue(countRs.next());
            assertEquals(1, countRs.getInt(1));
            countRs.close();

            st.execute("INSERT INTO system_audit_logs (log_type, audit_action, actor) VALUES ('AUDIT', 'HISTORICAL_IMPORT_CONFIRMED', 'admin')");
            st.execute("INSERT INTO system_audit_logs (log_type, audit_action, actor) VALUES ('AUDIT', 'HISTORICAL_IMPORT_ROLLED_BACK', 'admin')");
        } finally {
            Files.deleteIfExists(legacyAuditDb);
        }
    }
}
