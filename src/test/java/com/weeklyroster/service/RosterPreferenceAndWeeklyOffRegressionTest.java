package com.weeklyroster.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.weeklyroster.dto.response.RosterAssignmentResponse;
import com.weeklyroster.dto.response.RosterCycleResponse;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.EmployeePreference;
import com.weeklyroster.entity.Gender;
import com.weeklyroster.entity.PreferenceStatus;
import com.weeklyroster.entity.RecurringPreferenceType;
import com.weeklyroster.entity.RecurringShiftPreference;
import com.weeklyroster.entity.RosterAssignment;
import com.weeklyroster.entity.RosterCycle;
import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.repository.EmailDeliveryLogRepository;
import com.weeklyroster.repository.EmployeePreferenceRepository;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.repository.LeaveRequestRepository;
import com.weeklyroster.repository.RecurringShiftPreferenceRepository;
import com.weeklyroster.repository.RosterAssignmentRepository;
import com.weeklyroster.repository.RosterCycleRepository;
import com.weeklyroster.repository.RosterOverrideRepository;
import com.weeklyroster.repository.ShiftRepository;

class RosterPreferenceAndWeeklyOffRegressionTest {

    private EmployeeRepository employeeRepository;
    private ShiftRepository shiftRepository;
    private RosterCycleRepository cycleRepository;
    private RosterAssignmentRepository assignmentRepository;
    private RosterOverrideRepository overrideRepository;
    private LeaveRequestRepository leaveRepository;
    private EmailDeliveryLogRepository emailLogRepository;
    private EmployeePreferenceRepository preferenceRepository;

    private RosterService rosterService;
    private List<Employee> employees;
    private List<Shift> shifts;
    private Shift nightShift;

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

        rosterService = new RosterService(
                employeeRepository, shiftRepository, cycleRepository,
                assignmentRepository, overrideRepository, leaveRepository,
                emailLogRepository, null, null, null, preferenceRepository);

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

        Shift morning = createShift(1L, ShiftType.MORNING, 2, LocalTime.of(6, 0), LocalTime.of(14, 30), false);
        Shift general = createShift(2L, ShiftType.GENERAL, 2, LocalTime.of(9, 30), LocalTime.of(18, 0), false);
        Shift evening = createShift(3L, ShiftType.EVENING, 1, LocalTime.of(14, 0), LocalTime.of(22, 0), false);
        nightShift = createShift(4L, ShiftType.NIGHT, 1, LocalTime.of(22, 0), LocalTime.of(7, 0), true);
        Shift off = createShift(5L, ShiftType.OFF, 0, null, null, false);
        shifts = List.of(morning, general, evening, nightShift, off);

