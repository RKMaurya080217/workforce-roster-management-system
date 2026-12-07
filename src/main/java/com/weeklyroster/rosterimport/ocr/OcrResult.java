package com.weeklyroster.rosterimport.ocr;

import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;
import java.util.List;

/**
 * Structured OCR outcome distinguishing whether an OCR engine actually executed from business validation.
 */
public record OcrResult(
        boolean executed,
        String engineName,
        List<OcrTextLine> lines,
        String fullText,
        double averageConfidence,
        ImportConfidenceLevel confidenceLevel,
        String warningMessage
) {
    public static OcrResult unavailable(String engineName, String message) {
        return new OcrResult(false, engineName, List.of(), "", 0.0d, ImportConfidenceLevel.UNKNOWN, message);
    }

    public static ImportConfidenceLevel classifyConfidence(double score) {
        if (score >= 0.85d) {
            return ImportConfidenceLevel.HIGH;
        }
        if (score >= 0.60d) {
            return ImportConfidenceLevel.MEDIUM;
        }
        return ImportConfidenceLevel.LOW;
    }
}
