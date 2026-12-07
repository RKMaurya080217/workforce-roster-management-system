package com.weeklyroster.rosterimport.dto;

import com.weeklyroster.entity.ShiftType;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

/**
 * Tamper-evident post-import provenance snapshot persisted on confirmation
 * so rollback can verify every cycle and assignment remained unmodified since import.
 */
public record ImportedRecordsSnapshot(
        String batchCode,
        Long batchId,
        List<Long> createdCycleIds,
        List<ImportedAssignmentSnapshot> assignments,
        String snapshotSha256
) {
    public record ImportedAssignmentSnapshot(
            Long assignmentId,
            Long cycleId,
            Long employeeId,
            LocalDate rosterDate,
            Long shiftId,
            ShiftType shiftType,
            boolean weeklyOff,
            boolean onLeave,
            LocalTime shiftStartTime,
            LocalTime shiftEndTime,
            Boolean shiftOvernight
    ) {
    }
}
