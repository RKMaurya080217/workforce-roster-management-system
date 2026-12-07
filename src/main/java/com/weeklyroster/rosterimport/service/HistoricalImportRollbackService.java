package com.weeklyroster.rosterimport.service;

import com.weeklyroster.config.DatabaseWriteCoordinator;
import com.weeklyroster.entity.AuditAction;
import com.weeklyroster.entity.RosterAssignment;
import com.weeklyroster.entity.RosterCycle;
import com.weeklyroster.entity.RosterStatus;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.exception.ResourceNotFoundException;
import com.weeklyroster.repository.RosterAssignmentRepository;
import com.weeklyroster.repository.RosterCycleRepository;
import com.weeklyroster.rosterimport.dto.HistoricalImportBatchDTO;
import com.weeklyroster.rosterimport.dto.HistoricalImportRollbackRequest;
import com.weeklyroster.rosterimport.dto.ImportedRecordsSnapshot;
import com.weeklyroster.rosterimport.dto.ImportedRecordsSnapshot.ImportedAssignmentSnapshot;
import com.weeklyroster.rosterimport.entity.HistoricalImportBatch;
import com.weeklyroster.rosterimport.entity.ImportBatchStatus;
import com.weeklyroster.rosterimport.repository.HistoricalImportRepository;
import com.weeklyroster.service.AuditService;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Performs safe, strictly scoped batch-level rollback for IMPORTED historical batches.
 * Blocks rollback whenever ownership cannot be proven or any imported cycle/assignment
 * was modified, unlocked, overridden, or reused by another process after confirmation.
 */
@Service
public class HistoricalImportRollbackService {

    private static final ZoneId KOLKATA_ZONE = ZoneId.of("Asia/Kolkata");

    private final HistoricalImportRepository historicalImportRepository;
    private final HistoricalImportStagingService stagingService;
    private final RosterCycleRepository cycleRepository;
    private final RosterAssignmentRepository assignmentRepository;
    private final AuditService auditService;
    private final DatabaseWriteCoordinator databaseWriteCoordinator;

    @Autowired
    public HistoricalImportRollbackService(
            HistoricalImportRepository historicalImportRepository,
            HistoricalImportStagingService stagingService,
            RosterCycleRepository cycleRepository,
            RosterAssignmentRepository assignmentRepository,
            @Autowired(required = false) AuditService auditService,
            @Autowired(required = false) DatabaseWriteCoordinator databaseWriteCoordinator) {
        this.historicalImportRepository = historicalImportRepository;
        this.stagingService = stagingService;
        this.cycleRepository = cycleRepository;
        this.assignmentRepository = assignmentRepository;
        this.auditService = auditService;
        this.databaseWriteCoordinator = databaseWriteCoordinator;
    }

    public HistoricalImportBatchDTO rollbackBatch(Long batchId,
                                                  HistoricalImportRollbackRequest request,
                                                  String adminUsername) {
        if (databaseWriteCoordinator != null) {
            return databaseWriteCoordinator.executeTransactionalWrite(
                    () -> doRollbackBatch(batchId, request, adminUsername));
        }
        return doRollbackBatch(batchId, request, adminUsername);
    }

