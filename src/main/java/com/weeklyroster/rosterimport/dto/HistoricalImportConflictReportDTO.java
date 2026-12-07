package com.weeklyroster.rosterimport.dto;

import com.weeklyroster.rosterimport.entity.ImportBatchStatus;
import com.weeklyroster.rosterimport.validation.ImportIssueSeverity;
import com.weeklyroster.rosterimport.validation.ImportValidationIssue;
import java.time.LocalDate;
import java.util.List;

/**
 * Structured pre-confirmation conflict and validation report against live WRMS tables.
 */
public record HistoricalImportConflictReportDTO(
        Long batchId,
        String batchCode,
        ImportBatchStatus status,
        Long version,
        boolean canConfirm,
        int totalRows,
        int plannedCyclesCount,
        int plannedAssignmentsCount,
        int errorCount,
        int warningCount,
        int infoCount,
        List<CycleOverlapConflictDTO> cycleConflicts,
        List<AssignmentConflictDTO> assignmentConflicts,
        List<HolidayConflictDTO> holidayConflicts,
        List<LeaveConflictDTO> leaveConflicts,
        List<ImportValidationIssue> draftIssues,
        List<ProposedCycleSummaryDTO> proposedCycles
) {
    public record CycleOverlapConflictDTO(
            LocalDate importWeekStart,
            LocalDate importWeekEnd,
            Long existingCycleId,
            LocalDate existingStartDate,
            LocalDate existingEndDate,
            String existingStatus,
            ImportIssueSeverity severity,
            String message
    ) {
    }

    public record AssignmentConflictDTO(
            Long employeeId,
            String employeeCode,
            String employeeName,
            LocalDate rosterDate,
            Long existingAssignmentId,
            Long existingCycleId,
            String existingShift,
            ImportIssueSeverity severity,
            String message
    ) {
    }

    public record HolidayConflictDTO(
            Long employeeId,
            String employeeCode,
            LocalDate date,
            String holidayName,
            String importedShift,
            ImportIssueSeverity severity,
            String message
    ) {
    }

    public record LeaveConflictDTO(
            Long employeeId,
            String employeeCode,
            LocalDate date,
            Long leaveRequestId,
            String importedShift,
            ImportIssueSeverity severity,
            String message
    ) {
    }

    public record ProposedCycleSummaryDTO(
            LocalDate startDate,
            LocalDate endDate,
            int employeeCount,
            int assignmentCount
    ) {
    }
}
