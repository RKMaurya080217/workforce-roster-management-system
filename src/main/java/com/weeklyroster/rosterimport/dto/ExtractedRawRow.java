package com.weeklyroster.rosterimport.dto;

import java.util.List;

/**
 * Raw 1-based tabular row extracted from a spreadsheet or CSV stream.
 */
public record ExtractedRawRow(
        int rowNumber,
        List<String> cells
) {
}
