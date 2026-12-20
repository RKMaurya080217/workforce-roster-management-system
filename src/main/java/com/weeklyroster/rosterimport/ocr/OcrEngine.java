package com.weeklyroster.rosterimport.ocr;

import java.awt.image.BufferedImage;
import java.util.List;

/**
 * Pluggable local OCR engine abstraction so Tesseract runtime availability can be probed safely
 * and controlled test doubles can exercise OCR parsing and error paths deterministically.
 */
public interface OcrEngine {

    boolean isAvailable();

    String getEngineName();

    String getStatusMessage();

    List<String> getSetupInstructions();

    OcrResult recognizeImage(BufferedImage image, String sourceLabel);
}
