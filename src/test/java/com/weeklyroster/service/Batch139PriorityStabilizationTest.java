package com.weeklyroster.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weeklyroster.dto.request.ApplyLeaveRequest;
import com.weeklyroster.dto.request.EmployeeRequest;
import com.weeklyroster.dto.request.LeaveDecisionRequest;
import com.weeklyroster.dto.request.LoginRequest;
import com.weeklyroster.dto.request.UpdateShiftRequest;
import com.weeklyroster.dto.response.AuthResponse;
import com.weeklyroster.dto.response.LeaveResponse;
import com.weeklyroster.dto.response.RosterAssignmentResponse;
import com.weeklyroster.dto.response.RosterCycleResponse;
import com.weeklyroster.dto.response.ShiftResponse;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.EmployeePreference;
import com.weeklyroster.entity.Gender;
import com.weeklyroster.entity.GenerationMode;
import com.weeklyroster.entity.LeaveStatus;
import com.weeklyroster.entity.PreferenceStatus;
import com.weeklyroster.entity.Role;
import com.weeklyroster.entity.RosterAssignment;
import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.entity.User;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.repository.EmployeePreferenceRepository;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.repository.LeaveRequestRepository;
import com.weeklyroster.repository.RosterAssignmentRepository;
import com.weeklyroster.repository.RosterCycleRepository;
import com.weeklyroster.repository.ShiftRepository;
import com.weeklyroster.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.TemporalAdjusters;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "wrms.dev.credential-mirror.enabled=false",
        "spring.datasource.url=jdbc:sqlite:target/test-wrms-b139.db?busy_timeout=30000&journal_mode=WAL"
})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class Batch139PriorityStabilizationTest {

    private static final String REAL_DB_PATH = "data/wrms.db";
    private static final String REPLICA_DB_PATH = "target/test-wrms-b139.db";

    static {
        try {
            System.setProperty("spring.profiles.active", "test");
            System.setProperty("spring.datasource.url", "jdbc:sqlite:" + REPLICA_DB_PATH + "?busy_timeout=30000&journal_mode=WAL");
            File targetDir = new File("target");
            if (!targetDir.exists()) targetDir.mkdirs();
            File realDb = new File(REAL_DB_PATH);
            File testDb = new File(REPLICA_DB_PATH);
            if (realDb.exists()) {
                Files.copy(realDb.toPath(), testDb.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            System.err.println("[BATCH 139] Replica setup warning: " + e.getMessage());
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ShiftRepository shiftRepository;
    @Autowired private ShiftService shiftService;
    @Autowired private EmployeeService employeeService;
    @Autowired private RosterService rosterService;
    @Autowired private RosterCycleRepository rosterCycleRepository;
    @Autowired private RosterAssignmentRepository rosterAssignmentRepository;
    @Autowired private EmployeePreferenceRepository preferenceRepository;
    @Autowired private LeaveService leaveService;
    @Autowired private LeaveRequestRepository leaveRequestRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private String adminToken;

    private void setAdminContext() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("admin", "admin",
                        List.of(new SimpleGrantedAuthority("ROLE_ADMIN")))
        );
    }

    @BeforeEach
    void setUp() throws Exception {
        SecurityContextHolder.clearContext();
        // Configure deterministic admin credential inside the isolated test replica ONLY (data/wrms.db untouched)
        User adminUser = userRepository.findByUsernameIgnoreCase("admin").orElse(null);
        if (adminUser == null) {
            adminUser = new User();
            adminUser.setUsername("admin");
            adminUser.setPassword(passwordEncoder.encode("Admin@123"));
            adminUser.setRole(Role.ROLE_ADMIN);
            adminUser.setEnabled(true);
            userRepository.save(adminUser);
        } else if (!passwordEncoder.matches("Admin@123", adminUser.getPassword())) {
            adminUser.setPassword(passwordEncoder.encode("Admin@123"));
            userRepository.save(adminUser);
        }
        if (adminToken == null) {
            adminToken = loginAndGetToken("admin", "Admin@123", 200);
        }
    }

    private String loginAndGetToken(String username, String password, int expectedStatus) throws Exception {
        SecurityContextHolder.clearContext();
        String body = objectMapper.writeValueAsString(new LoginRequest(username, password));
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().is(expectedStatus))
                .andReturn();
        if (expectedStatus == 200) {
            JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
            return root.path("token").asText();
        }
        return null;
    }

    @Test
    @Order(1)
    @DisplayName("01. Database Hygiene: Clean 7 employees, no test/synthetic records, local fonts & assets served 200")
    void testDatabaseHygieneAndStaticAssets() throws Exception {
        List<Employee> all = employeeRepository.findAll();
        assertEquals(7, all.size(), "Database must contain strictly 7 clean baseline employees");
        assertTrue(all.stream().noneMatch(e ->
                (e.getEmail() != null && e.getEmail().toLowerCase().endsWith("@example.com"))
                        || "AutoFirst".equalsIgnoreCase(e.getFirstName())
                        || "LifecycleUpdated".equalsIgnoreCase(e.getFirstName())
                        || (e.getEmployeeCode() != null && e.getEmployeeCode().toUpperCase().startsWith("B73LOCAL"))));

        assertTrue(userRepository.findAll().stream().noneMatch(u ->
                u.getUsername() != null && (u.getUsername().toLowerCase().startsWith("b73local")
                        || "sqlitetest".equalsIgnoreCase(u.getUsername()))));

        mockMvc.perform(get("/")).andExpect(status().isOk());
        mockMvc.perform(get("/styles.css")).andExpect(status().isOk());
        mockMvc.perform(get("/app.js")).andExpect(status().isOk());
        mockMvc.perform(get("/fonts/plus-jakarta-sans-400.woff2")).andExpect(status().isOk());
        mockMvc.perform(get("/fonts/jetbrains-mono-400.woff2")).andExpect(status().isOk());
        mockMvc.perform(get("/fonts/noto-sans-devanagari-400.woff2")).andExpect(status().isOk());
    }

    @Test
    @Order(2)
    @DisplayName("02. Auth & RBAC: Admin, existing/new Employee, code/email, wrong password, unknown, inactive, RBAC 200 vs 403")
    void testAuthenticationAndRbacEndToEnd() throws Exception {
        // 1. Admin token already obtained via 200 OK; verify admin route access
        mockMvc.perform(get("/api/admin/system-health")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        // 2. Existing employee login by lowercase code, uppercase code, and email (ensure known test pass in isolated replica)
        User emp1User = userRepository.findByUsernameIgnoreCase("emp001").orElseThrow();
        emp1User.setPassword(passwordEncoder.encode("password123"));
        emp1User.setEnabled(true);
        userRepository.save(emp1User);

        String empToken = loginAndGetToken("emp001", "password123", 200);
        assertNotNull(empToken);
        assertFalse(empToken.isBlank());
        loginAndGetToken("EMP001", "password123", 200);
        loginAndGetToken("rkmaurya080217@gmail.com", "password123", 200);

        // Employee self routes -> 200 OK
        mockMvc.perform(get("/api/employees/me")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeCode").value("EMP001"));
        mockMvc.perform(get("/api/shifts")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk());

        // Employee Admin routes -> 403 Forbidden
        mockMvc.perform(get("/api/admin/system-health")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/leaves/calendar")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isForbidden());

        // 3. Invalid password -> 401
        loginAndGetToken("emp001", "wrong-pass-123", 401);

        // 4. Unknown user -> 401
        loginAndGetToken("nonexistent_user_999", "password123", 401);

        // 5. Create employee WITHOUT explicit username -> auto-provisioned login works immediately
        EmployeeRequest createReq = new EmployeeRequest(
                "EMP939", "TestNine", "Stabilize", "emp939@wrms.local",
                Gender.MALE, null, null, null, null, null, null, "OPERATIONS", false, 1, null
        );
        setAdminContext();
        var created = employeeService.create(createReq);
        SecurityContextHolder.clearContext();
        try {
            String newEmpToken = loginAndGetToken("emp939", "password123", 200);
            mockMvc.perform(get("/api/employees/me")
                            .header("Authorization", "Bearer " + newEmpToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.employeeCode").value("EMP939"));

            // 6. Deactivate employee -> 401 on login
            setAdminContext();
            employeeService.toggleStatus(created.id());
            SecurityContextHolder.clearContext();
            loginAndGetToken("emp939", "password123", 401);

            // Re-activate -> 200 restored
            setAdminContext();
            employeeService.toggleStatus(created.id());
            SecurityContextHolder.clearContext();
            loginAndGetToken("emp939", "password123", 200);
        } finally {
            employeeRepository.findByEmployeeCode("EMP939").ifPresent(e -> {
                var u = e.getUser();
                e.setUser(null);
                employeeRepository.delete(e);
                if (u != null) userRepository.delete(u);
            });
        }
    }

    @Test
    @Order(3)
    @DisplayName("03. Admin Shift Timings: Edit midnight overnight duration, snapshot historical rosters, reset defaults & RBAC")
    void testShiftTimingManagementAndSnapshots() throws Exception {
        Shift night = shiftRepository.findByShiftType(ShiftType.NIGHT).orElseThrow();
        try {
            // Employee blocked from modifying shifts
            String empToken = loginAndGetToken("emp001", "password123", 200);
            mockMvc.perform(put("/api/shifts/" + night.getId())
                            .header("Authorization", "Bearer " + empToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"capacity\":1,\"startTime\":\"21:30\",\"endTime\":\"06:30\",\"overnight\":true}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/shifts/reset-defaults")
                            .header("Authorization", "Bearer " + empToken))
                    .andExpect(status().isForbidden());

            // Admin updates Night shift via HTTP to 22:30 - 06:30 (480 min / 8h, overnight)
            mockMvc.perform(put("/api/shifts/" + night.getId())
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"capacity\":1,\"startTime\":\"22:30\",\"endTime\":\"06:30\",\"overnight\":true}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.durationMinutes").value(480))
                    .andExpect(jsonPath("$.durationDisplay").value("8h"))
                    .andExpect(jsonPath("$.overnight").value(true));

            // Validation rejects equal times & < 60m
            assertThrows(BusinessException.class, () ->
                    shiftService.update(night.getId(), new UpdateShiftRequest(1, LocalTime.of(9, 0), LocalTime.of(9, 0), false)));
            assertThrows(BusinessException.class, () ->
                    shiftService.update(night.getId(), new UpdateShiftRequest(1, LocalTime.of(9, 0), LocalTime.of(9, 30), false)));

            // Generate roster and verify historical timing snapshot on assignment stays 22:30 - 06:30 after reset
            LocalDate monday = LocalDate.of(2029, 6, 4);
            setAdminContext();
            rosterCycleRepository.findByStartDate(monday).ifPresent(c -> rosterService.deleteCycle(c.getId()));
            RosterCycleResponse cycle = rosterService.generateWeeklyRoster(monday, GenerationMode.AUTOMATIC, 6);
            SecurityContextHolder.clearContext();
            try {
                RosterAssignmentResponse nightAssign = cycle.assignments().stream()
                        .filter(a -> !a.weeklyOff() && a.shiftType() == ShiftType.NIGHT)
                        .findFirst().orElseThrow();
                RosterAssignment persistedBefore = rosterAssignmentRepository.findById(nightAssign.id()).orElseThrow();
                assertTrue(persistedBefore.resolveTimingDisplay().contains("22:30"), "Snapshot should record 22:30: " + persistedBefore.resolveTimingDisplay());

                // Reset defaults via API -> restores 22:00 - 07:00
                mockMvc.perform(post("/api/shifts/reset-defaults")
                                .header("Authorization", "Bearer " + adminToken))
                        .andExpect(status().isOk());

                // Historical assignment in DB still preserves 22:30 snapshot!
                RosterAssignment persistedAfter = rosterAssignmentRepository.findById(nightAssign.id()).orElseThrow();
                assertEquals(LocalTime.of(22, 30), persistedAfter.getShiftStartTime());
                assertTrue(persistedAfter.resolveTimingDisplay().contains("22:30"));
            } finally {
                setAdminContext();
                rosterCycleRepository.findByStartDate(monday).ifPresent(c -> rosterService.deleteCycle(c.getId()));
                SecurityContextHolder.clearContext();
            }
        } finally {
            setAdminContext();
            shiftService.resetDefaultTimings();
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    @Order(4)
    @DisplayName("04. Smart Preference Priority & Disallowed Exclusion: Preferred respected, avoid never assigned, shortages warned")
    void testPreferencePriorityDisallowedAndWarnings() {
        setAdminContext();
        Employee jeevan = employeeRepository.findByEmployeeCode("EMP005").orElseThrow();
        Employee sambhav = employeeRepository.findByEmployeeCode("EMP007").orElseThrow();
        preferenceRepository.deleteAll();

        LocalDate monday = LocalDate.of(2029, 7, 2);
        rosterCycleRepository.findByStartDate(monday).ifPresent(c -> rosterService.deleteCycle(c.getId()));

        try {
            EmployeePreference jeevanPref = new EmployeePreference();
            jeevanPref.setEmployee(jeevan);
            jeevanPref.setPreferredShiftTypes("MORNING");
            jeevanPref.setAvoidShiftTypes("EVENING");
            jeevanPref.setStatus(PreferenceStatus.APPROVED);
            preferenceRepository.saveAndFlush(jeevanPref);

            EmployeePreference sambhavPref = new EmployeePreference();
            sambhavPref.setEmployee(sambhav);
            sambhavPref.setPreferredShiftTypes("MORNING,GENERAL");
            sambhavPref.setAvoidShiftTypes("NIGHT");
            sambhavPref.setStatus(PreferenceStatus.APPROVED);
            preferenceRepository.saveAndFlush(sambhavPref);

            RosterCycleResponse cycle = rosterService.generateWeeklyRoster(monday, GenerationMode.AUTOMATIC, 6);
            assertNotNull(cycle);
            assertEquals(0, cycle.criticalConflicts(), "Critical conflicts: " + cycle.conflicts());

            List<RosterAssignmentResponse> jeevanRows = cycle.assignments().stream()
                    .filter(a -> a.employeeId().equals(jeevan.getId()) && !a.weeklyOff() && !a.onLeave())
                    .toList();
            assertFalse(jeevanRows.isEmpty());
            assertTrue(jeevanRows.stream().noneMatch(a -> a.shiftType() == ShiftType.EVENING),
                    "Disallowed shift EVENING must NEVER be assigned to Jeevan");
            long morningHits = jeevanRows.stream().filter(a -> a.shiftType() == ShiftType.MORNING).count();
            assertTrue(morningHits >= 4, "Preferred MORNING must dominate Jeevan's schedule (got " + morningHits + ")");

            List<RosterAssignmentResponse> sambhavRows = cycle.assignments().stream()
                    .filter(a -> a.employeeId().equals(sambhav.getId()) && !a.weeklyOff() && !a.onLeave())
                    .toList();
            assertTrue(sambhavRows.stream().noneMatch(a -> a.shiftType() == ShiftType.NIGHT),
                    "Disallowed shift NIGHT must NEVER be assigned to Sambhav");

            assertTrue(cycle.coverageReport().warnings().stream()
                            .anyMatch(w -> w.contains("Preference Satisfaction:")),
                    "Coverage warnings must include Preference Satisfaction report: " + cycle.coverageReport().warnings());
        } finally {
            setAdminContext();
            rosterCycleRepository.findByStartDate(monday).ifPresent(c -> rosterService.deleteCycle(c.getId()));
            preferenceRepository.deleteAll();
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    @Order(5)
    @DisplayName("05. Leave Calendar & Workflow: Apply, overlap rejection, Approve/Reject, Admin /calendar 200 & Employee isolation")
    void testLeaveWorkflowAndTeamCalendar() throws Exception {
        setAdminContext();
        Employee emp1 = employeeRepository.findByEmployeeCode("EMP001").orElseThrow();
        Employee emp3 = employeeRepository.findByEmployeeCode("EMP003").orElseThrow();
        LocalDate d1 = LocalDate.now().plusDays(14);
        LocalDate d2 = LocalDate.now().plusDays(21);

        try {
            LeaveResponse approved = leaveService.apply(new ApplyLeaveRequest(emp1.getId(), d1, d1.plusDays(1), "Family event"));
            assertEquals(LeaveStatus.PENDING, approved.status());

            // Overlapping leave rejected cleanly
            assertThrows(BusinessException.class, () ->
                    leaveService.apply(new ApplyLeaveRequest(emp1.getId(), d1.plusDays(1), d1.plusDays(2), "Overlap")));

            LeaveResponse afterApprove = leaveService.approve(approved.id(), new LeaveDecisionRequest("Approved"));
            assertEquals(LeaveStatus.APPROVED, afterApprove.status());

            LeaveResponse rejected = leaveService.apply(new ApplyLeaveRequest(emp3.getId(), d2, d2, "Personal"));
            LeaveResponse afterReject = leaveService.reject(rejected.id(), new LeaveDecisionRequest("Peak load"));
            assertEquals(LeaveStatus.REJECTED, afterReject.status());

            // Admin /api/leaves/calendar shows both approved and rejected
            SecurityContextHolder.clearContext();
            mockMvc.perform(get("/api/leaves/calendar")
                            .param("startDate", d1.minusDays(1).toString())
                            .param("endDate", d2.plusDays(1).toString())
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(2));

            // Employee /api/leaves/my/{id} is isolated to own leaves
            String emp1Token = loginAndGetToken("emp001", "password123", 200);
            mockMvc.perform(get("/api/leaves/my/" + emp1.getId())
                            .header("Authorization", "Bearer " + emp1Token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].employeeId").value(emp1.getId()));
        } finally {
            setAdminContext();
            leaveRequestRepository.deleteAll();
            SecurityContextHolder.clearContext();
        }
    }
}
