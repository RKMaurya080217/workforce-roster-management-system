package com.weeklyroster.rosterimport.validation;

import java.util.List;

/**
 * Summary validation report produced for an extracted historical roster staging batch.
 */
public record RosterExtractionValidationResult(
        boolean valid,
        int totalRows,
        int totalCells,
        int validCells,
        int reviewRequiredCells,
        int unknownShiftCells,
        int blankShiftCells,
        int unmatchedEmployees,
        int ambiguousEmployees,
        int fuzzySuggestedEmployees,
        int duplicateRowCount,
        int errorCount,
        int warningCount,
        boolean duplicateUploadDetected,
        String duplicateOfBatchCode,
        List<ImportValidationIssue> issues
) {
}
