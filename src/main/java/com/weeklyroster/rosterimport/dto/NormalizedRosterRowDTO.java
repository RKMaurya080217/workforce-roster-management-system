package com.weeklyroster.rosterimport.dto;

import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;
import java.util.List;

/**
 * Normalized employee row extracted from CSV, Excel, PDF, or OCR sources with Admin correction provenance.
 */
public record NormalizedRosterRowDTO(
        String sheetName,
        int rowNumber,
        String rawEmployeeCode,
        String rawEmployeeEmail,
        String rawEmployeeName,
        String rawDepartment,
        EmployeeMatchResult employeeMatch,
        List<NormalizedCellDTO> cells,
        String originalEmployeeLabel,
        boolean manuallyMapped,
        Integer sourcePageNumber,
        ImportConfidenceLevel confidenceLevel,
        Double confidenceScore
) {
    public NormalizedRosterRowDTO(
            String sheetName,
            int rowNumber,
            String rawEmployeeCode,
            String rawEmployeeEmail,
            String rawEmployeeName,
            String rawDepartment,
            EmployeeMatchResult employeeMatch,
            List<NormalizedCellDTO> cells
    ) {
        this(sheetName, rowNumber, rawEmployeeCode, rawEmployeeEmail, rawEmployeeName,
                rawDepartment, employeeMatch, cells, rawEmployeeName, false,
                null, ImportConfidenceLevel.HIGH, 1.0d);
    }

    public NormalizedRosterRowDTO(
            String sheetName,
            int rowNumber,
            String rawEmployeeCode,
            String rawEmployeeEmail,
            String rawEmployeeName,
            String rawDepartment,
            EmployeeMatchResult employeeMatch,
            List<NormalizedCellDTO> cells,
            String originalEmployeeLabel,
            boolean manuallyMapped
    ) {
        this(sheetName, rowNumber, rawEmployeeCode, rawEmployeeEmail, rawEmployeeName,
                rawDepartment, employeeMatch, cells, originalEmployeeLabel, manuallyMapped,
                null, ImportConfidenceLevel.HIGH, 1.0d);
    }
}
