package com.weeklyroster.rosterimport.dto;

import java.util.List;

/**
 * Normalized employee row extracted from a CSV file or Excel worksheet with Admin correction provenance.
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
        boolean manuallyMapped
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
                rawDepartment, employeeMatch, cells, rawEmployeeName, false);
    }
}
