package com.weeklyroster.rosterimport.service;

import com.weeklyroster.config.DatabaseWriteCoordinator;
import com.weeklyroster.entity.*;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.exception.ResourceNotFoundException;
import com.weeklyroster.repository.*;
import com.weeklyroster.rosterimport.dto.*;
import com.weeklyroster.rosterimport.dto.ImportedRecordsSnapshot.ImportedAssignmentSnapshot;
import com.weeklyroster.rosterimport.entity.HistoricalImportBatch;
import com.weeklyroster.rosterimport.entity.ImportBatchStatus;
import com.weeklyroster.rosterimport.exception.DuplicateImportBatchException;
import com.weeklyroster.rosterimport.repository.HistoricalImportRepository;
import com.weeklyroster.rosterimport.validation.CellValidationStatus;
import com.weeklyroster.service.AuditService;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Atomically confirms a validated PENDING_REVIEW batch inside a single write-coordinated
 * database transaction. Creates LOCKED historical RosterCycle and RosterAssignment rows
 * with timing snapshots and zero notification/email/scheduler side effects.
 */
@Service
public class HistoricalImportConfirmationService {

    private static final ZoneId KOLKATA_ZONE = ZoneId.of("Asia/Kolkata");
    public static final String HISTORICAL_ASSIGNMENT_SOURCE = "HISTORICAL_IMPORT";

    private final HistoricalImportRepository historicalImportRepository;
    private final HistoricalImportStagingService stagingService;
    private final HistoricalImportConflictValidationService conflictValidationService;
    private final RosterFileValidationService fileValidationService;
    private final EmployeeRepository employeeRepository;
    private final ShiftRepository shiftRepository;
    private final RosterCycleRepository cycleRepository;
    private final RosterAssignmentRepository assignmentRepository;
    private final AuditService auditService;
    private final DatabaseWriteCoordinator databaseWriteCoordinator;

    @Autowired
    public HistoricalImportConfirmationService(
            HistoricalImportRepository historicalImportRepository,
            HistoricalImportStagingService stagingService,
            HistoricalImportConflictValidationService conflictValidationService,
            RosterFileValidationService fileValidationService,
            EmployeeRepository employeeRepository,
            ShiftRepository shiftRepository,
            RosterCycleRepository cycleRepository,
            RosterAssignmentRepository assignmentRepository,
            @Autowired(required = false) AuditService auditService,
            @Autowired(required = false) DatabaseWriteCoordinator databaseWriteCoordinator) {
        this.historicalImportRepository = historicalImportRepository;
        this.stagingService = stagingService;
        this.conflictValidationService = conflictValidationService;
        this.fileValidationService = fileValidationService;
        this.employeeRepository = employeeRepository;
        this.shiftRepository = shiftRepository;
        this.cycleRepository = cycleRepository;
        this.assignmentRepository = assignmentRepository;
        this.auditService = auditService;
        this.databaseWriteCoordinator = databaseWriteCoordinator;
    }

    public HistoricalImportBatchDTO confirmBatch(Long batchId,
                                                 HistoricalImportConfirmRequest request,
                                                 String adminUsername) {
        if (databaseWriteCoordinator != null) {
            return databaseWriteCoordinator.executeTransactionalWrite(
                    () -> doConfirmBatch(batchId, request, adminUsername));
        }
        return doConfirmBatch(batchId, request, adminUsername);
    }

