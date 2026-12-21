package com.weeklyroster.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Method;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.weeklyroster.dto.response.RosterAssignmentResponse;
import com.weeklyroster.dto.response.RosterCycleResponse;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.EmployeePreference;
import com.weeklyroster.entity.Gender;
import com.weeklyroster.entity.GenerationMode;
import com.weeklyroster.entity.PreferenceStatus;
import com.weeklyroster.entity.RecurringPreferenceType;
import com.weeklyroster.entity.RecurringShiftPreference;
import com.weeklyroster.entity.RosterAssignment;
import com.weeklyroster.entity.RosterCycle;
import com.weeklyroster.entity.RosterStatus;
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

class Strict24x7SolverAndFullPinGridTest {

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
    private Shift nightShift;
    private Shift offShift;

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
        Employee e5 = createEmployee(5L, "EMP005", "Tushar", "Chandila", Gender.MALE, false, 2);
        Employee e6 = createEmployee(6L, "EMP006", "Divyansh", "Sharma", Gender.MALE, true, 0);
        Employee e7 = createEmployee(7L, "EMP007", "Sambhav", "Jain", Gender.MALE, false, 2);
        employees = List.of(e1, e2, e3, e4, e5, e6, e7);

        Shift morning = createShift(1L, ShiftType.MORNING, 2, LocalTime.of(6, 0), LocalTime.of(14, 30), false);
        Shift general = createShift(2L, ShiftType.GENERAL, 2, LocalTime.of(9, 30), LocalTime.of(18, 0), false);
        Shift evening = createShift(3L, ShiftType.EVENING, 2, LocalTime.of(14, 0), LocalTime.of(22, 0), false);
        nightShift = createShift(4L, ShiftType.NIGHT, 1, LocalTime.of(22, 0), LocalTime.of(7, 0), true);
        offShift = createShift(5L, ShiftType.OFF, 0, null, null, false);
        List<Shift> shifts = List.of(morning, general, evening, nightShift, offShift);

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
            c.setId(401L);
            return c;
        });
        lenient().when(assignmentRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(assignmentRepository.findWorkedAssignmentsBefore(anyLong(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        lenient().when(assignmentRepository.findByEmployeeIdAndRosterDateBetween(anyLong(), any(LocalDate.class), any(LocalDate.class)))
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

    private RosterAssignment createPastNight(Employee emp, LocalDate date) {
        RosterCycle past = new RosterCycle();
        past.setId(99L);
        past.setStatus(RosterStatus.FINAL);
        RosterAssignment a = new RosterAssignment();
        a.setCycle(past);
        a.setEmployee(emp);
        a.setRosterDate(date);
        a.setShift(nightShift);
        a.setWeeklyOff(false);
        a.setOnLeave(false);
        return a;
    }

    private RosterAssignmentResponse findSlot(RosterCycleResponse cycle, Long empId, LocalDate date) {
        return cycle.assignments().stream()
                .filter(a -> a.employeeId().equals(empId) && a.rosterDate().equals(date))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing slot for emp " + empId + " on " + date));
    }

    @SuppressWarnings("unchecked")
    private Map<ShiftType, Integer> invokeFeasibleDemands(LocalDate date, List<Employee> available) throws Exception {
        Method m = RosterService.class.getDeclaredMethod("calculateDailyFeasibleDemands", LocalDate.class, List.class, Map.class);
        m.setAccessible(true);
        Map<ShiftType, Integer> configured = Map.of(
                ShiftType.MORNING, 2,
                ShiftType.GENERAL, 2,
                ShiftType.EVENING, 2,
                ShiftType.NIGHT, 1
        );
        return (Map<ShiftType, Integer>) m.invoke(rosterService, date, available, configured);
    }

    @Test
    @DisplayName("Exact daily headcount rules hold for W=7, W=6, W=5, W=4, W=3, W=2, and W=1")
    void exactDailyHeadcountRules() throws Exception {
        LocalDate monday = LocalDate.of(2027, 1, 4);

        // W=7 (5M, 2F): N=1, E=2, M=2, G=2
        Map<ShiftType, Integer> w7 = invokeFeasibleDemands(monday, employees);
        assertEquals(1, w7.get(ShiftType.NIGHT));
        assertEquals(2, w7.get(ShiftType.EVENING));
        assertEquals(2, w7.get(ShiftType.MORNING));
        assertEquals(2, w7.get(ShiftType.GENERAL));

        // W=6 (4M, 2F): N=1, E=1, M=2, G=2
        Map<ShiftType, Integer> w6 = invokeFeasibleDemands(monday, employees.subList(0, 6));
        assertEquals(1, w6.get(ShiftType.NIGHT));
        assertEquals(1, w6.get(ShiftType.EVENING));
        assertEquals(2, w6.get(ShiftType.MORNING));
        assertEquals(2, w6.get(ShiftType.GENERAL));

        // W=5 (3M, 2F): N=1, E=1, M=1, G=2 (do NOT force GENERAL = 0)
        Map<ShiftType, Integer> w5 = invokeFeasibleDemands(monday, employees.subList(0, 5));
        assertEquals(1, w5.get(ShiftType.NIGHT));
        assertEquals(1, w5.get(ShiftType.EVENING));
        assertEquals(1, w5.get(ShiftType.MORNING));
        assertEquals(2, w5.get(ShiftType.GENERAL));

        // W=4 (2M, 2F): N=1, E=1, M=1, G=1
        Map<ShiftType, Integer> w4 = invokeFeasibleDemands(monday, employees.subList(0, 4));
        assertEquals(1, w4.get(ShiftType.NIGHT));
        assertEquals(1, w4.get(ShiftType.EVENING));
        assertEquals(1, w4.get(ShiftType.MORNING));
        assertEquals(1, w4.get(ShiftType.GENERAL));

        // W=3 (2M, 1F): N=1, E=1, M=1, G=0
        Map<ShiftType, Integer> w3 = invokeFeasibleDemands(monday, employees.subList(0, 3));
        assertEquals(1, w3.get(ShiftType.NIGHT));
        assertEquals(1, w3.get(ShiftType.EVENING));
        assertEquals(1, w3.get(ShiftType.MORNING));
        assertEquals(0, w3.get(ShiftType.GENERAL));

        // W=2 with 1M, 1F: M=1, E=1, N=0, G=0
        Map<ShiftType, Integer> w2Mixed = invokeFeasibleDemands(monday, employees.subList(0, 2));
        assertEquals(1, w2Mixed.get(ShiftType.MORNING));
        assertEquals(1, w2Mixed.get(ShiftType.EVENING));
        assertEquals(0, w2Mixed.get(ShiftType.NIGHT));
        assertEquals(0, w2Mixed.get(ShiftType.GENERAL));

        // W=2 with 0M, 2F: gender safe (M=1, G=1, E=0, N=0)
        Map<ShiftType, Integer> w2Females = invokeFeasibleDemands(monday, List.of(employees.get(1), employees.get(3)));
        assertEquals(1, w2Females.get(ShiftType.MORNING));
        assertEquals(1, w2Females.get(ShiftType.GENERAL));
        assertEquals(0, w2Females.get(ShiftType.EVENING));
        assertEquals(0, w2Females.get(ShiftType.NIGHT));

        // W=1 (1F): M=1 only
        Map<ShiftType, Integer> w1 = invokeFeasibleDemands(monday, List.of(employees.get(1)));
        assertEquals(1, w1.get(ShiftType.MORNING));
        assertEquals(0, w1.get(ShiftType.EVENING));
        assertEquals(0, w1.get(ShiftType.NIGHT));
        assertEquals(0, w1.get(ShiftType.GENERAL));
    }

    @Test
    @DisplayName("Every single day Mon-Sun has exact NIGHT=1 (eligible male only)")
    void everyDayHasExactlyOneMaleNight() {
        LocalDate monday = LocalDate.of(2027, 1, 4);
        RosterCycleResponse generated = rosterService.generateWeeklyRoster(monday, GenerationMode.MANUAL, 6);

        for (int i = 0; i < 7; i++) {
            LocalDate day = monday.plusDays(i);
            List<RosterAssignmentResponse> nightWorkers = generated.assignments().stream()
                    .filter(a -> a.rosterDate().equals(day) && !a.weeklyOff() && !a.onLeave() && a.shiftType() == ShiftType.NIGHT)
                    .toList();
            assertEquals(1, nightWorkers.size(), "Expected exact NIGHT=1 on " + day + ", got " + nightWorkers.size());
            Long empId = nightWorkers.get(0).employeeId();
            Employee emp = employees.stream().filter(e -> e.getId().equals(empId)).findFirst().orElseThrow();
            assertEquals(Gender.MALE, emp.getGender(), "NIGHT worker on " + day + " must be MALE");
        }
    }

    @Test
    @DisplayName("Monthly fairness prioritizes the eligible male with fewer nights in rolling 30-day window")
    void monthlyFairnessPrioritizesMaleWithFewestNights() {
        LocalDate monday = LocalDate.of(2027, 1, 18);

        // EMP001, EMP005, EMP007 already worked 6 nights each in the past 30 days; EMP003 has 0 nights.
        List<RosterAssignment> sixNightsEmp1 = new ArrayList<>();
        List<RosterAssignment> sixNightsEmp5 = new ArrayList<>();
        List<RosterAssignment> sixNightsEmp7 = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            sixNightsEmp1.add(createPastNight(employees.get(0), monday.minusDays(i * 3L + 2)));
            sixNightsEmp5.add(createPastNight(employees.get(4), monday.minusDays(i * 3L + 3)));
            sixNightsEmp7.add(createPastNight(employees.get(6), monday.minusDays(i * 3L + 4)));
        }
        when(assignmentRepository.findByEmployeeIdAndRosterDateBetween(eq(1L), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(sixNightsEmp1);
        when(assignmentRepository.findByEmployeeIdAndRosterDateBetween(eq(3L), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        when(assignmentRepository.findByEmployeeIdAndRosterDateBetween(eq(5L), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(sixNightsEmp5);
        when(assignmentRepository.findByEmployeeIdAndRosterDateBetween(eq(7L), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(sixNightsEmp7);

        RosterCycleResponse generated = rosterService.generateWeeklyRoster(monday, GenerationMode.MANUAL, 6);

        long emp3Nights = generated.assignments().stream()
                .filter(a -> a.employeeId().equals(3L) && !a.weeklyOff() && !a.onLeave() && a.shiftType() == ShiftType.NIGHT)
                .count();
        assertTrue(emp3Nights >= 2, "EMP003 (0 monthly nights) must be prioritized for a 2-night block over 6-night peers, got: " + emp3Nights);
        // Monday night specifically must go to EMP003 (fewest monthly nights)
        assertEquals(ShiftType.NIGHT, findSlot(generated, 3L, monday).shiftType(),
                "Monday NIGHT must go to EMP003 who has 0 nights in the last 30 days");
    }

    @Test
    @DisplayName("Pinning specific working shifts (EMP003 Wed NIGHT, EMP001 Mon EVENING) stays locked with D+1 recovery OFF")
    void pinnedWorkingShiftsStayLockedAndAutoRecoverAfterNight() {
        LocalDate monday = LocalDate.of(2027, 1, 11);
        LocalDate wednesday = monday.plusDays(2);
        LocalDate thursday = monday.plusDays(3);

        Map<Long, Map<String, String>> pinned = new LinkedHashMap<>();
        pinned.put(3L, Map.of(wednesday.toString(), "NIGHT"));
        pinned.put(1L, Map.of(monday.toString(), "EVENING"));

        RosterCycleResponse generated = rosterService.generateWeeklyRoster(monday, GenerationMode.MANUAL, 6, pinned);

        RosterAssignmentResponse e3Wed = findSlot(generated, 3L, wednesday);
        assertEquals(ShiftType.NIGHT, e3Wed.shiftType(), "EMP003 pinned Wed NIGHT must stay locked");
        assertFalse(e3Wed.weeklyOff());
        assertEquals("PREGEN_NIGHT", e3Wed.assignmentSource());
        assertTrue(Boolean.TRUE.equals(e3Wed.manualAssignment()));

        RosterAssignmentResponse e3Thu = findSlot(generated, 3L, thursday);
        assertTrue(e3Thu.weeklyOff(), "EMP003 Thu after pinned Wed NIGHT must automatically be recovery OFF");
        assertEquals("PREGEN_OFF", e3Thu.assignmentSource());

        RosterAssignmentResponse e1Mon = findSlot(generated, 1L, monday);
        assertEquals(ShiftType.EVENING, e1Mon.shiftType(), "EMP001 pinned Mon EVENING must stay locked");
        assertFalse(e1Mon.weeklyOff());
        assertEquals("PREGEN_EVENING", e1Mon.assignmentSource());

        // Pinning daytime shift immediately after pinned NIGHT must fail fast with CRITICAL CONFLICT
        Map<Long, Map<String, String>> badAfterNight = Map.of(
                3L, Map.of(wednesday.toString(), "NIGHT", thursday.toString(), "EVENING")
        );
        BusinessException ex = assertThrows(BusinessException.class,
                () -> rosterService.generateWeeklyRoster(monday, GenerationMode.MANUAL, 6, badAfterNight));
        assertTrue(ex.getMessage().contains("CRITICAL CONFLICT"), "Expected CRITICAL CONFLICT, got: " + ex.getMessage());

        // Female employee pinned to EVENING must throw CRITICAL CONFLICT
        Map<Long, Map<String, String>> femaleEvening = Map.of(2L, Map.of(monday.toString(), "EVENING"));
        BusinessException exFemale = assertThrows(BusinessException.class,
                () -> rosterService.generateWeeklyRoster(monday, GenerationMode.MANUAL, 6, femaleEvening));
        assertTrue(exFemale.getMessage().contains("CRITICAL CONFLICT"), "Expected CRITICAL CONFLICT, got: " + exFemale.getMessage());
    }

    @Test
    @DisplayName("Strict GENERAL-only approved preference and DO_NOT_ASSIGN restrictions are strictly honored")
    void strictGeneralOnlyAndDoNotAssignHonored() {
        LocalDate monday = LocalDate.of(2027, 1, 25);

        // EMP004 (Female): strict GENERAL-only approved preference
        EmployeePreference emp4GeneralOnly = new EmployeePreference();
        emp4GeneralOnly.setId(501L);
        emp4GeneralOnly.setEmployee(employees.get(3));
        emp4GeneralOnly.setPreferredShiftTypes("GENERAL");
        emp4GeneralOnly.setStatus(PreferenceStatus.APPROVED);
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(4L)).thenReturn(List.of(emp4GeneralOnly));

        // EMP001 (Male): DO_NOT_ASSIGN NIGHT on Monday, Tuesday, Wednesday
        List<RecurringShiftPreference> avoids = List.of(
                new RecurringShiftPreference(employees.get(0), DayOfWeek.MONDAY, ShiftType.NIGHT,
                        RecurringPreferenceType.DO_NOT_ASSIGN, LocalDate.of(2026, 1, 1), null, true, "No Mon night", "admin"),
                new RecurringShiftPreference(employees.get(0), DayOfWeek.TUESDAY, ShiftType.NIGHT,
                        RecurringPreferenceType.DO_NOT_ASSIGN, LocalDate.of(2026, 1, 1), null, true, "No Tue night", "admin"),
                new RecurringShiftPreference(employees.get(0), DayOfWeek.WEDNESDAY, ShiftType.NIGHT,
                        RecurringPreferenceType.DO_NOT_ASSIGN, LocalDate.of(2026, 1, 1), null, true, "No Wed night", "admin")
        );
        when(recurringRepo.findByActiveTrue()).thenReturn(avoids);

        RosterCycleResponse generated = rosterService.generateWeeklyRoster(monday, GenerationMode.MANUAL, 6);

        // EMP004 must ONLY receive GENERAL on all working days
        List<RosterAssignmentResponse> emp4Work = generated.assignments().stream()
                .filter(a -> a.employeeId().equals(4L) && !a.weeklyOff() && !a.onLeave())
                .toList();
        assertFalse(emp4Work.isEmpty());
        for (RosterAssignmentResponse a : emp4Work) {
            assertEquals(ShiftType.GENERAL, a.shiftType(),
                    "EMP004 with GENERAL-only approved preference got " + a.shiftType() + " on " + a.rosterDate()
                            + " | day=" + generated.assignments().stream()
                                    .filter(x -> x.rosterDate().equals(a.rosterDate()))
                                    .map(x -> x.employeeCode() + ":" + (x.weeklyOff() ? "OFF" : (x.onLeave() ? "LV" : x.shiftType())))
                                    .reduce((x, y) -> x + "," + y).orElse(""));
        }

        // EMP001 must NEVER receive NIGHT on Mon, Tue, or Wed
        for (int offset = 0; offset < 3; offset++) {
            LocalDate d = monday.plusDays(offset);
            RosterAssignmentResponse slot = findSlot(generated, 1L, d);
            assertNotEquals(ShiftType.NIGHT, slot.shiftType(),
                    "EMP001 DO_NOT_ASSIGN NIGHT on " + d + " must never be violated");
        }
    }

    private EmployeePreference makeApprovedPref(Long id, Employee emp, String csvShifts) {
        EmployeePreference p = new EmployeePreference();
        p.setId(id);
        p.setEmployee(emp);
        p.setPreferredShiftTypes(csvShifts);
        p.setStatus(PreferenceStatus.APPROVED);
        return p;
    }

    @Test
    @DisplayName("Live matrix 2027-01-04..10 (with real DataInitializer pairing/dev/maxNights) enforces strict preference whitelist, <=4 EVENING cap, and NIGHT=1")
    void jan04ToJan10ExactLiveMatrixEnforcesStrictPrefsAndEveningCap() {
        LocalDate monday = LocalDate.of(2027, 1, 4);

        // Match exact DataInitializer.java employee scheduling attributes:
        // EMP001 (Rajat): paired with EMP002, maxNights=1
        // EMP002 (Prachi): paired with EMP001
        // EMP003 (Shriram): maxNights=2
        // EMP004 (Sapna): developmentTeam=true
        // EMP005 (Jeevan): maxNights=3
        // EMP006 (Divyansh): developmentTeam=true
        // EMP007 (Sambhav): maxNights=1
        Employee e1 = employees.get(0);
        Employee e2 = employees.get(1);
        Employee e4 = employees.get(3);
        Employee e5 = employees.get(4);
        Employee e7 = employees.get(6);
        e1.setMaxNightsPerWeek(1);
        e1.setPairedEmployeeId(e2.getId());
        e2.setPairedEmployeeId(e1.getId());
        e4.setDevelopmentTeam(true);
        e5.setFirstName("Jeevan");
        e5.setLastName("Singh");
        e5.setMaxNightsPerWeek(3);
        e7.setMaxNightsPerWeek(1);

        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(1L))
                .thenReturn(List.of(makeApprovedPref(1L, e1, "EVENING,NIGHT")));
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(2L))
                .thenReturn(List.of(makeApprovedPref(2L, e2, "MORNING")));
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(3L))
                .thenReturn(List.of(makeApprovedPref(3L, employees.get(2), "GENERAL,NIGHT")));
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(4L))
                .thenReturn(List.of(makeApprovedPref(4L, e4, "GENERAL")));
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(5L))
                .thenReturn(List.of(makeApprovedPref(5L, e5, "MORNING,EVENING,NIGHT")));
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(6L))
                .thenReturn(List.of(makeApprovedPref(6L, employees.get(5), "GENERAL,NIGHT")));
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(7L))
                .thenReturn(List.of(makeApprovedPref(7L, e7, "EVENING,MORNING,NIGHT")));

        // Exact pinned OFF cells from the live screenshot:
        // EMP001 Wed, EMP002 Sun, EMP003 Sun, EMP004 Sat, EMP005 Fri, EMP006 Sun, EMP007 Thu
        Map<Long, Map<String, String>> pinnedOffs = new LinkedHashMap<>();
        pinnedOffs.put(1L, Map.of(monday.plusDays(2).toString(), "OFF"));
        pinnedOffs.put(2L, Map.of(monday.plusDays(6).toString(), "OFF"));
        pinnedOffs.put(3L, Map.of(monday.plusDays(6).toString(), "OFF"));
        pinnedOffs.put(4L, Map.of(monday.plusDays(5).toString(), "OFF"));
        pinnedOffs.put(5L, Map.of(monday.plusDays(4).toString(), "OFF"));
        pinnedOffs.put(6L, Map.of(monday.plusDays(6).toString(), "OFF"));
        pinnedOffs.put(7L, Map.of(monday.plusDays(3).toString(), "OFF"));

        RosterCycleResponse generated = rosterService.generateWeeklyRoster(monday, GenerationMode.MANUAL, 6, pinnedOffs);

        // Print summary for visibility
        StringBuilder sb = new StringBuilder("Generated 2027-01-04..10:\n");
        for (Employee emp : employees) {
            sb.append(emp.getEmployeeCode()).append(" ");
            for (int i = 0; i < 7; i++) {
                LocalDate d = monday.plusDays(i);
                RosterAssignmentResponse s = findSlot(generated, emp.getId(), d);
                String lbl = s.onLeave() ? "LV" : (s.weeklyOff() ? "OFF" : s.shiftType().name().substring(0, 3));
                sb.append(d.getDayOfWeek().name().substring(0, 3)).append("=").append(lbl).append(" ");
            }
            sb.append("\n");
        }
        String schedule = sb.toString();

        // 0. Every pinned OFF stays OFF
        for (Map.Entry<Long, Map<String, String>> entry : pinnedOffs.entrySet()) {
            Long empId = entry.getKey();
            for (String iso : entry.getValue().keySet()) {
                LocalDate d = LocalDate.parse(iso);
                RosterAssignmentResponse slot = findSlot(generated, empId, d);
                assertTrue(slot.weeklyOff(),
                        "Pinned OFF for EMP" + empId + " on " + d + " must stay OFF\n" + schedule);
            }
        }

        // 1. EMP001 (EVENING -> NIGHT): 0 MORNING and 0 GENERAL
        long emp1MorningOrGeneral = generated.assignments().stream()
                .filter(a -> a.employeeId().equals(1L) && !a.weeklyOff() && !a.onLeave()
                        && (a.shiftType() == ShiftType.MORNING || a.shiftType() == ShiftType.GENERAL))
                .count();
        assertEquals(0, emp1MorningOrGeneral,
                "EMP001 (EVENING,NIGHT) must receive 0 MORNING/GENERAL\n" + schedule);

        // 2. EMP003 (GENERAL -> NIGHT): 0 MORNING and 0 EVENING
        long emp3MorningOrEvening = generated.assignments().stream()
                .filter(a -> a.employeeId().equals(3L) && !a.weeklyOff() && !a.onLeave()
                        && (a.shiftType() == ShiftType.MORNING || a.shiftType() == ShiftType.EVENING))
                .count();
        assertEquals(0, emp3MorningOrEvening,
                "EMP003 (GENERAL,NIGHT) must receive 0 MORNING/EVENING\n" + schedule);

        // 2b. EMP005 (MORNING -> EVENING -> NIGHT): 0 GENERAL
        long emp5General = generated.assignments().stream()
                .filter(a -> a.employeeId().equals(5L) && !a.weeklyOff() && !a.onLeave()
                        && a.shiftType() == ShiftType.GENERAL)
                .count();
        assertEquals(0, emp5General,
                "EMP005 (MORNING,EVENING,NIGHT) must receive 0 GENERAL\n" + schedule);

        // 3. Hard weekly EVENING cap: every employee <= 4 EVENING shifts
        for (Employee emp : employees) {
            long eveCount = generated.assignments().stream()
                    .filter(a -> a.employeeId().equals(emp.getId()) && !a.weeklyOff() && !a.onLeave()
                            && a.shiftType() == ShiftType.EVENING)
                    .count();
            assertTrue(eveCount <= 4,
                    emp.getEmployeeCode() + " received " + eveCount + " EVENING shifts (max 4)\n" + schedule);
        }

        // 4. Every day Mon-Sun has exact NIGHT=1 (Male only)
        for (int i = 0; i < 7; i++) {
            LocalDate day = monday.plusDays(i);
            List<RosterAssignmentResponse> nightWorkers = generated.assignments().stream()
                    .filter(a -> a.rosterDate().equals(day) && !a.weeklyOff() && !a.onLeave() && a.shiftType() == ShiftType.NIGHT)
                    .toList();
            assertEquals(1, nightWorkers.size(), "Expected exact NIGHT=1 on " + day + "\n" + schedule);
            Long empId = nightWorkers.get(0).employeeId();
            Employee emp = employees.stream().filter(e -> e.getId().equals(empId)).findFirst().orElseThrow();
            assertEquals(Gender.MALE, emp.getGender(), "NIGHT worker on " + day + " must be MALE");
        }
        System.out.println(schedule);
    }
}
