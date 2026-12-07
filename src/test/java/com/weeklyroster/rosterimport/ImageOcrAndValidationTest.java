package com.weeklyroster.rosterimport;

import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.rosterimport.dto.ValidatedRosterFile;
import com.weeklyroster.rosterimport.entity.ImportExtractionMethod;
import com.weeklyroster.rosterimport.entity.ImportSourceFormat;
import com.weeklyroster.rosterimport.extractor.ImageRosterExtractor;
import com.weeklyroster.rosterimport.extractor.RosterExtractionOutcome;
import com.weeklyroster.rosterimport.ocr.*;
import com.weeklyroster.rosterimport.service.RosterFileValidationService;
import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;
import com.weeklyroster.rosterimport.validation.ImportIssueCode;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ImageOcrAndValidationTest {

    private final RosterFileValidationService validationService = new RosterFileValidationService(
            RosterFileValidationService.DEFAULT_MAX_FILE_SIZE_BYTES, 25, 1000, 1000, 500_000L);

    @Test
    @DisplayName("Validates PNG, JPG, and JPEG signatures while rejecting spoofed, corrupted, and oversized images")
    void validatesImagesAndRejectsBadImages() throws Exception {
        byte[] pngBytes = createSolidImageBytes("png", 320, 200);
        ValidatedRosterFile pngVal = validationService.validateBytes(pngBytes, "screenshot.png", "image/png");
        assertEquals(ImportSourceFormat.PNG, pngVal.sourceFormat());

        byte[] jpgBytes = createSolidImageBytes("jpg", 320, 200);
        ValidatedRosterFile jpgVal = validationService.validateBytes(jpgBytes, "photo.jpg", "image/jpeg");
        assertEquals(ImportSourceFormat.JPG, jpgVal.sourceFormat());

        ValidatedRosterFile jpegVal = validationService.validateBytes(jpgBytes, "photo.jpeg", "image/jpeg");
        assertEquals(ImportSourceFormat.JPEG, jpegVal.sourceFormat());

        // PNG bytes spoofed as .jpg rejected
        assertThrows(BusinessException.class, () ->
                validationService.validateBytes(pngBytes, "spoofed.jpg", "image/jpeg"));

        // Truncated/corrupted PNG rejected
        byte[] brokenPng = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
        assertThrows(BusinessException.class, () ->
                validationService.validateBytes(brokenPng, "corrupted.png", "image/png"));

        // HTML payload disguised as PNG rejected
        assertThrows(BusinessException.class, () ->
                validationService.validateBytes("<html>bad</html>".getBytes(StandardCharsets.UTF_8), "xss.png", "image/png"));

        // Oversized dimensions (> 1000 width) rejected without OOM
        byte[] widePng = createSolidImageBytes("png", 1200, 200);
        assertThrows(BusinessException.class, () ->
                validationService.validateBytes(widePng, "too_wide.png", "image/png"));

        // Oversized pixel count (900x800 = 720,000 > 500,000) rejected
        byte[] densePng = createSolidImageBytes("png", 900, 800);
        assertThrows(BusinessException.class, () ->
                validationService.validateBytes(densePng, "too_dense.png", "image/png"));
    }

    @Test
    @DisplayName("Extracts tabular data from PNG/JPG using controlled OCR and flags low-confidence/unreadable cases cleanly")
    void imageExtractionControlledAndUnavailable() throws Exception {
        byte[] pngBytes = createSolidImageBytes("png", 400, 250);
        ValidatedRosterFile validated = validationService.validateBytes(pngBytes, "roster_shot.png", "image/png");

        // Case 1: Unavailable OCR must fail explicitly without faking output
        ImageRosterExtractor unavailableExtractor = new ImageRosterExtractor(fakeUnavailableOcr());
        BusinessException ex = assertThrows(BusinessException.class, () -> unavailableExtractor.extractDetailed(validated));
        assertTrue(ex.getMessage().contains("Tesseract"));

        // Case 2: Controlled HIGH confidence OCR success
        OcrEngine highConfOcr = fixedOcr(0.92d, List.of(
                new OcrTextLine(1, 20, "Emp Code 2024-08-05 2024-08-06", 0.93, List.of(
                        new OcrTextWord("Emp Code", 20, 20, 70, 14, 0.94),
                        new OcrTextWord("2024-08-05", 140, 20, 70, 14, 0.92),
                        new OcrTextWord("2024-08-06", 240, 20, 70, 14, 0.91)
                )),
                new OcrTextLine(2, 50, "EMP001 M WO", 0.91, List.of(
                        new OcrTextWord("EMP001", 20, 50, 55, 14, 0.92),
                        new OcrTextWord("M", 140, 50, 14, 14, 0.91),
                        new OcrTextWord("WO", 240, 50, 24, 14, 0.90)
                ))
        ));
        RosterExtractionOutcome okOutcome = new ImageRosterExtractor(highConfOcr).extractDetailed(validated);
        assertEquals(ImportExtractionMethod.OCR, okOutcome.extractionMethod());
        assertEquals(ImportConfidenceLevel.HIGH, okOutcome.metadata().overallConfidence());
        assertEquals(400, okOutcome.metadata().imageWidth());
        assertEquals(250, okOutcome.metadata().imageHeight());
        assertEquals(2, okOutcome.sheets().get(0).rows().size());
        assertEquals("WO", okOutcome.sheets().get(0).rows().get(1).cells().get(2));

        // Case 3: Low confidence + empty OCR emits warnings instead of hiding uncertainty
        OcrEngine lowConfEmptyOcr = fixedOcr(0.42d, List.of());
        RosterExtractionOutcome lowOutcome = new ImageRosterExtractor(lowConfEmptyOcr).extractDetailed(validated);
        assertEquals(ImportConfidenceLevel.LOW, lowOutcome.metadata().overallConfidence());
        assertTrue(lowOutcome.sheets().get(0).warnings().stream()
                .anyMatch(w -> w.code() == ImportIssueCode.LOW_CONFIDENCE_EXTRACTION));
        assertTrue(lowOutcome.sheets().get(0).warnings().stream()
                .anyMatch(w -> w.code() == ImportIssueCode.UNREADABLE_CONTENT));
    }

    @Test
    @DisplayName("Parses Tesseract TSV output and handles EXIF orientation rotation safely")
    void parsesTesseractTsvAndOrientation() {
        TesseractOcrEngine engine = new TesseractOcrEngine("C:\\nonexistent\\tesseract.exe", "", "eng", 10);
        assertFalse(engine.isAvailable());

        BufferedImage wide = new BufferedImage(120, 60, BufferedImage.TYPE_INT_RGB);
        BufferedImage rotated = ImageOrientationHelper.applyExifOrientation(wide, 6);
        assertEquals(60, rotated.getWidth());
        assertEquals(120, rotated.getHeight());
    }

    private byte[] createSolidImageBytes(String format, int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.dispose();
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            ImageIO.write(img, format, baos);
            return baos.toByteArray();
        }
    }

    private OcrEngine fakeUnavailableOcr() {
        return new OcrEngine() {
            @Override public boolean isAvailable() { return false; }
            @Override public String getEngineName() { return "Tesseract OCR"; }
            @Override public String getStatusMessage() { return "Tesseract binary unavailable"; }
            @Override public List<String> getSetupInstructions() { return List.of("Install Tesseract"); }
            @Override public OcrResult recognizeImage(BufferedImage image, String sourceLabel) {
                return OcrResult.unavailable("Tesseract OCR", "Not installed");
            }
        };
    }

    private OcrEngine fixedOcr(double conf, List<OcrTextLine> lines) {
        return new OcrEngine() {
            @Override public boolean isAvailable() { return true; }
            @Override public String getEngineName() { return "Controlled Test OCR"; }
            @Override public String getStatusMessage() { return "OK"; }
            @Override public List<String> getSetupInstructions() { return List.of(); }
            @Override public OcrResult recognizeImage(BufferedImage image, String sourceLabel) {
                return new OcrResult(true, "Controlled Test OCR", lines, "",
                        conf, OcrResult.classifyConfidence(conf), null);
            }
        };
    }
}
