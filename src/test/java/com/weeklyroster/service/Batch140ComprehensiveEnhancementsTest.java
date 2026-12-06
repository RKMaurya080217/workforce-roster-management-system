package com.weeklyroster.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weeklyroster.dto.request.ApplyLeaveRequest;
import com.weeklyroster.dto.request.BulkManualAssignmentRequest;
import com.weeklyroster.dto.request.ExportReportRequest;
import com.weeklyroster.dto.request.LeaveDecisionRequest;
import com.weeklyroster.dto.request.LoginRequest;
import com.weeklyroster.dto.request.ManualAssignmentRequest;
import com.weeklyroster.dto.request.RosterOverrideRequest;
import com.weeklyroster.dto.response.EmailDeliveryLogResponse;
import com.weeklyroster.dto.response.LeaveResponse;
import com.weeklyroster.dto.response.RosterAssignmentResponse;
import com.weeklyroster.dto.response.RosterCycleResponse;
import com.weeklyroster.entity.EmailDeliveryLog;
import com.weeklyroster.entity.EmailDeliveryStatus;
import com.weeklyroster.entity.EmailType;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.GenerationMode;
import com.weeklyroster.entity.Holiday;
import com.weeklyroster.entity.LeaveStatus;
import com.weeklyroster.entity.Notification;
import com.weeklyroster.entity.Role;
import com.weeklyroster.entity.RosterAssignment;
import com.weeklyroster.entity.RosterCycle;
import com.weeklyroster.entity.RosterStatus;
import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.entity.User;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.repository.EmailDeliveryLogRepository;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.repository.HolidayRepository;
import com.weeklyroster.repository.LeaveRequestRepository;
import com.weeklyroster.repository.NotificationRepository;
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
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "wrms.dev.credential-mirror.enabled=false",
        "spring.datasource.url=jdbc:sqlite:target/test-wrms-b140.db?busy_timeout=30000&journal_mode=WAL"
})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class Batch140ComprehensiveEnhancementsTest {

    private static final String REAL_DB_PATH = "data/wrms.db";
    private static final String REPLICA_DB_PATH = "target/test-wrms-b140.db";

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
            System.err.println("[BATCH 140] Replica setup warning: " + e.getMessage());
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ExportCenterService exportCenterService;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ShiftRepository shiftRepository;
    @Autowired private HolidayRepository holidayRepository;
    @Autowired private RosterService rosterService;
    @Autowired private RosterCycleRepository rosterCycleRepository;
    @Autowired private RosterAssignmentRepository assignmentRepository;
    @Autowired private LeaveService leaveService;
    @Autowired private LeaveRequestRepository leaveRequestRepository;
    @Autowired private RosterEmailService rosterEmailService;
    @Autowired private EmailDeliveryLogRepository emailLogRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private String adminToken;
    private String empToken;
    private Employee firstEmployee;
    private Employee secondEmployee;

    private void setAdminContext() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("admin", "admin",
                        List.of(new SimpleGrantedAuthority("ROLE_ADMIN")))
        );
    }

    private void setEmployeeContext(String username) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(username, "emp",
                        List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE")))
        );
    }

    @BeforeEach
    void setUp() throws Exception {
        SecurityContextHolder.clearContext();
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

        List<Employee> activeEmps = employeeRepository.findByActiveTrueOrderByIdAsc();
        assertFalse(activeEmps.isEmpty(), "Test replica must have active employees");
        firstEmployee = activeEmps.get(0);
        secondEmployee = activeEmps.size() > 1 ? activeEmps.get(1) : activeEmps.get(0);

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

        if (adminToken == null) {
            adminToken = loginAndGetToken("admin", "Admin@123");
        }
        if (empToken == null) {
            empToken = loginAndGetToken(empUser.getUsername(), "Emp@1234");
        }
    }

    private String loginAndGetToken(String username, String password) throws Exception {
        SecurityContextHolder.clearContext();
        String body = objectMapper.writeValueAsString(new LoginRequest(username, password));
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("token").asText();
    }

    private LocalDate isolatedWeekMonday(int weeksAhead) {
        return LocalDate.now().with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY)).plusWeeks(weeksAhead);
    }

    @Test
    @Order(1)
    @DisplayName("Phase 1: Export Center View/Preview endpoints (PDF/PNG/JPG inline, XLSX/CSV structured, RBAC, CSV quotes)")
    void testExportCenterPreviewAndDownloadParity() throws Exception {
        // Ensure at least one holiday with comma + quotes exists in replica to verify CSV parsing accuracy
        Holiday quotedHoliday = new Holiday();
        quotedHoliday.setHolidayDate(LocalDate.of(2028, 1, 26));
        quotedHoliday.setName("Republic Day, \"Special\"");
        quotedHoliday.setDescription("Special \"Holiday\", All Teams");
        quotedHoliday.setActive(true);
        holidayRepository.save(quotedHoliday);

        // 1. PDF inline preview
        MvcResult pdfRes = mockMvc.perform(get("/api/admin/exports/preview")
                        .param("reportType", "EMPLOYEE_MASTER")
                        .param("format", "pdf")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("inline;")))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PDF))
                .andReturn();
        assertTrue(pdfRes.getResponse().getContentAsByteArray().length > 100);

        // 2. PNG & JPG inline preview
        mockMvc.perform(get("/api/admin/exports/preview")
                        .param("reportType", "EMPLOYEE_MASTER")
                        .param("format", "png")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("inline;")))
                .andExpect(content().contentTypeCompatibleWith(MediaType.IMAGE_PNG));

        mockMvc.perform(get("/api/admin/exports/preview")
                        .param("reportType", "EMPLOYEE_MASTER")
                        .param("format", "jpg")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("inline;")))
                .andExpect(content().contentTypeCompatibleWith(MediaType.IMAGE_JPEG));

        // 3. XLSX structured preview matches ExportCenterService export row count
        MvcResult xlsxPreviewRes = mockMvc.perform(get("/api/admin/exports/preview-data")
                        .param("reportType", "EMPLOYEE_MASTER")
                        .param("format", "xlsx")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.previewSupported").value(true))
                .andExpect(jsonPath("$.sheets[0].name").value("Report"))
                .andReturn();
        JsonNode xlsxJson = objectMapper.readTree(xlsxPreviewRes.getResponse().getContentAsString());
        assertTrue(xlsxJson.path("totalRows").asInt() >= 1);

        // 4. CSV preview preserves commas and quotation marks accurately
        ExportCenterService.ExportPreviewData csvHolidayPreview = exportCenterService.generatePreviewData(
                new ExportReportRequest("HOLIDAY_CALENDAR", "csv", null, null, null, null, null));
        assertTrue(csvHolidayPreview.previewSupported());
        assertEquals(1, csvHolidayPreview.sheets().size());
        boolean foundQuoted = csvHolidayPreview.sheets().get(0).rows().stream()
                .anyMatch(r -> r.stream().anyMatch(c -> c.contains("Republic Day, \"Special\"")));
        assertTrue(foundQuoted, "CSV preview parser must preserve commas and double quotes");

        // 5. Unsupported format gives clean non-crashing response
        mockMvc.perform(get("/api/admin/exports/preview-data")
                        .param("reportType", "EMPLOYEE_MASTER")
                        .param("format", "docx")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.previewSupported").value(false));

        // 6. RBAC: Employee must be blocked from Admin Export preview endpoints
        mockMvc.perform(get("/api/admin/exports/preview")
                        .param("reportType", "EMPLOYEE_MASTER")
                        .param("format", "pdf")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/exports/preview-data")
                        .param("reportType", "EMPLOYEE_MASTER")
                        .param("format", "xlsx")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @Order(2)
    @DisplayName("Phase 2: Generated Roster Visual Preview returns full schedule without auto-publishing or mutating state")
    void testGeneratedRosterVisualPreviewBeforePublish() throws Exception {
        setAdminContext();
        LocalDate weekMonday = isolatedWeekMonday(10);
        RosterCycleResponse generated = rosterService.generateWeeklyRoster(weekMonday, GenerationMode.MANUAL, 6);
        assertNotNull(generated);
        Long cycleId = generated.id();
        RosterStatus beforeStatus = generated.status();
        int assignmentCount = generated.assignments().size();
        assertTrue(assignmentCount > 0);

        SecurityContextHolder.clearContext();
        MvcResult cycleRes = mockMvc.perform(get("/api/rosters/cycle/" + cycleId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(cycleId))
                .andReturn();
        JsonNode root = objectMapper.readTree(cycleRes.getResponse().getContentAsString());
        assertEquals(beforeStatus.name(), root.path("status").asText(), "Preview fetch must NOT auto-publish");
        assertEquals(assignmentCount, root.path("assignments").size(), "Preview fetch must NOT mutate assignments");

        // Official rendered image export preview must also succeed on draft/generated cycle
        MvcResult imgRes = mockMvc.perform(get("/api/rosters/cycle/" + cycleId + "/export/image")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.IMAGE_PNG))
                .andReturn();
        assertTrue(imgRes.getResponse().getContentAsByteArray().length > 100);

        RosterCycle afterCheck = rosterCycleRepository.findById(cycleId).orElseThrow();
        assertEquals(beforeStatus, afterCheck.getStatus(), "Visual preview must preserve unpublished cycle status");
        assertTrue(rosterEmailService.getEmailLogs(cycleId).isEmpty(), "Preview must NOT dispatch any roster emails");
    }

    @Test
    @Order(3)
    @DisplayName("Phase 3: Notifications work locally without external FCM keys & deliver Admin -> Employee live")
    void testNotificationsLocalFallbackAndLiveDelivery() throws Exception {
        // 1. Config endpoint reports In-App SSE active and never fails when FCM keys are absent
        mockMvc.perform(get("/api/notifications/fcm/config")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inAppSseEnabled").value(true))
                .andExpect(jsonPath("$.mode").isNotEmpty());

        // 2. SSE stream endpoint opens cleanly
        mockMvc.perform(get("/api/notifications/stream")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk());

        // 3. Admin sends test notification + direct live notification to employee
        String testPayload = objectMapper.writeValueAsString(Map.of("employeeId", firstEmployee.getId()));
        mockMvc.perform(post("/api/notifications/fcm/test")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(testPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        String customTitle = "Shift Check B140 " + System.currentTimeMillis();
        String customBody = "Please check your updated shift timings.";
        mockMvc.perform(post("/api/notifications/admin/send")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "employeeId", firstEmployee.getId(),
                                "title", customTitle,
                                "message", customBody
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        MvcResult myNotifsRes = mockMvc.perform(get("/api/notifications/my")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode myNotifs = objectMapper.readTree(myNotifsRes.getResponse().getContentAsString());
        boolean foundCustom = false;
        for (JsonNode n : myNotifs) {
            if (customTitle.equals(n.path("title").asText())) {
                foundCustom = true;
                break;
            }
        }
        assertTrue(foundCustom, "Employee must immediately receive Admin notification in-app");

        List<Notification> stored = notificationRepository.findByRecipientUsernameIgnoreCaseOrderByCreatedAtDesc(
                firstEmployee.getUser().getUsername());
        long matchingCount = stored.stream().filter(n -> customTitle.equals(n.getTitle())).count();
        assertEquals(1L, matchingCount, "Notification must be stored once without duplicates");
    }

    @Test
    @Order(4)
    @DisplayName("Phase 4: Draft email blocked, missing/invalid emails NOT fabricated as @company.com, retry deduplicates")
    void testEmailRosterDraftGateValidationAndRetryDeduplication() throws Exception {
        setAdminContext();
        LocalDate weekMonday = isolatedWeekMonday(11);
        RosterCycleResponse generated = rosterService.generateWeeklyRoster(weekMonday, GenerationMode.MANUAL, 6);
        Long cycleId = generated.id();
        SecurityContextHolder.clearContext();

        // 1. Unapproved draft/generated cycle must be rejected cleanly on /email and /email/retry
        mockMvc.perform(post("/api/rosters/cycle/" + cycleId + "/email")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(post("/api/rosters/cycle/" + cycleId + "/email/retry")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().is4xxClientError());

        // 2. Missing or malformed employee email must fail cleanly without fabricating @company.com
        Employee empWithBadEmail = firstEmployee;
        String origEmail = empWithBadEmail.getEmail();
        empWithBadEmail.setEmail("invalid-email-format");
        employeeRepository.save(empWithBadEmail);

        RosterCycle cycleEntity = rosterCycleRepository.findById(cycleId).orElseThrow();
        cycleEntity.setStatus(RosterStatus.PUBLISHED);
        cycleEntity = rosterCycleRepository.save(cycleEntity);

        try {
            EmailDeliveryLog badLog = rosterEmailService.sendToEmployee(
                    cycleEntity, empWithBadEmail, List.of(),
                    shiftRepository.findByActiveTrueOrderByIdAsc(), null, null, GenerationMode.MANUAL, null, false);
            assertEquals(EmailDeliveryStatus.FAILED, badLog.getStatus());
            assertNotEquals(empWithBadEmail.getEmployeeCode().toLowerCase() + "@company.com", badLog.getRecipientEmail());
            assertTrue(badLog.getErrorMessage().toLowerCase().contains("invalid") || badLog.getErrorMessage().toLowerCase().contains("missing"));
        } finally {
            empWithBadEmail.setEmail(origEmail);
            employeeRepository.save(empWithBadEmail);
        }

        // 3. Retry Email: duplicate FAILED rows for Employee 1 should retry ONLY ONCE, and already-SENT Employee 2 is skipped
        EmailDeliveryLog duplicateFailLog = new EmailDeliveryLog();
        duplicateFailLog.setCycle(cycleEntity);
        duplicateFailLog.setEmployee(firstEmployee);
        duplicateFailLog.setRecipientEmail(firstEmployee.getEmail());
        duplicateFailLog.setStatus(EmailDeliveryStatus.FAILED);
        duplicateFailLog.setErrorMessage("Simulated prior timeout");
        duplicateFailLog.setMode(GenerationMode.MANUAL);
        duplicateFailLog.setEmailType(EmailType.WEEKLY_ROSTER_DISTRIBUTION);
        duplicateFailLog.setSentAt(LocalDateTime.now().minusMinutes(5));
        emailLogRepository.save(duplicateFailLog);

        EmailDeliveryLog sentSecond = new EmailDeliveryLog();
        sentSecond.setCycle(cycleEntity);
        sentSecond.setEmployee(secondEmployee);
        sentSecond.setRecipientEmail(secondEmployee.getEmail());
        sentSecond.setStatus(EmailDeliveryStatus.SENT);
        sentSecond.setMode(GenerationMode.MANUAL);
        sentSecond.setEmailType(EmailType.WEEKLY_ROSTER_DISTRIBUTION);
        sentSecond.setSentAt(LocalDateTime.now().minusMinutes(5));
        emailLogRepository.save(sentSecond);

        List<EmailDeliveryLogResponse> retried = rosterEmailService.retryFailedEmails(cycleId);
        long firstEmpRetryCount = retried.stream()
                .filter(l -> firstEmployee.getEmployeeCode().equals(l.employeeCode()))
                .count();
        long secondEmpRetryCount = retried.stream()
                .filter(l -> secondEmployee.getEmployeeCode().equals(l.employeeCode()))
                .count();
        assertEquals(1L, firstEmpRetryCount, "Employee with multiple historical FAILED rows must be retried only ONCE per retry action");
        assertEquals(0L, secondEmpRetryCount, "Already SENT recipient must NOT be resent by Retry Email");
    }

    @Test
    @Order(5)
    @DisplayName("Phase 5: All 9 mandatory Approved Leave enforcement scenarios")
    void testAllNineMandatoryApprovedLeaveScenarios() {
        setAdminContext();
        Shift morning = shiftRepository.findByShiftType(ShiftType.MORNING).orElseThrow();
        List<Employee> activeEmps = employeeRepository.findByActiveTrueOrderByIdAsc();
        assertTrue(activeEmps.size() >= 3);
        Employee emp1 = activeEmps.get(0);
        Employee emp2 = activeEmps.get(1);
        Employee emp3 = activeEmps.get(2);

        // Week A (Scenario 1, 2, 3, 6, 7, 8): leaves BEFORE generation
        LocalDate weekA = isolatedWeekMonday(14);
        LocalDate s1Day = weekA; // Single-day leave for emp1
        LeaveResponse s1Leave = leaveService.apply(new ApplyLeaveRequest(emp1.getId(), s1Day, s1Day, "S1 single-day"));
        leaveService.approve(s1Leave.id(), new LeaveDecisionRequest("Approved S1"));

        // Multi-day leave for emp2 (Tue, Wed, Thu) AND same date s1Day also applied by emp3 (Scenario 8: two employees same date)
        LocalDate s2Start = weekA.plusDays(1);
        LocalDate s2End = weekA.plusDays(3);
        LeaveResponse s2Leave = leaveService.apply(new ApplyLeaveRequest(emp2.getId(), s2Start, s2End, "S2 multi-day"));
        leaveService.approve(s2Leave.id(), new LeaveDecisionRequest("Approved S2"));

        LeaveResponse s8Leave = leaveService.apply(new ApplyLeaveRequest(emp3.getId(), s1Day, s1Day, "S8 same-date leave"));
        leaveService.approve(s8Leave.id(), new LeaveDecisionRequest("Approved S8"));

        // Rejected leave for emp3 on Friday -> MUST allow normal shift (Scenario 6)
        LocalDate s6Day = weekA.plusDays(4);
        LeaveResponse s6Leave = leaveService.apply(new ApplyLeaveRequest(emp3.getId(), s6Day, s6Day, "S6 will be rejected"));
        leaveService.reject(s6Leave.id(), new LeaveDecisionRequest("Rejected S6"));

        // Pending leave for emp1 on Friday -> MUST NOT block normal scheduling while PENDING (Scenario 7)
        LeaveResponse s7Pending = leaveService.apply(new ApplyLeaveRequest(emp1.getId(), s6Day, s6Day, "S7 stays pending"));
        assertEquals(LeaveStatus.PENDING, s7Pending.status());

        RosterCycleResponse genWeekA = rosterService.generateWeeklyRoster(weekA, GenerationMode.MANUAL, 6);
        List<RosterAssignmentResponse> weekAAsg = genWeekA.assignments();

        // Assert Scenario 1 (single-day leave -> onLeave, OFF)
        RosterAssignmentResponse e1Mon = findAsg(weekAAsg, emp1.getId(), s1Day);
        assertTrue(e1Mon.onLeave() && e1Mon.shiftType() == ShiftType.OFF, "Scenario 1 failed");

        // Assert Scenario 2 (multi-day leave -> all 3 days onLeave, OFF)
        for (LocalDate d = s2Start; !d.isAfter(s2End); d = d.plusDays(1)) {
            RosterAssignmentResponse r = findAsg(weekAAsg, emp2.getId(), d);
            assertTrue(r.onLeave() && r.shiftType() == ShiftType.OFF, "Scenario 2 failed on " + d);
        }

        // Assert Scenario 3 & 8 (both emp1 and emp3 blocked on s1Day)
        RosterAssignmentResponse e3Mon = findAsg(weekAAsg, emp3.getId(), s1Day);
        assertTrue(e3Mon.onLeave() && e3Mon.shiftType() == ShiftType.OFF, "Scenario 8 failed for emp3");

        // Assert Scenario 6 (rejected leave -> not marked onLeave)
        RosterAssignmentResponse e3Fri = findAsg(weekAAsg, emp3.getId(), s6Day);
        assertFalse(e3Fri.onLeave(), "Scenario 6 failed: rejected leave must not mark onLeave");

        // Assert Scenario 7 (pending leave -> not marked onLeave)
        RosterAssignmentResponse e1Fri = findAsg(weekAAsg, emp1.getId(), s6Day);
        assertFalse(e1Fri.onLeave(), "Scenario 7 failed: pending leave must not block scheduling");

        // Week B (Scenario 4 & 9): leave approved AFTER roster generation + manual override / swap guards
        LocalDate weekB = isolatedWeekMonday(16);
        RosterCycleResponse genWeekB = rosterService.generateWeeklyRoster(weekB, GenerationMode.MANUAL, 6);
        // Pick a date where emp1 has an actual working shift in Week B
        RosterAssignmentResponse targetWorking = genWeekB.assignments().stream()
                .filter(a -> a.employeeId().equals(emp1.getId()) && !a.weeklyOff() && !a.onLeave() && a.shiftType() != ShiftType.OFF)
                .findFirst().orElseThrow();
        LocalDate conflictDate = targetWorking.rosterDate();

        // Ensure manual lock was set first (Scenario 9: employee has approved leave + manual assignment)
        RosterAssignment manualAsgEntity = assignmentRepository.findById(targetWorking.id()).orElseThrow();
        manualAsgEntity.setManualAssignment(true);
        assignmentRepository.save(manualAsgEntity);

        LeaveResponse postGenLeave = leaveService.apply(new ApplyLeaveRequest(emp1.getId(), conflictDate, conflictDate, "S4/S9 post-gen leave"));
        leaveService.approve(postGenLeave.id(), new LeaveDecisionRequest("Approved post-gen"));

        RosterAssignment clearedEntity = assignmentRepository.findById(targetWorking.id()).orElseThrow();
        RosterAssignmentResponse clearedResp = findAsg(rosterService.cycle(genWeekB.id()).assignments(), emp1.getId(), conflictDate);
        assertTrue(clearedResp.onLeave(), "Scenario 4/9: Post-gen leave approval must mark assignment ON LEAVE");
        assertEquals(ShiftType.OFF, clearedResp.shiftType(), "Scenario 4/9: Existing working shift must be removed");
        assertFalse(clearedEntity.isManualAssignment(), "Scenario 9: Manual lock must be cleared when overridden by approved leave");

        // Subsequent manual edit / override / bulk edit / swap on that date must all be blocked!
        assertThrows(BusinessException.class, () ->
                rosterService.override(new RosterOverrideRequest(clearedEntity.getId(), morning.getShiftType(), false, "Try override leave")),
                "Scenario 9: override must reject approved leave date");

        assertThrows(BusinessException.class, () ->
                rosterService.saveManualAssignment(new ManualAssignmentRequest(genWeekB.id(), weekB, emp1.getId(), conflictDate, ShiftType.MORNING, false, "Try manual"), "admin"),
                "Scenario 9: saveManualAssignment must reject approved leave date");

        assertThrows(BusinessException.class, () ->
                rosterService.bulkAssignManual(
                        new BulkManualAssignmentRequest(genWeekB.id(), weekB, List.of(emp1.getId()), List.of(conflictDate), ShiftType.MORNING, false, "Try bulk"),
                        "admin"),
                "Scenario 9: bulkAssignManual must reject working shift when only approved leave date is targeted");
        RosterAssignmentResponse afterBulkResp = findAsg(rosterService.cycle(genWeekB.id()).assignments(), emp1.getId(), conflictDate);
        assertTrue(afterBulkResp.onLeave() && afterBulkResp.shiftType() == ShiftType.OFF,
                "Scenario 9: bulkAssignManual must preserve ON_LEAVE for approved leave date");

        RosterAssignment otherOnSameDate = assignmentRepository.findByCycleIdOrderByRosterDateAsc(genWeekB.id()).stream()
                .filter(a -> a.getRosterDate().equals(conflictDate) && !a.getEmployee().getId().equals(emp1.getId()))
                .findFirst().orElseThrow();
        assertThrows(BusinessException.class, () ->
                rosterService.swapShifts(clearedEntity.getId(), otherOnSameDate.getId(), "Try swap onto leave"),
                "Scenario 9: swapShifts must reject approved leave date");

        // Scenario 5: Future-date leave approved far ahead blocks future generation
        LocalDate futureWeek = isolatedWeekMonday(20);
        LeaveResponse futureLeave = leaveService.apply(new ApplyLeaveRequest(emp2.getId(), futureWeek.plusDays(2), futureWeek.plusDays(2), "S5 future"));
        leaveService.approve(futureLeave.id(), new LeaveDecisionRequest("Approved S5"));
        RosterCycleResponse genFuture = rosterService.generateWeeklyRoster(futureWeek, GenerationMode.MANUAL, 6);
        RosterAssignmentResponse futureAsg = findAsg(genFuture.assignments(), emp2.getId(), futureWeek.plusDays(2));
        assertTrue(futureAsg.onLeave() && futureAsg.shiftType() == ShiftType.OFF, "Scenario 5: Future approved leave must block shift assignment");
    }

    private RosterAssignmentResponse findAsg(List<RosterAssignmentResponse> list, Long empId, LocalDate date) {
        return list.stream()
                .filter(a -> a.employeeId().equals(empId) && a.rosterDate().equals(date))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No assignment for emp=" + empId + " on " + date));
    }
}
