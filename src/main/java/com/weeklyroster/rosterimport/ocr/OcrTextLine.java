package com.weeklyroster.rosterimport.ocr;

import java.util.List;

/**
 * Horizontal OCR text line grouped from word tokens along with average confidence.
 */
public record OcrTextLine(
        int lineNumber,
        int top,
        String text,
        double confidence,
        List<OcrTextWord> words
) {
}
