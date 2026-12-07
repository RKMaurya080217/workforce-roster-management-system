package com.weeklyroster.rosterimport.dto;

import com.weeklyroster.rosterimport.validation.ImportValidationIssue;
import java.util.List;

/**
 * Raw grid extracted from one CSV input or Excel worksheet before header/shift normalization.
 */
public record ExtractedRawSheet(
        String sheetName,
        List<ExtractedRawRow> rows,
        List<ImportValidationIssue> warnings
) {
}
