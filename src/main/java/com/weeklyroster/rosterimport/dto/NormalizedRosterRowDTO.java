package com.weeklyroster.rosterimport.dto;

import java.util.List;

/**
 * Normalized employee row extracted from a CSV file or Excel worksheet.
 */
public record NormalizedRosterRowDTO(
        String sheetName,
        int rowNumber,
        String rawEmployeeCode,
        String rawEmployeeEmail,
        String rawEmployeeName,
        String rawDepartment,
        EmployeeMatchResult employeeMatch,
        List<NormalizedCellDTO> cells
) {
}
