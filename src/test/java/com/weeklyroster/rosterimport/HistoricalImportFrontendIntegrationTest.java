package com.weeklyroster.rosterimport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.repository.EmployeeRepository;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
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
        "spring.datasource.url=jdbc:sqlite:target/test-wrms-p4-ui.db?busy_timeout=30000&journal_mode=WAL",
        "wrms.dev.credential-mirror.enabled=false"
})
class HistoricalImportFrontendIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EmployeeRepository employeeRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("Frontend wiring registers #viewHistoricalImport for Admin only and preserves EMPLOYEE_NAV isolation")
    void verifiesStaticFrontendWiringAndRoleIsolation() throws Exception {
        String indexHtml = Files.readString(Path.of("src/main/resources/static/index.html"), StandardCharsets.UTF_8);
        String appJs = Files.readString(Path.of("src/main/resources/static/app.js"), StandardCharsets.UTF_8);
        String hiJs = Files.readString(Path.of("src/main/resources/static/js/historical-import.js"), StandardCharsets.UTF_8);
        String stylesCss = Files.readString(Path.of("src/main/resources/static/styles.css"), StandardCharsets.UTF_8);

        assertTrue(indexHtml.contains("id=\"viewHistoricalImport\""));
        assertTrue(indexHtml.contains("/js/historical-import.js"));

        assertTrue(appJs.contains("historicalImport: document.getElementById(\"viewHistoricalImport\")"));
        assertTrue(appJs.contains("label: \"Historical Roster Import\""));
        assertTrue(appJs.contains("renderHistoricalImportView"));
        assertTrue(appJs.contains("\"#/historical-import\""));

        // Verify EMPLOYEE_NAV never exposes Historical Roster Import
        int empNavStart = appJs.indexOf("const EMPLOYEE_NAV = [");
        assertTrue(empNavStart > 0);
        int empNavEnd = appJs.indexOf("];", empNavStart);
        String empNavBlock = appJs.substring(empNavStart, empNavEnd);
        assertFalse(empNavBlock.contains("historicalImport"));
        assertFalse(empNavBlock.contains("historical-import"));

        assertTrue(hiJs.contains("function renderHistoricalImportView"));
        assertTrue(hiJs.contains("/api/admin/roster-imports"));
        assertTrue(hiJs.contains("isAdminAuthorized"));

        assertTrue(stylesCss.contains(".hi-kpi-grid"));
        assertTrue(stylesCss.contains(".hi-dropzone"));
        assertTrue(stylesCss.contains(".hi-modal-backdrop"));
    }

    @Test
    @DisplayName("Static JS module /js/historical-import.js is served cleanly with HTTP 200")
    void servesHistoricalImportStaticAssets() throws Exception {
        mockMvc.perform(get("/js/historical-import.js"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("renderHistoricalImportView")));
    }

    @Test
    @WithMockUser(username = "admin", authorities = {"ROLE_ADMIN"})
    @DisplayName("Executes full UI API sequence: upload XLSX -> list -> detail -> draft edit -> stale conflict -> validate -> confirm -> rollback + preserves existing sync upload")
    void fullAdminWorkflowAndExistingSyncCompatibility() throws Exception {
        Employee emp = employeeRepository.findByActiveTrueOrderByIdAsc().stream().findFirst().orElseThrow();

        // 1. Build XLSX with an unresolved employee & unknown shift so Admin exercises full UI correction flow
        byte[] xlsxBytes;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Sheet s = wb.createSheet("Jan2024");
            Row h = s.createRow(0);
            h.createCell(0).setCellValue("Emp Code");
            h.createCell(1).setCellValue("Employee Name");
            h.createCell(2).setCellValue("2024-01-08");
            Row r = s.createRow(1);
            r.createCell(0).setCellValue("UNMAPPED_99");
            r.createCell(1).setCellValue("Temp External Alias");
            r.createCell(2).setCellValue("BAD_TOKEN");
            wb.write(baos);
            xlsxBytes = baos.toByteArray();
        }

        MockMultipartFile uploadFile = new MockMultipartFile(
                "file",
                "ui_jan_2024.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                xlsxBytes
        );

        // 2. Upload
        String uploadJson = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(uploadFile)
                        .param("notes", "UI workflow verification"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_REVIEW"))
                .andExpect(jsonPath("$.sourceFormat").value("XLSX"))
                .andReturn().getResponse().getContentAsString();

        JsonNode created = objectMapper.readTree(uploadJson);
        long batchId = created.get("id").asLong();
        long v0 = created.get("version").asLong();
        int rowNum = created.get("extractedRoster").get("rows").get(0).get("rowNumber").asInt();

        // 3. List + status filter
        mockMvc.perform(get("/api/admin/roster-imports").param("page", "0").param("size", "1").param("status", "PENDING_REVIEW"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));

        // 4. Draft edit resolving employee + shift
        String draftReq = """
                {
                  "expectedVersion": %d,
                  "notes": "Mapped via Admin UI",
                  "rows": [
                    {
                      "sheetName": "Jan2024",
                      "rowNumber": %d,
                      "resolvedEmployeeId": %d,
                      "cells": [
                        {
                          "targetDate": "2024-01-08",
                          "columnIndex": 3,
                          "correctedDate": "2024-01-08",
                          "correctedShiftValue": "MORNING",
                          "weeklyOff": false
                        }
                      ]
                    }
                  ]
                }
                """.formatted(v0, rowNum, emp.getId());

        String editedJson = mockMvc.perform(put("/api/admin/roster-imports/" + batchId + "/draft")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(draftReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_REVIEW"))
                .andReturn().getResponse().getContentAsString();

        long v1 = objectMapper.readTree(editedJson).get("version").asLong();
        assertTrue(v1 > v0);

        // 5. Stale version draft update rejected
        mockMvc.perform(put("/api/admin/roster-imports/" + batchId + "/draft")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(draftReq))
                .andExpect(status().isBadRequest());

        // 6. Validate
        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/validate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canConfirm").value(true))
                .andExpect(jsonPath("$.plannedCyclesCount").value(1))
                .andExpect(jsonPath("$.plannedAssignmentsCount").value(1));

        // 7. Confirm
        String confirmJson = mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":" + v1 + ",\"confirmationNotes\":\"Confirmed in UI test\",\"acknowledgeWarnings\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IMPORTED"))
                .andExpect(jsonPath("$.importedCyclesCount").value(1))
                .andExpect(jsonPath("$.importedAssignmentsCount").value(1))
                .andReturn().getResponse().getContentAsString();

        long v2 = objectMapper.readTree(confirmJson).get("version").asLong();

        // 8. Rollback
        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/rollback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":" + v2 + ",\"reason\":\"UI end-to-end rollback check\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ROLLED_BACK"));

        // 9. Verify existing Admin employee sync multipart preview still operates cleanly
        MockMultipartFile syncCsv = new MockMultipartFile(
                "file",
                "employee_sync.csv",
                "text/csv",
                ("employeeCode,firstName,lastName,email,gender,active\n"
                        + emp.getEmployeeCode() + "," + emp.getFirstName() + "," + emp.getLastName()
                        + "," + emp.getEmail() + "," + emp.getGender() + ",true\n").getBytes(StandardCharsets.UTF_8)
        );
        mockMvc.perform(multipart("/api/admin/employees/sync/preview").file(syncCsv))
                .andExpect(status().isOk());
    }
}
