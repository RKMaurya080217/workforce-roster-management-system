package com.weeklyroster.rosterimport.dto;

import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;

/**
 * Admin request to correct staged historical roster draft rows and cells while in PENDING_REVIEW.
 */
public record HistoricalImportDraftUpdateRequest(
        Long expectedVersion,
        String notes,
        @Valid List<DraftRowCorrection> rows
) {
    public record DraftRowCorrection(
            String sheetName,
            int rowNumber,
            Long resolvedEmployeeId,
            String correctedEmployeeCode,
            String correctedEmployeeName,
            @Valid List<DraftCellCorrection> cells
    ) {
    }

    public record DraftCellCorrection(
            LocalDate targetDate,
            Integer columnIndex,
            LocalDate correctedDate,
            String correctedShiftValue,
            Boolean weeklyOff
    ) {
    }
}
