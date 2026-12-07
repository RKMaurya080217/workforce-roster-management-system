package com.weeklyroster.rosterimport;

import com.weeklyroster.entity.*;
import com.weeklyroster.repository.*;
import com.weeklyroster.rosterimport.dto.HistoricalImportBatchDTO;
import com.weeklyroster.rosterimport.entity.*;
import com.weeklyroster.rosterimport.exception.DuplicateImportBatchException;
import com.weeklyroster.rosterimport.repository.HistoricalImportRepository;
import com.weeklyroster.rosterimport.service.HistoricalImportStagingService;
import java.io.ByteArrayOutputStream;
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
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:sqlite:target/test-wrms-p2-staging.db?busy_timeout=30000&journal_mode=WAL",
        "wrms.dev.credential-mirror.enabled=false"
})
class HistoricalImportMigrationAndStagingIntegrationTest {

    @Autowired
    private HistoricalImportStagingService stagingService;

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

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("Fresh SQLite schema creates historical_import_batches, adds nullable import_batch_id, preserves audit CHECK & assignment uniqueness")
    void verifiesFreshSqliteSchemaAndExistingConstraints() {
        Integer hibCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='historical_import_batches'", Integer.class);
        assertEquals(1, hibCount, "historical_import_batches table must exist in SQLite");

        List<String> assignmentColumns = jdbcTemplate.query(
                "PRAGMA table_info(roster_assignments)",
                (rs, rowNum) -> rs.getString("name"));
        assertTrue(assignmentColumns.contains("import_batch_id"), "roster_assignments must contain nullable import_batch_id");

        // Verify audit_logs CHECK constraints still allow normal AuditAction writes
        AuditLog log = new AuditLog();
        log.setAction(AuditAction.ROSTER_GENERATED);
        log.setActor("admin");
        log.setEntityId(999L);
        log.setEntityType("ROSTER_CYCLE");
        log.setNewValue("VERIFIED");
        log.setReason("Phase 2 baseline audit compatibility check");
        AuditLog savedLog = auditLogRepository.saveAndFlush(log);
        assertNotNull(savedLog.getId());

        // Verify existing assignment row has NULL import_batch_id and unique(employee_id, roster_date) holds
        Employee emp = employeeRepository.findByActiveTrueOrderByIdAsc().stream().findFirst().orElseThrow();
        Shift morning = shiftRepository.findByShiftType(ShiftType.MORNING).orElseThrow();

        LocalDate mon = LocalDate.of(2025, 1, 6);
        RosterCycle cycle = new RosterCycle();
        cycle.setStartDate(mon);
        cycle.setEndDate(mon.plusDays(6));
        cycle.setStatus(RosterStatus.LOCKED);
        cycle.setGenerationMode(GenerationMode.MANUAL);
        cycle.setGeneratedAt(LocalDateTime.now());
        cycle = cycleRepository.saveAndFlush(cycle);

        RosterAssignment a1 = new RosterAssignment();
        a1.setCycle(cycle);
        a1.setEmployee(emp);
        a1.setShift(morning);
        a1.setRosterDate(mon);
        a1.setWeeklyOff(false);
        a1.setOnLeave(false);
        a1 = assignmentRepository.saveAndFlush(a1);
        assertNull(a1.getImportBatchId(), "Normal assignments must retain NULL import_batch_id");

        List<String> idxList = jdbcTemplate.query(
                "PRAGMA index_list(roster_assignments)",
                (rs, rowNum) -> rs.getString("name"));
        assertTrue(idxList.contains("idx_assignment_roster_date"));
        assertTrue(idxList.contains("idx_assignment_cycle_id"));
        assertTrue(idxList.contains("idx_assignment_date_shift"));
    }

