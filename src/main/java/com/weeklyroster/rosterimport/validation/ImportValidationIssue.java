package com.weeklyroster.rosterimport.validation;

/**
 * Single validation finding pointing back to the original worksheet, row, and column.
 */
public record ImportValidationIssue(
        ImportIssueCode code,
        ImportIssueSeverity severity,
        String sheetName,
        int rowNumber,
        int columnIndex,
        String columnHeader,
        String rawValue,
        String message
) {
}
