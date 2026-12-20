package com.weeklyroster.rosterimport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.repository.EmployeeRepository;
import java.nio.charset.StandardCharsets;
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
        "spring.datasource.url=jdbc:sqlite:target/test-wrms-p3-api.db?busy_timeout=30000&journal_mode=WAL",
        "wrms.dev.credential-mirror.enabled=false"
})
class HistoricalImportControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EmployeeRepository employeeRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("Rejects unauthenticated requests with 401 across all /api/admin/roster-imports endpoints")
    void unauthenticatedRequestsRejected() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "test.csv", "text/csv", "Emp Code,2024-01-01\nEMP001,M\n".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(multipart("/api/admin/roster-imports/upload").file(file))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/roster-imports"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/roster-imports/1"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(put("/api/admin/roster-imports/1/draft")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"rows\":[]}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/admin/roster-imports/1/validate"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/admin/roster-imports/1/confirm")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/admin/roster-imports/1/rollback")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"revert\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(username = "emp001", authorities = {"ROLE_EMPLOYEE"})
    @DisplayName("Rejects ROLE_EMPLOYEE with 403 Forbidden across all historical import endpoints")
    void employeeRoleRejected() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "test.csv", "text/csv", "Emp Code,2024-01-01\nEMP001,M\n".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(multipart("/api/admin/roster-imports/upload").file(file))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/roster-imports"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/roster-imports/1"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/admin/roster-imports/1/draft")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"rows\":[]}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/admin/roster-imports/1/validate"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/admin/roster-imports/1/confirm")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/admin/roster-imports/1/rollback")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"revert\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "admin", authorities = {"ROLE_ADMIN"})
    @DisplayName("Allows ROLE_ADMIN upload, pagination, detail fetch, and rejects bad batch IDs, invalid bodies, oversized & unsupported uploads")
    void adminEndpointsAndInputValidation() throws Exception {
        Employee emp = employeeRepository.findByActiveTrueOrderByIdAsc().stream().findFirst().orElseThrow();
        String csv = "Emp Code,Employee Name,2024-03-04,2024-03-05\n"
                + emp.getEmployeeCode() + "," + emp.getFirstName() + " " + emp.getLastName() + ",M,G\n";

        MockMultipartFile validFile = new MockMultipartFile(
                "file", "hist_mar_2024.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        String uploadResp = mockMvc.perform(multipart("/api/admin/roster-imports/upload")
                        .file(validFile)
                        .param("notes", "March historical check"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_REVIEW"))
                .andExpect(jsonPath("$.sourceFormat").value("CSV"))
                .andReturn().getResponse().getContentAsString();

        JsonNode batchNode = objectMapper.readTree(uploadResp);
        long batchId = batchNode.get("id").asLong();
        assertTrue(batchId > 0);

        mockMvc.perform(get("/api/admin/roster-imports").param("page", "0").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.totalElements").isNumber());

        mockMvc.perform(get("/api/admin/roster-imports/" + batchId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(batchId))
                .andExpect(jsonPath("$.extractedRoster.rows.length()").value(1));

        // Invalid batch ID -> 404
        mockMvc.perform(get("/api/admin/roster-imports/99999999"))
                .andExpect(status().isNotFound());

        // Blank rollback reason -> 400 validation failed
        mockMvc.perform(post("/api/admin/roster-imports/" + batchId + "/rollback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"   \"}"))
                .andExpect(status().isBadRequest());

        // Unsupported .html upload -> 400
        MockMultipartFile badHtml = new MockMultipartFile(
                "file", "evil.html", "text/html", "<html><body>x</body></html>".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/admin/roster-imports/upload").file(badHtml))
                .andExpect(status().isBadRequest());

        // Oversized upload (> 10MB) -> 400
        byte[] oversized = new byte[10 * 1024 * 1024 + 512];
        oversized[0] = 'E';
        MockMultipartFile tooBig = new MockMultipartFile("file", "huge.csv", "text/csv", oversized);
        mockMvc.perform(multipart("/api/admin/roster-imports/upload").file(tooBig))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("exceeds maximum allowed size")));
    }
}
