package com.weeklyroster.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weeklyroster.dto.request.ApplyLeaveRequest;
import com.weeklyroster.dto.request.LoginRequest;
import com.weeklyroster.dto.response.LeaveResponse;
import com.weeklyroster.dto.response.RosterAssignmentResponse;
import com.weeklyroster.dto.response.RosterCycleResponse;
import com.weeklyroster.entity.*;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.repository.*;
import org.junit.jupiter.api.*;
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

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "wrms.dev.credential-mirror.enabled=false",
        "spring.datasource.url=jdbc:sqlite:target/test-wrms-b141.db?busy_timeout=30000&journal_mode=WAL"
})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class Batch141EmployeeReportsAndImpactTest {

    private static final String REAL_DB_PATH = "data/wrms.db";
    private static final String REPLICA_DB_PATH = "target/test-wrms-b141.db";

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
            System.err.println("[BATCH 141] Replica setup warning: " + e.getMessage());
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ShiftRepository shiftRepository;
    @Autowired private HolidayRepository holidayRepository;
    @Autowired private RosterService rosterService;
    @Autowired private RosterCycleRepository cycleRepository;
    @Autowired private RosterAssignmentRepository assignmentRepository;
    @Autowired private LeaveService leaveService;
    @Autowired private LeaveRequestRepository leaveRepository;
    @Autowired private RosterHealthService rosterHealthService;
    @Autowired private PasswordEncoder passwordEncoder;

    private String adminToken;
    private String empToken;
    private Employee firstEmployee;

    private void setAdminContext() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("admin", "admin",
                        List.of(new SimpleGrantedAuthority("ROLE_ADMIN")))
        );
    }

    @BeforeEach
    void setUp() throws Exception {
        SecurityContextHolder.clearContext();
        User adminUser = userRepository.findByUsernameIgnoreCase("admin").orElseGet(() -> {
            User u = new User();
            u.setUsername("admin");
            u.setPassword(passwordEncoder.encode("Admin@123"));
            u.setRole(Role.ROLE_ADMIN);
            u.setEnabled(true);
            return userRepository.save(u);
        });
        if (!passwordEncoder.matches("Admin@123", adminUser.getPassword())) {
            adminUser.setPassword(passwordEncoder.encode("Admin@123"));
            userRepository.save(adminUser);
        }

        firstEmployee = employeeRepository.findByActiveTrueOrderByIdAsc().get(0);
        User empUser = firstEmployee.getUser();
        if (empUser == null) {
            empUser = userRepository.findByUsernameIgnoreCase(firstEmployee.getEmployeeCode().toLowerCase()).orElseGet(() -> {
                User u = new User();
                u.setUsername(firstEmployee.getEmployeeCode().toLowerCase());
                u.setPassword(passwordEncoder.encode("Emp@1234"));
                u.setRole(Role.ROLE_EMPLOYEE);
                u.setEnabled(true);
                u.setEmployee(firstEmployee);
                return userRepository.save(u);
            });
            firstEmployee.setUser(empUser);
            employeeRepository.save(firstEmployee);
        } else if (!passwordEncoder.matches("Emp@1234", empUser.getPassword())) {
            empUser.setPassword(passwordEncoder.encode("Emp@1234"));
            userRepository.save(empUser);
        }

        if (adminToken == null) adminToken = loginToken("admin", "Admin@123");
        if (empToken == null) empToken = loginToken(empUser.getUsername(), "Emp@1234");
    }

    private String loginToken(String username, String password) throws Exception {
        String body = objectMapper.writeValueAsString(new LoginRequest(username, password));
        MvcResult r = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).path("token").asText();
    }

    @Test
    @Order(1)
    @DisplayName("1. Employee Reports: Individual & All-Employees, Scheduled vs Actual Honesty, Historical Snapshot Invariance & Exports")
    void testEmployeeReportsAndHistoricalInvariance() throws Exception {
        setAdminContext();
        LocalDate weekMon = LocalDate.now().with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY)).plusWeeks(24);
        RosterCycleResponse generated = rosterService.generateWeeklyRoster(weekMon, GenerationMode.MANUAL, 6);
        assertNotNull(generated);

        // Add Holiday on Thursday of that week after generation or test holiday classification cleanly
        Holiday h = new Holiday();
        h.setHolidayDate(weekMon.plusDays(3));
        h.setName("Analytics Test Holiday");
        h.setDescription("Holiday classification test");
        h.setActive(true);
        holidayRepository.save(h);

        SecurityContextHolder.clearContext();

        // Fetch baseline Custom weekly report BEFORE mutating shift timings
        MvcResult beforeRes = mockMvc.perform(get("/api/admin/employee-reports/summary")
                        .param("periodType", "CUSTOM")
                        .param("startDate", weekMon.toString())
                        .param("endDate", weekMon.plusDays(6).toString())
                        .param("employeeId", String.valueOf(firstEmployee.getId()))
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attendanceSourceAvailable").value(false))
                .andExpect(jsonPath("$.totals.actualHoursDisplay").value("Not Recorded"))
                .andExpect(jsonPath("$.employeeSummaries[0].employeeId").value(firstEmployee.getId()))
                .andReturn();
        String jsonStr = beforeRes.getResponse().getContentAsString();
        assertFalse(jsonStr.toLowerCase().contains("password"), "Reports must NEVER leak credentials");
        JsonNode beforeJson = objectMapper.readTree(jsonStr);
        long expectedMinsBefore = beforeJson.path("totals").path("scheduledMinutes").asLong();
        assertTrue(expectedMinsBefore > 0, "Generated roster must produce positive scheduled minutes");

        // Mutate General shift timings in DB — historical snapshotted assignments MUST retain exact previous hours
        Shift genShift = shiftRepository.findByShiftType(ShiftType.GENERAL).orElseThrow();
        LocalTime origGenStart = genShift.getStartTime();
        LocalTime origGenEnd = genShift.getEndTime();
        genShift.setStartTime(LocalTime.of(10, 0));
        genShift.setEndTime(LocalTime.of(14, 0)); // artificially shorten live config to 4h
        shiftRepository.save(genShift);
        try {
            MvcResult afterRes = mockMvc.perform(get("/api/admin/employee-reports/summary")
                            .param("periodType", "CUSTOM")
                            .param("startDate", weekMon.toString())
                            .param("endDate", weekMon.plusDays(6).toString())
                            .param("employeeId", String.valueOf(firstEmployee.getId()))
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andReturn();
            long minsAfter = objectMapper.readTree(afterRes.getResponse().getContentAsString())
                    .path("totals").path("scheduledMinutes").asLong();
            assertEquals(expectedMinsBefore, minsAfter,
                    "Historical report scheduled hours must remain immutable when Shift Settings change later");
        } finally {
            genShift.setStartTime(origGenStart);
            genShift.setEndTime(origGenEnd);
            shiftRepository.save(genShift);
        }

        // All Employees Multi-Sheet XLSX Export & Multi-Sheet Preview parity
        MvcResult previewDataRes = mockMvc.perform(get("/api/admin/employee-reports/preview-data")
                        .param("periodType", "WEEKLY")
                        .param("weekStart", weekMon.toString())
                        .param("category", "COMPLETE_EMPLOYEE_REPORT")
                        .param("format", "xlsx")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.previewSupported").value(true))
                .andReturn();
        JsonNode pNode = objectMapper.readTree(previewDataRes.getResponse().getContentAsString());
        assertTrue(pNode.path("sheets").size() >= 5, "Consolidated report must preserve multiple sheets");

        MvcResult xlsxRes = mockMvc.perform(get("/api/admin/employee-reports/export")
                        .param("periodType", "WEEKLY")
                        .param("weekStart", weekMon.toString())
                        .param("category", "COMPLETE_EMPLOYEE_REPORT")
                        .param("format", "xlsx")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        List<String> zipNames = new ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(xlsxRes.getResponse().getContentAsByteArray()))) {
            ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                zipNames.add(ze.getName());
            }
        }
        assertTrue(zipNames.contains("xl/worksheets/sheet2.xml"), "Exported .xlsx must be a genuine multi-sheet workbook");

        // Attendance pure helper verification (Not Recorded / Incomplete / Valid)
        assertEquals("Not Recorded", EmployeeReportService.classifyAttendancePair(null, null));
        assertEquals("Incomplete Attendance Record", EmployeeReportService.classifyAttendancePair(LocalDateTime.of(2026, 8, 1, 9, 0), null));
        assertEquals("8h 30m", EmployeeReportService.classifyAttendancePair(LocalDateTime.of(2026, 8, 1, 9, 30), LocalDateTime.of(2026, 8, 1, 18, 0)));

        // Invalid date range returns 400
        mockMvc.perform(get("/api/admin/employee-reports/summary")
                        .param("periodType", "CUSTOM")
                        .param("startDate", "2026-12-10")
                        .param("endDate", "2026-12-01")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().is4xxClientError());

        // RBAC: Employee role blocked
        mockMvc.perform(get("/api/admin/employee-reports/summary")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/employee-reports/export")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @Order(2)
    @DisplayName("2. Leave Impact Preview returns staffing deficit accurately without auto-deciding")
    void testLeaveImpactPreviewBeforeDecision() throws Exception {
        setAdminContext();
        LocalDate weekMon = LocalDate.now().with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY)).plusWeeks(26);
        RosterCycleResponse gen = rosterService.generateWeeklyRoster(weekMon, GenerationMode.MANUAL, 6);

        // Pick a NIGHT duty assignment so removing that single employee leaves 0 NIGHT staff -> shortage & replacementRequired!
        RosterAssignmentResponse nightAsg = gen.assignments().stream()
                .filter(a -> !a.weeklyOff() && !a.onLeave() && a.shiftType() == ShiftType.NIGHT)
                .findFirst().orElseThrow();

        LeaveResponse pending = leaveService.apply(new ApplyLeaveRequest(
                nightAsg.employeeId(), nightAsg.rosterDate(), nightAsg.rosterDate(), "Medical appointment"));
        assertEquals(LeaveStatus.PENDING, pending.status());
        SecurityContextHolder.clearContext();

        mockMvc.perform(get("/api/leaves/" + pending.id() + "/impact-preview")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.leaveId").value(pending.id()))
                .andExpect(jsonPath("$.employeeId").value(nightAsg.employeeId()))
                .andExpect(jsonPath("$.hasExistingAssignments").value(true))
                .andExpect(jsonPath("$.replacementRequired").value(true))
                .andExpect(jsonPath("$.shortageDaysCount").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.affectedDays[0].affectedShift").value("NIGHT"))
                .andExpect(jsonPath("$.affectedDays[0].remainingAvailableStaff").value(0));

        // Confirm preview did NOT approve or reject the leave automatically
        LeaveRequest afterPreview = leaveRepository.findById(pending.id()).orElseThrow();
        assertEquals(LeaveStatus.PENDING, afterPreview.getStatus(), "Leave Impact Preview must NOT alter leave status");

        // RBAC check
        mockMvc.perform(get("/api/leaves/" + pending.id() + "/impact-preview")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @Order(3)
    @DisplayName("3. Publish Confirmation Validation blocks invalid shift timing / critical conflicts")
    void testPublishValidationBlocksMissingTimingOrCriticalConflict() {
        setAdminContext();
        LocalDate weekMon = LocalDate.now().with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY)).plusWeeks(28);
        RosterCycleResponse gen = rosterService.generateWeeklyRoster(weekMon, GenerationMode.MANUAL, 6);
        RosterCycle cycle = cycleRepository.findById(gen.id()).orElseThrow();

        List<RosterAssignment> asgs = assignmentRepository.findByCycleIdOrderByRosterDateAsc(cycle.getId());
        RosterAssignment sampleWork = asgs.stream()
                .filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() != ShiftType.OFF)
                .findFirst().orElseThrow();

        // Simulate missing timing in memory passed to health evaluator (does not corrupt persisted DB)
        sampleWork.setShiftStartTime(null);
        sampleWork.setShiftEndTime(null);
        Shift noTimingShift = new Shift();
        noTimingShift.setShiftType(sampleWork.getShift().getShiftType());
        noTimingShift.setCapacity(sampleWork.getShift().getCapacity());
        sampleWork.setShift(noTimingShift);

        var health = rosterHealthService.evaluateHealth(cycle, asgs);
        assertFalse(health.readyToPublish(), "Missing shift timings must block roster publication");
        assertTrue(health.conflicts().stream().anyMatch(c -> "INVALID_SHIFT_TIMING".equals(c.ruleName())),
                "Must emit INVALID_SHIFT_TIMING critical conflict");
    }
}
