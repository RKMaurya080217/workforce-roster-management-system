package com.weeklyroster.service;

import com.weeklyroster.dto.ApplicablePreference;
import com.weeklyroster.entity.*;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.exception.ResourceNotFoundException;
import com.weeklyroster.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.time.temporal.WeekFields;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Comprehensive Employee Reports & Analytics service aggregating profile data,
 * scheduled shift hours (using stored assignment snapshot timings), attendance
 * status honesty ("Not Recorded" / "Incomplete Attendance Record" when missing/partial),
 * weekly offs, holidays, leaves, roster change history, workload fairness,
 * rest-hour / fatigue audits, and daily workforce impact without double-counting.
 */
@Service
@Transactional(readOnly = true)
public class EmployeeReportService {

    public static final String ATTENDANCE_NOT_RECORDED = "Not Recorded";
    public static final String ATTENDANCE_INCOMPLETE = "Incomplete Attendance Record";
    private static final double MIN_REQUIRED_REST_HOURS = 12.0;
    private static final ZoneId KOLKATA_ZONE = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final EmployeeRepository employeeRepository;
    private final RosterAssignmentRepository assignmentRepository;
    private final RosterCycleRepository cycleRepository;
    private final ShiftRepository shiftRepository;
    private final LeaveRequestRepository leaveRepository;
    private final HolidayRepository holidayRepository;
    private final EmployeePreferenceRepository preferenceRepository;
    private final RosterOverrideRepository overrideRepository;
    private final RosterVersionRepository versionRepository;

    @Autowired
    public EmployeeReportService(
            EmployeeRepository employeeRepository,
            RosterAssignmentRepository assignmentRepository,
            RosterCycleRepository cycleRepository,
            ShiftRepository shiftRepository,
            LeaveRequestRepository leaveRepository,
            @Autowired(required = false) HolidayRepository holidayRepository,
            @Autowired(required = false) EmployeePreferenceRepository preferenceRepository,
            @Autowired(required = false) RosterOverrideRepository overrideRepository,
            @Autowired(required = false) RosterVersionRepository versionRepository) {
        this.employeeRepository = employeeRepository;
        this.assignmentRepository = assignmentRepository;
        this.cycleRepository = cycleRepository;
        this.shiftRepository = shiftRepository;
        this.leaveRepository = leaveRepository;
        this.holidayRepository = holidayRepository;
        this.preferenceRepository = preferenceRepository;
        this.overrideRepository = overrideRepository;
        this.versionRepository = versionRepository;
    }

    public record ReportFilter(
            Long employeeId,
            String department,
            String periodType,
            LocalDate startDate,
            LocalDate endDate,
            Integer year,
            Integer month,
            Integer quarter,
            LocalDate weekStart,
            ShiftType shiftType,
            LeaveStatus leaveStatus,
            String category
    ) {}

    public record ReportPeriod(String periodType, LocalDate startDate, LocalDate endDate, int totalDays) {}

    public record EmployeeSummaryRow(
            Long employeeId,
            String employeeCode,
            String employeeName,
            String email,
            String mobileNumber,
            LocalDate joiningDate,
            LocalDate resignationDate,
            String department,
            String employmentStatus,
            boolean developmentTeam,
            int morningShifts,
            int generalShifts,
            int eveningShifts,
            int nightShifts,
            int totalShifts,
            long scheduledMinutes,
            double scheduledHours,
            String scheduledHoursDisplay,
            String actualHoursDisplay,
            String varianceDisplay,
            int weeklyOffs,
            int weeklyOffWorked,
            int holidayOffs,
            int holidayWorked,
            int totalLeaveApplications,
            int approvedLeaveDays,
            int pendingLeaveApplications,
            int rejectedLeaveApplications,
            int cancelledLeaveApplications,
            int preferenceSatisfiedCount,
            int preferenceTotalOpportunities,
            double preferenceSatisfactionPct,
            int unwantedShiftCount,
            int maxConsecutiveWorkDays,
            int restViolationsCount,
            Double minRestHoursObserved,
            double workloadScore,
            String fairnessBand,
            String fairnessContextNote
    ) {}

    public record PeriodBreakdownRow(
            String granularity,
            String periodKey,
            String dateRange,
            int morningShifts,
            int generalShifts,
            int eveningShifts,
            int nightShifts,
            int totalShifts,
            double scheduledHours,
            String scheduledHoursDisplay,
            String actualHoursDisplay,
            int weeklyOffs,
            int holidayOffs,
            int holidayWorked,
            int approvedLeaveDays
    ) {}

    public record ShiftHistoryRow(
            LocalDate date,
            String dayOfWeek,
            Long employeeId,
            String employeeCode,
            String employeeName,
            String department,
            String shiftType,
            String timingDisplay,
            double scheduledHours,
            String scheduledHoursDisplay,
            String actualHoursStatus,
            String classification,
            String cycleStatus,
            Long cycleId,
            String source,
            String reason,
            String preferenceStatus,
            boolean unwantedShift
    ) {}

    public record LeaveHistoryRow(
            Long leaveId,
            Long employeeId,
            String employeeCode,
            String employeeName,
            LocalDate startDate,
            LocalDate endDate,
            int daysCount,
            String status,
            String requestType,
            String reason,
            String adminRemarks,
            String requestedAt,
            String reviewedAt
    ) {}

    public record RosterHistoryRow(
            LocalDate rosterDate,
            Long employeeId,
            String employeeCode,
            String employeeName,
            Long cycleId,
            String versionLabel,
            String publishedAt,
            String originalShift,
            String revisedShift,
            String changeReason,
            String changedAt,
            String source
    ) {}

    public record RestAnalysisRow(
            LocalDate date,
            Long employeeId,
            String employeeCode,
            String employeeName,
            String previousShift,
            String previousTiming,
            String currentShift,
            String currentTiming,
            Double restHours,
            boolean meetsMinimumRest,
            int consecutiveWorkDays,
            boolean nightWithoutRequiredOff,
            String statusLabel,
            String detail
    ) {}

    public record DailyWorkforceImpactRow(
            LocalDate date,
            String dayOfWeek,
            String holidayName,
            int approvedLeaveCount,
            int pendingLeaveCount,
            int weeklyOffCount,
            int holidayOffCount,
            int holidayWorkedCount,
            int morningAssigned,
            int generalAssigned,
            int eveningAssigned,
            int nightAssigned,
            int availableUnassignedCount,
            int totalActiveStaff,
            String staffingStatus
    ) {}

    public record DataValidationIssue(
            String category,
            String severity,
            LocalDate date,
            String employeeCode,
            String employeeName,
            String description
    ) {}

    public record EmployeeReportBundle(
            ReportPeriod period,
            String category,
            boolean attendanceSourceAvailable,
            String attendanceNotice,
            Map<String, Object> totals,
            List<String> availableDepartments,
            List<EmployeeSummaryRow> employeeSummaries,
            List<PeriodBreakdownRow> periodBreakdowns,
            List<ShiftHistoryRow> shiftHistoryRows,
            List<LeaveHistoryRow> leaveHistoryRows,
            List<RosterHistoryRow> rosterHistoryRows,
            List<RestAnalysisRow> restAnalysisRows,
            List<DailyWorkforceImpactRow> dailyWorkforceImpactRows,
            List<DataValidationIssue> dataValidationIssues
    ) {}

    /**
     * Pure attendance record evaluator supporting future/optional check-in/out records
     * without fabricating missing punches or treating absence of data as 0 hours.
     */
    public static String classifyAttendancePair(LocalDateTime checkIn, LocalDateTime checkOut) {
        if (checkIn == null && checkOut == null) {
            return ATTENDANCE_NOT_RECORDED;
        }
        if (checkIn == null || checkOut == null || checkOut.isBefore(checkIn)) {
            return ATTENDANCE_INCOMPLETE;
        }
        long mins = Duration.between(checkIn, checkOut).toMinutes();
        return formatMinutes(mins);
    }

