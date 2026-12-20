package com.weeklyroster.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.weeklyroster.dto.response.RosterAssignmentResponse;
import com.weeklyroster.dto.response.RosterCandidateResponse;
import com.weeklyroster.dto.response.RosterCycleResponse;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.EmployeePreference;
import com.weeklyroster.entity.Gender;
import com.weeklyroster.entity.GenerationMode;
import com.weeklyroster.entity.PreferenceStatus;
import com.weeklyroster.entity.RecurringPreferenceType;
import com.weeklyroster.entity.RecurringShiftPreference;
import com.weeklyroster.entity.RosterCycle;
import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.repository.EmailDeliveryLogRepository;
import com.weeklyroster.repository.EmployeePreferenceRepository;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.repository.LeaveRequestRepository;
import com.weeklyroster.repository.RecurringShiftPreferenceRepository;
import com.weeklyroster.repository.RosterAssignmentRepository;
import com.weeklyroster.repository.RosterCycleRepository;
import com.weeklyroster.repository.RosterOverrideRepository;
import com.weeklyroster.repository.ShiftRepository;

class PreGenerationOffLeavePickerTest {

    private EmployeeRepository employeeRepository;
    private ShiftRepository shiftRepository;
    private RosterCycleRepository cycleRepository;
    private RosterAssignmentRepository assignmentRepository;
    private RosterOverrideRepository overrideRepository;
    private LeaveRequestRepository leaveRepository;
    private EmailDeliveryLogRepository emailLogRepository;
    private EmployeePreferenceRepository preferenceRepository;
    private RecurringShiftPreferenceRepository recurringRepo;

    private RosterService rosterService;
    private List<Employee> employees;
    private List<Shift> shifts;

