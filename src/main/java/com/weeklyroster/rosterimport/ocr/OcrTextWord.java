package com.weeklyroster.rosterimport.ocr;

/**
 * Single OCR-recognized word token with bounding box and confidence score [0.0, 1.0].
 */
public record OcrTextWord(
        String text,
        int left,
        int top,
        int width,
        int height,
        double confidence
) {
}