    public ReportPeriod resolvePeriod(ReportFilter filter) {
        LocalDate today = LocalDate.now(KOLKATA_ZONE);
        String pt = (filter != null && filter.periodType() != null && !filter.periodType().isBlank())
                ? filter.periodType().trim().toUpperCase(Locale.ROOT)
                : (filter != null && (filter.startDate() != null || filter.endDate() != null) ? "CUSTOM" : "MONTHLY");

        LocalDate start;
        LocalDate end;

        switch (pt) {
            case "WEEKLY" -> {
                LocalDate base = (filter != null && filter.weekStart() != null)
                        ? filter.weekStart()
                        : ((filter != null && filter.startDate() != null) ? filter.startDate() : today);
                start = base.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                end = start.plusDays(6);
            }
            case "QUARTERLY" -> {
                int y = (filter != null && filter.year() != null && filter.year() > 1990) ? filter.year() : today.getYear();
                int defaultQ = ((today.getMonthValue() - 1) / 3) + 1;
                int q = (filter != null && filter.quarter() != null && filter.quarter() >= 1 && filter.quarter() <= 4)
                        ? filter.quarter() : defaultQ;
                int startMonth = (q - 1) * 3 + 1;
                start = LocalDate.of(y, startMonth, 1);
                end = start.plusMonths(3).minusDays(1);
            }
            case "YEARLY" -> {
                int y = (filter != null && filter.year() != null && filter.year() > 1990) ? filter.year() : today.getYear();
                start = LocalDate.of(y, 1, 1);
                end = LocalDate.of(y, 12, 31);
            }
            case "CUSTOM" -> {
                start = (filter != null && filter.startDate() != null)
                        ? filter.startDate() : today.with(TemporalAdjusters.firstDayOfMonth());
                end = (filter != null && filter.endDate() != null)
                        ? filter.endDate() : start.plusMonths(1).minusDays(1);
            }
            default -> {
                pt = "MONTHLY";
                int y = (filter != null && filter.year() != null && filter.year() > 1990) ? filter.year() : today.getYear();
                int m = (filter != null && filter.month() != null && filter.month() >= 1 && filter.month() <= 12)
                        ? filter.month() : today.getMonthValue();
                start = LocalDate.of(y, m, 1);
                end = start.with(TemporalAdjusters.lastDayOfMonth());
            }
        }

        if (start.isAfter(end)) {
            throw new BusinessException("Invalid report date range: startDate (" + start + ") cannot be after endDate (" + end + ").");
        }
        long span = ChronoUnit.DAYS.between(start, end) + 1;
        if (span > 1830) {
            throw new BusinessException("Report date range exceeds maximum supported window of 5 years.");
        }
        return new ReportPeriod(pt, start, end, (int) span);
    }

