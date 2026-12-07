package com.weeklyroster.rosterimport.dto;

import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.rosterimport.validation.CellValidationStatus;
import java.time.LocalDate;

/**
 * Normalized extracted shift cell preserving raw text, location metadata, and review status.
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
        String warningMessage
) {
}