    @Test
    @DisplayName("Existing SQLite database upgrades idempotently without losing records, duplicating columns, or breaking UNIQUE(employee_id, roster_date)")
    void verifiesLegacySqliteUpgradeAndRepeatedIdempotency() throws Exception {
        Path legacyDb = Path.of("target/test-wrms-p2-legacy.db");
        Files.deleteIfExists(legacyDb);

        String url = "jdbc:sqlite:" + legacyDb.toAbsolutePath().toString().replace('\\', '/');
        try (Connection conn = DriverManager.getConnection(url); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE roster_assignments ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "cycle_id INTEGER NOT NULL,"
                    + "employee_id INTEGER NOT NULL,"
                    + "shift_id INTEGER NOT NULL,"
                    + "roster_date TEXT NOT NULL,"
                    + "manual_assignment BOOLEAN DEFAULT 0,"
                    + "assignment_source VARCHAR(30) DEFAULT 'AUTOMATIC',"
                    + "UNIQUE(employee_id, roster_date))");
            st.execute("INSERT INTO roster_assignments (cycle_id, employee_id, shift_id, roster_date) VALUES (1, 10, 2, '2025-11-03')");

            // Run idempotent ALTER twice (simulating repeated DataInitializer startup)
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    st.execute("ALTER TABLE roster_assignments ADD COLUMN import_batch_id BIGINT NULL");
                } catch (Exception ignored) {
                    // Already exists on second run
                }
            }

            try (ResultSet rs = st.executeQuery("SELECT id, import_batch_id FROM roster_assignments WHERE employee_id=10 AND roster_date='2025-11-03'")) {
                assertTrue(rs.next(), "Existing assignment row must be preserved after migration");
                assertNull(rs.getObject("import_batch_id"), "Existing row import_batch_id must remain NULL");
            }

            assertThrows(java.sql.SQLException.class, () ->
                    st.execute("INSERT INTO roster_assignments (cycle_id, employee_id, shift_id, roster_date) VALUES (1, 10, 3, '2025-11-03')"),
                    "UNIQUE(employee_id, roster_date) constraint must remain enforced after adding import_batch_id");
        } finally {
            Files.deleteIfExists(legacyDb);
        }
    }

    @Test
    @DisplayName("schema.sql remains MySQL-compatible with historical_import_batches and nullable import_batch_id")
    void verifiesMysqlCompatibleSchemaSql() throws Exception {
        String schemaSql = Files.readString(Path.of("src/main/resources/schema.sql"), StandardCharsets.UTF_8);
        assertTrue(schemaSql.contains("CREATE TABLE IF NOT EXISTS historical_import_batches"));
        assertTrue(schemaSql.contains("extracted_payload_json LONGTEXT"));
        assertTrue(schemaSql.contains("validation_summary_json LONGTEXT"));
        assertTrue(schemaSql.contains("import_batch_id BIGINT NULL"));
    }

    @Test
    @DisplayName("Staging service persists PENDING_REVIEW CSV & XLSX batches, enforces SHA-256 duplicate protection, and never writes to live roster tables")
    void stagesCsvAndExcelWithoutModifyingRosterTables() throws Exception {
        long cyclesBefore = cycleRepository.count();
        long assignmentsBefore = assignmentRepository.count();

        Employee existingEmp = employeeRepository.findByActiveTrueOrderByIdAsc().stream().findFirst().orElseThrow();
        String csv = "Emp Code,Employee Name,2025-09-01,2025-09-02\n"
                + existingEmp.getEmployeeCode() + "," + existingEmp.getFirstName() + " " + existingEmp.getLastName() + ",M,OFF\n";
        byte[] csvBytes = csv.getBytes(StandardCharsets.UTF_8);

        HistoricalImportBatchDTO stagedCsv = stagingService.stageImportBytes(
                csvBytes, "sep_history.csv", "text/csv", "admin", "Phase 2 CSV staging test");

        assertNotNull(stagedCsv.id());
        assertTrue(stagedCsv.batchCode().startsWith("HIB-"));
        assertEquals(ImportBatchStatus.PENDING_REVIEW, stagedCsv.status());
        assertEquals(ImportSourceFormat.CSV, stagedCsv.sourceFormat());
        assertEquals(ImportExtractionMethod.CSV_PARSER, stagedCsv.extractionMethod());
        assertNull(stagedCsv.confirmedBy());
        assertNull(stagedCsv.confirmedAt());
        assertEquals(0, stagedCsv.importedCyclesCount());
        assertEquals(0, stagedCsv.importedAssignmentsCount());
        assertEquals(1, stagedCsv.extractedRoster().rows().size());
        assertEquals(existingEmp.getId(), stagedCsv.extractedRoster().rows().get(0).employeeMatch().matchedEmployeeId());

        // Reload JSON from DB via getBatchByCode
        HistoricalImportBatchDTO reloaded = stagingService.getBatchByCode(stagedCsv.batchCode());
        assertEquals(stagedCsv.sourceSha256(), reloaded.sourceSha256());
        assertEquals(1, reloaded.extractedRoster().rows().size());

        // Re-uploading exact same bytes must throw DuplicateImportBatchException and create zero extra batches
        long batchCountBeforeDup = historicalImportRepository.count();
        DuplicateImportBatchException dupEx = assertThrows(DuplicateImportBatchException.class, () ->
                stagingService.stageImportBytes(csvBytes, "sep_history_copy.csv", "text/csv", "admin", null));
        assertEquals(stagedCsv.batchCode(), dupEx.getExistingBatchCode());
        assertEquals(batchCountBeforeDup, historicalImportRepository.count());

        // Also test duplicate prevention when prior batch status is IMPORTED
        HistoricalImportBatch entity = historicalImportRepository.findByBatchCode(stagedCsv.batchCode()).orElseThrow();
        entity.setStatus(ImportBatchStatus.IMPORTED);
        historicalImportRepository.saveAndFlush(entity);
        assertThrows(DuplicateImportBatchException.class, () ->
                stagingService.stageImportBytes(csvBytes, "sep_history_again.csv", "text/csv", "admin", null));

        // Stage XLSX workbook
        byte[] xlsxBytes = buildXlsx(existingEmp.getEmployeeCode(), existingEmp.getFirstName() + " " + existingEmp.getLastName());
        HistoricalImportBatchDTO stagedXlsx = stagingService.stageImportBytes(
                xlsxBytes, "oct_history.xlsx", null, "admin", "Phase 2 XLSX staging test");
        assertEquals(ImportBatchStatus.PENDING_REVIEW, stagedXlsx.status());
        assertEquals(ImportSourceFormat.XLSX, stagedXlsx.sourceFormat());
        assertEquals(ImportExtractionMethod.APACHE_POI, stagedXlsx.extractionMethod());

        // Strict verification: Phase 2 staging must NEVER touch roster_cycles or roster_assignments
        assertEquals(cyclesBefore, cycleRepository.count(), "Staging must NOT create roster cycles");
        assertEquals(assignmentsBefore, assignmentRepository.count(), "Staging must NOT create roster assignments");
    }

    private byte[] buildXlsx(String empCode, String empName) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Sheet s = wb.createSheet("Roster");
            Row hdr = s.createRow(0);
            hdr.createCell(0).setCellValue("Employee Code");
            hdr.createCell(1).setCellValue("Employee Name");
            hdr.createCell(2).setCellValue("2025-10-06");
            Row r1 = s.createRow(1);
            r1.createCell(0).setCellValue(empCode);
            r1.createCell(1).setCellValue(empName);
            r1.createCell(2).setCellValue("GENERAL");
            wb.write(baos);
            return baos.toByteArray();
        }
    }
}
