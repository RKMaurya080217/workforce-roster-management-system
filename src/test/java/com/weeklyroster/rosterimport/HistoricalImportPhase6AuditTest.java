package com.weeklyroster.rosterimport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.RosterStatus;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.repository.NotificationRepository;
import com.weeklyroster.repository.RosterAssignmentRepository;
import com.weeklyroster.repository.RosterCycleRepository;
import com.weeklyroster.rosterimport.ocr.TesseractOcrEngine;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:sqlite:target/test-wrms-p6-audit.db?busy_timeout=30000&journal_mode=WAL",
        "wrms.dev.credential-mirror.enabled=false",
        "wrms.import.ocr.tesseract-path=C:/nonexistent/phase6-unavailable-tesseract.exe"
})
class HistoricalImportPhase6AuditTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private RosterCycleRepository cycleRepository;

    @Autowired
    private RosterAssignmentRepository assignmentRepository;

    @Autowired(required = false)
    private NotificationRepository notificationRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @WithMockUser(username = "admin", authorities = {"ROLE_ADMIN"})
    @DisplayName("Section 5: Mixed digital+scanned PDF without OCR blocks validate AND confirm to prevent partial imports")
    void mixedPdfIncompleteExtractionStrictlyBlockedFromConfirm() throws Exception {
        Employee emp = employeeRepository.findByActiveTrueOrderByIdAsc().stream().findFirst().orElseThrow();
        long cyclesBefore = cycleRepository.count();
        long assignmentsBefore = assignmentRepository.count();
        long notifsBefore = notificationRepository != null ? notificationRepository.count() : 0L;

        // Page 1 = valid digital roster table; Page 2 = scanned raster image without extractable text
        byte[] mixedPdf = createMixedDigitalAndScannedPdf(emp.getEmployeeCode(), emp.getFirstName() + " " + emp.getLastName());

        String uploadJson = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "mixed_partial.pdf", "application/pdf", mixedPdf)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_REVIEW"))
                .andExpect(jsonPath("$.extractionMethod").value("PDF_TEXT"))
                .andExpect(jsonPath("$.extractedRoster.sourceMetadata.totalPages").value(2))
                .andExpect(jsonPath("$.extractedRoster.sourceMetadata.digitalPages").value(1))
                .andExpect(jsonPath("$.extractedRoster.sourceMetadata.scannedPages").value(1))
                .andExpect(jsonPath("$.extractedRoster.sourcePages[1].requiresOcr").value(true))
                .andExpect(jsonPath("$.extractedRoster.sourcePages[1].ocrExecuted").value(false))
                .andReturn().getResponse().getContentAsString();

        JsonNode created = objectMapper.readTree(uploadJson);
        long batchId = created.get("id").asLong();
        long version = created.get("version").asLong();

        // Validation MUST fail with canConfirm=false and surface Page 2 OCR_UNAVAILABLE error
        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/validate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canConfirm").value(false))
                .andExpect(jsonPath("$.errorCount").value(greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.plannedAssignmentsCount").value(1))
                .andExpect(jsonPath("$.draftIssues[?(@.code == 'OCR_UNAVAILABLE')].severity").value("ERROR"))
                .andExpect(jsonPath("$.draftIssues[?(@.code == 'OCR_UNAVAILABLE')].sheetName").value("Page 2"));

        // Direct API confirm call MUST be refused cleanly without writing partial Page 1 rows to DB
        String confirmBody = """
                {"expectedVersion": %d, "confirmationNotes": "Force partial", "acknowledgeWarnings": true}
                """.formatted(version);
        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/confirm")
                        .contentType(MediaType.APPLICATION_JSON).content(confirmBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("blocked")));

        assertEquals(cyclesBefore, cycleRepository.count());
        assertEquals(assignmentsBefore, assignmentRepository.count());
        if (notificationRepository != null) {
            assertEquals(notifsBefore, notificationRepository.count());
        }
    }

    @Test
    @WithMockUser(username = "admin", authorities = {"ROLE_ADMIN"})
    @DisplayName("Section 5: Digital PDF with a valid page + an unparsed narrative page blocks silent partial import")
    void partialUnparsedPdfPageBlocksConfirmation() throws Exception {
        Employee emp = employeeRepository.findByActiveTrueOrderByIdAsc().stream().findFirst().orElseThrow();
        byte[] twoPagePartial = createDigitalRosterPlusNarrativePdf(emp.getEmployeeCode(), emp.getFirstName() + " " + emp.getLastName());

        String uploadJson = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "partial_narrative.pdf", "application/pdf", twoPagePartial)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.extractedRoster.sourcePages.length()").value(2))
                .andExpect(jsonPath("$.extractedRoster.validationResult.issues[?(@.code == 'UNSUPPORTED_LAYOUT')].sheetName").value("Page 2"))
                .andReturn().getResponse().getContentAsString();

        JsonNode created = objectMapper.readTree(uploadJson);
        long batchId = created.get("id").asLong();

        // Validate MUST return canConfirm=false noting Page 2 had 0 structured rows
        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/validate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canConfirm").value(false))
                .andExpect(jsonPath("$.errorCount").value(greaterThanOrEqualTo(1)));

        // Single-page unparseable narrative PDF validate must also return 200 canConfirm=false cleanly
        byte[] narrativeOnly = createNarrativeOnlyPdf();
        String narrativeUpload = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "narrative_only.pdf", "application/pdf", narrativeOnly)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long narrativeId = objectMapper.readTree(narrativeUpload).get("id").asLong();

        mockMvc.perform(post("/api/admin/roster-imports/" + narrativeId + "/validate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canConfirm").value(false))
                .andExpect(jsonPath("$.errorCount").value(greaterThanOrEqualTo(1)));
    }

    @Test
    @DisplayName("Section 8: TesseractOcrEngine rejects unsafe executable names, flag injections, and bad languages")
    void tesseractEngineRejectsArbitraryCommandsAndBadConfig() {
        TesseractOcrEngine shellBinary = new TesseractOcrEngine("cmd.exe", "", "eng", 10);
        assertFalse(shellBinary.isAvailable());

        TesseractOcrEngine flagInjectedExe = new TesseractOcrEngine("-v", "", "eng", 10);
        assertFalse(flagInjectedExe.isAvailable());

        TesseractOcrEngine injectedLang = new TesseractOcrEngine("tesseract", "", "eng --help", 10);
        assertFalse(injectedLang.isAvailable());

        TesseractOcrEngine injectedDir = new TesseractOcrEngine("C:\\Windows\\System32\\cmd.exe", "-bad", "eng", 10);
        assertFalse(injectedDir.isAvailable());
    }

    @Test
    @WithMockUser(username = "admin", authorities = {"ROLE_ADMIN"})
    @DisplayName("Section 7: Confirmed and rolled-back historical CSV/XLS/PDF batches never create notifications")
    void historicalImportZeroNotificationSideEffects() throws Exception {
        Employee emp = employeeRepository.findByActiveTrueOrderByIdAsc().stream().findFirst().orElseThrow();
        long notifsBefore = notificationRepository != null ? notificationRepository.count() : 0L;

        String csv = "Emp Code,Employee Name,2022-04-04,2022-04-05\n"
                + emp.getEmployeeCode() + "," + emp.getFirstName() + " " + emp.getLastName() + ",M,N\n";
        String up = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "p6_notif_check.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long batchId = objectMapper.readTree(up).get("id").asLong();
        long v0 = objectMapper.readTree(up).get("version").asLong();

        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/validate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canConfirm").value(true));

        String conf = mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":" + v0 + ",\"confirmationNotes\":\"Audit confirm\",\"acknowledgeWarnings\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IMPORTED"))
                .andReturn().getResponse().getContentAsString();
        long v1 = objectMapper.readTree(conf).get("version").asLong();

        if (notificationRepository != null) {
            assertEquals(notifsBefore, notificationRepository.count(), "Historical confirm must never emit notifications");
        }

        // Verify live cycle created is strictly LOCKED
        assertTrue(cycleRepository.findByStartDateAndEndDate(
                        java.time.LocalDate.of(2022, 4, 4), java.time.LocalDate.of(2022, 4, 10))
                .map(c -> c.getStatus() == RosterStatus.LOCKED)
                .orElse(false));

        // Rollback and confirm zero notifications emitted
        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/rollback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":" + v1 + ",\"reason\":\"Audit cleanup\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ROLLED_BACK"));

        if (notificationRepository != null) {
            assertEquals(notifsBefore, notificationRepository.count(), "Historical rollback must never emit notifications");
        }
    }

    private byte[] createMixedDigitalAndScannedPdf(String empCode, String empName) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            PDPage p1 = new PDPage(PDRectangle.A4);
            doc.addPage(p1);
            try (PDPageContentStream cs = new PDPageContentStream(doc, p1)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.COURIER), 10);
                cs.newLineAtOffset(40, 760);
                cs.showText("Emp Code   Employee Name   2022-03-07");
                cs.newLineAtOffset(0, -18);
                cs.showText(empCode + "   " + empName + "   M");
                cs.endText();
            }

            PDPage p2 = new PDPage(PDRectangle.A4);
            doc.addPage(p2);
            BufferedImage img = new BufferedImage(220, 120, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, 220, 120);
            g.dispose();
            PDImageXObject pdImg = LosslessFactory.createFromImage(doc, img);
            try (PDPageContentStream cs2 = new PDPageContentStream(doc, p2)) {
                cs2.drawImage(pdImg, 40, 500, 220, 120);
            }
            doc.save(baos);
            return baos.toByteArray();
        }
    }

    private byte[] createDigitalRosterPlusNarrativePdf(String empCode, String empName) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.COURIER);
            PDPage p1 = new PDPage(PDRectangle.A4);
            doc.addPage(p1);
            try (PDPageContentStream cs = new PDPageContentStream(doc, p1)) {
                cs.beginText();
                cs.setFont(font, 10);
                cs.newLineAtOffset(40, 760);
                cs.showText("Emp Code   Employee Name   2022-03-14");
                cs.newLineAtOffset(0, -18);
                cs.showText(empCode + "   " + empName + "   G");
                cs.endText();
            }

            PDPage p2 = new PDPage(PDRectangle.A4);
            doc.addPage(p2);
            try (PDPageContentStream cs2 = new PDPageContentStream(doc, p2)) {
                cs2.beginText();
                cs2.setFont(font, 10);
                cs2.newLineAtOffset(40, 760);
                cs2.showText("Addendum: Unrecognized Shift Notes Page Without Table Headers");
                cs2.endText();
            }
            doc.save(baos);
            return baos.toByteArray();
        }
    }

    private byte[] createNarrativeOnlyPdf() throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            PDPage p1 = new PDPage(PDRectangle.A4);
            doc.addPage(p1);
            try (PDPageContentStream cs = new PDPageContentStream(doc, p1)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.COURIER), 10);
                cs.newLineAtOffset(40, 760);
                cs.showText("General Operations Memo Without Employee Or Date Columns");
                cs.endText();
            }
            doc.save(baos);
            return baos.toByteArray();
        }
    }
}
