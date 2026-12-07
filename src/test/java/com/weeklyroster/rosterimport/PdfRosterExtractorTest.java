package com.weeklyroster.rosterimport;

import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.rosterimport.dto.ExtractedRawSheet;
import com.weeklyroster.rosterimport.dto.ValidatedRosterFile;
import com.weeklyroster.rosterimport.entity.ImportExtractionMethod;
import com.weeklyroster.rosterimport.entity.ImportSourceFormat;
import com.weeklyroster.rosterimport.extractor.PdfRosterExtractor;
import com.weeklyroster.rosterimport.extractor.RosterExtractionOutcome;
import com.weeklyroster.rosterimport.ocr.OcrEngine;
import com.weeklyroster.rosterimport.ocr.OcrResult;
import com.weeklyroster.rosterimport.ocr.OcrTextLine;
import com.weeklyroster.rosterimport.ocr.OcrTextWord;
import com.weeklyroster.rosterimport.service.RosterFileValidationService;
import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;
import com.weeklyroster.rosterimport.validation.ImportIssueCode;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PdfRosterExtractorTest {

    private final RosterFileValidationService validationService = new RosterFileValidationService(
            RosterFileValidationService.DEFAULT_MAX_FILE_SIZE_BYTES, 5, 6000, 6000, 24_000_000L);

    @Test
    @DisplayName("Extracts multi-page digital PDF tables cleanly while preserving page numbers and columns")
    void extractsMultiPageDigitalPdf() throws Exception {
        byte[] pdfBytes = createDigitalPdf(List.of(
                new String[]{
                        "Emp Code   Employee Name   2024-07-01   2024-07-02",
                        "EMP001     Alice Smith     M            G",
                        "EMP002     Bob Patel                    OFF"
                },
                new String[]{
                        "Emp Code   Employee Name   2024-07-03   2024-07-04",
                        "EMP001     Alice Smith     E            N"
                }
        ));

        ValidatedRosterFile validated = validationService.validateBytes(pdfBytes, "july_roster.pdf", "application/pdf");
        assertEquals(ImportSourceFormat.PDF, validated.sourceFormat());

        PdfRosterExtractor extractor = new PdfRosterExtractor(unavailableOcr(), 25, 24, 200f, 24_000_000L);
        RosterExtractionOutcome outcome = extractor.extractDetailed(validated);

        assertEquals(ImportExtractionMethod.PDF_TEXT, outcome.extractionMethod());
        assertEquals(2, outcome.sheets().size());
        assertEquals("Page 1", outcome.sheets().get(0).sheetName());
        assertEquals("Page 2", outcome.sheets().get(1).sheetName());
        assertEquals(2, outcome.metadata().totalPages());
        assertEquals(2, outcome.metadata().digitalPages());
        assertEquals(0, outcome.metadata().scannedPages());
        assertEquals(ImportConfidenceLevel.HIGH, outcome.metadata().overallConfidence());
        assertFalse(outcome.metadata().aiVisionEnabled());

        // Verify sparse blank cell aligned into 2024-07-02 column cleanly on Page 1 row 3
        ExtractedRawSheet p1 = outcome.sheets().get(0);
        assertEquals("OFF", p1.rows().get(2).cells().get(3));
        assertTrue(outcome.sourcePages().get(0).rawTextPreview().contains("Alice Smith"));
    }

    @Test
    @DisplayName("Handles mixed digital and scanned PDF pages when OCR is unavailable vs available")
    void handlesMixedDigitalAndScannedPdf() throws Exception {
        byte[] mixedPdf = createMixedDigitalAndScannedPdf();
        ValidatedRosterFile validated = validationService.validateBytes(mixedPdf, "mixed.pdf", "application/pdf");

        // Case A: OCR unavailable -> digital Page 1 preserved, scanned Page 2 flagged with OCR_UNAVAILABLE
        PdfRosterExtractor noOcrExtractor = new PdfRosterExtractor(unavailableOcr(), 25, 24, 150f, 24_000_000L);
        RosterExtractionOutcome partial = noOcrExtractor.extractDetailed(validated);
        assertEquals(ImportExtractionMethod.PDF_TEXT, partial.extractionMethod());
        assertEquals(1, partial.sheets().size());
        assertEquals(2, partial.metadata().totalPages());
        assertEquals(1, partial.metadata().digitalPages());
        assertEquals(1, partial.metadata().scannedPages());
        assertTrue(partial.documentIssues().stream().anyMatch(i -> i.code() == ImportIssueCode.OCR_UNAVAILABLE));

        // Case B: OCR available -> HYBRID_PDF extracting both Page 1 (PDF_TEXT) and Page 2 (OCR)
        AtomicInteger ocrCalls = new AtomicInteger(0);
        OcrEngine controlledOcr = controlledOcrEngine(ocrCalls, 0.89d, List.of(
                new OcrTextLine(1, 20, "Emp Code 2024-07-08", 0.90, List.of(
                        new OcrTextWord("Emp Code", 20, 20, 60, 14, 0.91),
                        new OcrTextWord("2024-07-08", 160, 20, 70, 14, 0.89)
                )),
                new OcrTextLine(2, 48, "EMP001 G", 0.88, List.of(
                        new OcrTextWord("EMP001", 20, 48, 50, 14, 0.89),
                        new OcrTextWord("G", 160, 48, 12, 14, 0.87)
                ))
        ));
        PdfRosterExtractor hybridExtractor = new PdfRosterExtractor(controlledOcr, 25, 24, 150f, 24_000_000L);
        RosterExtractionOutcome hybrid = hybridExtractor.extractDetailed(validated);

        assertEquals(1, ocrCalls.get());
        assertEquals(ImportExtractionMethod.HYBRID_PDF, hybrid.extractionMethod());
        assertEquals(2, hybrid.sheets().size());
        assertEquals("PDF_TEXT", hybrid.sourcePages().get(0).extractionMethod());
        assertEquals("OCR", hybrid.sourcePages().get(1).extractionMethod());
        assertTrue(hybrid.sourcePages().get(1).ocrExecuted());
    }

    @Test
    @DisplayName("Detects scanned-only PDF and rejects cleanly without faking OCR when Tesseract is unavailable")
    void scannedOnlyPdfRejectedWhenOcrUnavailable() throws Exception {
        byte[] scannedPdf = createScannedOnlyPdf();
        ValidatedRosterFile validated = validationService.validateBytes(scannedPdf, "scanned_only.pdf", "application/pdf");

        PdfRosterExtractor extractor = new PdfRosterExtractor(unavailableOcr(), 25, 24, 150f, 24_000_000L);
        BusinessException ex = assertThrows(BusinessException.class, () -> extractor.extractDetailed(validated));
        assertTrue(ex.getMessage().toLowerCase().contains("ocr"));
    }

    @Test
    @DisplayName("Rejects encrypted, empty, corrupted, spoofed, and page-limit-exceeded PDFs safely")
    void rejectsUnsafePdfInputs() throws Exception {
        // Corrupted bytes
        assertThrows(BusinessException.class, () -> validationService.validateBytes(
                "%PDF-1.4\ncorrupted_binary_payload".getBytes(StandardCharsets.UTF_8), "broken.pdf", "application/pdf"));

        // Spoofed executable disguised as .pdf
        assertThrows(BusinessException.class, () -> validationService.validateBytes(
                new byte[]{'M', 'Z', 0x01, 0x02}, "payload.pdf", "application/pdf"));

        // Blank digital PDF (0 extractable text / 0 scanned image content)
        byte[] blankPdf = createDigitalPdf(java.util.Collections.singletonList(new String[]{""}));
        ValidatedRosterFile blankVal = validationService.validateBytes(blankPdf, "blank.pdf", "application/pdf");
        PdfRosterExtractor extractor = new PdfRosterExtractor(unavailableOcr(), 5, 24, 150f, 24_000_000L);
        assertThrows(BusinessException.class, () -> extractor.extractDetailed(blankVal));

        // Password-protected / encrypted PDF
        byte[] encryptedPdf = createEncryptedPdf();
        assertThrows(BusinessException.class, () -> validationService.validateBytes(
                encryptedPdf, "locked.pdf", "application/pdf"));

        // Exceeding maxPdfPages (6 pages > limit 5)
        byte[] sixPagePdf = createDigitalPdf(List.of(
                new String[]{"Emp Code 2024-07-01"},
                new String[]{"Emp Code 2024-07-02"},
                new String[]{"Emp Code 2024-07-03"},
                new String[]{"Emp Code 2024-07-04"},
                new String[]{"Emp Code 2024-07-05"},
                new String[]{"Emp Code 2024-07-06"}
        ));
        BusinessException pageEx = assertThrows(BusinessException.class, () -> validationService.validateBytes(
                sixPagePdf, "too_many_pages.pdf", "application/pdf"));
        assertTrue(pageEx.getMessage().contains("pages"));
    }

    private byte[] createDigitalPdf(List<String[]> pages) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.COURIER);
            for (String[] lines : pages) {
                PDPage page = new PDPage(PDRectangle.A4);
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(font, 10);
                    float y = 760;
                    for (String line : lines) {
                        if (!line.isEmpty()) {
                            cs.newLineAtOffset(40, y);
                            cs.showText(line);
                            cs.newLineAtOffset(-40, -y);
                        }
                        y -= 18;
                    }
                    cs.endText();
                }
            }
            doc.save(baos);
            return baos.toByteArray();
        }
    }

    private byte[] createMixedDigitalAndScannedPdf() throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            PDPage p1 = new PDPage(PDRectangle.A4);
            doc.addPage(p1);
            try (PDPageContentStream cs = new PDPageContentStream(doc, p1)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.COURIER), 10);
                cs.newLineAtOffset(40, 760);
                cs.showText("Emp Code   Employee Name   2024-07-01");
                cs.newLineAtOffset(0, -18);
                cs.showText("EMP001     Alice Smith     M");
                cs.endText();
            }

            PDPage p2 = new PDPage(PDRectangle.A4);
            doc.addPage(p2);
            BufferedImage img = new BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, 200, 100);
            g.dispose();
            PDImageXObject pdImg = LosslessFactory.createFromImage(doc, img);
            try (PDPageContentStream cs2 = new PDPageContentStream(doc, p2)) {
                cs2.drawImage(pdImg, 50, 500, 200, 100);
            }
            doc.save(baos);
            return baos.toByteArray();
        }
    }

    private byte[] createScannedOnlyPdf() throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            PDPage p = new PDPage(PDRectangle.A4);
            doc.addPage(p);
            BufferedImage img = new BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB);
            PDImageXObject pdImg = LosslessFactory.createFromImage(doc, img);
            try (PDPageContentStream cs = new PDPageContentStream(doc, p)) {
                cs.drawImage(pdImg, 40, 500, 200, 100);
            }
            doc.save(baos);
            return baos.toByteArray();
        }
    }

    private byte[] createEncryptedPdf() throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            doc.addPage(new PDPage());
            AccessPermission ap = new AccessPermission();
            ap.setCanExtractContent(false);
            StandardProtectionPolicy spp = new StandardProtectionPolicy("owner123", "user123", ap);
            doc.protect(spp);
            doc.save(baos);
            return baos.toByteArray();
        }
    }

    private OcrEngine unavailableOcr() {
        return new OcrEngine() {
            @Override public boolean isAvailable() { return false; }
            @Override public String getEngineName() { return "Tesseract OCR"; }
            @Override public String getStatusMessage() { return "Not installed"; }
            @Override public List<String> getSetupInstructions() { return List.of("Install tesseract"); }
            @Override public OcrResult recognizeImage(BufferedImage image, String sourceLabel) {
                return OcrResult.unavailable("Tesseract OCR", "Not installed");
            }
        };
    }

    private OcrEngine controlledOcrEngine(AtomicInteger calls, double avgConf, List<OcrTextLine> lines) {
        return new OcrEngine() {
            @Override public boolean isAvailable() { return true; }
            @Override public String getEngineName() { return "Test Controlled OCR"; }
            @Override public String getStatusMessage() { return "Ready"; }
            @Override public List<String> getSetupInstructions() { return List.of(); }
            @Override public OcrResult recognizeImage(BufferedImage image, String sourceLabel) {
                calls.incrementAndGet();
                return new OcrResult(true, "Test Controlled OCR", lines, "EMP001",
                        avgConf, OcrResult.classifyConfidence(avgConf), null);
            }
        };
    }
}
