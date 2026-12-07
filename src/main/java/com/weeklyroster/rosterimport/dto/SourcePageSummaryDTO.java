package com.weeklyroster.rosterimport.dto;

import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;

/**
 * Per-page or per-image provenance and extraction diagnostic summary stored inside staged payload JSON.
 */
public record SourcePageSummaryDTO(
        int pageNumber,
        String sourceLabel,
        String extractionMethod,
        boolean requiresOcr,
        boolean ocrExecuted,
        ImportConfidenceLevel confidenceLevel,
        Double confidenceScore,
        int extractedRowCount,
        String warningMessage,
        String rawTextPreview
) {
}