    @BeforeEach
    void setUp() {
        employeeRepository = mock(EmployeeRepository.class);
        shiftRepository = mock(ShiftRepository.class);
        cycleRepository = mock(RosterCycleRepository.class);
        assignmentRepository = mock(RosterAssignmentRepository.class);
        overrideRepository = mock(RosterOverrideRepository.class);
        leaveRepository = mock(LeaveRequestRepository.class);
        emailLogRepository = mock(EmailDeliveryLogRepository.class);
        preferenceRepository = mock(EmployeePreferenceRepository.class);
        recurringRepo = mock(RecurringShiftPreferenceRepository.class);

        rosterService = new RosterService(
                employeeRepository, shiftRepository, cycleRepository,
                assignmentRepository, overrideRepository, leaveRepository,
                emailLogRepository, null, null, null, preferenceRepository);
        rosterService.setRecurringShiftPreferenceRepository(recurringRepo);

        Employee e1 = createEmployee(1L, "EMP001", "Rajat", "Maurya", Gender.MALE, false, 2);
        Employee e2 = createEmployee(2L, "EMP002", "Prachi", "Mishra", Gender.FEMALE, false, 0);
        Employee e3 = createEmployee(3L, "EMP003", "Shriram", "Kumar", Gender.MALE, false, 2);
        Employee e4 = createEmployee(4L, "EMP004", "Sapna", "Pandey", Gender.FEMALE, false, 0);
        Employee e5 = createEmployee(5L, "EMP005", "Tushar", "Chandila", Gender.MALE, false, 1);
        Employee e6 = createEmployee(6L, "EMP006", "Divyansh", "Sharma", Gender.MALE, true, 0);
        Employee e7 = createEmployee(7L, "EMP007", "Sambhav", "Jain", Gender.MALE, false, 2);
        e1.setPairedEmployeeId(2L);
        e2.setPairedEmployeeId(1L);
        employees = List.of(e1, e2, e3, e4, e5, e6, e7);

        shifts = List.of(
                createShift(1L, ShiftType.MORNING, 2, LocalTime.of(6, 0), LocalTime.of(14, 30), false),
                createShift(2L, ShiftType.GENERAL, 2, LocalTime.of(9, 30), LocalTime.of(18, 0), false),
                createShift(3L, ShiftType.EVENING, 1, LocalTime.of(14, 0), LocalTime.of(22, 0), false),
                createShift(4L, ShiftType.NIGHT, 1, LocalTime.of(22, 0), LocalTime.of(7, 0), true),
                createShift(5L, ShiftType.OFF, 0, null, null, false)
        );

        when(shiftRepository.findByActiveTrueOrderByIdAsc()).thenReturn(shifts);
        when(employeeRepository.findByActiveTrueOrderByIdAsc()).thenReturn(employees);
        when(employeeRepository.findAll()).thenReturn(employees);
        when(employeeRepository.countByActiveTrue()).thenReturn(7L);
        lenient().when(cycleRepository.findByStartDateAndEndDate(any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(Optional.empty());
        lenient().when(cycleRepository.findOverlappingCycles(any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        lenient().when(cycleRepository.save(any(RosterCycle.class))).thenAnswer(inv -> {
            RosterCycle c = inv.getArgument(0);
            c.setId(301L);
            return c;
        });
        lenient().when(assignmentRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(assignmentRepository.findWorkedAssignmentsBefore(anyLong(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        lenient().when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(anyLong()))
                .thenReturn(Collections.emptyList());
        lenient().when(recurringRepo.findByActiveTrue()).thenReturn(Collections.emptyList());
    }

    private Employee createEmployee(Long id, String code, String first, String last, Gender gender,
            boolean devTeam, Integer maxNights) {
        Employee e = new Employee();
        e.setId(id);
        e.setEmployeeCode(code);
        e.setFirstName(first);
        e.setLastName(last);
        e.setEmail(code.toLowerCase() + "@company.com");
        e.setGender(gender);
        e.setActive(true);
        e.setDevelopmentTeam(devTeam);
        e.setMaxNightsPerWeek(maxNights);
        return e;
    }

    private Shift createShift(Long id, ShiftType type, int capacity, LocalTime start, LocalTime end, boolean overnight) {
        Shift s = new Shift();
        s.setId(id);
        s.setShiftType(type);
        s.setCapacity(capacity);
        s.setActive(true);
        s.setStartTime(start);
        s.setEndTime(end);
        s.setOvernight(overnight);
        return s;
    }

    private RosterAssignmentResponse findSlot(RosterCycleResponse cycle, Long empId, LocalDate date) {
        return cycle.assignments().stream()
                .filter(a -> a.employeeId().equals(empId) && a.rosterDate().equals(date))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing slot for emp " + empId + " on " + date));
    }

    @Test
    @DisplayName("Pre-selected OFF and LEAVE pins remain locked and remaining slots honor approved shift preferences")
    void pinnedOffAndLeaveSlotsAreStrictlyLockedAndPreferencesHonored() {
        Employee emp1 = employees.get(0);
        EmployeePreference emp1Pref = new EmployeePreference();
        emp1Pref.setId(101L);
        emp1Pref.setEmployee(emp1);
        emp1Pref.setPreferredShiftTypes("EVENING, NIGHT");
        emp1Pref.setStatus(PreferenceStatus.APPROVED);
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(1L)).thenReturn(List.of(emp1Pref));

        RecurringShiftPreference emp6SunOff = new RecurringShiftPreference(
                employees.get(5), DayOfWeek.SUNDAY, ShiftType.OFF,
                RecurringPreferenceType.PREFERRED, LocalDate.of(2026, 1, 1), null, true, "Sunday OFF", "admin");
        when(recurringRepo.findByActiveTrue()).thenReturn(List.of(emp6SunOff));

        LocalDate monday = LocalDate.of(2026, 12, 28);
        LocalDate tuesday = monday.plusDays(1);
        LocalDate wednesday = monday.plusDays(2);
        LocalDate friday = monday.plusDays(4);

        Map<Long, Map<String, String>> pinned = new LinkedHashMap<>();
        pinned.put(1L, Map.of(wednesday.toString(), "OFF"));
        pinned.put(2L, Map.of(friday.toString(), "OFF"));
        pinned.put(3L, Map.of(tuesday.toString(), "LEAVE"));

        RosterCycleResponse generated = rosterService.generateWeeklyRoster(monday, GenerationMode.MANUAL, 6, pinned);
        assertEquals(49, generated.assignments().size());

        RosterAssignmentResponse e1Wed = findSlot(generated, 1L, wednesday);
        assertTrue(e1Wed.weeklyOff(), "EMP001 pinned Wednesday OFF must remain OFF");
        assertFalse(e1Wed.onLeave());
        assertEquals("PREGEN_OFF", e1Wed.assignmentSource());
        assertTrue(Boolean.TRUE.equals(e1Wed.manualAssignment()));

        RosterAssignmentResponse e2Fri = findSlot(generated, 2L, friday);
        assertTrue(e2Fri.weeklyOff(), "EMP002 pinned Friday OFF must remain OFF");
        assertEquals("PREGEN_OFF", e2Fri.assignmentSource());

        RosterAssignmentResponse e3Tue = findSlot(generated, 3L, tuesday);
        assertTrue(e3Tue.onLeave(), "EMP003 pinned Tuesday LEAVE must remain on leave");
        assertFalse(e3Tue.weeklyOff());
        assertEquals("PREGEN_LEAVE", e3Tue.assignmentSource());

        long emp1Evening = generated.assignments().stream()
                .filter(a -> a.employeeId().equals(1L) && !a.weeklyOff() && !a.onLeave() && a.shiftType() == ShiftType.EVENING)
                .count();
        long emp1Unpreferred = generated.assignments().stream()
                .filter(a -> a.employeeId().equals(1L) && !a.weeklyOff() && !a.onLeave()
                        && (a.shiftType() == ShiftType.MORNING || a.shiftType() == ShiftType.GENERAL))
                .count();
        String emp1Schedule = generated.assignments().stream()
                .filter(a -> a.employeeId().equals(1L))
                .map(a -> a.rosterDate() + ":" + (a.onLeave() ? "LEAVE" : (a.weeklyOff() ? "OFF" : a.shiftType())))
                .reduce((a, b) -> a + ", " + b).orElse("");
        assertTrue(emp1Evening >= 3, "EMP001 remaining working days must still honor EVENING preference (got " + emp1Evening + "): " + emp1Schedule);
        assertEquals(0L, emp1Unpreferred, "EMP001 must not be pushed into unpreferred MORNING/GENERAL: " + emp1Schedule);

        // Multi-candidate generation must also preserve every pinned slot across all candidates
        List<RosterCandidateResponse> candidates = rosterService.generateMultipleCandidates(monday, 6, 3, pinned);
        assertEquals(3, candidates.size());
        for (RosterCandidateResponse cand : candidates) {
            RosterCycleResponse cr = cand.roster();
            assertTrue(findSlot(cr, 1L, wednesday).weeklyOff(), "Candidate " + cand.candidateId() + " lost EMP001 pinned OFF");
            assertTrue(findSlot(cr, 2L, friday).weeklyOff(), "Candidate " + cand.candidateId() + " lost EMP002 pinned OFF");
            assertTrue(findSlot(cr, 3L, tuesday).onLeave(), "Candidate " + cand.candidateId() + " lost EMP003 pinned LEAVE");
        }
    }

    @Test
    @DisplayName("Over-booked OFF/LEAVE day throws CRITICAL CONFLICT instead of silently overriding Admin pins")
    void overbookedDayThrowsCriticalConflictWithoutOverriding() {
        LocalDate monday = LocalDate.of(2026, 12, 28);
        String tuesday = monday.plusDays(1).toString();

        Map<Long, Map<String, String>> overbooked = new LinkedHashMap<>();
        overbooked.put(1L, Map.of(tuesday, "OFF"));
        overbooked.put(2L, Map.of(tuesday, "OFF"));
        overbooked.put(3L, Map.of(tuesday, "LEAVE"));
        overbooked.put(4L, Map.of(tuesday, "OFF"));
        overbooked.put(5L, Map.of(tuesday, "LEAVE"));

        BusinessException ex1 = assertThrows(BusinessException.class,
                () -> rosterService.generateWeeklyRoster(monday, GenerationMode.MANUAL, 6, overbooked));
        assertTrue(ex1.getMessage().contains("CRITICAL CONFLICT"), "Expected CRITICAL CONFLICT, got: " + ex1.getMessage());

        BusinessException ex2 = assertThrows(BusinessException.class,
                () -> rosterService.generateMultipleCandidates(monday, 6, 3, overbooked));
        assertTrue(ex2.getMessage().contains("CRITICAL CONFLICT"), "Expected CRITICAL CONFLICT, got: " + ex2.getMessage());

        Map<Long, Map<String, String>> invalid = Map.of(1L, Map.of(tuesday, "INVALID_SHIFT"));
        BusinessException ex3 = assertThrows(BusinessException.class,
                () -> rosterService.generateWeeklyRoster(monday, GenerationMode.MANUAL, 6, invalid));
        assertTrue(ex3.getMessage().contains("CRITICAL CONFLICT"), "Expected CRITICAL CONFLICT for invalid pin value, got: " + ex3.getMessage());

        Map<Long, Map<String, String>> femaleNight = Map.of(2L, Map.of(tuesday, "NIGHT"));
        BusinessException ex4 = assertThrows(BusinessException.class,
                () -> rosterService.generateWeeklyRoster(monday, GenerationMode.MANUAL, 6, femaleNight));
        assertTrue(ex4.getMessage().contains("CRITICAL CONFLICT"), "Expected CRITICAL CONFLICT for female NIGHT pin, got: " + ex4.getMessage());
    }

    @Test
    @DisplayName("Multiple pinned OFF days for the same employee in 6-day mode are never stripped by exact-off repair")
    void multiplePinnedOffsForSameEmployeeStayLocked() {
        LocalDate monday = LocalDate.of(2026, 12, 28);
        LocalDate thursday = monday.plusDays(3);
        LocalDate friday = monday.plusDays(4);

        Map<Long, Map<String, String>> pinned = Map.of(
                5L, Map.of(thursday.toString(), "OFF", friday.toString(), "OFF")
        );

        RosterCycleResponse generated = rosterService.generateWeeklyRoster(monday, GenerationMode.MANUAL, 6, pinned);
        assertTrue(findSlot(generated, 5L, thursday).weeklyOff(), "EMP005 pinned Thursday OFF must stay locked");
        assertTrue(findSlot(generated, 5L, friday).weeklyOff(), "EMP005 pinned Friday OFF must stay locked");
        assertEquals("PREGEN_OFF", findSlot(generated, 5L, thursday).assignmentSource());
        assertEquals("PREGEN_OFF", findSlot(generated, 5L, friday).assignmentSource());
    }
}
