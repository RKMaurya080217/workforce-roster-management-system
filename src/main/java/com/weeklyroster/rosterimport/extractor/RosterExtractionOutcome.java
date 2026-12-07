package com.weeklyroster.rosterimport.extractor;

import com.weeklyroster.rosterimport.dto.DocumentExtractionMetadataDTO;
import com.weeklyroster.rosterimport.dto.ExtractedRawSheet;
import com.weeklyroster.rosterimport.dto.SourcePageSummaryDTO;
import com.weeklyroster.rosterimport.entity.ImportExtractionMethod;
import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;
import com.weeklyroster.rosterimport.validation.ImportValidationIssue;
import java.util.List;
import java.util.Map;

/**
 * Rich extraction container returned by tabular, PDF, and image OCR extractors while preserving
 * compatibility with existing CSV/Excel extractors.
 */
public record RosterExtractionOutcome(
        List<ExtractedRawSheet> sheets,
        ImportExtractionMethod extractionMethod,
        DocumentExtractionMetadataDTO metadata,
        List<SourcePageSummaryDTO> sourcePages,
        Map<String, SheetConfidenceMeta> sheetConfidenceByName,
        List<ImportValidationIssue> documentIssues
) {
    public record SheetConfidenceMeta(
            int pageNumber,
            ImportConfidenceLevel confidenceLevel,
            double confidenceScore,
            Map<Integer, Double> rowConfidenceScores,
            String extractionMethodLabel
    ) {
    }

    public static RosterExtractionOutcome simple(List<ExtractedRawSheet> sheets, ImportExtractionMethod method) {
        return new RosterExtractionOutcome(
                sheets != null ? sheets : List.of(),
                method,
                null,
                List.of(),
                Map.of(),
                List.of()
        );
    }
}