    @Transactional
    protected HistoricalImportBatchDTO doConfirmBatch(Long batchId,
                                                      HistoricalImportConfirmRequest request,
                                                      String adminUsername) {
        HistoricalImportBatch batch = historicalImportRepository.findById(batchId)
                .orElseThrow(() -> new ResourceNotFoundException("Import batch not found: " + batchId));

        if (batch.getStatus() != ImportBatchStatus.PENDING_REVIEW) {
            throw new BusinessException("Batch " + batch.getBatchCode() + " cannot be confirmed because its status is "
                    + batch.getStatus());
        }

        if (request != null && request.expectedVersion() != null
                && !Objects.equals(request.expectedVersion(), batch.getVersion())) {
            throw new BusinessException("Concurrent modification detected on batch " + batch.getBatchCode()
                    + ": expected version " + request.expectedVersion()
                    + " but current version is " + batch.getVersion());
        }

        // Guard against another batch with same checksum already confirmed
        List<HistoricalImportBatch> alreadyImported = historicalImportRepository
                .findBySourceSha256AndStatusInOrderByUploadedAtDesc(
                        batch.getSourceSha256(), List.of(ImportBatchStatus.IMPORTED));
        for (HistoricalImportBatch existing : alreadyImported) {
            if (!existing.getId().equals(batch.getId())) {
                throw new DuplicateImportBatchException(
                        existing.getBatchCode(), existing.getStatus(), batch.getSourceSha256());
            }
        }

        // Re-validate inside transaction against freshest database state
        HistoricalImportConflictReportDTO conflictReport = conflictValidationService.inspectBatchConflicts(batch);
        if (!conflictReport.canConfirm()) {
            throw new BusinessException("Import blocked for batch " + batch.getBatchCode() + ": "
                    + conflictReport.errorCount() + " blocking validation/conflict error(s) detected");
        }
        if (request != null && Boolean.FALSE.equals(request.acknowledgeWarnings()) && conflictReport.warningCount() > 0) {
            throw new BusinessException("Import blocked for batch " + batch.getBatchCode() + ": "
                    + conflictReport.warningCount() + " warning(s) require explicit acknowledgement");
        }

        ExtractedRosterDTO payload = stagingService.readJson(batch.getExtractedPayloadJson(), ExtractedRosterDTO.class);
        Map<Long, Employee> employeeCache = new HashMap<>();
        employeeRepository.findAllByOrderByIdAsc().forEach(e -> employeeCache.put(e.getId(), e));

        Map<ShiftType, Shift> shiftMap = new EnumMap<>(ShiftType.class);
        shiftRepository.findAll().forEach(s -> {
            if (s.getShiftType() != null) {
                shiftMap.put(s.getShiftType(), s);
            }
        });

        Map<LocalDate, List<PendingAssignment>> assignmentsByWeek = new TreeMap<>();
        for (NormalizedRosterRowDTO row : payload.rows()) {
            Employee emp = employeeCache.get(row.employeeMatch().matchedEmployeeId());
            if (emp == null) {
                throw new BusinessException("Resolved employee ID "
                        + row.employeeMatch().matchedEmployeeId() + " no longer exists");
            }
            for (NormalizedCellDTO cell : row.cells()) {
                if (cell.validationStatus() != CellValidationStatus.VALID || cell.normalizedShift() == null) {
                    continue;
                }
                LocalDate weekMonday = cell.parsedDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                assignmentsByWeek.computeIfAbsent(weekMonday, k -> new ArrayList<>())
                        .add(new PendingAssignment(emp, cell));
            }
        }

        if (assignmentsByWeek.isEmpty()) {
            throw new BusinessException("No valid assignments present to import for batch " + batch.getBatchCode());
        }

        String actor = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        LocalDateTime now = LocalDateTime.now(KOLKATA_ZONE);

        List<Long> createdCycleIds = new ArrayList<>();
        List<ImportedAssignmentSnapshot> savedSnapshots = new ArrayList<>();

        for (Map.Entry<LocalDate, List<PendingAssignment>> weekEntry : assignmentsByWeek.entrySet()) {
            LocalDate weekStart = weekEntry.getKey();
            LocalDate weekEnd = weekStart.plusDays(6);

            RosterCycle cycle = new RosterCycle();
            cycle.setStartDate(weekStart);
            cycle.setEndDate(weekEnd);
            cycle.setGeneratedAt(now);
            cycle.setGenerationMode(GenerationMode.MANUAL);
            cycle.setStatus(RosterStatus.LOCKED);
            cycle.setPublishedAt(now);
            cycle.setPublishedBy(actor);
            cycle.setLockedAt(now);
            cycle.setLockedBy(actor);
            cycle.setWorkingDays(deriveWorkingDays(weekEntry.getValue()));
            cycle.setImportBatchId(batch.getId());

            RosterCycle savedCycle = cycleRepository.saveAndFlush(cycle);
            createdCycleIds.add(savedCycle.getId());

            List<RosterAssignment> toInsert = new ArrayList<>();
            for (PendingAssignment pa : weekEntry.getValue()) {
                ShiftType shiftType = pa.cell().normalizedShift();
                Shift shift = shiftMap.get(shiftType);
                if (shift == null) {
                    throw new BusinessException("Configured WRMS Shift record missing for type: " + shiftType);
                }
                boolean isOff = shiftType == ShiftType.OFF;
                RosterAssignment assignment = new RosterAssignment();
                assignment.setCycle(savedCycle);
                assignment.setEmployee(pa.employee());
                assignment.setRosterDate(pa.cell().parsedDate());
                assignment.setWeeklyOff(isOff);
                assignment.setOnLeave(false);
                assignment.setOverridden(false);
                assignment.setManualAssignment(true);
                assignment.setAssignmentSource(HISTORICAL_ASSIGNMENT_SOURCE);
                assignment.setImportBatchId(batch.getId());
                assignment.setAssignmentReason("Historical Roster Import (" + batch.getBatchCode() + ")");
                // Populate shift & historical timing snapshot
                assignment.setShift(shift);
                toInsert.add(assignment);
            }

            List<RosterAssignment> savedWeekAssignments = assignmentRepository.saveAllAndFlush(toInsert);
            for (RosterAssignment saved : savedWeekAssignments) {
                savedSnapshots.add(new ImportedAssignmentSnapshot(
                        saved.getId(),
                        savedCycle.getId(),
                        saved.getEmployee().getId(),
                        saved.getRosterDate(),
                        saved.getShift().getId(),
                        saved.getShift().getShiftType(),
                        saved.isWeeklyOff(),
                        saved.isOnLeave(),
                        saved.getShiftStartTime(),
                        saved.getShiftEndTime(),
                        saved.getShiftOvernight()
                ));
            }
        }

        String digestInput = batch.getId() + "|" + batch.getBatchCode() + "|"
                + createdCycleIds + "|" + savedSnapshots.size();
        String snapshotSha = fileValidationService.computeSha256Hex(
                digestInput.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ImportedRecordsSnapshot snapshot = new ImportedRecordsSnapshot(
                batch.getBatchCode(),
                batch.getId(),
                List.copyOf(createdCycleIds),
                List.copyOf(savedSnapshots),
                snapshotSha
        );

        batch.setStatus(ImportBatchStatus.IMPORTED);
        batch.setConfirmedBy(actor);
        batch.setConfirmedAt(now);
        batch.setImportedCyclesCount(createdCycleIds.size());
        batch.setImportedAssignmentsCount(savedSnapshots.size());
        batch.setImportedRecordsSnapshotJson(stagingService.writeJson(snapshot));
        if (request != null && request.confirmationNotes() != null && !request.confirmationNotes().isBlank()) {
            String note = request.confirmationNotes().trim();
            batch.setNotes(note.length() > 500 ? note.substring(0, 500) : note);
        }

        HistoricalImportBatch updatedBatch = historicalImportRepository.saveAndFlush(batch);

        if (auditService != null) {
            auditService.log(
                    AuditAction.HISTORICAL_IMPORT_CONFIRMED,
                    "HISTORICAL_IMPORT_BATCH",
                    updatedBatch.getId(),
                    null,
                    null,
                    null,
                    ImportBatchStatus.PENDING_REVIEW.name(),
                    ImportBatchStatus.IMPORTED.name(),
                    "Confirmed historical import batch " + updatedBatch.getBatchCode()
                            + " (cycles=" + createdCycleIds.size()
                            + ", assignments=" + savedSnapshots.size() + ")",
                    HISTORICAL_ASSIGNMENT_SOURCE
            );
        }

        return stagingService.toDto(updatedBatch, payload, payload.validationResult());
    }

    private int deriveWorkingDays(List<PendingAssignment> weekAssignments) {
        if (weekAssignments == null || weekAssignments.isEmpty()) {
            return 6;
        }
        Map<Long, Map<LocalDate, ShiftType>> byEmpDate = new HashMap<>();
        for (PendingAssignment pa : weekAssignments) {
            if (pa.employee() == null || pa.employee().getId() == null || pa.cell().parsedDate() == null) {
                continue;
            }
            byEmpDate.computeIfAbsent(pa.employee().getId(), k -> new HashMap<>())
                    .put(pa.cell().parsedDate(), pa.cell().normalizedShift());
        }

        int fiveDayCount = 0;
        int sixDayCount = 0;
        for (Map<LocalDate, ShiftType> empWeek : byEmpDate.values()) {
            if (empWeek.size() < 7) {
                continue;
            }
            long offDays = empWeek.values().stream().filter(st -> st == ShiftType.OFF).count();
            if (offDays == 2) {
                fiveDayCount++;
            } else if (offDays == 1) {
                sixDayCount++;
            }
        }
        if (fiveDayCount > 0 && fiveDayCount > sixDayCount) {
            return 5;
        }
        return 6;
    }

    private record PendingAssignment(Employee employee, NormalizedCellDTO cell) {
    }
}
