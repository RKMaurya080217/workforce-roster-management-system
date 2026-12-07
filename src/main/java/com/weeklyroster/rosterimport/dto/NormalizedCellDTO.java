package com.weeklyroster.rosterimport.dto;

import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.rosterimport.validation.CellValidationStatus;
import java.time.LocalDate;

/**
 * Normalized extracted shift cell preserving original extracted text, location metadata,
 * Admin correction provenance, and review status.
 */
public record NormalizedCellDTO(
        String dateHeaderRaw,
        LocalDate parsedDate,
        int rowNumber,
        int columnIndex,
        String sheetName,
        String rawValue,
        ShiftType normalizedShift,
        String normalizedCategory,
        CellValidationStatus validationStatus,
        String warningMessage,
        String originalRawValue,
        boolean manuallyEdited
) {
    public NormalizedCellDTO(
            String dateHeaderRaw,
            LocalDate parsedDate,
            int rowNumber,
            int columnIndex,
            String sheetName,
            String rawValue,
            ShiftType normalizedShift,
            String normalizedCategory,
            CellValidationStatus validationStatus,
            String warningMessage
    ) {
        this(dateHeaderRaw, parsedDate, rowNumber, columnIndex, sheetName, rawValue,
                normalizedShift, normalizedCategory, validationStatus, warningMessage, rawValue, false);
    }
}
