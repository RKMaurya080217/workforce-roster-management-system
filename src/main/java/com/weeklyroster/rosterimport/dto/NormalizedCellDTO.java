package com.weeklyroster.rosterimport.dto;

import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.rosterimport.validation.CellValidationStatus;
import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;
import java.time.LocalDate;

/**
 * Normalized extracted shift cell preserving original extracted text, location metadata,
 * Admin correction provenance, confidence metadata, and review status.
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
        boolean manuallyEdited,
        Integer sourcePageNumber,
        ImportConfidenceLevel confidenceLevel,
        Double confidenceScore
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
                normalizedShift, normalizedCategory, validationStatus, warningMessage, rawValue, false,
                null, ImportConfidenceLevel.HIGH, 1.0d);
    }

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
            String warningMessage,
            String originalRawValue,
            boolean manuallyEdited
    ) {
        this(dateHeaderRaw, parsedDate, rowNumber, columnIndex, sheetName, rawValue,
                normalizedShift, normalizedCategory, validationStatus, warningMessage, originalRawValue, manuallyEdited,
                null, ImportConfidenceLevel.HIGH, 1.0d);
    }
}