    public EmployeeReportBundle generateReportBundle(ReportFilter rawFilter) {
        ReportFilter filter = rawFilter != null
                ? rawFilter
                : new ReportFilter(null, null, "MONTHLY", null, null, null, null, null, null, null, null, "COMPLETE_EMPLOYEE_REPORT");
        ReportPeriod period = resolvePeriod(filter);
        LocalDate start = period.startDate();
        LocalDate end = period.endDate();
        String category = filter.category() != null && !filter.category().isBlank()
                ? filter.category().trim().toUpperCase(Locale.ROOT)
                : "COMPLETE_EMPLOYEE_REPORT";

        List<Employee> allStaff = employeeRepository.findAll();
        List<String> availableDepartments = allStaff.stream()
                .map(Employee::getDepartment)
                .filter(d -> d != null && !d.isBlank())
                .map(String::trim)
                .distinct()
                .sorted()
                .toList();

        List<Employee> targetEmployees;
        if (filter.employeeId() != null) {
            Employee single = employeeRepository.findById(filter.employeeId())
                    .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + filter.employeeId()));
            targetEmployees = List.of(single);
        } else {
            targetEmployees = allStaff.stream()
                    .filter(Employee::isActive)
                    .sorted(Comparator.comparing(Employee::getId))
                    .toList();
            if (filter.department() != null && !filter.department().isBlank() && !"ALL".equalsIgnoreCase(filter.department())) {
                String dept = filter.department().trim();
                targetEmployees = targetEmployees.stream()
                        .filter(e -> e.getDepartment() != null && e.getDepartment().equalsIgnoreCase(dept))
                        .toList();
            }
        }
        Set<Long> targetEmpIds = targetEmployees.stream().map(Employee::getId).collect(Collectors.toSet());

        Map<ShiftType, Shift> shiftDefs = new EnumMap<>(ShiftType.class);
        for (Shift s : shiftRepository.findAll()) {
            if (s.getShiftType() != null) shiftDefs.put(s.getShiftType(), s);
        }

        // Holidays within period
        List<Holiday> activeHolidays = holidayRepository != null
                ? holidayRepository.findByHolidayDateBetweenAndActiveTrue(start, end)
                : List.of();
        Map<LocalDate, Holiday> holidayByDate = new HashMap<>();
        for (Holiday h : activeHolidays) {
            if (h.getHolidayDate() != null) {
                holidayByDate.put(h.getHolidayDate(), h);
            }
        }

        // All leave requests overlapping [start, end]
        List<LeaveRequest> overlappingLeaves = leaveRepository.findByStartDateLessThanEqualAndEndDateGreaterThanEqual(end, start);
        Map<Long, List<LeaveRequest>> leavesByEmp = overlappingLeaves.stream()
                .filter(l -> l.getEmployee() != null && targetEmpIds.contains(l.getEmployee().getId()))
                .collect(Collectors.groupingBy(l -> l.getEmployee().getId()));

        // Assignments within [start - 1, end] (extra day before start allows accurate day-1 rest checks)
        List<RosterAssignment> rawAssignmentsWithPrev = assignmentRepository.findByRosterDateBetweenWithDetails(start.minusDays(1), end);
        List<DataValidationIssue> validationIssues = new ArrayList<>();
        Map<Long, Map<LocalDate, RosterAssignment>> effectiveAsgByEmpDate = new HashMap<>();
        Map<Long, RosterAssignment> prevDayBeforeStartByEmp = new HashMap<>();

        // Deduplicate & detect any duplicates/invalid records without silently erasing auditability
        Map<String, List<RosterAssignment>> groupedByEmpDate = new LinkedHashMap<>();
        for (RosterAssignment a : rawAssignmentsWithPrev) {
            if (a.getEmployee() == null || a.getRosterDate() == null) continue;
            if (!targetEmpIds.contains(a.getEmployee().getId())) continue;
            RosterCycle c = a.getCycle();
            if (c != null && c.getStatus() == RosterStatus.CANDIDATE) {
                continue; // Never count discarded solver candidate rows
            }
            String key = a.getEmployee().getId() + "_" + a.getRosterDate();
            groupedByEmpDate.computeIfAbsent(key, k -> new ArrayList<>()).add(a);
        }

        for (List<RosterAssignment> sameCellList : groupedByEmpDate.values()) {
            sameCellList.sort((a, b) -> {
                int pA = cyclePriority(a.getCycle());
                int pB = cyclePriority(b.getCycle());
                if (pA != pB) return Integer.compare(pB, pA);
                return Long.compare(b.getId() != null ? b.getId() : 0L, a.getId() != null ? a.getId() : 0L);
            });
            RosterAssignment primary = sameCellList.get(0);
            Long empId = primary.getEmployee().getId();
            LocalDate d = primary.getRosterDate();

            if (!d.isBefore(start) && sameCellList.size() > 1) {
                validationIssues.add(new DataValidationIssue(
                        "DUPLICATE_ASSIGNMENT",
                        "CRITICAL",
                        d,
                        primary.getEmployee().getEmployeeCode(),
                        fullName(primary.getEmployee()),
                        "Detected " + sameCellList.size() + " assignment records on " + d + "; deduplicated using latest non-candidate cycle."
                ));
            }
            if (d.equals(start.minusDays(1))) {
                prevDayBeforeStartByEmp.put(empId, primary);
            } else if (!d.isBefore(start) && !d.isAfter(end)) {
                effectiveAsgByEmpDate.computeIfAbsent(empId, k -> new HashMap<>()).put(d, primary);
            }
        }

        // Load approved preferences per employee for satisfaction / unwanted shift evaluation
        Map<Long, ApplicablePreference> prefMap = loadLatestPreferences(targetEmployees);

        // Compute per-employee summary, shift history, rest analysis, leave history & period breakdowns
        List<EmployeeSummaryRow> rawSummaries = new ArrayList<>();
        List<ShiftHistoryRow> shiftHistoryRows = new ArrayList<>();
        List<LeaveHistoryRow> leaveHistoryRows = new ArrayList<>();
        List<RestAnalysisRow> restAnalysisRows = new ArrayList<>();
        Map<String, PeriodAcc> weeklyAcc = new TreeMap<>();
        Map<String, PeriodAcc> monthlyAcc = new TreeMap<>();
        Map<String, PeriodAcc> yearlyAcc = new TreeMap<>();

        Map<LocalDate, DailyAcc> dailyImpactMap = new TreeMap<>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            dailyImpactMap.put(d, new DailyAcc(d, holidayByDate.get(d)));
        }

        double totalWorkloadScoreSum = 0;

        for (Employee emp : targetEmployees) {
            List<LeaveRequest> empLeaves = leavesByEmp.getOrDefault(emp.getId(), List.of());

            // Build deduplicated approved-leave dates set + detect overlapping leave applications
            Set<LocalDate> approvedLeaveDates = new HashSet<>();
            Set<LocalDate> pendingLeaveDates = new HashSet<>();
            int totalLeaveApps = empLeaves.size();
            int pendingApps = 0;
            int rejectedApps = 0;
            int cancelledApps = 0;

            for (LeaveRequest lr : empLeaves) {
                LocalDate ls = lr.getStartDate().isBefore(start) ? start : lr.getStartDate();
                LocalDate le = lr.getEndDate().isAfter(end) ? end : lr.getEndDate();
                int daysInRange = (int) ChronoUnit.DAYS.between(lr.getStartDate(), lr.getEndDate()) + 1;

                if (filter.leaveStatus() == null || filter.leaveStatus() == lr.getStatus()) {
                    leaveHistoryRows.add(new LeaveHistoryRow(
                            lr.getId(),
                            emp.getId(),
                            emp.getEmployeeCode(),
                            fullName(emp),
                            lr.getStartDate(),
                            lr.getEndDate(),
                            daysInRange,
                            lr.getStatus() != null ? lr.getStatus().name() : "-",
                            lr.getRequestType() != null ? lr.getRequestType() : "LEAVE",
                            lr.getReason(),
                            lr.getAdminRemarks(),
                            lr.getRequestedAt() != null ? lr.getRequestedAt().format(TS_FMT) : "-",
                            lr.getReviewedAt() != null ? lr.getReviewedAt().format(TS_FMT) : "-"
                    ));
                }

                if (lr.getStatus() == LeaveStatus.APPROVED || lr.getStatus() == LeaveStatus.PENDING_CANCELLATION || lr.getStatus() == LeaveStatus.PENDING_MODIFICATION) {
                    if (lr.getStatus() == LeaveStatus.APPROVED) {
                        for (LocalDate d = ls; !d.isAfter(le); d = d.plusDays(1)) {
                            if (!approvedLeaveDates.add(d)) {
                                validationIssues.add(new DataValidationIssue(
                                        "OVERLAPPING_LEAVE",
                                        "WARNING",
                                        d,
                                        emp.getEmployeeCode(),
                                        fullName(emp),
                                        "Multiple approved leave entries overlap on " + d + "; counted once."
                                ));
                            }
                        }
                    } else {
                        pendingApps++;
                        for (LocalDate d = ls; !d.isAfter(le); d = d.plusDays(1)) {
                            pendingLeaveDates.add(d);
                        }
                    }
                } else if (lr.getStatus() == LeaveStatus.PENDING) {
                    pendingApps++;
                    for (LocalDate d = ls; !d.isAfter(le); d = d.plusDays(1)) {
                        pendingLeaveDates.add(d);
                    }
                } else if (lr.getStatus() == LeaveStatus.REJECTED) {
                    rejectedApps++;
                } else if (lr.getStatus() == LeaveStatus.CANCELLED) {
                    cancelledApps++;
                }
            }

            Map<LocalDate, RosterAssignment> empCells = effectiveAsgByEmpDate.getOrDefault(emp.getId(), Map.of());
            ApplicablePreference pref = prefMap.getOrDefault(emp.getId(), ApplicablePreference.none(emp.getId()));

            int morning = 0, general = 0, evening = 0, night = 0;
            int totalShifts = 0;
            long scheduledMinutes = 0L;
            int weeklyOffs = 0, weeklyOffWorked = 0;
            int holidayOffs = 0, holidayWorked = 0;
            int prefOpp = 0, prefSat = 0, unwantedCount = 0;
            int maxConsecutiveWork = 0, currentConsecutiveWork = 0;
            int restViolations = 0;
            Double minRestObserved = null;
            int weekendDuties = 0, shiftChanges = 0;
            ShiftType prevShiftTypeForChanges = null;

            RosterAssignment prevWorkAssignment = prevDayBeforeStartByEmp.get(emp.getId());
            boolean prevWasWorked = isWorkingAssignment(prevWorkAssignment);
            LocalDateTime prevShiftEndDt = prevWasWorked ? resolveEndDateTime(prevWorkAssignment, shiftDefs) : null;

            for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
                RosterAssignment a = empCells.get(d);
                Holiday h = holidayByDate.get(d);
                boolean isApprovedLeaveDate = approvedLeaveDates.contains(d);
                boolean isPendingLeaveDate = pendingLeaveDates.contains(d);
                DailyAcc dayAcc = dailyImpactMap.get(d);
                if (emp.isActive()) {
                    dayAcc.totalActiveStaff++;
                }
                if (isPendingLeaveDate && !isApprovedLeaveDate) {
                    dayAcc.pendingLeaveCount++;
                }

                final LocalDate curDate = d;
                String weekKey = formatWeekKey(curDate);
                String monthKey = curDate.getYear() + "-" + String.format("%02d", curDate.getMonthValue());
                String yearKey = String.valueOf(curDate.getYear());
                PeriodAcc wAcc = weeklyAcc.computeIfAbsent(weekKey, k -> new PeriodAcc("WEEKLY", weekKey, formatWeekRangeLabel(curDate)));
                PeriodAcc mAcc = monthlyAcc.computeIfAbsent(monthKey, k -> new PeriodAcc("MONTHLY", monthKey, curDate.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + " " + curDate.getYear()));
                PeriodAcc yAcc = yearlyAcc.computeIfAbsent(yearKey, k -> new PeriodAcc("YEARLY", yearKey, yearKey));

                boolean workedThisDay = isWorkingAssignment(a);
                boolean offFlag = (a != null && (a.isWeeklyOff() || (a.getShift() != null && a.getShift().getShiftType() == ShiftType.OFF)));
                boolean leaveFlagOnAsg = (a != null && a.isOnLeave());

                // Conflict detection: approved leave vs worked shift
                if (isApprovedLeaveDate && workedThisDay) {
                    validationIssues.add(new DataValidationIssue(
                            "APPROVED_LEAVE_CONFLICT",
                            "CRITICAL",
                            d,
                            emp.getEmployeeCode(),
                            fullName(emp),
                            "Employee has approved leave on " + d + " alongside a working shift (" + a.getShift().getShiftType() + ")."
                    ));
                }

                if (workedThisDay) {
                    ShiftType st = a.getShift().getShiftType();
                    if (isApprovedLeaveDate) {
                        dayAcc.approvedLeaveCount++;
                    }

                    long durMins = resolveScheduledMinutes(a, shiftDefs);
                    if (durMins <= 0) {
                        validationIssues.add(new DataValidationIssue(
                                "INVALID_SHIFT_DURATION",
                                "WARNING",
                                d,
                                emp.getEmployeeCode(),
                                fullName(emp),
                                "Missing or zero shift duration on " + d + " for shift " + st
                        ));
                    }

                    boolean matchesShiftFilter = (filter.shiftType() == null || filter.shiftType() == st);
                    if (matchesShiftFilter) {
                        totalShifts++;
                        scheduledMinutes += durMins;
                        switch (st) {
                            case MORNING -> { morning++; wAcc.morning++; mAcc.morning++; yAcc.morning++; dayAcc.morningAssigned++; }
                            case GENERAL -> { general++; wAcc.general++; mAcc.general++; yAcc.general++; dayAcc.generalAssigned++; }
                            case EVENING -> { evening++; wAcc.evening++; mAcc.evening++; yAcc.evening++; dayAcc.eveningAssigned++; }
                            case NIGHT -> { night++; wAcc.night++; mAcc.night++; yAcc.night++; dayAcc.nightAssigned++; }
                            case OFF -> {}
                        }
                        wAcc.scheduledMinutes += durMins;
                        mAcc.scheduledMinutes += durMins;
                        yAcc.scheduledMinutes += durMins;
                    }

                    if (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY) {
                        weekendDuties++;
                    }
                    if (prevShiftTypeForChanges != null && prevShiftTypeForChanges != st) {
                        shiftChanges++;
                    }
                    prevShiftTypeForChanges = st;

                    String classification;
                    if (h != null) {
                        holidayWorked++;
                        wAcc.holidayWorked++;
                        mAcc.holidayWorked++;
                        yAcc.holidayWorked++;
                        dayAcc.holidayWorkedCount++;
                        classification = "HOLIDAY_WORKED";
                    } else if (a.getPreviousShiftType() == ShiftType.OFF) {
                        weeklyOffWorked++;
                        classification = "WEEKLY_OFF_WORKED";
                    } else {
                        classification = "WORKED";
                    }

                    if (h != null && offFlag) {
                        validationIssues.add(new DataValidationIssue(
                                "HOLIDAY_WEEKLY_OFF_OVERLAP",
                                "CRITICAL",
                                d,
                                emp.getEmployeeCode(),
                                fullName(emp),
                                "Holiday date " + d + " marked as Weekly OFF instead of Holiday."
                        ));
                    }

                    // Preference evaluation
                    String prefStatus = "N/A";
                    boolean unwanted = false;
                    if (hasPreferenceConstraints(pref)) {
                        if (pref.isShiftAvoidedOnDate(st, d) || pref.isDayPreferredOff(d.getDayOfWeek())) {
                            prefOpp++;
                            unwanted = true;
                            unwantedCount++;
                            prefStatus = "UNWANTED";
                        } else if (pref.preferredShifts() != null && !pref.preferredShifts().isEmpty()) {
                            prefOpp++;
                            if (pref.isShiftPreferred(st)) {
                                prefSat++;
                                prefStatus = "PREFERRED_MATCHED";
                            } else {
                                prefStatus = "ALTERNATE";
                            }
                        }
                    }

                    // Consecutive workdays + rest calculation
                    currentConsecutiveWork++;
                    maxConsecutiveWork = Math.max(maxConsecutiveWork, currentConsecutiveWork);

                    LocalDateTime currStartDt = resolveStartDateTime(a, shiftDefs);
                    LocalDateTime currEndDt = resolveEndDateTime(a, shiftDefs);
                    Double restHrs = null;
                    boolean meetsRest = true;
                    boolean nightNoOff = false;

                    if (prevWasWorked && prevShiftEndDt != null && currStartDt != null) {
                        long restMins = Duration.between(prevShiftEndDt, currStartDt).toMinutes();
                        restHrs = Math.round((restMins / 60.0) * 100.0) / 100.0;
                        minRestObserved = (minRestObserved == null) ? restHrs : Math.min(minRestObserved, restHrs);
                        if (restHrs < MIN_REQUIRED_REST_HOURS) {
                            meetsRest = false;
                            restViolations++;
                        }
                        if (prevWorkAssignment != null && prevWorkAssignment.getShift() != null
                                && prevWorkAssignment.getShift().getShiftType() == ShiftType.NIGHT
                                && st != ShiftType.NIGHT) {
                            nightNoOff = true;
                        }
                    }

                    if (!meetsRest || nightNoOff || currentConsecutiveWork > 6) {
                        restAnalysisRows.add(new RestAnalysisRow(
                                d,
                                emp.getId(),
                                emp.getEmployeeCode(),
                                fullName(emp),
                                prevWorkAssignment != null && prevWorkAssignment.getShift() != null ? prevWorkAssignment.getShift().getShiftType().name() : "NONE",
                                prevWorkAssignment != null ? prevWorkAssignment.resolveTimingDisplay() : "-",
                                st.name(),
                                a.resolveTimingDisplay(),
                                restHrs,
                                meetsRest,
                                currentConsecutiveWork,
                                nightNoOff,
                                (!meetsRest || nightNoOff) ? "VIOLATION" : "HIGH_CONSECUTIVE",
                                !meetsRest
                                        ? "Rest interval (" + restHrs + "h) below minimum " + (int) MIN_REQUIRED_REST_HOURS + "h requirement"
                                        : (nightNoOff ? "Worked shift immediately following Night shift without recovery off"
                                        : "Extended consecutive working streak (" + currentConsecutiveWork + " days)")
                        ));
                    } else if (restHrs != null && "REST_HOURS_REPORT".equals(category)) {
                        restAnalysisRows.add(new RestAnalysisRow(
                                d,
                                emp.getId(),
                                emp.getEmployeeCode(),
                                fullName(emp),
                                prevWorkAssignment.getShift().getShiftType().name(),
                                prevWorkAssignment.resolveTimingDisplay(),
                                st.name(),
                                a.resolveTimingDisplay(),
                                restHrs,
                                true,
                                currentConsecutiveWork,
                                false,
                                "COMPLIANT",
                                "Compliant >= 12h rest"
                        ));
                    }

                    if (matchesShiftFilter) {
                        double schedHrs = Math.round((durMins / 60.0) * 100.0) / 100.0;
                        String cycleStatus = (a.getCycle() != null && a.getCycle().getStatus() != null) ? a.getCycle().getStatus().name() : "UNLINKED";
                        shiftHistoryRows.add(new ShiftHistoryRow(
                                d,
                                d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                                emp.getId(),
                                emp.getEmployeeCode(),
                                fullName(emp),
                                emp.getDepartment(),
                                st.name(),
                                a.resolveTimingDisplay(),
                                schedHrs,
                                formatMinutes(durMins),
                                ATTENDANCE_NOT_RECORDED,
                                classification,
                                cycleStatus,
                                a.getCycle() != null ? a.getCycle().getId() : null,
                                a.getAssignmentSource(),
                                a.getOverrideReason() != null ? a.getOverrideReason() : (a.getAssignmentReason() != null ? a.getAssignmentReason() : "-"),
                                prefStatus,
                                unwanted
                        ));
                    }

                    prevWasWorked = true;
                    prevWorkAssignment = a;
                    prevShiftEndDt = currEndDt;
                } else {
                    currentConsecutiveWork = 0;
                    prevWasWorked = false;
                    prevShiftEndDt = null;
                    prevShiftTypeForChanges = null;

                    // Precedence when NOT worked: Holiday Off -> Approved Leave -> Weekly Off
                    if (h != null) {
                        holidayOffs++;
                        wAcc.holidayOffs++;
                        mAcc.holidayOffs++;
                        yAcc.holidayOffs++;
                        dayAcc.holidayOffCount++;
                        if (offFlag) {
                            validationIssues.add(new DataValidationIssue(
                                    "HOLIDAY_WEEKLY_OFF_OVERLAP",
                                    "WARNING",
                                    d,
                                    emp.getEmployeeCode(),
                                    fullName(emp),
                                    "Official holiday on " + d + " (" + h.getName() + ") also flagged weeklyOff=true; counted strictly as Holiday Off."
                            ));
                        }
                        if (filter.shiftType() == null) {
                            shiftHistoryRows.add(new ShiftHistoryRow(
                                    d,
                                    d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                                    emp.getId(),
                                    emp.getEmployeeCode(),
                                    fullName(emp),
                                    emp.getDepartment(),
                                    "HOLIDAY",
                                    "No working hours",
                                    0.0,
                                    "0h",
                                    ATTENDANCE_NOT_RECORDED,
                                    "HOLIDAY_OFF",
                                    a != null && a.getCycle() != null && a.getCycle().getStatus() != null ? a.getCycle().getStatus().name() : "-",
                                    a != null && a.getCycle() != null ? a.getCycle().getId() : null,
                                    "HOLIDAY_CALENDAR",
                                    h.getName(),
                                    "N/A",
                                    false
                            ));
                        }
                    } else if (isApprovedLeaveDate || leaveFlagOnAsg) {
                        approvedLeaveDates.add(d);
                        wAcc.approvedLeaveDays++;
                        mAcc.approvedLeaveDays++;
                        yAcc.approvedLeaveDays++;
                        dayAcc.approvedLeaveCount++;
                        if (filter.shiftType() == null) {
                            shiftHistoryRows.add(new ShiftHistoryRow(
                                    d,
                                    d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                                    emp.getId(),
                                    emp.getEmployeeCode(),
                                    fullName(emp),
                                    emp.getDepartment(),
                                    "LEAVE",
                                    "No working hours",
                                    0.0,
                                    "0h",
                                    ATTENDANCE_NOT_RECORDED,
                                    "APPROVED_LEAVE",
                                    a != null && a.getCycle() != null && a.getCycle().getStatus() != null ? a.getCycle().getStatus().name() : "-",
                                    a != null && a.getCycle() != null ? a.getCycle().getId() : null,
                                    "LEAVE",
                                    a != null && a.getAssignmentReason() != null ? a.getAssignmentReason() : "Approved Leave",
                                    "N/A",
                                    false
                            ));
                        }
                    } else if (offFlag) {
                        weeklyOffs++;
                        wAcc.weeklyOffs++;
                        mAcc.weeklyOffs++;
                        yAcc.weeklyOffs++;
                        dayAcc.weeklyOffCount++;
                        if (pref.hasPreferredOffDays()) {
                            prefOpp++;
                            if (pref.isDayPreferredOff(d.getDayOfWeek())) {
                                prefSat++;
                            }
                        }
                        if (filter.shiftType() == null) {
                            shiftHistoryRows.add(new ShiftHistoryRow(
                                    d,
                                    d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                                    emp.getId(),
                                    emp.getEmployeeCode(),
                                    fullName(emp),
                                    emp.getDepartment(),
                                    "OFF",
                                    "No working hours",
                                    0.0,
                                    "0h",
                                    ATTENDANCE_NOT_RECORDED,
                                    "WEEKLY_OFF",
                                    a.getCycle() != null && a.getCycle().getStatus() != null ? a.getCycle().getStatus().name() : "-",
                                    a.getCycle() != null ? a.getCycle().getId() : null,
                                    a.getAssignmentSource(),
                                    a.getAssignmentReason() != null ? a.getAssignmentReason() : "Weekly Off",
                                    "N/A",
                                    false
                            ));
                        }
                    } else if (a == null && emp.isActive() && emp.isEligibleForDate(d)) {
                        dayAcc.availableUnassignedCount++;
                    }
                }
            }

            double schedHoursDecimal = Math.round((scheduledMinutes / 60.0) * 100.0) / 100.0;
            double prefPct = prefOpp > 0 ? Math.round((prefSat * 100.0 / prefOpp) * 10.0) / 10.0 : 100.0;
            double workloadScore = Math.round(((totalShifts * 1.0) + (night * 2.5) + (evening * 1.5)
                    + (weekendDuties * 1.8) + (holidayWorked * 2.0)
                    + (Math.max(0, maxConsecutiveWork - 5) * 1.5) + (shiftChanges * 0.5)) * 10.0) / 10.0;
            totalWorkloadScoreSum += workloadScore;

            int approvedLeaveDaysCount = approvedLeaveDates.size();
            String contextNote = buildFairnessContextNote(emp, approvedLeaveDaysCount, pref, start, end);

            rawSummaries.add(new EmployeeSummaryRow(
                    emp.getId(),
                    emp.getEmployeeCode(),
                    fullName(emp),
                    emp.getEmail(),
                    emp.getContactNumber(),
                    emp.getJoiningDate(),
                    emp.getResignationDate(),
                    emp.getDepartment() != null ? emp.getDepartment() : "OPERATIONS",
                    emp.isActive() ? "ACTIVE" : "INACTIVE",
                    emp.isDevelopmentTeam(),
                    morning,
                    general,
                    evening,
                    night,
                    totalShifts,
                    scheduledMinutes,
                    schedHoursDecimal,
                    formatMinutes(scheduledMinutes),
                    ATTENDANCE_NOT_RECORDED,
                    ATTENDANCE_NOT_RECORDED,
                    weeklyOffs,
                    weeklyOffWorked,
                    holidayOffs,
                    holidayWorked,
                    totalLeaveApps,
                    approvedLeaveDaysCount,
                    pendingApps,
                    rejectedApps,
                    cancelledApps,
                    prefSat,
                    prefOpp,
                    prefPct,
                    unwantedCount,
                    maxConsecutiveWork,
                    restViolations,
                    minRestObserved,
                    workloadScore,
                    "PENDING_BAND",
                    contextNote
            ));
        }

        // Compute fairness band relative to team average (transparency without punitive labels)
        double avgScore = rawSummaries.isEmpty() ? 0.0 : (totalWorkloadScoreSum / rawSummaries.size());
        List<EmployeeSummaryRow> finalSummaries = new ArrayList<>(rawSummaries.size());
        for (EmployeeSummaryRow s : rawSummaries) {
            String band;
            if (avgScore <= 0.1) {
                band = "NO_DUTY_DATA";
            } else if (s.workloadScore() > avgScore * 1.25) {
                band = "ABOVE_AVERAGE_LOAD";
            } else if (s.workloadScore() < avgScore * 0.70) {
                band = "BELOW_AVERAGE_LOAD";
            } else {
                band = "BALANCED";
            }
            finalSummaries.add(new EmployeeSummaryRow(
                    s.employeeId(), s.employeeCode(), s.employeeName(), s.email(), s.mobileNumber(),
                    s.joiningDate(), s.resignationDate(), s.department(), s.employmentStatus(), s.developmentTeam(),
                    s.morningShifts(), s.generalShifts(), s.eveningShifts(), s.nightShifts(), s.totalShifts(),
                    s.scheduledMinutes(), s.scheduledHours(), s.scheduledHoursDisplay(), s.actualHoursDisplay(), s.varianceDisplay(),
                    s.weeklyOffs(), s.weeklyOffWorked(), s.holidayOffs(), s.holidayWorked(),
                    s.totalLeaveApplications(), s.approvedLeaveDays(), s.pendingLeaveApplications(), s.rejectedLeaveApplications(), s.cancelledLeaveApplications(),
                    s.preferenceSatisfiedCount(), s.preferenceTotalOpportunities(), s.preferenceSatisfactionPct(), s.unwantedShiftCount(),
                    s.maxConsecutiveWorkDays(), s.restViolationsCount(), s.minRestHoursObserved(),
                    s.workloadScore(), band, s.fairnessContextNote()
            ));
        }

        // Roster History rows from Overrides + Versions + Modified Assignments
        List<RosterHistoryRow> rosterHistoryRows = collectRosterHistory(start, end, targetEmpIds, effectiveAsgByEmpDate);

        // Combine period breakdowns (weekly, monthly, yearly)
        List<PeriodBreakdownRow> periodBreakdowns = new ArrayList<>();
        weeklyAcc.values().forEach(acc -> periodBreakdowns.add(acc.toRow()));
        monthlyAcc.values().forEach(acc -> periodBreakdowns.add(acc.toRow()));
        yearlyAcc.values().forEach(acc -> periodBreakdowns.add(acc.toRow()));

        List<DailyWorkforceImpactRow> dailyImpactRows = dailyImpactMap.values().stream()
                .map(DailyAcc::toRow)
                .toList();

        // Aggregate totals safely
        long grandSchedMins = finalSummaries.stream().mapToLong(EmployeeSummaryRow::scheduledMinutes).sum();
        int grandShifts = finalSummaries.stream().mapToInt(EmployeeSummaryRow::totalShifts).sum();
        int grandOffs = finalSummaries.stream().mapToInt(EmployeeSummaryRow::weeklyOffs).sum();
        int grandHolidayOff = finalSummaries.stream().mapToInt(EmployeeSummaryRow::holidayOffs).sum();
        int grandHolidayWorked = finalSummaries.stream().mapToInt(EmployeeSummaryRow::holidayWorked).sum();
        int grandApprovedLeave = finalSummaries.stream().mapToInt(EmployeeSummaryRow::approvedLeaveDays).sum();
        int grandRestViolations = finalSummaries.stream().mapToInt(EmployeeSummaryRow::restViolationsCount).sum();

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("employeesCount", finalSummaries.size());
        totals.put("totalShifts", grandShifts);
        totals.put("scheduledMinutes", grandSchedMins);
        totals.put("scheduledHours", Math.round((grandSchedMins / 60.0) * 100.0) / 100.0);
        totals.put("scheduledHoursDisplay", formatMinutes(grandSchedMins));
        totals.put("actualHoursDisplay", ATTENDANCE_NOT_RECORDED);
        totals.put("varianceDisplay", ATTENDANCE_NOT_RECORDED);
        totals.put("weeklyOffs", grandOffs);
        totals.put("holidayOffs", grandHolidayOff);
        totals.put("holidayWorked", grandHolidayWorked);
        totals.put("approvedLeaveDays", grandApprovedLeave);
        totals.put("restViolationsCount", grandRestViolations);
        totals.put("averageWorkloadScore", Math.round(avgScore * 10.0) / 10.0);
        totals.put("validationIssuesCount", validationIssues.size());

        return new EmployeeReportBundle(
                period,
                category,
                false,
                "Actual attendance / check-in / check-out source is not configured in WRMS; Actual Working Hours is reported as 'Not Recorded' and kept strictly separate from Scheduled Working Hours.",
                totals,
                availableDepartments,
                finalSummaries,
                periodBreakdowns,
                shiftHistoryRows,
                leaveHistoryRows,
                rosterHistoryRows,
                restAnalysisRows,
                dailyImpactRows,
                validationIssues
        );
    }

    public List<ExportCenterService.ExportPreviewSheet> buildExportSheets(ReportFilter filter) {
        EmployeeReportBundle bundle = generateReportBundle(filter);
        String cat = bundle.category();
        List<ExportCenterService.ExportPreviewSheet> sheets = new ArrayList<>();

        switch (cat) {
            case "EMPLOYEE_PROFILE" -> sheets.add(buildProfileSheet(bundle));
            case "SHIFT_HISTORY" -> sheets.add(buildShiftHistorySheet(bundle));
            case "SCHEDULED_HOURS", "SCHEDULED_HOURS_REPORT" -> {
                sheets.add(buildHoursSummarySheet(bundle));
                sheets.add(buildPeriodBreakdownSheet(bundle));
            }
            case "ACTUAL_HOURS", "ATTENDANCE" -> sheets.add(buildActualHoursSheet(bundle));
            case "SCHEDULED_VS_ACTUAL" -> {
                sheets.add(buildHoursSummarySheet(bundle));
                sheets.add(buildShiftHistorySheet(bundle));
            }
            case "WEEKLY_OFF" -> sheets.add(buildFilteredClassificationSheet(bundle, "Weekly Off History", Set.of("WEEKLY_OFF", "WEEKLY_OFF_WORKED")));
            case "HOLIDAY" -> sheets.add(buildFilteredClassificationSheet(bundle, "Holiday History", Set.of("HOLIDAY_OFF", "HOLIDAY_WORKED")));
            case "LEAVE_HISTORY" -> sheets.add(buildLeaveHistorySheet(bundle));
            case "ROSTER_HISTORY" -> sheets.add(buildRosterHistorySheet(bundle));
            case "WORKLOAD_FAIRNESS" -> sheets.add(buildWorkloadFairnessSheet(bundle));
            case "REST_HOURS_CONSECUTIVE", "REST_HOURS_REPORT" -> sheets.add(buildRestAnalysisSheet(bundle));
            case "LEAVE_HOLIDAY_WORKFORCE_IMPACT", "LEAVE_HOLIDAY_IMPACT" -> sheets.add(buildDailyImpactSheet(bundle));
            case "MONTHLY_EMPLOYEE_SUMMARY" -> {
                sheets.add(buildSummarySheet(bundle));
                sheets.add(buildPeriodBreakdownSheet(bundle));
            }
            default -> {
                // COMPLETE_EMPLOYEE_REPORT or ALL_EMPLOYEES_CONSOLIDATED
                sheets.add(buildSummarySheet(bundle));
                sheets.add(buildPeriodBreakdownSheet(bundle));
                sheets.add(buildWorkloadFairnessSheet(bundle));
                sheets.add(buildShiftHistorySheet(bundle));
                sheets.add(buildRestAnalysisSheet(bundle));
                sheets.add(buildLeaveHistorySheet(bundle));
                sheets.add(buildDailyImpactSheet(bundle));
                sheets.add(buildRosterHistorySheet(bundle));
                if (!bundle.dataValidationIssues().isEmpty()) {
                    sheets.add(buildValidationSheet(bundle));
                }
            }
        }
        return sheets;
    }

    private ExportCenterService.ExportPreviewSheet buildProfileSheet(EmployeeReportBundle b) {
        List<String> headers = List.of("Emp Code", "Name", "Department", "Status", "Email", "Mobile", "Joining Date", "Resignation Date", "Dev Team");
        List<List<String>> rows = b.employeeSummaries().stream().map(e -> List.of(
                safe(e.employeeCode()), safe(e.employeeName()), safe(e.department()), safe(e.employmentStatus()),
                safe(e.email()), safe(e.mobileNumber()),
                e.joiningDate() != null ? e.joiningDate().toString() : "-",
                e.resignationDate() != null ? e.resignationDate().toString() : "-",
                e.developmentTeam() ? "YES" : "NO"
        )).toList();
        return new ExportCenterService.ExportPreviewSheet("Employee Profile", headers, rows);
    }

    private ExportCenterService.ExportPreviewSheet buildSummarySheet(EmployeeReportBundle b) {
        List<String> headers = List.of(
                "Code", "Employee Name", "Department", "Morning", "General", "Evening", "Night",
                "Total Shifts", "Scheduled Hours", "Actual Hours", "Difference", "Weekly Offs",
                "Holiday Offs", "Holiday Worked", "Approved Leaves", "Pending Leaves",
                "Pref Match %", "Max Consec Days", "Rest Violations", "Fairness Band"
        );
        List<List<String>> rows = b.employeeSummaries().stream().map(e -> List.of(
                safe(e.employeeCode()), safe(e.employeeName()), safe(e.department()),
                String.valueOf(e.morningShifts()), String.valueOf(e.generalShifts()),
                String.valueOf(e.eveningShifts()), String.valueOf(e.nightShifts()),
                String.valueOf(e.totalShifts()), e.scheduledHoursDisplay(), e.actualHoursDisplay(),
                e.varianceDisplay(), String.valueOf(e.weeklyOffs()),
                String.valueOf(e.holidayOffs()), String.valueOf(e.holidayWorked()),
                String.valueOf(e.approvedLeaveDays()), String.valueOf(e.pendingLeaveApplications()),
                e.preferenceSatisfactionPct() + "%", String.valueOf(e.maxConsecutiveWorkDays()),
                String.valueOf(e.restViolationsCount()), e.fairnessBand()
        )).toList();
        return new ExportCenterService.ExportPreviewSheet("Employee Summary", headers, rows);
    }

    private ExportCenterService.ExportPreviewSheet buildHoursSummarySheet(EmployeeReportBundle b) {
        List<String> headers = List.of("Code", "Employee Name", "Total Shifts", "Scheduled Minutes", "Scheduled Hours", "Actual Working Hours", "Scheduled vs Actual Variance");
        List<List<String>> rows = b.employeeSummaries().stream().map(e -> List.of(
                safe(e.employeeCode()), safe(e.employeeName()), String.valueOf(e.totalShifts()),
                String.valueOf(e.scheduledMinutes()), e.scheduledHoursDisplay(),
                e.actualHoursDisplay(), e.varianceDisplay()
        )).toList();
        return new ExportCenterService.ExportPreviewSheet("Scheduled vs Actual Hours", headers, rows);
    }

    private ExportCenterService.ExportPreviewSheet buildActualHoursSheet(EmployeeReportBundle b) {
        List<String> headers = List.of("Code", "Employee Name", "Attendance Source", "Actual Working Hours", "Present Days", "Absent Days", "Note");
        List<List<String>> rows = b.employeeSummaries().stream().map(e -> List.of(
                safe(e.employeeCode()), safe(e.employeeName()), "Not Configured",
                ATTENDANCE_NOT_RECORDED, ATTENDANCE_NOT_RECORDED, ATTENDANCE_NOT_RECORDED,
                "Actual hours are never fabricated when attendance source is absent"
        )).toList();
        return new ExportCenterService.ExportPreviewSheet("Actual Hours & Attendance", headers, rows);
    }

    private ExportCenterService.ExportPreviewSheet buildPeriodBreakdownSheet(EmployeeReportBundle b) {
        List<String> headers = List.of("Granularity", "Period", "Date Range", "Morning", "General", "Evening", "Night", "Total Shifts", "Scheduled Hours", "Actual Hours", "Weekly Offs", "Holiday Offs", "Holiday Worked", "Approved Leaves");
        List<List<String>> rows = b.periodBreakdowns().stream().map(p -> List.of(
                p.granularity(), p.periodKey(), p.dateRange(),
                String.valueOf(p.morningShifts()), String.valueOf(p.generalShifts()),
                String.valueOf(p.eveningShifts()), String.valueOf(p.nightShifts()),
                String.valueOf(p.totalShifts()), p.scheduledHoursDisplay(), p.actualHoursDisplay(),
                String.valueOf(p.weeklyOffs()), String.valueOf(p.holidayOffs()),
                String.valueOf(p.holidayWorked()), String.valueOf(p.approvedLeaveDays())
        )).toList();
        return new ExportCenterService.ExportPreviewSheet("Period Breakdown", headers, rows);
    }

    private ExportCenterService.ExportPreviewSheet buildShiftHistorySheet(EmployeeReportBundle b) {
        List<String> headers = List.of("Date", "Day", "Code", "Employee Name", "Shift", "Timing", "Scheduled Hrs", "Actual Hrs", "Classification", "Cycle Status", "Source", "Preference", "Reason");
        List<List<String>> rows = b.shiftHistoryRows().stream().map(r -> List.of(
                r.date().toString(), r.dayOfWeek(), safe(r.employeeCode()), safe(r.employeeName()),
                r.shiftType(), r.timingDisplay(), r.scheduledHoursDisplay(), r.actualHoursStatus(),
                r.classification(), r.cycleStatus(), safe(r.source()), safe(r.preferenceStatus()), safe(r.reason())
        )).toList();
        return new ExportCenterService.ExportPreviewSheet("Shift History", headers, rows);
    }

    private ExportCenterService.ExportPreviewSheet buildFilteredClassificationSheet(EmployeeReportBundle b, String name, Set<String> classes) {
        List<String> headers = List.of("Date", "Day", "Code", "Employee Name", "Classification", "Shift / Note", "Cycle Status");
        List<List<String>> rows = b.shiftHistoryRows().stream()
                .filter(r -> classes.contains(r.classification()))
                .map(r -> List.of(
                        r.date().toString(), r.dayOfWeek(), safe(r.employeeCode()), safe(r.employeeName()),
                        r.classification(), safe(r.reason()), r.cycleStatus()
                )).toList();
        return new ExportCenterService.ExportPreviewSheet(name, headers, rows);
    }

    private ExportCenterService.ExportPreviewSheet buildLeaveHistorySheet(EmployeeReportBundle b) {
        List<String> headers = List.of("Leave ID", "Code", "Employee Name", "Start Date", "End Date", "Days", "Status", "Type", "Reason", "Admin Remarks", "Requested At", "Reviewed At");
        List<List<String>> rows = b.leaveHistoryRows().stream().map(l -> List.of(
                String.valueOf(l.leaveId()), safe(l.employeeCode()), safe(l.employeeName()),
                l.startDate().toString(), l.endDate().toString(), String.valueOf(l.daysCount()),
                l.status(), l.requestType(), safe(l.reason()), safe(l.adminRemarks()), l.requestedAt(), l.reviewedAt()
        )).toList();
        return new ExportCenterService.ExportPreviewSheet("Leave History", headers, rows);
    }

    private ExportCenterService.ExportPreviewSheet buildRosterHistorySheet(EmployeeReportBundle b) {
        List<String> headers = List.of("Date", "Code", "Employee Name", "Cycle ID", "Version", "Published At", "Original Shift", "Revised Shift", "Change Reason", "Changed At", "Source");
        List<List<String>> rows = b.rosterHistoryRows().stream().map(r -> List.of(
                r.rosterDate() != null ? r.rosterDate().toString() : "-",
                safe(r.employeeCode()), safe(r.employeeName()),
                r.cycleId() != null ? String.valueOf(r.cycleId()) : "-",
                safe(r.versionLabel()), safe(r.publishedAt()), safe(r.originalShift()),
                safe(r.revisedShift()), safe(r.changeReason()), safe(r.changedAt()), safe(r.source())
        )).toList();
        return new ExportCenterService.ExportPreviewSheet("Roster History", headers, rows);
    }

    private ExportCenterService.ExportPreviewSheet buildWorkloadFairnessSheet(EmployeeReportBundle b) {
        List<String> headers = List.of("Code", "Employee Name", "Total Shifts", "Morning", "General", "Evening", "Night", "Scheduled Hours", "Actual Hours", "Weekly Offs", "Holiday Worked", "Max Consec Days", "Workload Score", "Distribution Band", "Availability Context");
        List<List<String>> rows = b.employeeSummaries().stream().map(e -> List.of(
                safe(e.employeeCode()), safe(e.employeeName()), String.valueOf(e.totalShifts()),
                String.valueOf(e.morningShifts()), String.valueOf(e.generalShifts()),
                String.valueOf(e.eveningShifts()), String.valueOf(e.nightShifts()),
                e.scheduledHoursDisplay(), e.actualHoursDisplay(),
                String.valueOf(e.weeklyOffs()), String.valueOf(e.holidayWorked()),
                String.valueOf(e.maxConsecutiveWorkDays()), String.valueOf(e.workloadScore()),
                e.fairnessBand(), e.fairnessContextNote()
        )).toList();
        return new ExportCenterService.ExportPreviewSheet("Workload Fairness", headers, rows);
    }

    private ExportCenterService.ExportPreviewSheet buildRestAnalysisSheet(EmployeeReportBundle b) {
        List<String> headers = List.of("Date", "Code", "Employee Name", "Prev Shift", "Current Shift", "Rest Hours", "Meets 12h", "Consecutive Days", "Status", "Detail");
        List<List<String>> rows = b.restAnalysisRows().stream().map(r -> List.of(
                r.date().toString(), safe(r.employeeCode()), safe(r.employeeName()),
                r.previousShift(), r.currentShift(),
                r.restHours() != null ? (r.restHours() + "h") : "-",
                r.meetsMinimumRest() ? "YES" : "NO",
                String.valueOf(r.consecutiveWorkDays()), r.statusLabel(), safe(r.detail())
        )).toList();
        return new ExportCenterService.ExportPreviewSheet("Rest & Consecutive Days", headers, rows);
    }

    private ExportCenterService.ExportPreviewSheet buildDailyImpactSheet(EmployeeReportBundle b) {
        List<String> headers = List.of("Date", "Day", "Holiday", "Approved Leave", "Pending Leave", "Weekly Off", "Holiday Off", "Holiday Worked", "Morning", "General", "Evening", "Night", "Available/Unassigned", "Active Staff", "Status");
        List<List<String>> rows = b.dailyWorkforceImpactRows().stream().map(d -> List.of(
                d.date().toString(), d.dayOfWeek(), safe(d.holidayName()),
                String.valueOf(d.approvedLeaveCount()), String.valueOf(d.pendingLeaveCount()),
                String.valueOf(d.weeklyOffCount()), String.valueOf(d.holidayOffCount()),
                String.valueOf(d.holidayWorkedCount()), String.valueOf(d.morningAssigned()),
                String.valueOf(d.generalAssigned()), String.valueOf(d.eveningAssigned()),
                String.valueOf(d.nightAssigned()), String.valueOf(d.availableUnassignedCount()),
                String.valueOf(d.totalActiveStaff()), d.staffingStatus()
        )).toList();
        return new ExportCenterService.ExportPreviewSheet("Leave & Holiday Impact", headers, rows);
    }

    private ExportCenterService.ExportPreviewSheet buildValidationSheet(EmployeeReportBundle b) {
        List<String> headers = List.of("Category", "Severity", "Date", "Code", "Employee Name", "Description");
        List<List<String>> rows = b.dataValidationIssues().stream().map(v -> List.of(
                v.category(), v.severity(), v.date() != null ? v.date().toString() : "-",
                safe(v.employeeCode()), safe(v.employeeName()), safe(v.description())
        )).toList();
        return new ExportCenterService.ExportPreviewSheet("Data Validation", headers, rows);
    }

    private List<RosterHistoryRow> collectRosterHistory(
            LocalDate start, LocalDate end, Set<Long> targetEmpIds,
            Map<Long, Map<LocalDate, RosterAssignment>> effectiveCells) {
        List<RosterHistoryRow> rows = new ArrayList<>();
        Map<Long, String> cyclePubCache = new HashMap<>();
        Map<Long, Integer> cycleVersionCache = new HashMap<>();

        if (overrideRepository != null) {
            try {
                List<RosterOverride> overrides = overrideRepository.findByDateRange(start, end);
                for (RosterOverride ov : overrides) {
                    RosterAssignment a = ov.getAssignment();
                    if (a == null || a.getEmployee() == null || !targetEmpIds.contains(a.getEmployee().getId())) continue;
                    RosterCycle c = a.getCycle();
                    Long cid = c != null ? c.getId() : null;
                    rows.add(new RosterHistoryRow(
                            a.getRosterDate(),
                            a.getEmployee().getId(),
                            a.getEmployee().getEmployeeCode(),
                            fullName(a.getEmployee()),
                            cid,
                            cid != null ? resolveVersionLabel(cid, cycleVersionCache) : "-",
                            c != null && c.getPublishedAt() != null ? c.getPublishedAt().format(TS_FMT) : "-",
                            ov.getPreviousShiftType() != null ? ov.getPreviousShiftType().name() : "-",
                            ov.isWeeklyOff() ? "OFF" : (ov.getNewShiftType() != null ? ov.getNewShiftType().name() : "-"),
                            ov.getReason() != null ? ov.getReason() : "-",
                            ov.getCreatedAt() != null ? ov.getCreatedAt().format(TS_FMT) : "-",
                            "ADMIN_OVERRIDE"
                    ));
                }
            } catch (Exception ignored) {}
        }

        // Also include assignments with previousShiftType recorded outside RosterOverride rows
        Set<String> seenKeys = rows.stream()
                .map(r -> r.employeeId() + "_" + r.rosterDate())
                .collect(Collectors.toSet());
        for (Map.Entry<Long, Map<LocalDate, RosterAssignment>> entry : effectiveCells.entrySet()) {
            for (RosterAssignment a : entry.getValue().values()) {
                if (a.getPreviousShiftType() == null && !a.isOverridden()) continue;
                String key = entry.getKey() + "_" + a.getRosterDate();
                if (seenKeys.contains(key)) continue;
                RosterCycle c = a.getCycle();
                Long cid = c != null ? c.getId() : null;
                rows.add(new RosterHistoryRow(
                        a.getRosterDate(),
                        a.getEmployee().getId(),
                        a.getEmployee().getEmployeeCode(),
                        fullName(a.getEmployee()),
                        cid,
                        cid != null ? resolveVersionLabel(cid, cycleVersionCache) : "-",
                        c != null && c.getPublishedAt() != null ? c.getPublishedAt().format(TS_FMT) : "-",
                        a.getPreviousShiftType() != null ? a.getPreviousShiftType().name() : "-",
                        a.isOnLeave() ? "LEAVE" : (a.isWeeklyOff() ? "OFF" : (a.getShift() != null ? a.getShift().getShiftType().name() : "-")),
                        a.getOverrideReason() != null ? a.getOverrideReason() : (a.getAssignmentReason() != null ? a.getAssignmentReason() : "-"),
                        a.getOverrideCreatedAt() != null ? a.getOverrideCreatedAt().format(TS_FMT) : "-",
                        a.getAssignmentSource()
                ));
            }
        }
        rows.sort(Comparator.comparing(RosterHistoryRow::rosterDate, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(RosterHistoryRow::employeeCode, Comparator.nullsLast(Comparator.naturalOrder())));
        return rows;
    }

    private String resolveVersionLabel(Long cycleId, Map<Long, Integer> cache) {
        if (versionRepository == null || cycleId == null) return "v1";
        int count = cache.computeIfAbsent(cycleId, id -> Math.max(1, versionRepository.countByCycleId(id)));
        return "v" + count;
    }

    private Map<Long, ApplicablePreference> loadLatestPreferences(List<Employee> employees) {
        if (preferenceRepository == null) return Map.of();
        Map<Long, ApplicablePreference> map = new HashMap<>();
        for (Employee e : employees) {
            try {
                Optional<EmployeePreference> opt = preferenceRepository.findTopByEmployeeIdAndStatusOrderByCreatedAtDesc(e.getId(), PreferenceStatus.APPROVED);
                if (opt.isPresent()) {
                    EmployeePreference p = opt.get();
                    map.put(e.getId(), new ApplicablePreference(
                            p.getId(),
                            e.getId(),
                            parseShiftSet(p.getPreferredShiftTypes()),
                            parseShiftSet(p.getAvoidShiftTypes()),
                            parseDaySet(p.getPreferredOffDays()),
                            parseDaySet(p.getPreferredWorkingDays()),
                            p.getTemporaryRestrictions(),
                            p.getStatus() == PreferenceStatus.APPROVED
                    ));
                }
            } catch (Exception ignored) {}
        }
        return map;
    }

    private boolean hasPreferenceConstraints(ApplicablePreference pref) {
        if (pref == null) return false;
        return (pref.preferredShifts() != null && !pref.preferredShifts().isEmpty())
                || (pref.avoidShifts() != null && !pref.avoidShifts().isEmpty())
                || (pref.preferredOffDays() != null && !pref.preferredOffDays().isEmpty())
                || (pref.preferredWorkingDays() != null && !pref.preferredWorkingDays().isEmpty());
    }

    private Set<ShiftType> parseShiftSet(String csv) {
        if (csv == null || csv.isBlank()) return Collections.emptySet();
        Set<ShiftType> set = EnumSet.noneOf(ShiftType.class);
        for (String tok : csv.split(",")) {
            try {
                String t = tok.trim().toUpperCase(Locale.ROOT);
                if (!t.isEmpty()) set.add(ShiftType.valueOf(t));
            } catch (Exception ignored) {}
        }
        return set;
    }

    private Set<DayOfWeek> parseDaySet(String csv) {
        if (csv == null || csv.isBlank()) return Collections.emptySet();
        Set<DayOfWeek> set = EnumSet.noneOf(DayOfWeek.class);
        for (String tok : csv.split(",")) {
            try {
                String t = tok.trim().toUpperCase(Locale.ROOT);
                if (!t.isEmpty()) set.add(DayOfWeek.valueOf(t));
            } catch (Exception ignored) {}
        }
        return set;
    }

    private int cyclePriority(RosterCycle c) {
        if (c == null || c.getStatus() == null) return 1;
        return switch (c.getStatus()) {
            case LOCKED, FINAL, PUBLISHED -> 5;
            case ACTIVE, COMPLETED -> 4;
            case GENERATED, TENTATIVE, SELECTED -> 3;
            case DRAFT -> 2;
            case ARCHIVED -> 1;
            case CANDIDATE -> 0;
        };
    }

    private boolean isWorkingAssignment(RosterAssignment a) {
        return a != null && !a.isWeeklyOff() && !a.isOnLeave()
                && a.getShift() != null && a.getShift().getShiftType() != ShiftType.OFF;
    }

    private long resolveScheduledMinutes(RosterAssignment a, Map<ShiftType, Shift> shiftDefs) {
        if (!isWorkingAssignment(a)) return 0L;
        ShiftType st = a.getShift().getShiftType();
        LocalTime s = a.resolveEffectiveStartTime();
        LocalTime e = a.resolveEffectiveEndTime();
        boolean ovn = a.resolveEffectiveOvernight();
        if ((s == null || e == null) && shiftDefs.containsKey(st)) {
            Shift def = shiftDefs.get(st);
            s = def.getStartTime();
            e = def.getEndTime();
            ovn = def.isEffectiveOvernight();
        }
        return Shift.computeDurationMinutes(st, s, e, ovn);
    }

    private LocalDateTime resolveStartDateTime(RosterAssignment a, Map<ShiftType, Shift> shiftDefs) {
        if (a == null || a.getRosterDate() == null || !isWorkingAssignment(a)) return null;
        ShiftType st = a.getShift().getShiftType();
        LocalTime s = a.resolveEffectiveStartTime();
        if (s == null && shiftDefs.containsKey(st)) s = shiftDefs.get(st).getStartTime();
        if (s == null) return null;
        return LocalDateTime.of(a.getRosterDate(), s);
    }

    private LocalDateTime resolveEndDateTime(RosterAssignment a, Map<ShiftType, Shift> shiftDefs) {
        if (a == null || a.getRosterDate() == null || !isWorkingAssignment(a)) return null;
        ShiftType st = a.getShift().getShiftType();
        LocalTime s = a.resolveEffectiveStartTime();
        LocalTime e = a.resolveEffectiveEndTime();
        boolean ovn = a.resolveEffectiveOvernight();
        if ((s == null || e == null) && shiftDefs.containsKey(st)) {
            Shift def = shiftDefs.get(st);
            if (s == null) s = def.getStartTime();
            if (e == null) e = def.getEndTime();
            ovn = ovn || def.isEffectiveOvernight();
        }
        if (s == null || e == null) return null;
        LocalDate endDate = (ovn || !e.isAfter(s)) ? a.getRosterDate().plusDays(1) : a.getRosterDate();
        return LocalDateTime.of(endDate, e);
    }

    private String buildFairnessContextNote(Employee emp, int approvedLeaveDays, ApplicablePreference pref, LocalDate start, LocalDate end) {
        List<String> notes = new ArrayList<>();
        if (approvedLeaveDays > 0) notes.add(approvedLeaveDays + "d approved leave");
        if (emp.isDevelopmentTeam()) notes.add("Dev Team");
        if (emp.getJoiningDate() != null && emp.getJoiningDate().isAfter(start)) notes.add("Joined " + emp.getJoiningDate());
        if (emp.getResignationDate() != null && !emp.getResignationDate().isAfter(end)) notes.add("Resigning " + emp.getResignationDate());
        if (hasPreferenceConstraints(pref)) notes.add("Has shift preferences");
        return notes.isEmpty() ? "Full period availability" : String.join(" • ", notes);
    }

    public static String formatMinutes(long mins) {
        if (mins <= 0) return "0h";
        long h = mins / 60;
        long m = mins % 60;
        return m == 0 ? (h + "h") : (h + "h " + m + "m");
    }

    private static String fullName(Employee emp) {
        if (emp == null) return "Employee";
        String first = emp.getFirstName() != null ? emp.getFirstName().trim() : "";
        String last = emp.getLastName() != null ? emp.getLastName().trim() : "";
        return (first + " " + last).trim();
    }

    private static String safe(String s) {
        return (s == null || s.isBlank()) ? "-" : s;
    }

    private static String formatWeekKey(LocalDate d) {
        WeekFields wf = WeekFields.ISO;
        return d.get(wf.weekBasedYear()) + "-W" + String.format("%02d", d.get(wf.weekOfWeekBasedYear()));
    }

    private static String formatWeekRangeLabel(LocalDate d) {
        LocalDate mon = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        return mon + " to " + mon.plusDays(6);
    }

    private static final class PeriodAcc {
        final String granularity;
        final String periodKey;
        final String dateRange;
        int morning, general, evening, night;
        long scheduledMinutes;
        int weeklyOffs, holidayOffs, holidayWorked, approvedLeaveDays;

        PeriodAcc(String granularity, String periodKey, String dateRange) {
            this.granularity = granularity;
            this.periodKey = periodKey;
            this.dateRange = dateRange;
        }

        PeriodBreakdownRow toRow() {
            int tot = morning + general + evening + night;
            return new PeriodBreakdownRow(
                    granularity, periodKey, dateRange,
                    morning, general, evening, night, tot,
                    Math.round((scheduledMinutes / 60.0) * 100.0) / 100.0,
                    formatMinutes(scheduledMinutes),
                    ATTENDANCE_NOT_RECORDED,
                    weeklyOffs, holidayOffs, holidayWorked, approvedLeaveDays
            );
        }
    }

    private static final class DailyAcc {
        final LocalDate date;
        final Holiday holiday;
        int approvedLeaveCount, pendingLeaveCount, weeklyOffCount, holidayOffCount, holidayWorkedCount;
        int morningAssigned, generalAssigned, eveningAssigned, nightAssigned, availableUnassignedCount, totalActiveStaff;

        DailyAcc(LocalDate date, Holiday holiday) {
            this.date = date;
            this.holiday = holiday;
        }

        DailyWorkforceImpactRow toRow() {
            int working = morningAssigned + generalAssigned + eveningAssigned + nightAssigned;
            String status;
            if (working == 0 && holiday != null) {
                status = "HOLIDAY";
            } else if (working > 0 && (morningAssigned == 0 || eveningAssigned == 0 || nightAssigned == 0)) {
                status = "CHECK_SHIFT_COVERAGE";
            } else {
                status = working > 0 ? "STAFFED" : "UNSCHEDULED";
            }
            return new DailyWorkforceImpactRow(
                    date,
                    date.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                    holiday != null ? holiday.getName() : "-",
                    approvedLeaveCount,
                    pendingLeaveCount,
                    weeklyOffCount,
                    holidayOffCount,
                    holidayWorkedCount,
                    morningAssigned,
                    generalAssigned,
                    eveningAssigned,
                    nightAssigned,
                    availableUnassignedCount,
                    totalActiveStaff,
                    status
            );
        }
    }
}
