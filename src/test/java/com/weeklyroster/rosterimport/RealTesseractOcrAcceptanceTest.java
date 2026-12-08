package com.weeklyroster.rosterimport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.RosterAssignment;
import com.weeklyroster.entity.RosterCycle;
import com.weeklyroster.entity.RosterStatus;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.repository.NotificationRepository;
import com.weeklyroster.repository.RosterAssignmentRepository;
import com.weeklyroster.repository.RosterCycleRepository;
import com.weeklyroster.rosterimport.ocr.OcrEngine;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.LocalDate;
import java.util.*;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Phase 8 native Tesseract OCR acceptance tests using REAL local tesseract.exe execution (zero OCR mocks).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:sqlite:target/test-wrms-p8-real-ocr.db?busy_timeout=30000&journal_mode=WAL",
        "wrms.dev.credential-mirror.enabled=false"
})
class RealTesseractOcrAcceptanceTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OcrEngine ocrEngine;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private RosterCycleRepository cycleRepository;

    @Autowired
    private RosterAssignmentRepository assignmentRepository;

    @Autowired(required = false)
    private NotificationRepository notificationRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    boolean isNativeTesseractAvailable() {
        return ocrEngine != null && ocrEngine.isAvailable();
    }

    @Test
    @EnabledIf("isNativeTesseractAvailable")
    @WithMockUser(username = "admin", authorities = {"ROLE_ADMIN"})
    @DisplayName("Phase 8.2: Live Spring OcrEngine detects real local Tesseract binary and /capabilities returns ocrAvailable=true")
    void verifiesRealTesseractCapabilities() throws Exception {
        assertTrue(ocrEngine.isAvailable(), "Real Tesseract OCR must be available in Phase 8 test environment");
        mockMvc.perform(get("/api/admin/roster-imports/capabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ocrAvailable").value(true))
                .andExpect(jsonPath("$.ocrEngineName").value("Tesseract OCR"))
                .andExpect(jsonPath("$.aiVisionEnabled").value(false));
    }

    @Test
    @EnabledIf("isNativeTesseractAvailable")
    @WithMockUser(username = "admin", authorities = {"ROLE_ADMIN"})
    @DisplayName("Phase 8.3a: Real PNG & JPG screenshot OCR extracts employees, dates, M/G/E/N/OFF/WO shifts, confirms & rolls back cleanly")
    void realPngAndJpgScreenshotOcrLifecycle() throws Exception {
        List<Employee> activeEmps = employeeRepository.findByActiveTrueOrderByIdAsc();
        assertTrue(activeEmps.size() >= 2);
        Employee e1 = activeEmps.get(0);
        Employee e2 = activeEmps.get(1);
        String name1 = (e1.getFirstName() + " " + (e1.getLastName() != null ? e1.getLastName() : "")).trim();
        String name2 = (e2.getFirstName() + " " + (e2.getLastName() != null ? e2.getLastName() : "")).trim();

        String[] lines = new String[]{
                String.format("%-10s %-18s %-12s %-12s %-12s %-12s", "Emp Code", "Employee Name", "2020-01-06", "2020-01-07", "2020-01-08", "2020-01-09"),
                String.format("%-10s %-18s %-12s %-12s %-12s %-12s", e1.getEmployeeCode(), name1, "M", "G", "E", "OFF"),
                String.format("%-10s %-18s %-12s %-12s %-12s %-12s", e2.getEmployeeCode(), name2, "N", "WO", "M", "E")
        };

        // 1. PNG screenshot upload + full lifecycle
        byte[] pngBytes = renderRosterImage("png", lines, 1500, 360, false, false);
        long notifsBefore = notificationRepository != null ? notificationRepository.count() : 0L;

        String pngResp = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "real_png_roster.png", "image/png", pngBytes))
                        .param("notes", "Phase 8 PNG real OCR"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_REVIEW"))
                .andExpect(jsonPath("$.sourceFormat").value("PNG"))
                .andExpect(jsonPath("$.extractionMethod").value("OCR"))
                .andExpect(jsonPath("$.extractedRoster.sourceMetadata.ocrAvailable").value(true))
                .andExpect(jsonPath("$.extractedRoster.sourcePages[0].ocrExecuted").value(true))
                .andReturn().getResponse().getContentAsString();

        JsonNode pngBatch = objectMapper.readTree(pngResp);
        printOcrReport("PNG_CLEAN_ROSTER", pngBatch);

        JsonNode rows = pngBatch.get("extractedRoster").get("rows");
        assertEquals(2, rows.size(), "Expected 2 extracted employee rows from PNG OCR");
        assertEquals(e1.getId(), rows.get(0).get("employeeMatch").get("matchedEmployeeId").asLong());
        assertEquals(e2.getId(), rows.get(1).get("employeeMatch").get("matchedEmployeeId").asLong());
        assertEquals(4, rows.get(0).get("cells").size());
        assertEquals("MORNING", rows.get(0).get("cells").get(0).get("normalizedShift").asText());
        assertEquals("GENERAL", rows.get(0).get("cells").get(1).get("normalizedShift").asText());
        assertEquals("EVENING", rows.get(0).get("cells").get(2).get("normalizedShift").asText());
        assertEquals("OFF", rows.get(0).get("cells").get(3).get("normalizedShift").asText());
        assertEquals("NIGHT", rows.get(1).get("cells").get(0).get("normalizedShift").asText());
        assertEquals("OFF", rows.get(1).get("cells").get(1).get("normalizedShift").asText()); // WO -> OFF

        // Validate -> Confirm -> Rollback
        long batchId = pngBatch.get("id").asLong();
        long ver = pngBatch.get("version").asLong();
        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/validate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canConfirm").value(true))
                .andExpect(jsonPath("$.plannedAssignmentsCount").value(8));

        String confJson = mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":" + ver + ",\"confirmationNotes\":\"PNG real OCR verified\",\"acknowledgeWarnings\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IMPORTED"))
                .andExpect(jsonPath("$.importedAssignmentsCount").value(8))
                .andReturn().getResponse().getContentAsString();
        long verAfterConfirm = objectMapper.readTree(confJson).get("version").asLong();

        RosterCycle importedCycle = cycleRepository.findByStartDateAndEndDate(
                LocalDate.of(2020, 1, 6), LocalDate.of(2020, 1, 12)).orElseThrow();
        assertEquals(RosterStatus.LOCKED, importedCycle.getStatus());
        List<RosterAssignment> imported = assignmentRepository.findByCycleIdOrderByRosterDateAsc(importedCycle.getId());
        assertEquals(8, imported.size());
        if (notificationRepository != null) {
            assertEquals(notifsBefore, notificationRepository.count());
        }

        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/rollback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":" + verAfterConfirm + ",\"reason\":\"Phase 8 PNG rollback check\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ROLLED_BACK"));
        assertTrue(cycleRepository.findByStartDateAndEndDate(
                LocalDate.of(2020, 1, 6), LocalDate.of(2020, 1, 12)).isEmpty());

        // 2. JPG clean screenshot verification
        String[] jpgLines = new String[]{
                String.format("%-10s %-18s %-12s %-12s", "Emp Code", "Employee Name", "2020-02-03", "2020-02-04"),
                String.format("%-10s %-18s %-12s %-12s", e1.getEmployeeCode(), name1, "M", "N")
        };
        byte[] jpgBytes = renderRosterImage("jpg", jpgLines, 1200, 260, false, false);
        String jpgResp = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "real_jpg_roster.jpg", "image/jpeg", jpgBytes)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sourceFormat").value("JPG"))
                .andExpect(jsonPath("$.extractionMethod").value("OCR"))
                .andReturn().getResponse().getContentAsString();
        JsonNode jpgBatch = objectMapper.readTree(jpgResp);
        printOcrReport("JPG_CLEAN_ROSTER", jpgBatch);
        assertEquals(1, jpgBatch.get("extractedRoster").get("rows").size());
        assertEquals(e1.getId(), jpgBatch.get("extractedRoster").get("rows").get(0).get("employeeMatch").get("matchedEmployeeId").asLong());
    }

    @Test
    @EnabledIf("isNativeTesseractAvailable")
    @WithMockUser(username = "admin", authorities = {"ROLE_ADMIN"})
    @DisplayName("Phase 8.3b: EXIF-rotated 90-degree JPEG auto-orients and extracts via real Tesseract; low-res/noisy/ambiguous flagged for review")
    void realRotatedAndNoisyImageOcr() throws Exception {
        Employee e1 = employeeRepository.findByActiveTrueOrderByIdAsc().stream().findFirst().orElseThrow();
        String name1 = (e1.getFirstName() + " " + (e1.getLastName() != null ? e1.getLastName() : "")).trim();

        // 1. 90-degree rotated JPEG with EXIF Orientation=6 tag (Orientation 6 rotates 90 CW to upright!)
        String[] rotLines = new String[]{
                String.format("%-10s %-18s %-12s %-12s", "Emp Code", "Employee Name", "2020-03-02", "2020-03-03"),
                String.format("%-10s %-18s %-12s %-12s", e1.getEmployeeCode(), name1, "G", "E")
        };
        BufferedImage upright = drawRosterBitmap(rotLines, 1200, 260, false, false);
        BufferedImage rotated270 = rotateImage(upright, 270); // Stored rotated 270 CW; EXIF Orientation=6 (90 CW) fixes it upright!
        byte[] exifRotatedJpeg = writeJpegWithExifOrientation(rotated270, 6);

        String rotResp = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "rotated_exif6.jpeg", "image/jpeg", exifRotatedJpeg)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sourceFormat").value("JPEG"))
                .andExpect(jsonPath("$.extractionMethod").value("OCR"))
                .andReturn().getResponse().getContentAsString();
        JsonNode rotBatch = objectMapper.readTree(rotResp);
        printOcrReport("JPEG_ROTATED_90_EXIF6", rotBatch);
        assertEquals(1, rotBatch.get("extractedRoster").get("rows").size());
        assertEquals(e1.getId(), rotBatch.get("extractedRoster").get("rows").get(0).get("employeeMatch").get("matchedEmployeeId").asLong());

        // 1b. Sideways 90-degree pixel-rotated PNG WITHOUT EXIF -> Tesseract OSD auto-detects orientation cleanly!
        String[] osdLines = new String[]{
                String.format("%-10s %-18s %-12s %-12s", "Emp Code", "Employee Name", "2020-03-09", "2020-03-10"),
                String.format("%-10s %-18s %-12s %-12s", e1.getEmployeeCode(), name1, "M", "OFF")
        };
        BufferedImage osdSideways = rotateImage(drawRosterBitmap(osdLines, 1200, 260, false, false), 270);
        ByteArrayOutputStream osdBaos = new ByteArrayOutputStream();
        ImageIO.write(osdSideways, "png", osdBaos);
        String osdResp = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "rotated_pixel_osd.png", "image/png", osdBaos.toByteArray())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.extractionMethod").value("OCR"))
                .andReturn().getResponse().getContentAsString();
        JsonNode osdBatch = objectMapper.readTree(osdResp);
        printOcrReport("PNG_ROTATED_90_NO_EXIF_OSD", osdBatch);
        assertEquals(1, osdBatch.get("extractedRoster").get("rows").size());
        assertEquals(e1.getId(), osdBatch.get("extractedRoster").get("rows").get(0).get("employeeMatch").get("matchedEmployeeId").asLong());

        // 2. Noisy / low-contrast PNG + unrecognized shift token & unknown employee -> flagged for review, never turned into OFF
        String[] noisyLines = new String[]{
                "Emp Code   Employee Name      2020-04-06   2020-04-07",
                "UNKNOWN99  Blurry Alias       Z9           L"
        };
        byte[] noisyPng = renderRosterImage("png", noisyLines, 900, 220, true, false);
        String noisyResp = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "noisy_ambiguous.png", "image/png", noisyPng)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_REVIEW"))
                .andReturn().getResponse().getContentAsString();
        JsonNode noisyBatch = objectMapper.readTree(noisyResp);
        printOcrReport("PNG_NOISY_AMBIGUOUS", noisyBatch);
        long noisyId = noisyBatch.get("id").asLong();
        mockMvc.perform(post("/api/admin/roster-imports/" + noisyId + "/validate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canConfirm").value(false));

        // 3. Unreadable blank/garbled noise PNG -> zero valid assignments & blocks confirmation
        byte[] unreadablePng = renderRosterImage("png", new String[]{""}, 500, 200, true, true);
        String unreadableResp = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "unreadable_noise.png", "image/png", unreadablePng)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode unreadableBatch = objectMapper.readTree(unreadableResp);
        printOcrReport("PNG_UNREADABLE_NOISE", unreadableBatch);
        long unreadId = unreadableBatch.get("id").asLong();
        mockMvc.perform(post("/api/admin/roster-imports/" + unreadId + "/validate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canConfirm").value(false))
                .andExpect(jsonPath("$.errorCount").value(greaterThanOrEqualTo(1)));
    }

    @Test
    @EnabledIf("isNativeTesseractAvailable")
    @WithMockUser(username = "admin", authorities = {"ROLE_ADMIN"})
    @DisplayName("Phase 8.4 & 8.5: Real single-page scanned, multi-page scanned, mixed HYBRID_PDF, and unreadable-page blocking")
    void realScannedAndMixedPdfOcr() throws Exception {
        Employee e1 = employeeRepository.findByActiveTrueOrderByIdAsc().stream().findFirst().orElseThrow();
        String name1 = (e1.getFirstName() + " " + (e1.getLastName() != null ? e1.getLastName() : "")).trim();

        // 1. Multi-page SCANNED PDF (2 raster pages, ZERO PDF text operators -> real Tesseract OCR runs on BOTH pages!)
        byte[] multiScanned = createScannedPdf(List.of(
                drawRosterBitmap(new String[]{
                        String.format("%-10s %-18s %-12s", "Emp Code", "Employee Name", "2020-05-04"),
                        String.format("%-10s %-18s %-12s", e1.getEmployeeCode(), name1, "M")
                }, 1200, 260, false, false),
                drawRosterBitmap(new String[]{
                        String.format("%-10s %-18s %-12s", "Emp Code", "Employee Name", "2020-05-05"),
                        String.format("%-10s %-18s %-12s", e1.getEmployeeCode(), name1, "OFF")
                }, 1200, 260, false, false)
        ));

        String multiResp = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "multi_scanned.pdf", "application/pdf", multiScanned)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.extractionMethod").value("OCR"))
                .andExpect(jsonPath("$.extractedRoster.sourceMetadata.totalPages").value(2))
                .andExpect(jsonPath("$.extractedRoster.sourceMetadata.digitalPages").value(0))
                .andExpect(jsonPath("$.extractedRoster.sourceMetadata.scannedPages").value(2))
                .andExpect(jsonPath("$.extractedRoster.sourcePages[0].ocrExecuted").value(true))
                .andExpect(jsonPath("$.extractedRoster.sourcePages[1].ocrExecuted").value(true))
                .andReturn().getResponse().getContentAsString();
        JsonNode multiNode = objectMapper.readTree(multiResp);
        printOcrReport("MULTI_PAGE_SCANNED_PDF", multiNode);
        assertEquals(2, multiNode.get("extractedRoster").get("rows").size());

        mockMvc.perform(post("/api/admin/roster-imports/" + multiNode.get("id").asLong() + "/validate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canConfirm").value(true))
                .andExpect(jsonPath("$.plannedAssignmentsCount").value(2));

        // 1b. Rotated scanned PDF page (90/270 deg sideways raster with zero EXIF -> OSD rotates upright!)
        BufferedImage rotatedScannedPage = rotateImage(drawRosterBitmap(new String[]{
                String.format("%-10s %-18s %-12s", "Emp Code", "Employee Name", "2020-05-11"),
                String.format("%-10s %-18s %-12s", e1.getEmployeeCode(), name1, "E")
        }, 1200, 260, false, false), 270);
        byte[] rotScannedPdf = createScannedPdf(java.util.Collections.singletonList(rotatedScannedPage));
        String rotPdfResp = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "rotated_scanned.pdf", "application/pdf", rotScannedPdf)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.extractionMethod").value("OCR"))
                .andExpect(jsonPath("$.extractedRoster.sourcePages[0].ocrExecuted").value(true))
                .andReturn().getResponse().getContentAsString();
        JsonNode rotPdfNode = objectMapper.readTree(rotPdfResp);
        printOcrReport("ROTATED_SCANNED_PDF_OSD", rotPdfNode);
        assertEquals(1, rotPdfNode.get("extractedRoster").get("rows").size());

        // 2. Mixed Digital (Page 1 PDF_TEXT) + Scanned (Page 2 real OCR) -> HYBRID_PDF
        byte[] mixedHybrid = createMixedDigitalPlusScannedPdf(
                new String[]{
                        "Emp Code   Employee Name   2020-06-01",
                        e1.getEmployeeCode() + "   " + name1 + "   G"
                },
                drawRosterBitmap(new String[]{
                        String.format("%-10s %-18s %-12s", "Emp Code", "Employee Name", "2020-06-02"),
                        String.format("%-10s %-18s %-12s", e1.getEmployeeCode(), name1, "N")
                }, 1200, 260, false, false)
        );
        String hybridResp = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "mixed_hybrid.pdf", "application/pdf", mixedHybrid)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.extractionMethod").value("HYBRID_PDF"))
                .andExpect(jsonPath("$.extractedRoster.sourcePages[0].extractionMethod").value("PDF_TEXT"))
                .andExpect(jsonPath("$.extractedRoster.sourcePages[1].extractionMethod").value("OCR"))
                .andExpect(jsonPath("$.extractedRoster.sourcePages[1].ocrExecuted").value(true))
                .andReturn().getResponse().getContentAsString();
        JsonNode hybridNode = objectMapper.readTree(hybridResp);
        printOcrReport("MIXED_HYBRID_PDF", hybridNode);

        mockMvc.perform(post("/api/admin/roster-imports/" + hybridNode.get("id").asLong() + "/validate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canConfirm").value(true))
                .andExpect(jsonPath("$.plannedAssignmentsCount").value(2));

        // 3. Mixed PDF with Digital Page 1 + Unreadable Scanned Page 2 -> real OCR executes on Page 2, returns 0 rows, BLOCKS confirm!
        byte[] partialBadPdf = createMixedDigitalPlusScannedPdf(
                new String[]{
                        "Emp Code   Employee Name   2020-07-06",
                        e1.getEmployeeCode() + "   " + name1 + "   M"
                },
                drawRosterBitmap(new String[]{""}, 500, 200, true, true)
        );
        String partialResp = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "mixed_unreadable_p2.pdf", "application/pdf", partialBadPdf)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.extractedRoster.sourcePages[1].ocrExecuted").value(true))
                .andReturn().getResponse().getContentAsString();
        JsonNode partialNode = objectMapper.readTree(partialResp);
        printOcrReport("MIXED_PDF_UNREADABLE_PAGE2", partialNode);

        long partialId = partialNode.get("id").asLong();
        mockMvc.perform(post("/api/admin/roster-imports/" + partialId + "/validate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canConfirm").value(false))
                .andExpect(jsonPath("$.errorCount").value(greaterThanOrEqualTo(1)));
        mockMvc.perform(post("/api/admin/roster-imports/" + partialId + "/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":" + partialNode.get("version").asLong() + ",\"acknowledgeWarnings\":true}"))
                .andExpect(status().isBadRequest());
    }

    private void printOcrReport(String label, JsonNode batch) {
        JsonNode er = batch.get("extractedRoster");
        JsonNode meta = er.get("sourceMetadata");
        JsonNode val = er.get("validationResult");
        System.out.println("REAL_OCR_REPORT [" + label + "] method=" + batch.get("extractionMethod").asText()
                + " conf=" + (meta != null && meta.has("overallConfidence") ? meta.get("overallConfidence").asText() : "N/A")
                + " score=" + (meta != null && meta.has("confidenceScore") && !meta.get("confidenceScore").isNull() ? meta.get("confidenceScore").asDouble() : "N/A")
                + " rows=" + er.get("rows").size()
                + " validCells=" + val.get("validCells").asInt() + "/" + val.get("totalCells").asInt()
                + " errs=" + val.get("errorCount").asInt()
                + " warns=" + val.get("warningCount").asInt());
    }

    private BufferedImage drawRosterBitmap(String[] lines, int w, int h, boolean noisy, boolean blankGarbled) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        if (!blankGarbled) {
            g.setColor(noisy ? new Color(110, 110, 110) : Color.BLACK);
            g.setFont(new Font(Font.MONOSPACED, noisy ? Font.PLAIN : Font.BOLD, noisy ? 14 : 24));
            int y = 70;
            for (String line : lines) {
                g.drawString(line, 40, y);
                y += (noisy ? 36 : 70);
            }
        }
        if (noisy) {
            Random rnd = new Random(42L);
            for (int i = 0; i < (w * h) / 25; i++) {
                int rx = rnd.nextInt(w);
                int ry = rnd.nextInt(h);
                g.setColor(rnd.nextBoolean() ? Color.LIGHT_GRAY : Color.GRAY);
                g.fillRect(rx, ry, 2, 2);
            }
        }
        g.dispose();
        return img;
    }

    private byte[] renderRosterImage(String format, String[] lines, int w, int h, boolean noisy, boolean blankGarbled) throws Exception {
        BufferedImage img = drawRosterBitmap(lines, w, h, noisy, blankGarbled);
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            ImageIO.write(img, format, baos);
            return baos.toByteArray();
        }
    }

    private BufferedImage rotateImage(BufferedImage src, int degrees) {
        int w = src.getWidth();
        int h = src.getHeight();
        BufferedImage dest = new BufferedImage(h, w, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dest.createGraphics();
        AffineTransform tx = new AffineTransform();
        if (degrees == 270) {
            tx.translate(0, w);
            tx.rotate(3 * Math.PI / 2);
        } else if (degrees == 90) {
            tx.translate(h, 0);
            tx.rotate(Math.PI / 2);
        }
        g.drawImage(src, tx, null);
        g.dispose();
        return dest;
    }

    /**
     * Injects a clean APP1 Exif TIFF segment containing Orientation tag (0x0112) right after JPEG SOI (FF D8).
     */
    private byte[] writeJpegWithExifOrientation(BufferedImage image, int orientation) throws Exception {
        ByteArrayOutputStream rawJpeg = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", rawJpeg);
        byte[] jpeg = rawJpeg.toByteArray();

        // Build minimal little-endian EXIF APP1 payload: "Exif\0\0" + TIFF II header + 1 IFD0 entry (0x0112)
        ByteBuffer tiff = ByteBuffer.allocate(26).order(ByteOrder.LITTLE_ENDIAN);
        tiff.put((byte) 'I').put((byte) 'I');
        tiff.putShort((short) 42);
        tiff.putInt(8);           // IFD0 offset = 8
        tiff.putShort((short) 1); // 1 tag
        tiff.putShort((short) 0x0112); // Orientation tag
        tiff.putShort((short) 3); // SHORT
        tiff.putInt(1);           // count = 1
        tiff.putShort((short) orientation);
        tiff.putShort((short) 0);
        tiff.putInt(0);           // next IFD

        byte[] tiffBytes = tiff.array();
        int segLen = 2 + 6 + tiffBytes.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, 2); // FF D8
        out.write(0xFF);
        out.write(0xE1);
        out.write((segLen >> 8) & 0xFF);
        out.write(segLen & 0xFF);
        out.write(new byte[]{'E', 'x', 'i', 'f', 0, 0});
        out.write(tiffBytes);
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    private byte[] createScannedPdf(List<BufferedImage> images) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            for (BufferedImage img : images) {
                PDPage page = new PDPage(new PDRectangle(img.getWidth(), img.getHeight()));
                doc.addPage(page);
                PDImageXObject pdImg = LosslessFactory.createFromImage(doc, img);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.drawImage(pdImg, 0, 0, img.getWidth(), img.getHeight());
                }
            }
            doc.save(baos);
            return baos.toByteArray();
        }
    }

    private byte[] createMixedDigitalPlusScannedPdf(String[] p1Lines, BufferedImage p2Image) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            PDPage p1 = new PDPage(PDRectangle.A4);
            doc.addPage(p1);
            try (PDPageContentStream cs = new PDPageContentStream(doc, p1)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.COURIER), 10);
                float y = 760;
                for (String line : p1Lines) {
                    cs.newLineAtOffset(40, y);
                    cs.showText(line);
                    cs.newLineAtOffset(-40, -y);
                    y -= 18;
                }
                cs.endText();
            }

            PDPage p2 = new PDPage(new PDRectangle(p2Image.getWidth(), p2Image.getHeight()));
            doc.addPage(p2);
            PDImageXObject pdImg = LosslessFactory.createFromImage(doc, p2Image);
            try (PDPageContentStream cs2 = new PDPageContentStream(doc, p2)) {
                cs2.drawImage(pdImg, 0, 0, p2Image.getWidth(), p2Image.getHeight());
            }
            doc.save(baos);
            return baos.toByteArray();
        }
    }
}