        when(shiftRepository.findByActiveTrueOrderByIdAsc()).thenReturn(shifts);
        when(employeeRepository.findByActiveTrueOrderByIdAsc()).thenReturn(employees);
        when(employeeRepository.countByActiveTrue()).thenReturn(7L);
        lenient().when(cycleRepository.findByStartDateAndEndDate(any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(Optional.empty());
        lenient().when(cycleRepository.save(any(RosterCycle.class))).thenAnswer(inv -> {
            RosterCycle c = inv.getArgument(0);
            c.setId(201L);
            return c;
        });
        lenient().when(assignmentRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(assignmentRepository.findWorkedAssignmentsBefore(anyLong(), any(LocalDate.class)))
                .thenReturn(Collections.emptyList());
        lenient().when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(anyLong()))
                .thenReturn(Collections.emptyList());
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

    private EmployeePreference approvedPref(Long id, Employee emp, String preferredShifts, String preferredOffDays) {
        EmployeePreference p = new EmployeePreference();
        p.setId(id);
        p.setEmployee(emp);
        p.setPreferredShiftTypes(preferredShifts);
        p.setPreferredOffDays(preferredOffDays);
        p.setStatus(PreferenceStatus.APPROVED);
        return p;
    }

    @Test
    @DisplayName("Dec 28 - Jan 03: Paired EMP001 APPROVED EVENING,NIGHT preference is honored and non-preferring males never absorb >3 EVENING")
    void dec28CycleHonorsPairedEmployeeEveningNightPreferenceAndPreventsEveningDump() {
        Employee emp1 = employees.get(0);
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(1L))
                .thenReturn(List.of(approvedPref(10L, emp1, "EVENING,NIGHT", null)));

        LocalDate start = LocalDate.of(2026, 12, 28);
        LocalDate end = LocalDate.of(2027, 1, 3);
        RosterCycleResponse cycle = rosterService.generateWeeklyRoster(start);
        assertNotNull(cycle);
        assertEquals(49, cycle.assignments().size());

        List<RosterAssignmentResponse> emp1Assignments = cycle.assignments().stream()
                .filter(a -> a.employeeId().equals(1L))
                .toList();
        long emp1Evening = emp1Assignments.stream()
                .filter(a -> !a.weeklyOff() && a.shiftType() == ShiftType.EVENING)
                .count();
        long emp1Unpreferred = emp1Assignments.stream()
                .filter(a -> !a.weeklyOff() && !a.onLeave()
                        && (a.shiftType() == ShiftType.MORNING || a.shiftType() == ShiftType.GENERAL))
                .count();

        assertTrue(emp1Evening >= 3,
                "Paired EMP001 with APPROVED EVENING,NIGHT preference must receive EVENING shifts (got "
                        + emp1Evening + "): " + emp1Assignments);
        assertEquals(0, emp1Unpreferred,
                "EMP001 with APPROVED EVENING,NIGHT preference must not be silently overridden to MORNING/GENERAL: "
                        + emp1Assignments);

        Map<Long, List<RosterAssignmentResponse>> byEmp = cycle.assignments().stream()
                .collect(Collectors.groupingBy(RosterAssignmentResponse::employeeId));

        Long sundayNightEmpId = null;
        for (Employee emp : employees) {
            List<RosterAssignmentResponse> list = byEmp.getOrDefault(emp.getId(), Collections.emptyList());
            long offs = list.stream().filter(RosterAssignmentResponse::weeklyOff).count();
            boolean worksSundayNight = list.stream()
                    .anyMatch(a -> a.rosterDate().equals(end) && !a.weeklyOff() && a.shiftType() == ShiftType.NIGHT);
            if (worksSundayNight) {
                sundayNightEmpId = emp.getId();
                assertEquals(0L, offs,
                        "Sunday-Night worker " + emp.getEmployeeCode() + " defers recovery OFF to next Monday");
            } else {
                assertEquals(1L, offs,
                        "Active non-Sunday-Night employee " + emp.getEmployeeCode() + " must receive exactly 1 weekly OFF");
            }

            if (emp.getId() != 1L && emp.getGender() == Gender.MALE) {
                long eves = list.stream()
                        .filter(a -> !a.weeklyOff() && !a.onLeave() && a.shiftType() == ShiftType.EVENING)
                        .count();
                assertTrue(eves <= 3,
                        "Non-preferring male " + emp.getEmployeeCode() + " must not be dumped with >3 EVENING shifts (got "
                                + eves + "): " + list);
            }
        }

        // Verify next cycle (Jan 04 - Jan 10) gives the Sunday-Night worker their deferred Monday recovery OFF
        if (sundayNightEmpId != null) {
            final Long targetEmpId = sundayNightEmpId;
            Employee snEmp = employees.stream().filter(e -> e.getId().equals(targetEmpId)).findFirst().orElseThrow();
            RosterAssignment priorSunNight = new RosterAssignment();
            priorSunNight.setEmployee(snEmp);
            priorSunNight.setRosterDate(end);
            priorSunNight.setShift(nightShift);
            priorSunNight.setWeeklyOff(false);
            priorSunNight.setOnLeave(false);
            when(assignmentRepository.findWorkedAssignmentsBefore(eq(targetEmpId), eq(LocalDate.of(2027, 1, 4))))
                    .thenReturn(List.of(priorSunNight));

            RosterCycleResponse nextCycle = rosterService.generateWeeklyRoster(LocalDate.of(2027, 1, 4));
            boolean gotMondayRecoveryOff = nextCycle.assignments().stream()
                    .anyMatch(a -> a.employeeId().equals(targetEmpId)
                            && a.rosterDate().equals(LocalDate.of(2027, 1, 4))
                            && a.weeklyOff());
            assertTrue(gotMondayRecoveryOff,
                    "Prior Sunday-Night worker " + snEmp.getEmployeeCode() + " must receive Monday 2027-01-04 recovery OFF");
        }
    }

    @Test
    @DisplayName("Preferred off days are strictly honored when compatible with post-night recovery")
    void preferredOffDaysAreHonoredInDec28Cycle() {
        Employee emp2 = employees.get(1);
        Employee emp3 = employees.get(2);
        Employee emp4 = employees.get(3);
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(2L))
                .thenReturn(List.of(approvedPref(20L, emp2, "MORNING", "SUNDAY")));
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(3L))
                .thenReturn(List.of(approvedPref(21L, emp3, null, "FRIDAY")));
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(4L))
                .thenReturn(List.of(approvedPref(22L, emp4, "MORNING", "SATURDAY")));

        RosterCycleResponse cycle = rosterService.generateWeeklyRoster(LocalDate.of(2026, 12, 28));
        assertNotNull(cycle);

        boolean emp2SundayOff = cycle.assignments().stream()
                .anyMatch(a -> a.employeeId().equals(2L) && a.rosterDate().getDayOfWeek() == DayOfWeek.SUNDAY && a.weeklyOff());
        boolean emp4SaturdayOff = cycle.assignments().stream()
                .anyMatch(a -> a.employeeId().equals(4L) && a.rosterDate().getDayOfWeek() == DayOfWeek.SATURDAY && a.weeklyOff());
        boolean emp3FridayOff = cycle.assignments().stream()
                .anyMatch(a -> a.employeeId().equals(3L) && a.rosterDate().getDayOfWeek() == DayOfWeek.FRIDAY && a.weeklyOff());

        String emp3Schedule = cycle.assignments().stream()
                .filter(a -> a.employeeId().equals(3L))
                .map(a -> a.rosterDate().getDayOfWeek() + ":" + (a.weeklyOff() ? "OFF" : a.shiftType()))
                .collect(Collectors.joining(", "));
        assertTrue(emp2SundayOff, "EMP002 preferred off day SUNDAY should be honored");
        assertTrue(emp4SaturdayOff, "EMP004 preferred off day SATURDAY should be honored");
        assertTrue(emp3FridayOff, "EMP003 preferred off day FRIDAY should be honored; got " + emp3Schedule);
    }

    @Test
    @DisplayName("Live matrix (2026-12-28 to 2027-01-03): EMP001 EVENING/NIGHT, EMP006 recurring SUNDAY OFF, mandatory weekly OFFs")
    void livePreferenceMatrixDec28HonorsStrictPrefsAndRecurringSundayOff() {
        RecurringShiftPreferenceRepository recurringRepo = mock(RecurringShiftPreferenceRepository.class);
        rosterService.setRecurringShiftPreferenceRepository(recurringRepo);

        Employee emp1 = employees.get(0); // Rajat Maurya (paired with EMP002)
        Employee emp3 = employees.get(2);
        Employee emp4 = employees.get(3);
        Employee emp5 = employees.get(4);
        Employee emp6 = employees.get(5);
        Employee emp7 = employees.get(6);

        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(1L))
                .thenReturn(List.of(approvedPref(2L, emp1, "EVENING, NIGHT", null)));
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(3L))
                .thenReturn(List.of(approvedPref(3L, emp3, "GENERAL, NIGHT", null)));
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(4L))
                .thenReturn(List.of(approvedPref(4L, emp4, "MORNING, EVENING, NIGHT", null)));
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(5L))
                .thenReturn(List.of(approvedPref(5L, emp5, "GENERAL, NIGHT", null)));
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(6L))
                .thenReturn(List.of(approvedPref(6L, emp6, "EVENING, MORNING, NIGHT", null)));
        when(preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(7L))
                .thenReturn(List.of(approvedPref(7L, emp7, "GENERAL", null)));

        RecurringShiftPreference emp6SundayOff = new RecurringShiftPreference(
                emp6, DayOfWeek.SUNDAY, ShiftType.OFF,
                RecurringPreferenceType.PREFERRED,
                LocalDate.of(2026, 1, 1), null, true,
                "Recurring Sunday OFF", "admin");
        when(recurringRepo.findByActiveTrue()).thenReturn(List.of(emp6SundayOff));

        LocalDate start = LocalDate.of(2026, 12, 28);
        LocalDate end = LocalDate.of(2027, 1, 3);
        RosterCycleResponse cycle = rosterService.generateWeeklyRoster(start);
        assertNotNull(cycle);
        assertEquals(49, cycle.assignments().size());

        List<RosterAssignmentResponse> emp1List = cycle.assignments().stream()
                .filter(a -> a.employeeId().equals(1L)).toList();
        long emp1Evening = emp1List.stream().filter(a -> !a.weeklyOff() && a.shiftType() == ShiftType.EVENING).count();
        long emp1Unpreferred = emp1List.stream()
                .filter(a -> !a.weeklyOff() && !a.onLeave()
                        && (a.shiftType() == ShiftType.MORNING || a.shiftType() == ShiftType.GENERAL))
                .count();
        assertTrue(emp1Evening >= 3, "EMP001 must receive EVENING shifts (got " + emp1Evening + "): " + emp1List);
        assertEquals(0L, emp1Unpreferred,
                "EMP001 (APPROVED EVENING, NIGHT) must not be pushed into MORNING/GENERAL: " + emp1List);

        boolean emp6GotSundayOff = cycle.assignments().stream()
                .anyMatch(a -> a.employeeId().equals(6L) && a.rosterDate().equals(end) && a.weeklyOff());
        assertTrue(emp6GotSundayOff, "EMP006 recurring SUNDAY: OFF rule must be strictly honored");

        Map<Long, List<RosterAssignmentResponse>> byEmp = cycle.assignments().stream()
                .collect(Collectors.groupingBy(RosterAssignmentResponse::employeeId));
        for (Employee emp : employees) {
            List<RosterAssignmentResponse> list = byEmp.getOrDefault(emp.getId(), Collections.emptyList());
            long offs = list.stream().filter(RosterAssignmentResponse::weeklyOff).count();
            boolean worksSundayNight = list.stream()
                    .anyMatch(a -> a.rosterDate().equals(end) && !a.weeklyOff() && a.shiftType() == ShiftType.NIGHT);
            long expectedOffs = worksSundayNight ? 0L : 1L;
            assertEquals(expectedOffs, offs,
                    "Employee " + emp.getEmployeeCode() + " weekly OFF count mismatch (0 only for Sunday-Night deferred recovery): " + list);
        }
    }
}
