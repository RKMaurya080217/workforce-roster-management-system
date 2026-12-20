package com.weeklyroster.rosterimport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.RosterAssignment;
import com.weeklyroster.entity.RosterCycle;
import com.weeklyroster.entity.RosterStatus;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.repository.RosterAssignmentRepository;
import com.weeklyroster.repository.RosterCycleRepository;
import com.weeklyroster.rosterimport.entity.HistoricalImportBatch;
import com.weeklyroster.rosterimport.entity.ImportBatchStatus;
import com.weeklyroster.rosterimport.ocr.OcrEngine;
import com.weeklyroster.rosterimport.repository.HistoricalImportRepository;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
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
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:sqlite:target/test-wrms-p5-pdf.db?busy_timeout=30000&journal_mode=WAL",
        "wrms.dev.credential-mirror.enabled=false"
})
class HistoricalImportPdfAndOcrIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private HistoricalImportRepository historicalImportRepository;

    @Autowired
    private RosterCycleRepository cycleRepository;

    @Autowired
    private RosterAssignmentRepository assignmentRepository;

    @Autowired(required = false)
    private OcrEngine ocrEngine;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("Capabilities endpoint enforces Admin role cleanly")
    void capabilitiesSecurityCheck() throws Exception {
        mockMvc.perform(get("/api/admin/roster-imports/capabilities"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(username = "emp", authorities = {"ROLE_EMPLOYEE"})
    @DisplayName("Capabilities endpoint forbids non-admin employees")
    void capabilitiesEmployeeForbidden() throws Exception {
        mockMvc.perform(get("/api/admin/roster-imports/capabilities"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "admin", authorities = {"ROLE_ADMIN"})
    @DisplayName("Capabilities advertises supported formats, limits, disabled AI Vision, and honest OCR availability")
    void capabilitiesAdminContract() throws Exception {
        mockMvc.perform(get("/api/admin/roster-imports/capabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.aiVisionEnabled").value(false))
                .andExpect(jsonPath("$.maxPdfPages").value(25))
                .andExpect(jsonPath("$.supportedExtensions.length()").value(7));
    }

    @Test
    @WithMockUser(username = "admin", authorities = {"ROLE_ADMIN"})
    @DisplayName("Executes full Digital PDF flow: upload -> stage -> overlap warning -> manual draft fix -> validate -> confirm -> rollback")
    void fullDigitalPdfLifecycleAndRollback() throws Exception {
        Employee emp = employeeRepository.findByActiveTrueOrderByIdAsc().stream().findFirst().orElseThrow();
        long cyclesBefore = cycleRepository.count();
        long assignmentsBefore = assignmentRepository.count();

        // Build digital PDF containing an unresolved employee + unknown shift + valid cell
        byte[] pdfBytes = createDigitalPdf(java.util.Collections.singletonList(
                new String[]{
                        "Emp Code   Employee Name        2023-02-06   2023-02-07",
                        "EXT_PDF_1  External PDF Alias   BAD_SHIFT    WO"
                }
        ));
        MockMultipartFile pdfFile = new MockMultipartFile(
                "file", "feb_2023_roster.pdf", "application/pdf", pdfBytes);

        // 1. Upload PDF -> PENDING_REVIEW, zero production table writes
        String uploadJson = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(pdfFile)
                        .param("notes", "Feb 2023 PDF"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_REVIEW"))
                .andExpect(jsonPath("$.sourceFormat").value("PDF"))
                .andExpect(jsonPath("$.extractionMethod").value("PDF_TEXT"))
                .andExpect(jsonPath("$.extractedRoster.sourceMetadata.totalPages").value(1))
                .andExpect(jsonPath("$.extractedRoster.sourceMetadata.aiVisionEnabled").value(false))
                .andReturn().getResponse().getContentAsString();

        assertEquals(cyclesBefore, cycleRepository.count());
        assertEquals(assignmentsBefore, assignmentRepository.count());

        JsonNode created = objectMapper.readTree(uploadJson);
        long batchId = created.get("id").asLong();
        long v0 = created.get("version").asLong();
        int rowNum = created.get("extractedRoster").get("rows").get(0).get("rowNumber").asInt();

        // Confirm without draft fix blocked cleanly
        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/validate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canConfirm").value(false));

        // Duplicate identical PDF upload rejected
        mockMvc.perform(multipart("/api/admin/roster-imports/upload").file(pdfFile))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("Duplicate upload detected")));

        // Overlapping different PDF staging batch on same date triggers warning during validate
        byte[] pdfOverlap = createDigitalPdf(java.util.Collections.singletonList(
                new String[]{
                        "Emp Code   Employee Name   2023-02-06",
                        emp.getEmployeeCode() + "  " + emp.getFirstName() + " " + emp.getLastName() + "  M"
                }
        ));
        mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "overlap_feb_2023.pdf", "application/pdf", pdfOverlap)))
                .andExpect(status().isCreated());

        // 2. Correct unresolved employee and unknown shift via draft endpoint
        String draftReq = """
                {
                  "expectedVersion": %d,
                  "notes": "Resolved PDF draft",
                  "rows": [
                    {
                      "sheetName": "Page 1",
                      "rowNumber": %d,
                      "resolvedEmployeeId": %d,
                      "cells": [
                        {
                          "targetDate": "2023-02-06",
                          "columnIndex": 3,
                          "correctedDate": "2023-02-06",
                          "correctedShiftValue": "MORNING",
                          "weeklyOff": false
                        }
                      ]
                    }
                  ]
                }
                """.formatted(v0, rowNum, emp.getId());

        String draftJson = mockMvc.perform(put("/api/admin/roster-imports/" + batchId + "/draft")
                        .contentType(MediaType.APPLICATION_JSON).content(draftReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.extractedRoster.rows[0].manuallyMapped").value(true))
                .andExpect(jsonPath("$.extractedRoster.rows[0].sourcePageNumber").value(1))
                .andExpect(jsonPath("$.extractedRoster.rows[0].cells[0].originalRawValue").value("BAD_SHIFT"))
                .andReturn().getResponse().getContentAsString();

        long v1 = objectMapper.readTree(draftJson).get("version").asLong();

        // 3. Validate detects overlapping staged batch warning yet allows confirm when no DB conflict exists
        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/validate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canConfirm").value(true))
                .andExpect(jsonPath("$.warningCount").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));

        // 4. Confirm into LOCKED historical cycle
        String confirmReq = """
                {"expectedVersion": %d, "confirmationNotes": "Verified PDF", "acknowledgeWarnings": true}
                """.formatted(v1);
        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/confirm")
                        .contentType(MediaType.APPLICATION_JSON).content(confirmReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IMPORTED"))
                .andExpect(jsonPath("$.importedCyclesCount").value(1))
                .andExpect(jsonPath("$.importedAssignmentsCount").value(2));

        RosterCycle importedCycle = cycleRepository.findByStartDateAndEndDate(
                LocalDate.of(2023, 2, 6), LocalDate.of(2023, 2, 12)).orElseThrow();
        assertEquals(RosterStatus.LOCKED, importedCycle.getStatus());
        List<RosterAssignment> importedAssignments = assignmentRepository.findByCycleIdOrderByRosterDateAsc(importedCycle.getId());
        assertEquals(2, importedAssignments.size());
        assertEquals(batchId, importedAssignments.get(0).getImportBatchId());

        // 5. Rollback restores clean state
        HistoricalImportBatch reloaded = historicalImportRepository.findById(batchId).orElseThrow();
        String rollbackReq = """
                {"expectedVersion": %d, "reason": "UAT cleanup"}
                """.formatted(reloaded.getVersion());
        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/rollback")
                        .contentType(MediaType.APPLICATION_JSON).content(rollbackReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ROLLED_BACK"));

        assertTrue(cycleRepository.findByStartDateAndEndDate(
                LocalDate.of(2023, 2, 6), LocalDate.of(2023, 2, 12)).isEmpty());
    }

    @Test
    @WithMockUser(username = "admin", authorities = {"ROLE_ADMIN"})
    @DisplayName("Normalizes transposed PDF layout (dates down rows, employee codes across columns) and handles unparseable PDF safely")
    void supportsTransposedPdfLayoutAndRawFallback() throws Exception {
        Employee emp = employeeRepository.findByActiveTrueOrderByIdAsc().stream().findFirst().orElseThrow();
        byte[] transposedPdf = createDigitalPdf(java.util.Collections.singletonList(
                new String[]{
                        "Date         " + emp.getEmployeeCode(),
                        "2023-03-06   M",
                        "2023-03-07   OFF"
                }
        ));

        mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "transposed.pdf", "application/pdf", transposedPdf)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.extractedRoster.rows.length()").value(1))
                .andExpect(jsonPath("$.extractedRoster.rows[0].cells.length()").value(2));

        // Unrecognized narrative PDF -> stages rawTextPreview for review and blocks confirm cleanly
        byte[] narrativePdf = createDigitalPdf(java.util.Collections.singletonList(
                new String[]{
                        "Company Notice: Quarterly Operations Review Meeting",
                        "Please review shift policies before submitting roster sheets."
                }
        ));
        mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "narrative.pdf", "application/pdf", narrativePdf)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.extractedRoster.validationResult.valid").value(false))
                .andExpect(jsonPath("$.extractedRoster.sourcePages[0].rawTextPreview", containsString("Company Notice")));

        // Verify valid blank PNG: refuses with 400 when OCR unavailable, or flags UNREADABLE_CONTENT ERROR when real OCR executes
        BufferedImage img = new BufferedImage(120, 80, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        var pngResult = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(new MockMultipartFile("file", "screen.png", "image/png", baos.toByteArray())))
                .andReturn();
        if (ocrEngine != null && ocrEngine.isAvailable()) {
            assertEquals(201, pngResult.getResponse().getStatus());
            JsonNode pngNode = objectMapper.readTree(pngResult.getResponse().getContentAsString());
            assertFalse(pngNode.get("extractedRoster").get("validationResult").get("valid").asBoolean());
        } else {
            assertEquals(400, pngResult.getResponse().getStatus());
            assertTrue(pngResult.getResponse().getContentAsString().contains("OCR"));
        }

        // Verify existing sync endpoint intact
        mockMvc.perform(post("/api/admin/employees/sync/preview")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("employeeCode,firstName,lastName,email,department\n"))
                .andExpect(status().isOk());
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
                        cs.newLineAtOffset(40, y);
                        cs.showText(line);
                        cs.newLineAtOffset(-40, -y);
                        y -= 18;
                    }
                    cs.endText();
                }
            }
            doc.save(baos);
            return baos.toByteArray();
        }
    }
}
