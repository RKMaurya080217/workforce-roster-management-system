package com.weeklyroster.rosterimport.dto;

import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;

/**
 * Document-level extraction provenance, page statistics, OCR status, and AI-disabled confirmation.
 */
public record DocumentExtractionMetadataDTO(
        int totalPages,
        int digitalPages,
        int scannedPages,
        boolean ocrAvailable,
        String ocrEngineName,
        Integer imageWidth,
        Integer imageHeight,
        boolean aiVisionEnabled,
        ImportConfidenceLevel overallConfidence,
        Double confidenceScore
) {
}