    @Transactional
    protected HistoricalImportBatchDTO doRollbackBatch(Long batchId,
                                                       HistoricalImportRollbackRequest request,
                                                       String adminUsername) {
        if (request == null || request.reason() == null || request.reason().isBlank()) {
            throw new BusinessException("Rollback reason is mandatory");
        }

        HistoricalImportBatch batch = historicalImportRepository.findById(batchId)
                .orElseThrow(() -> new ResourceNotFoundException("Import batch not found: " + batchId));

        if (batch.getStatus() != ImportBatchStatus.IMPORTED) {
            throw new BusinessException("Only IMPORTED batches can be rolled back (current status: "
                    + batch.getStatus() + ")");
        }

        if (request.expectedVersion() != null && !Objects.equals(request.expectedVersion(), batch.getVersion())) {
            throw new BusinessException("Concurrent modification detected on batch " + batch.getBatchCode()
                    + ": expected version " + request.expectedVersion()
                    + " but current version is " + batch.getVersion());
        }

        ImportedRecordsSnapshot snapshot = stagingService.readJson(
                batch.getImportedRecordsSnapshotJson(), ImportedRecordsSnapshot.class);
        if (snapshot == null || snapshot.createdCycleIds() == null || snapshot.assignments() == null) {
            throw new BusinessException("Rollback blocked: post-import provenance snapshot is missing for batch "
                    + batch.getBatchCode());
        }

        List<RosterAssignment> currentBatchAssignments =
                assignmentRepository.findByImportBatchIdOrderByRosterDateAscEmployeeIdAsc(batch.getId());
        List<RosterCycle> currentBatchCycles =
                cycleRepository.findByImportBatchIdOrderByStartDateAsc(batch.getId());

        if (currentBatchAssignments.size() != snapshot.assignments().size()
                || currentBatchAssignments.size() != batch.getImportedAssignmentsCount()) {
            throw new BusinessException("Rollback blocked for batch " + batch.getBatchCode()
                    + ": imported assignment count changed since confirmation (expected "
                    + snapshot.assignments().size() + ", found " + currentBatchAssignments.size() + ")");
        }

        if (currentBatchCycles.size() != snapshot.createdCycleIds().size()
                || currentBatchCycles.size() != batch.getImportedCyclesCount()) {
            throw new BusinessException("Rollback blocked for batch " + batch.getBatchCode()
                    + ": imported cycle count changed since confirmation (expected "
                    + snapshot.createdCycleIds().size() + ", found " + currentBatchCycles.size() + ")");
        }

        Map<Long, RosterAssignment> currentById = new HashMap<>();
        for (RosterAssignment a : currentBatchAssignments) {
            currentById.put(a.getId(), a);
        }

        // Verify every imported assignment has not been overridden, altered, or mutated by leave/manual edits
        for (ImportedAssignmentSnapshot snap : snapshot.assignments()) {
            RosterAssignment live = currentById.get(snap.assignmentId());
            if (live == null) {
                throw new BusinessException("Rollback blocked: imported assignment #" + snap.assignmentId()
                        + " is missing or no longer owned by batch " + batch.getBatchCode());
            }
            if (!Objects.equals(live.getImportBatchId(), batch.getId())
                    || !HistoricalImportConfirmationService.HISTORICAL_ASSIGNMENT_SOURCE.equals(live.getAssignmentSource())) {
                throw new BusinessException("Rollback blocked: assignment #" + live.getId()
                        + " provenance no longer matches batch " + batch.getBatchCode());
            }
            if (live.isOverridden() || live.getOverrideCreatedAt() != null) {
                throw new BusinessException("Rollback blocked: imported assignment #" + live.getId()
                        + " (" + live.getRosterDate() + ") was overridden/modified after import");
            }
            if (live.isOnLeave() != snap.onLeave()
                    || live.isWeeklyOff() != snap.weeklyOff()
                    || !Objects.equals(live.getRosterDate(), snap.rosterDate())
                    || !Objects.equals(live.getCycle().getId(), snap.cycleId())
                    || !Objects.equals(live.getEmployee().getId(), snap.employeeId())
                    || !Objects.equals(live.getShift().getId(), snap.shiftId())
                    || !Objects.equals(live.getShiftStartTime(), snap.shiftStartTime())
                    || !Objects.equals(live.getShiftEndTime(), snap.shiftEndTime())
                    || !Objects.equals(live.getShiftOvernight(), snap.shiftOvernight())) {
                throw new BusinessException("Rollback blocked: imported assignment #" + live.getId()
                        + " (" + live.getRosterDate() + ") was modified after import confirmation");
            }
        }

        // Verify every imported cycle remains locked, unmodified, and exclusively populated by this batch
        Set<Long> expectedCycleIds = new HashSet<>(snapshot.createdCycleIds());
        for (RosterCycle liveCycle : currentBatchCycles) {
            if (!expectedCycleIds.contains(liveCycle.getId())
                    || !Objects.equals(liveCycle.getImportBatchId(), batch.getId())) {
                throw new BusinessException("Rollback blocked: cycle #" + liveCycle.getId()
                        + " ownership does not strictly match batch " + batch.getBatchCode());
            }
            if (liveCycle.getStatus() != RosterStatus.LOCKED || liveCycle.getUnlockedAt() != null) {
                throw new BusinessException("Rollback blocked: imported cycle #" + liveCycle.getId()
                        + " was unlocked or its status changed to " + liveCycle.getStatus());
            }
            List<RosterAssignment> allCycleAssignments = assignmentRepository.findByCycleIdOrderByRosterDateAsc(liveCycle.getId());
            for (RosterAssignment ca : allCycleAssignments) {
                if (!Objects.equals(ca.getImportBatchId(), batch.getId())) {
                    throw new BusinessException("Rollback blocked: imported cycle #" + liveCycle.getId()
                            + " contains assignment #" + ca.getId() + " not owned by batch " + batch.getBatchCode());
                }
            }
        }

        // Delete strictly by import_batch_id (never broad date range or employee ID)
        int deletedAssignments = assignmentRepository.deleteByImportBatchIdNative(batch.getId());
        if (deletedAssignments != snapshot.assignments().size()) {
            throw new BusinessException("Rollback safety mismatch: expected to delete "
                    + snapshot.assignments().size() + " assignment(s) but deleted " + deletedAssignments);
        }

        int deletedCycles = 0;
        for (Long cycleId : snapshot.createdCycleIds()) {
            deletedCycles += cycleRepository.deleteByIdAndImportBatchIdNative(cycleId, batch.getId());
        }
        if (deletedCycles != snapshot.createdCycleIds().size()) {
            throw new BusinessException("Rollback safety mismatch: expected to delete "
                    + snapshot.createdCycleIds().size() + " cycle(s) but deleted " + deletedCycles);
        }

        String actor = (adminUsername != null && !adminUsername.isBlank()) ? adminUsername.trim() : "admin";
        LocalDateTime now = LocalDateTime.now(KOLKATA_ZONE);
        String reason = request.reason().trim();

        batch.setStatus(ImportBatchStatus.ROLLED_BACK);
        batch.setRolledBackBy(actor);
        batch.setRolledBackAt(now);
        batch.setRollbackReason(reason.length() > 500 ? reason.substring(0, 500) : reason);
        HistoricalImportBatch updated = historicalImportRepository.saveAndFlush(batch);

        if (auditService != null) {
            auditService.log(
                    AuditAction.HISTORICAL_IMPORT_ROLLED_BACK,
                    "HISTORICAL_IMPORT_BATCH",
                    updated.getId(),
                    null,
                    null,
                    null,
                    ImportBatchStatus.IMPORTED.name(),
                    ImportBatchStatus.ROLLED_BACK.name(),
                    "Rolled back batch " + updated.getBatchCode()
                            + " (cycles=" + deletedCycles
                            + ", assignments=" + deletedAssignments
                            + ", reason=" + reason + ")",
                    HistoricalImportConfirmationService.HISTORICAL_ASSIGNMENT_SOURCE
            );
        }

        return stagingService.toDto(updated);
    }
}
