package com.weeklyroster.service;

import com.weeklyroster.dto.ApplicablePreference;
import com.weeklyroster.dto.response.ConflictItem;
import com.weeklyroster.dto.response.CoverageReportResponse;
import com.weeklyroster.dto.response.DailyCoverageReport;
import com.weeklyroster.dto.response.DutySummaryDto;
import com.weeklyroster.dto.response.EmployeeWorkloadMetric;
import com.weeklyroster.dto.response.ShiftCoverageSummary;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.Gender;
import com.weeklyroster.entity.RosterAssignment;
import com.weeklyroster.entity.RosterCycle;
import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.service.RosterService.FinalValidationResult;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Pure stateless roster validation, coverage reporting, and duty display helper extracted from
 * {@link RosterService}. Holds no Spring state and no repository dependencies; callers supply
 * read-only maps, holiday sets, and lazy lookup callbacks explicitly.
 */
public final class RosterValidationAndReportingHelper {

    private static final Logger log = LoggerFactory.getLogger(RosterValidationAndReportingHelper.class);

    private RosterValidationAndReportingHelper() {
    }

    public static void validateGeneratedRoster(
            RosterCycle cycle,
            List<RosterAssignment> assignments,
            Map<ShiftType, Shift> shifts,
            int maxNightsAllowed,
            Map<Long, ApplicablePreference> preferencesMap,
            BiFunction<Long, LocalDate, List<RosterAssignment>> workedBeforeLookup) {
        Map<Long, List<RosterAssignment>> empAssignments = new HashMap<>();
        for (RosterAssignment a : assignments) {
            empAssignments.computeIfAbsent(a.getEmployee().getId(), k -> new ArrayList<>()).add(a);
        }

        long activeMaleCount = empAssignments.values().stream()
                .map(l -> l.isEmpty() ? null : l.get(0).getEmployee())
                .filter(e -> e != null)
                .filter(e -> e.getGender() == Gender.MALE && e.isActive())
                .count();

        for (Map.Entry<Long, List<RosterAssignment>> entry : empAssignments.entrySet()) {
            List<RosterAssignment> list = entry.getValue();
            list.sort(Comparator.comparing(RosterAssignment::getRosterDate));
            Long empId = entry.getKey();
            ApplicablePreference pref = preferencesMap != null
                    ? preferencesMap.getOrDefault(empId, ApplicablePreference.none(empId))
                    : ApplicablePreference.none(empId);

            int nightCount = 0;
            int offCount = 0;
            int leaveCount = 0;
            RosterAssignment prevWorking = null;

            if (!list.isEmpty() && workedBeforeLookup != null) {
                LocalDate firstDate = list.get(0).getRosterDate();
                List<RosterAssignment> before = workedBeforeLookup.apply(entry.getKey(), firstDate);
                if (before != null && !before.isEmpty()) {
                    prevWorking = before.get(0);
                }
            }

            for (RosterAssignment curr : list) {
                Employee emp = curr.getEmployee();

                if (curr.isWeeklyOff()) offCount++;
                if (curr.isOnLeave()) leaveCount++;

                // Gender Constraint
                if (emp.getGender() == Gender.FEMALE) {
                    if (curr.getShift().getShiftType() == ShiftType.EVENING || curr.getShift().getShiftType() == ShiftType.NIGHT) {
                        throw new BusinessException("Validation failure: Female employee " + emp.getEmployeeCode()
                                + " assigned to " + curr.getShift().getShiftType() + " on " + curr.getRosterDate());
                    }
                }

                // Avoid Shift Hard Constraint (unless overridden by Admin or required for male night coverage)
                if (!curr.isOverridden() && !curr.isWeeklyOff() && !curr.isOnLeave()
                        && curr.getShift().getShiftType() != ShiftType.OFF) {
                    if (pref != null && pref.isShiftAvoided(curr.getShift().getShiftType())) {
                        if (curr.getShift().getShiftType() == ShiftType.NIGHT && emp.getGender() == Gender.MALE) {
                            // Soft preference traded off for mandatory male night requirement
                        } else {
                            throw new BusinessException("Validation failure: Employee " + emp.getEmployeeCode()
                                    + " assigned to avoided shift " + curr.getShift().getShiftType() + " on " + curr.getRosterDate());
                        }
                    }
                }

                if (!curr.isWeeklyOff() && !curr.isOnLeave() && curr.getShift().getShiftType() != ShiftType.OFF) {
                    if (curr.getShift().getShiftType() == ShiftType.NIGHT) {
                        nightCount++;
                    }

                    if (prevWorking != null) {
                        if (!ShiftTimingCalculator.hasMinimumRest(
                                prevWorking.getRosterDate(), prevWorking.getShift(), curr.getRosterDate(), curr.getShift())) {
                            Duration rest = ShiftTimingCalculator.calculateRestDuration(
                                    prevWorking.getRosterDate(), prevWorking.getShift(), curr.getRosterDate(), curr.getShift());
                            throw new BusinessException("Validation failure: Insufficient rest (" + rest.toHours() + "h " + (rest.toMinutes() % 60)
                                    + "m < " + ShiftTimingCalculator.MIN_REST_HOURS + "h) for employee " + emp.getEmployeeCode()
                                    + " between " + prevWorking.getRosterDate() + " " + prevWorking.getShift().getShiftType()
                                    + " and " + curr.getRosterDate() + " " + curr.getShift().getShiftType());
                        }
                    }
                    prevWorking = curr;
                }
            }

            if (nightCount > maxNightsAllowed) {
                throw new BusinessException("Validation failure: Employee " + entry.getKey()
                        + " assigned " + nightCount + " night shifts in cycle (max allowed is " + maxNightsAllowed + ")");
            }

            int expectedOffs = (cycle != null) ? cycle.getExpectedWeeklyOffs() : 1;
            int targetOffs = Math.min(expectedOffs, Math.max(0, 7 - leaveCount));
            if (offCount != targetOffs && leaveCount < 7) {
                Employee emp = list.get(0).getEmployee();
                throw new BusinessException("Validation failure: Employee " + emp.getEmployeeCode()
                        + " has " + offCount + " weekly OFF assignments in cycle (expected exactly " + targetOffs + ")");
            }

            // Batch 33: Mandatory Minimum Night Allocation Check for Eligible Males
            Employee emp = list.get(0).getEmployee();
            if (emp != null && emp.getGender() == Gender.MALE && emp.isActive() && leaveCount < 7 && activeMaleCount <= 7) {
                if (pref != null && (pref.isShiftAvoided(ShiftType.NIGHT)
                        || (pref.hasPreferredShifts() && !pref.isShiftPreferred(ShiftType.NIGHT)))) {
                    // Employee explicitly requested non-night shifts (e.g. MORNING or GENERAL) via approved preference
                } else if (nightCount < 1) {
                    throw new BusinessException("Validation failure: Mandatory minimum night allocation not satisfied for eligible male employee "
                            + emp.getEmployeeCode() + " (" + emp.getFirstName() + " " + emp.getLastName() + ") with 0 night shifts");
                }
            }
        }
    }

    public static CoverageReportResponse calculateCoverageReport(
            RosterCycle cycle,
            List<RosterAssignment> assignments,
            Map<ShiftType, Shift> shifts,
            List<ShiftType> assignmentOrder,
            ToIntFunction<LocalDate> requiredMorningMinFn,
            ToIntFunction<LocalDate> requiredEveningMinFn,
            ToIntFunction<LocalDate> requiredNightMinFn,
            Map<Long, ApplicablePreference> prefMap) {
        Map<LocalDate, Map<ShiftType, Integer>> countsByDate = new HashMap<>();

        for (RosterAssignment a : assignments) {
            if (!a.isWeeklyOff() && !a.isOnLeave() && a.getShift().getShiftType() != ShiftType.OFF) {
                countsByDate.computeIfAbsent(a.getRosterDate(), d -> new EnumMap<>(ShiftType.class))
                        .compute(a.getShift().getShiftType(), (k, v) -> v == null ? 1 : v + 1);
            }
        }

        List<DailyCoverageReport> dailyReports = new ArrayList<>();
        int totalConfiguredDemand = 0;
        int totalWorkforceCapacity = 0;
        int totalFeasibleCapacity = 0;
        int totalAssigned = 0;
        int totalOperationalShortage = 0;
        List<String> warnings = new ArrayList<>();

        for (int offset = 0; offset < 7; offset++) {
            LocalDate date = cycle.getStartDate().plusDays(offset);
            Map<ShiftType, Integer> dayCounts = countsByDate.getOrDefault(date, Map.of());
            int dayAssigned = dayCounts.values().stream().mapToInt(Integer::intValue).sum();

            // Calculate planned working staff for this date
            long offOrLeaveOnDate = assignments.stream()
                    .filter(a -> a.getRosterDate().equals(date)
                            && (a.isWeeklyOff() || a.isOnLeave() || a.getShift().getShiftType() == ShiftType.OFF))
                    .count();
            int plannedWorkingStaff = (int) (assignments.stream().filter(a -> a.getRosterDate().equals(date)).count() - offOrLeaveOnDate);

            Map<ShiftType, Integer> dayConfiguredDemands = new EnumMap<>(ShiftType.class);
            for (ShiftType type : assignmentOrder) {
                int cap = Math.max(1, shifts.get(type).getCapacity());
                dayConfiguredDemands.put(type, cap);
            }

            // Calculate realistic feasible daily demand tailored for available staff
            Map<ShiftType, Integer> dayFeasibleDemands = new EnumMap<>(ShiftType.class);
            int avail = Math.max(0, plannedWorkingStaff);
            int morningMin = requiredMorningMinFn.applyAsInt(date);
            int eveningMin = requiredEveningMinFn.applyAsInt(date);
            int nightMin = requiredNightMinFn.applyAsInt(date);

            int nightTarget = Math.max(nightMin, dayConfiguredDemands.getOrDefault(ShiftType.NIGHT, 1));
            int eveningTarget = Math.max(eveningMin, dayConfiguredDemands.getOrDefault(ShiftType.EVENING, 1));
            int morningTarget = Math.max(morningMin, dayConfiguredDemands.getOrDefault(ShiftType.MORNING, 2));
            int generalTarget = dayConfiguredDemands.getOrDefault(ShiftType.GENERAL, 2);

            dayFeasibleDemands.put(ShiftType.NIGHT, (nightTarget > 0 && avail >= 1) ? 1 : 0);
            dayFeasibleDemands.put(ShiftType.EVENING, (eveningTarget > 0 && avail >= 2) ? 1 : 0);
            dayFeasibleDemands.put(ShiftType.MORNING, (morningTarget > 0 && avail >= 3) ? 1 : 0);
            if (morningMin >= 2 && avail >= 4) {
                dayFeasibleDemands.put(ShiftType.MORNING, 2);
                dayFeasibleDemands.put(ShiftType.GENERAL, (generalTarget > 0 && avail >= 5) ? 1 : 0);
            } else {
                dayFeasibleDemands.put(ShiftType.GENERAL, (generalTarget > 0 && avail >= 4) ? 1 : 0);
            }

            int rem = Math.max(0, avail - dayFeasibleDemands.values().stream().mapToInt(Integer::intValue).sum());
            while (rem > 0) {
                boolean allocated = false;
                for (ShiftType type : List.of(ShiftType.MORNING, ShiftType.GENERAL, ShiftType.EVENING, ShiftType.NIGHT)) {
                    int cur = dayFeasibleDemands.getOrDefault(type, 0);
                    int target = dayConfiguredDemands.getOrDefault(type, 1);
                    if (type == ShiftType.MORNING) {
                        target = Math.max(target, morningMin);
                    }
                    if (cur < target && rem > 0) {
                        dayFeasibleDemands.put(type, cur + 1);
                        rem--;
                        allocated = true;
                    }
                }
                if (!allocated) {
                    dayFeasibleDemands.put(ShiftType.GENERAL, dayFeasibleDemands.getOrDefault(ShiftType.GENERAL, 0) + 1);
                    rem--;
                }
            }

            List<ShiftCoverageSummary> summaries = new ArrayList<>();
            int dayConfigured = 0;
            int dayFeasible = 0;

            int totalDayAssigned = dayCounts.getOrDefault(ShiftType.MORNING, 0) + dayCounts.getOrDefault(ShiftType.GENERAL, 0);
            int totalDayFeasible = dayFeasibleDemands.getOrDefault(ShiftType.MORNING, 0) + dayFeasibleDemands.getOrDefault(ShiftType.GENERAL, 0);

            for (ShiftType type : assignmentOrder) {
                int configured = dayConfiguredDemands.getOrDefault(type, 1);
                int feasible = dayFeasibleDemands.getOrDefault(type, 0);
                int actual = dayCounts.getOrDefault(type, 0);
                int opShortage;
                if (type == ShiftType.MORNING || type == ShiftType.GENERAL) {
                    opShortage = (actual == 0 && feasible > 0) ? 1 : Math.max(0, totalDayFeasible - totalDayAssigned);
                } else {
                    opShortage = Math.max(0, feasible - actual);
                }

                dayConfigured += configured;
                dayFeasible += feasible;

                String status;
                String reason = null;
                if (opShortage > 0) {
                    status = "SHORTAGE";
                    reason = "Feasible capacity target not met due to rest/availability rules";
                } else if (actual < configured) {
                    status = (type == ShiftType.NIGHT || type == ShiftType.EVENING)
                            ? "Workforce/eligibility-limited"
                            : "Workforce-limited";
                    reason = "Configured demand (" + configured + ") dynamically adapted to workforce capacity (" + feasible + ")";
                } else {
                    status = "FULL";
                    reason = "✓ Fully staffed within safety rules";
                }

                summaries.add(new ShiftCoverageSummary(type, configured, feasible, actual, opShortage, status, reason));
            }

            int dayOpShortage = Math.max(0, dayFeasible - dayAssigned);
            dailyReports.add(new DailyCoverageReport(date, 7, plannedWorkingStaff, (int) offOrLeaveOnDate,
                    dayConfigured, dayFeasible, dayAssigned, dayOpShortage, summaries));
            totalConfiguredDemand += dayConfigured;
            totalWorkforceCapacity += plannedWorkingStaff;
            totalFeasibleCapacity += dayFeasible;
            totalAssigned += dayAssigned;
            totalOperationalShortage += dayOpShortage;
        }

        int totalConfiguredShortage = Math.max(0, totalConfiguredDemand - totalAssigned);
        if (totalConfiguredShortage > 0 && totalOperationalShortage == 0) {
            warnings.add("Configured demand (" + totalConfiguredDemand + ") exceeds active workforce capacity ("
                    + totalWorkforceCapacity + "). All required shift types are fully covered.");
        }

        // Report preference satisfaction & preference-driven staffing shortages clearly to Admin
        if (prefMap != null && !prefMap.isEmpty()) {
            try {
                int checkedPrefs = 0;
                int satisfiedPrefs = 0;
                List<String> unsatisfiedDetails = new ArrayList<>();
                for (RosterAssignment a : assignments) {
                    if (a.getEmployee() == null || a.isOnLeave() || a.getShift() == null) continue;
                    ApplicablePreference p = prefMap.get(a.getEmployee().getId());
                    if (p == null) continue;
                    LocalDate d = a.getRosterDate();
                    ShiftType st = a.isWeeklyOff() ? ShiftType.OFF : a.getShift().getShiftType();
                    ShiftType target = p.getTargetShiftForDate(d);
                    if (target != null) {
                        checkedPrefs++;
                        if (st == target) {
                            satisfiedPrefs++;
                        } else {
                            unsatisfiedDetails.add(a.getEmployee().getEmployeeCode() + " on " + d
                                    + " (wanted " + target + ", got " + st + ")");
                        }
                    } else if (!a.isWeeklyOff() && st != ShiftType.OFF && p.hasPreferredShifts()) {
                        checkedPrefs++;
                        if (p.isShiftPreferred(st)) {
                            satisfiedPrefs++;
                        } else if (st != ShiftType.NIGHT) {
                            unsatisfiedDetails.add(a.getEmployee().getEmployeeCode() + " on " + d
                                    + " (preferred " + p.preferredShifts() + ", got " + st + ")");
                        } else {
                            // Night allocation is a hard safety/coverage floor; count as satisfied unless NIGHT was disallowed
                            satisfiedPrefs++;
                        }
                    }
                }
                if (checkedPrefs > 0) {
                    if (unsatisfiedDetails.isEmpty()) {
                        warnings.add("Preference Satisfaction: " + satisfiedPrefs + "/" + checkedPrefs + " preferred assignments satisfied.");
                    } else {
                        warnings.add("Preference Satisfaction: " + satisfiedPrefs + "/" + checkedPrefs + " satisfied; unmet: "
                                + String.join("; ", unsatisfiedDetails.stream().limit(5).toList())
                                + (unsatisfiedDetails.size() > 5 ? " (+" + (unsatisfiedDetails.size() - 5) + " more)" : ""));
                    }
                }
            } catch (Exception ignored) {
            }
        }

        return new CoverageReportResponse(totalConfiguredDemand, totalWorkforceCapacity, totalFeasibleCapacity,
                totalAssigned, totalOperationalShortage, totalConfiguredShortage, dailyReports, warnings);
    }

    public static String calculateDynamicStatusText(
            String status,
            String leaveReason,
            LocalDateTime startDateTime,
            LocalDateTime endDateTime,
            LocalDateTime currentDateTime) {
        if (status == null) return "Standby / Not Assigned";
        if ("HOLIDAY".equals(status)) return "Official Holiday: " + (leaveReason != null ? leaveReason : "Gazetted Holiday");
        if ("EMPLOYEE_HOLIDAY".equals(status)) return "Approved Employee Holiday/Off: " + (leaveReason != null ? leaveReason : "Requested Off");
        if ("LEAVE".equals(status)) return "On approved leave.";
        if ("OFF".equals(status)) return "Today is your weekly OFF.";
        if ("NO_ASSIGNMENT".equals(status)) return "Standby / Not Assigned";

        if ("WORKING".equals(status)) {
            if (startDateTime == null || endDateTime == null) {
                return "Currently scheduled on duty";
            }
            if (currentDateTime.isBefore(startDateTime)) {
                Duration duration = Duration.between(currentDateTime, startDateTime);
                long hours = duration.toHours();
                long minutes = duration.toMinutesPart();
                if (hours > 0) {
                    return "Starts in " + hours + "h " + minutes + "m";
                } else {
                    return "Starts in " + Math.max(1, minutes) + "m";
                }
            } else if (currentDateTime.isAfter(endDateTime)) {
                return "Shift completed";
            } else {
                return "Currently on duty";
            }
        }
        return "Standby / Not Assigned";
    }

    public static DutySummaryDto toDutySummaryDto(
            LocalDate date,
            String status,
            ShiftType shiftType,
            String shiftName,
            LocalTime startTime,
            LocalTime endTime,
            boolean overnight,
            LocalDateTime startDateTime,
            LocalDateTime endDateTime,
            String source) {
        String dayOfWeek = date.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
        return new DutySummaryDto(
                date,
                dayOfWeek,
                status,
                shiftType,
                shiftName,
                startTime,
                endTime,
                overnight,
                startDateTime != null ? startDateTime.toString() : null,
                endDateTime != null ? endDateTime.toString() : null,
                source
        );
    }

    public static String getShiftDisplayName(ShiftType type) {
        if (type == null) return "Off";
        return switch (type) {
            case MORNING -> "Morning Shift";
            case GENERAL -> "General Shift";
            case EVENING -> "Evening Shift";
            case NIGHT -> "Night Shift";
            case OFF -> "Weekly Off";
        };
    }

    public static FinalValidationResult evaluateFinalValidation(
            RosterCycle cycle,
            List<RosterAssignment> assignments,
            Map<ShiftType, Shift> shifts,
            int maxNightsAllowed,
            Map<Long, ApplicablePreference> preferencesMap,
            Set<LocalDate> holidayDates,
            BiFunction<Long, LocalDate, List<RosterAssignment>> workedBeforeLookup,
            BiPredicate<Long, LocalDate> approvedLeaveChecker,
            ToIntFunction<LocalDate> requiredMorningMinFn,
            ToIntFunction<LocalDate> requiredEveningMinFn,
            ToIntFunction<LocalDate> requiredNightMinFn,
            Predicate<Long> hasNightPreferenceFn) {
        List<ConflictItem> conflicts = new ArrayList<>();
        if (assignments == null || assignments.isEmpty()) {
            return new FinalValidationResult(false, "ROSTER INFEASIBLE", 0.0, "0 / 0", 1, 0, 0, 0.0,
                    List.of(new ConflictItem(cycle.getStartDate(), null, "All Staff", null, "NO_ASSIGNMENTS", "0", "42+",
                            "No roster assignments generated: Workforce capacity or constraint infeasibility",
                            "CRITICAL", "Verify workforce eligibility and constraint feasibility", false)),
                    Collections.emptyList());
        }

        Set<LocalDate> effectiveHolidays = holidayDates != null ? holidayDates : Collections.emptySet();
        Map<LocalDate, Map<ShiftType, List<RosterAssignment>>> dateShiftMap = new TreeMap<>();
        Map<Long, List<RosterAssignment>> empMap = new LinkedHashMap<>();
        Map<String, Integer> dupMap = new HashMap<>();

        for (RosterAssignment a : assignments) {
            LocalDate d = a.getRosterDate();
            dateShiftMap.computeIfAbsent(d, k -> new EnumMap<>(ShiftType.class));
            if (!a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() != ShiftType.OFF) {
                dateShiftMap.get(d).computeIfAbsent(a.getShift().getShiftType(), k -> new ArrayList<>()).add(a);
            }

            if (effectiveHolidays.contains(d) && a.isWeeklyOff()) {
                conflicts.add(new ConflictItem(
                        d, a.getEmployee() != null ? a.getEmployee().getId() : null,
                        a.getEmployee() != null ? a.getEmployee().getFirstName() : "Staff", null,
                        "HOLIDAY_NOT_WEEKLY_OFF", "Weekly OFF on Holiday", "Holiday Benefit + Separate Weekly OFF",
                        "Employee assigned Weekly OFF on official Holiday (" + d + "). Holiday must not be converted to Weekly OFF.",
                        "CRITICAL", "Ensure Holiday is distinct from Weekly OFF", false
                ));
            }

            if (a.getEmployee() != null) {
                empMap.computeIfAbsent(a.getEmployee().getId(), k -> new ArrayList<>()).add(a);
                String dupKey = a.getEmployee().getId() + "_" + d;
                dupMap.put(dupKey, dupMap.getOrDefault(dupKey, 0) + 1);
            }
        }

        long eligibleMaleStaff = empMap.values().stream()
                .filter(l -> !l.isEmpty() && l.get(0).getEmployee().getGender() == Gender.MALE
                        && l.get(0).getEmployee().isActive() && l.stream().filter(RosterAssignment::isOnLeave).count() < 7)
                .count();
        long nonDevEligibleMales = empMap.values().stream()
                .filter(l -> !l.isEmpty() && l.get(0).getEmployee().getGender() == Gender.MALE
                        && l.get(0).getEmployee().isActive()
                        && !l.get(0).getEmployee().isDevelopmentTeam()
                        && l.stream().filter(RosterAssignment::isOnLeave).count() < 7)
                .count();
        int totalMaleNightCapacity = 0;
        for (List<RosterAssignment> l : empMap.values()) {
            if (l.isEmpty()) continue;
            Employee emp = l.get(0).getEmployee();
            if (emp.getGender() != Gender.MALE || !emp.isActive() || emp.isDevelopmentTeam()
                    || l.stream().filter(RosterAssignment::isOnLeave).count() >= 7) {
                continue;
            }
            boolean workedSunNightBefore = workedSundayNightBefore(emp.getId(), cycle, workedBeforeLookup);
            if (workedSunNightBefore && nonDevEligibleMales > 2) {
                continue; // Monday recovery off prevents mid-week night duty in same cycle
            }
            int valWDays = (cycle != null && cycle.getWorkingDays() != null) ? cycle.getWorkingDays() : 6;
            boolean hasNightPref = hasNightPreferenceFn != null && hasNightPreferenceFn.test(emp.getId());
            int cap = RosterScoringHelper.resolveEffectiveMaxNights(
                    emp, maxNightsAllowed, nonDevEligibleMales, valWDays, hasNightPref);
            totalMaleNightCapacity += cap;
        }
        boolean isSixDayMode = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 6);
        boolean nightCapacityShortage = isSixDayMode
                ? (eligibleMaleStaff < 7)
                : (totalMaleNightCapacity < 7 || eligibleMaleStaff * maxNightsAllowed < 7);

        boolean coverageOk = true;
        for (LocalDate date = cycle.getStartDate(); !date.isAfter(cycle.getEndDate()); date = date.plusDays(1)) {
            Map<ShiftType, List<RosterAssignment>> shiftMap = dateShiftMap.getOrDefault(date, Collections.emptyMap());
            int mCount = shiftMap.getOrDefault(ShiftType.MORNING, Collections.emptyList()).size();
            int gCount = shiftMap.getOrDefault(ShiftType.GENERAL, Collections.emptyList()).size();
            int eCount = shiftMap.getOrDefault(ShiftType.EVENING, Collections.emptyList()).size();
            int nCount = shiftMap.getOrDefault(ShiftType.NIGHT, Collections.emptyList()).size();

            long workingCountOnDate = (mCount + gCount + eCount + nCount);
            boolean weekend = isWeekend(date);
            int reqMorning = weekend ? 1 : ((workingCountOnDate <= 5) ? 1 : requiredMorningMinFn.applyAsInt(date));
            int reqEvening = requiredEveningMinFn.applyAsInt(date);
            int reqNight = requiredNightMinFn.applyAsInt(date);
            int minTotalStaff = reqMorning + reqEvening + reqNight;

            if (workingCountOnDate < minTotalStaff) {
                coverageOk = false;
                conflicts.add(new ConflictItem(
                        date, null, "Staffing Capacity", null,
                        "STAFFING_CAPACITY_DEFICIT", workingCountOnDate + " available", ">= " + minTotalStaff + " required",
                        "Staffing conflict: Approved employee requirements for " + date
                                + " leave insufficient eligible employees for the required shifts (available: "
                                + workingCountOnDate + ", minimum required: " + minTotalStaff + ")",
                        "CRITICAL", "Review approved employee requirements for " + date, false
                ));
            }

            int maxMorning = shifts.containsKey(ShiftType.MORNING) ? Math.max(2, shifts.get(ShiftType.MORNING).getCapacity()) : 2;
            int maxEvening = shifts.containsKey(ShiftType.EVENING) ? Math.max(2, shifts.get(ShiftType.EVENING).getCapacity()) : 2;
            int maxNight = shifts.containsKey(ShiftType.NIGHT) ? shifts.get(ShiftType.NIGHT).getCapacity() : 1;
            int maxGeneral = shifts.containsKey(ShiftType.GENERAL)
                    ? (int) Math.max(Math.max(4L, workingCountOnDate - mCount - eCount - nCount), (long) shifts.get(ShiftType.GENERAL).getCapacity())
                    : (int) Math.max(4L, workingCountOnDate - 5L);

            if (mCount < reqMorning) {
                if (workingCountOnDate < (reqMorning + 2)) {
                    conflicts.add(new ConflictItem(date, null, "Morning Staffing", ShiftType.MORNING, "MIN_COVERAGE_MORNING",
                            mCount + " assigned", ">= " + reqMorning + " assigned",
                            "Morning shift unstaffed on " + date + " due to limited available working staff (" + workingCountOnDate + ")",
                            "WARNING", "Review staffing capacity", false));
                } else {
                    coverageOk = false;
                    conflicts.add(new ConflictItem(date, null, "Morning Staffing", ShiftType.MORNING, "MIN_COVERAGE_MORNING",
                            mCount + " assigned", ">= " + reqMorning + " assigned",
                            "Morning shift staffing deficit on " + date + " (" + mCount + " assigned, minimum " + reqMorning + " required)",
                            "CRITICAL", "Assign at least " + reqMorning + " staff to Morning", false));
                }
            } else if (mCount > maxMorning) {
                coverageOk = false;
                conflicts.add(new ConflictItem(date, null, "Morning Staffing", ShiftType.MORNING, "MAX_COVERAGE_MORNING",
                        mCount + " assigned", "<= " + maxMorning + " assigned",
                        "Morning shift staffing exceeds maximum limit on " + date + " (" + mCount + " assigned, maximum " + maxMorning + " allowed)",
                        "CRITICAL", "Reduce Morning shift staffing to at most " + maxMorning, false));
            }

            boolean is5DayWeekend = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 5 && weekend);
            boolean is6DayUnrequestedSunday = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 6
                    && date.getDayOfWeek() == DayOfWeek.SUNDAY);
            boolean isOptionalWeekendNight3Staff = is5DayWeekend || (is6DayUnrequestedSunday && nightCapacityShortage);
            if (workingCountOnDate == 3) {
                if (mCount == 1 && eCount == 1 && nCount == 1 && gCount == 0) {
                    conflicts.add(new ConflictItem(date, null, "Shortage Mode", null, "THREE_EMPLOYEE_SHORTAGE_MODE",
                            "M=1,E=1,N=1,G=0", "Supported shortage staffing",
                            "Supported 3-employee shortage mode active on " + date + ": Morning 1, Evening 1, Night 1, General 0",
                            "INFO", "Operational shortage coverage verified", false));
                } else if (isOptionalWeekendNight3Staff && mCount == 1 && eCount == 1 && nCount == 0 && gCount == 1) {
                    conflicts.add(new ConflictItem(date, null, "Shortage Mode", null, "THREE_EMPLOYEE_SHORTAGE_MODE",
                            "M=1,E=1,N=0,G=1", "Supported weekend coverage",
                            "Supported 3-employee weekend coverage active on " + date + ": Morning 1, Evening 1, General 1 (Night optional)",
                            "INFO", "Operational shortage coverage verified", false));
                } else {
                    coverageOk = false;
                    conflicts.add(new ConflictItem(date, null, "Shortage Mode", null, "INVALID_SHORTAGE_STAFFING",
                            "M=" + mCount + ",E=" + eCount + ",N=" + nCount + ",G=" + gCount, "M=1,E=1,N=1,G=0",
                            "3-employee shortage mode on " + date + " must be Morning 1, Evening 1, Night 1, General 0",
                            "CRITICAL", "Correct shortage mode allocation", false));
                }
            } else if (!weekend && gCount < 1) {
                if (workingCountOnDate < 4) {
                    conflicts.add(new ConflictItem(date, null, "General Staffing", ShiftType.GENERAL, "MIN_COVERAGE_GENERAL",
                            "0 assigned", ">= 1 assigned",
                            "General shift unstaffed on " + date + " due to limited available working staff (" + workingCountOnDate + ")",
                            "WARNING", "Review staffing capacity", false));
                } else {
                    coverageOk = false;
                    conflicts.add(new ConflictItem(date, null, "General Staffing", ShiftType.GENERAL, "MIN_COVERAGE_GENERAL",
                            "0 assigned", ">= 1 assigned",
                            "General shift has 0 assigned staff on " + date,
                            "CRITICAL", "Assign at least 1 staff to General", false));
                }
            } else if (workingCountOnDate >= 6 && gCount > maxGeneral) {
                coverageOk = false;
                conflicts.add(new ConflictItem(date, null, "General Staffing", ShiftType.GENERAL, "MAX_COVERAGE_GENERAL",
                        gCount + " assigned", "<= " + maxGeneral + " assigned",
                        "General shift staffing exceeds maximum limit under normal staffing on " + date + " (" + gCount + " assigned, maximum " + maxGeneral + " allowed)",
                        "CRITICAL", "Reduce General shift staffing to at most " + maxGeneral, false));
            }

            if (eCount < reqEvening) {
                if (workingCountOnDate < 2 || eligibleMaleStaff == 0) {
                    conflicts.add(new ConflictItem(date, null, "Evening Staffing", ShiftType.EVENING, "MIN_COVERAGE_EVENING",
                            eCount + " assigned", ">= " + reqEvening + " assigned",
                            "Evening shift unstaffed on " + date + " due to limited available working staff (" + workingCountOnDate + ")",
                            "WARNING", "Review staffing capacity", false));
                } else {
                    coverageOk = false;
                    conflicts.add(new ConflictItem(date, null, "Evening Staffing", ShiftType.EVENING, "MIN_COVERAGE_EVENING",
                            eCount + " assigned", ">= " + reqEvening + " assigned",
                            "Evening shift has " + eCount + " assigned staff on " + date + " (minimum " + reqEvening + " required)",
                            "CRITICAL", "Assign at least " + reqEvening + " staff to Evening", false));
                }
            } else if (eCount > maxEvening) {
                coverageOk = false;
                conflicts.add(new ConflictItem(date, null, "Evening Staffing", ShiftType.EVENING, "MAX_COVERAGE_EVENING",
                        eCount + " assigned", "<= " + maxEvening + " assigned",
                        "Evening shift staffing exceeds maximum limit on " + date + " (" + eCount + " assigned, maximum " + maxEvening + " allowed)",
                        "CRITICAL", "Reduce Evening shift staffing to at most " + maxEvening, false));
            }

            if (nCount < reqNight) {
                boolean is5DayWeekendNight = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 5 && weekend);
                boolean is6DayUnrequestedSundayNight = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 6
                        && date.getDayOfWeek() == DayOfWeek.SUNDAY);
                if (nightCapacityShortage || is5DayWeekendNight || is6DayUnrequestedSundayNight) {
                    conflicts.add(new ConflictItem(date, null, "Night Staffing", ShiftType.NIGHT, "MIN_COVERAGE_NIGHT",
                            "0 assigned", "1 assigned",
                            "Night shift unstaffed on " + date + " due to active male capacity (" + eligibleMaleStaff + " eligible males * " + maxNightsAllowed + " max nights < 7)",
                            "WARNING", "Review male workforce staffing capacity", false));
                } else {
                    coverageOk = false;
                    conflicts.add(new ConflictItem(date, null, "Night Staffing", ShiftType.NIGHT, "MIN_COVERAGE_NIGHT",
                            "0 assigned", "Exactly 1 assigned",
                            "Night shift has 0 assigned staff on " + date,
                            "CRITICAL", "Assign exactly 1 eligible male staff to Night", false));
                }
            } else if (nCount > maxNight) {
                coverageOk = false;
                conflicts.add(new ConflictItem(date, null, "Night Staffing", ShiftType.NIGHT, "EXACT_NIGHT_COVERAGE",
                        nCount + " assigned", "Exactly 1 assigned",
                        "Night shift has " + nCount + " staff assigned (strictly 1 required) on " + date,
                        "CRITICAL", "Reduce Night shift to 1 employee", false));
            }
        }

        for (Map.Entry<String, Integer> dup : dupMap.entrySet()) {
            if (dup.getValue() > 1) {
                String[] parts = dup.getKey().split("_");
                Long empId = Long.parseLong(parts[0]);
                LocalDate date = LocalDate.parse(parts[1]);
                long offCountOnDate = assignments.stream()
                        .filter(a -> a.getEmployee() != null && a.getEmployee().getId().equals(empId) && a.getRosterDate().equals(date))
                        .filter(a -> a.isWeeklyOff() || (a.getShift() != null && a.getShift().getShiftType() == ShiftType.OFF))
                        .count();
                boolean isDupOff = (offCountOnDate > 1);
                String rule = isDupOff ? "DUPLICATE_WEEKLY_OFF" : "DUPLICATE_ASSIGNMENT";
                String reason = isDupOff
                        ? "Employee has duplicate Weekly OFF assignments on " + date
                        : "Employee has multiple roster assignments on " + date;
                conflicts.add(new ConflictItem(date, empId, "Employee #" + empId, null, rule,
                        dup.getValue() + " assignments", "1 assignment", reason,
                        "CRITICAL", "Remove duplicate assignments", false));
            }
        }

        boolean restOk = true;
        boolean nightLimitOk = true;
        boolean genderOk = true;
        boolean maleNightOk = true;

        int totalPrefOpportunities = 0;
        int satisfiedPrefPoints = 0;
        int eligibleMaleCount = 0;
        int satisfiedMaleNightCount = 0;
        List<EmployeeWorkloadMetric> workloadMetrics = new ArrayList<>();

        for (List<RosterAssignment> empAssignments : empMap.values()) {
            if (empAssignments.isEmpty()) continue;
            empAssignments.sort(Comparator.comparing(RosterAssignment::getRosterDate));
            Employee emp = empAssignments.get(0).getEmployee();
            String empName = emp.getFirstName() + " " + (emp.getLastName() != null ? emp.getLastName() : "");
            Long empId = emp.getId();
            ApplicablePreference pref = preferencesMap != null
                    ? preferencesMap.getOrDefault(empId, ApplicablePreference.none(empId))
                    : ApplicablePreference.none(empId);

            int nightCount = 0;
            int offCount = 0;
            int leaveCount = 0;
            int morningCount = 0;
            int generalCount = 0;
            int eveningCount = 0;
            int consecutiveDays = 0;
            int maxConsecutiveDays = 0;
            int consecutiveNights = 0;
            int maxConsecutiveNights = 0;
            int weekendDuties = 0;
            RosterAssignment prevWorking = null;

            LocalDate firstDate = empAssignments.get(0).getRosterDate();
            if (workedBeforeLookup != null) {
                List<RosterAssignment> before = workedBeforeLookup.apply(empId, firstDate);
                if (before != null && !before.isEmpty()) {
                    prevWorking = before.get(0);
                }
            }

            for (RosterAssignment curr : empAssignments) {
                LocalDate d = curr.getRosterDate();
                boolean weekend = isWeekend(d);

                if (curr.isOnLeave()) {
                    leaveCount++;
                    consecutiveDays = 0;
                    consecutiveNights = 0;
                } else if (effectiveHolidays.contains(d) || "Official Holiday".equalsIgnoreCase(curr.getAssignmentReason())) {
                    consecutiveDays = 0;
                    consecutiveNights = 0;
                } else if (curr.isWeeklyOff() || (curr.getShift() != null && curr.getShift().getShiftType() == ShiftType.OFF)) {
                    offCount++;
                    consecutiveDays = 0;
                    consecutiveNights = 0;

                    if (pref.hasPreferredOffDays()) {
                        totalPrefOpportunities++;
                        if (pref.isDayPreferredOff(d.getDayOfWeek())) {
                            satisfiedPrefPoints++;
                        } else {
                            conflicts.add(new ConflictItem(d, empId, empName, null, "PREFERRED_OFF_NOT_MET",
                                    d.getDayOfWeek().name(), pref.preferredOffDays().toString(),
                                    "Preferred OFF day not satisfied on " + d + " because coverage/rest constraints required an alternate schedule",
                                    "WARNING", "Review employee OFF day allocation", false));
                        }
                    }
                } else {
                    if (approvedLeaveChecker != null && approvedLeaveChecker.test(empId, d)) {
                        coverageOk = false;
                        conflicts.add(new ConflictItem(
                                d, empId, empName, curr.getShift() != null ? curr.getShift().getShiftType() : null,
                                "APPROVED_LEAVE_VIOLATION", "Assigned Duty", "Must be ON_LEAVE",
                                "Employee " + empName + " has an approved leave/off request on " + d + " but was assigned a duty shift",
                                "CRITICAL", "Reassign to Leave / Off", false
                        ));
                    }
                    if (!emp.isEligibleForDate(d)) {
                        coverageOk = false;
                        String reason = (emp.getJoiningDate() != null && d.isBefore(emp.getJoiningDate()))
                                ? "prior to joining date (" + emp.getJoiningDate() + ")"
                                : "after resignation date (" + emp.getResignationDate() + ")";
                        conflicts.add(new ConflictItem(d, empId, empName, curr.getShift() != null ? curr.getShift().getShiftType() : null,
                                "INELIGIBLE_DATE_ASSIGNMENT", "Duty Assigned", "Must be INELIGIBLE",
                                "Employee " + empName + " assigned duty shift on " + d + " when ineligible (" + reason + ")",
                                "CRITICAL", "Remove assignment for ineligible date", false));
                    }
                    consecutiveDays++;
                    maxConsecutiveDays = Math.max(maxConsecutiveDays, consecutiveDays);
                    if (weekend) weekendDuties++;

                    ShiftType st = curr.getShift().getShiftType();
                    switch (st) {
                        case MORNING -> morningCount++;
                        case GENERAL -> generalCount++;
                        case EVENING -> eveningCount++;
                        case NIGHT -> {
                            nightCount++;
                            consecutiveNights++;
                            maxConsecutiveNights = Math.max(maxConsecutiveNights, consecutiveNights);
                            if (consecutiveNights > 2) {
                                nightLimitOk = false;
                                conflicts.add(new ConflictItem(d, empId, empName, ShiftType.NIGHT, "CONSECUTIVE_NIGHT_LIMIT",
                                        consecutiveNights + " consecutive nights", "<= 2 consecutive nights",
                                        "Employee " + empName + " assigned " + consecutiveNights + " consecutive night shifts (max 2 allowed)",
                                        "CRITICAL", "Reduce consecutive night shifts to at most 2", false));
                            }
                        }
                        default -> {
                        }
                    }
                    if (st != ShiftType.NIGHT) consecutiveNights = 0;

                    if (emp.getGender() == Gender.FEMALE && (st == ShiftType.EVENING || st == ShiftType.NIGHT)) {
                        genderOk = false;
                        conflicts.add(new ConflictItem(d, empId, empName, st, "FEMALE_RESTRICTION",
                                st.name(), "MORNING or GENERAL",
                                "Female employee " + empName + " assigned to restricted " + st + " shift on " + d,
                                "CRITICAL", "Reassign female employee to Day shift", false));
                    }

                    if (!curr.isOverridden() && pref.isShiftAvoided(st)) {
                        boolean maleNightReq = (st == ShiftType.NIGHT && emp.getGender() == Gender.MALE);
                        String sev = maleNightReq ? "WARNING" : "CRITICAL";
                        conflicts.add(new ConflictItem(d, empId, empName, st, "AVOID_SHIFT_VIOLATION",
                                st.name(), "Not " + st.name(),
                                "Employee " + empName + " assigned to approved avoided shift " + st + " on " + d
                                        + (maleNightReq ? " (required for mandatory male night coverage)" : ""),
                                sev, "Reassign away from avoided shift", false));
                    }

                    if (pref.hasPreferredShifts()) {
                        totalPrefOpportunities++;
                        if (pref.isShiftPreferred(st)) {
                            satisfiedPrefPoints++;
                        } else {
                            conflicts.add(new ConflictItem(d, empId, empName, st, "PREFERRED_SHIFT_NOT_MET",
                                    st.name(), pref.preferredShifts().toString(),
                                    "Preferred shift " + pref.preferredShifts() + " not selected (assigned " + st + ") on " + d
                                            + " due to workforce balancing",
                                    "WARNING", "Consider adjusting shift if feasible", false));
                        }
                    }

                    if (pref.hasAvoidShifts()) {
                        totalPrefOpportunities++;
                        if (!pref.isShiftAvoided(st)) {
                            satisfiedPrefPoints++;
                        }
                    }

                    if (pref.hasPreferredWorkingDays()) {
                        totalPrefOpportunities++;
                        if (pref.isDayPreferredWorking(d.getDayOfWeek())) {
                            satisfiedPrefPoints++;
                        }
                    }

                    if (prevWorking != null) {
                        if (!ShiftTimingCalculator.hasMinimumRest(
                                prevWorking.getRosterDate(), prevWorking.getShift(), d, curr.getShift())) {
                            restOk = false;
                            Duration rest = ShiftTimingCalculator.calculateRestDuration(
                                    prevWorking.getRosterDate(), prevWorking.getShift(), d, curr.getShift());
                            conflicts.add(new ConflictItem(d, empId, empName, st, "REST_INTERVAL_12H",
                                    rest.toHours() + "h " + (rest.toMinutes() % 60) + "m rest", ">= 12h rest",
                                    prevWorking.getShift().getShiftType() + " -> " + st
                                            + " violates 12h minimum rest rule between " + prevWorking.getRosterDate() + " and " + d,
                                    "CRITICAL", "Schedule a rest day or shift with >= 12h separation", false));
                        }
                    }
                    prevWorking = curr;
                }

                // BATCH 109/128: Strict Hard Rule: Every NIGHT shift block must be followed by WEEKLY OFF on the following calendar day
                if (!curr.isWeeklyOff() && !curr.isOnLeave()
                        && curr.getShift() != null && curr.getShift().getShiftType() == ShiftType.NIGHT) {
                    int currIdx = empAssignments.indexOf(curr);
                    if (currIdx < empAssignments.size() - 1) {
                        RosterAssignment nextAssign = empAssignments.get(currIdx + 1);
                        boolean nextIsOff = nextAssign.isWeeklyOff()
                                || (nextAssign.getShift() != null && nextAssign.getShift().getShiftType() == ShiftType.OFF);
                        boolean nextIsNight = (!nextAssign.isWeeklyOff() && !nextAssign.isOnLeave()
                                && nextAssign.getShift() != null && nextAssign.getShift().getShiftType() == ShiftType.NIGHT);
                        if (!nextIsOff && !nextIsNight) {
                            coverageOk = false;
                            restOk = false;
                            ShiftType nextSt = (nextAssign.getShift() != null) ? nextAssign.getShift().getShiftType() : ShiftType.GENERAL;
                            conflicts.add(new ConflictItem(
                                    nextAssign.getRosterDate(), empId, empName, nextSt,
                                    "NIGHT_REQUIRES_NEXT_DAY_OFF", nextSt.name(), "WEEKLY_OFF",
                                    "CRIS mandatory fatigue safety rule violation: Employee " + empName + " worked NIGHT on " + d
                                            + " but is assigned " + nextSt.name() + " on the following calendar day ("
                                            + nextAssign.getRosterDate() + "). Must receive WEEKLY OFF.",
                                    "CRITICAL", "Assign Weekly OFF on " + nextAssign.getRosterDate(), false
                            ));
                        }
                    }
                }

                if (curr.isOverridden()) {
                    conflicts.add(new ConflictItem(d, empId, empName,
                            curr.getShift() != null ? curr.getShift().getShiftType() : null,
                            "ADMIN_OVERRIDE_PRESERVED", "Overridden", "Preserved",
                            "Admin manual override preserved for " + empName + " on " + d,
                            "INFO", "Administrative override active", false));
                }
            }

            if (nightCount > maxNightsAllowed) {
                nightLimitOk = false;
                conflicts.add(new ConflictItem(cycle.getStartDate(), empId, empName, ShiftType.NIGHT, "MAX_NIGHT_LIMIT",
                        nightCount + " night shifts", "<= " + maxNightsAllowed + " night shifts",
                        empName + " assigned " + nightCount + " night shifts (max allowed is " + maxNightsAllowed + ")",
                        "CRITICAL", "Reduce night shifts to at most " + maxNightsAllowed, false));
            }

            // BATCH 128: Check night clustering: If nightCount == 2, must be clustered consecutively
            if (nightCount == 2 && maxConsecutiveNights < 2) {
                nightLimitOk = false;
                conflicts.add(new ConflictItem(cycle.getStartDate(), empId, empName, ShiftType.NIGHT, "NIGHT_SHIFTS_NOT_CLUSTERED",
                        "Scattered night shifts", "Consecutive night shifts block",
                        "Employee " + empName + " assigned 2 night shifts that are scattered instead of clustered consecutively as a block",
                        "CRITICAL", "Cluster night shifts consecutively", false));
            }

            // BATCH 135: Strict Invariant: Weekly Off can NEVER precede a Night shift in the same roster cycle
            LocalDate earliestNight = null;
            for (RosterAssignment a : empAssignments) {
                if (!a.isWeeklyOff() && !a.isOnLeave()
                        && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT) {
                    if (earliestNight == null || a.getRosterDate().isBefore(earliestNight)) {
                        earliestNight = a.getRosterDate();
                    }
                }
            }
            boolean hasSundayNightBefore = workedSundayNightBefore(empId, cycle, workedBeforeLookup);

            int expectedOffs = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 5) ? 2 : 1;
            if (earliestNight != null) {
                for (RosterAssignment a : empAssignments) {
                    if (a.isWeeklyOff() && a.getRosterDate().isBefore(earliestNight)) {
                        if (hasSundayNightBefore && a.getRosterDate().equals(cycle.getStartDate())) {
                            continue; // Monday is mandatory post-night off following Sunday night before
                        }
                        if (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 5
                                && (earliestNight.getDayOfWeek() == DayOfWeek.SATURDAY
                                || earliestNight.getDayOfWeek() == DayOfWeek.SUNDAY)) {
                            continue; // In 5-day mode, weekend night shifts require weekday offs to meet the 2-off invariant
                        }
                        coverageOk = false;
                        restOk = false;
                        conflicts.add(new ConflictItem(
                                a.getRosterDate(), empId, empName, ShiftType.OFF,
                                "WEEKLY_OFF_BEFORE_NIGHT_VIOLATION", "WEEKLY_OFF before NIGHT", "NIGHT before WEEKLY_OFF",
                                "Invalid roster sequence for " + empName + ": Weekly OFF assigned on " + a.getRosterDate()
                                        + " precedes a later Night shift on " + earliestNight
                                        + " in the same cycle. Required sequence is NIGHT -> immediate next-day WEEKLY OFF.",
                                "CRITICAL", "Reassign pre-night Weekly OFF to working duty and place Weekly OFF immediately following the night shift", false
                        ));
                    }
                }
            }

            boolean worksSundayNight = (cycle != null && cycle.getEndDate() != null) && empAssignments.stream()
                    .anyMatch(a -> a.getRosterDate().equals(cycle.getEndDate()) && !a.isWeeklyOff() && !a.isOnLeave()
                            && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT);
            boolean worksSaturdayNight = (cycle != null && cycle.getEndDate() != null) && empAssignments.stream()
                    .anyMatch(a -> a.getRosterDate().equals(cycle.getEndDate().minusDays(1)) && !a.isWeeklyOff() && !a.isOnLeave()
                            && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT);
            boolean worksSundayNightBefore = hasSundayNightBefore;

            int targetOffs = expectedOffs;
            if (expectedOffs == 1) {
                if (worksSundayNight) {
                    targetOffs = worksSundayNightBefore ? 1 : 0;
                }
            } else if (expectedOffs == 2) {
                if (worksSaturdayNight && !worksSundayNight) {
                    targetOffs = worksSundayNightBefore ? 2 : 1;
                } else if (worksSundayNight) {
                    targetOffs = worksSundayNightBefore ? 1 : 0;
                }
            }
            if (leaveCount < 7 && offCount != targetOffs) {
                String rule = (offCount < targetOffs ? (offCount == 0 ? "NO_WEEKLY_OFF" : "MIN_WEEKLY_OFF") : "EXCESS_WEEKLY_OFF");
                String expectedStr = "Exactly " + targetOffs + " Weekly OFF" + (targetOffs > 1 ? "s" : "");
                String scheduleStr = empAssignments.stream()
                        .map(a -> a.getRosterDate() + ":" + (a.isWeeklyOff() ? "OFF" : (a.getShift() != null ? a.getShift().getShiftType().name() : "NULL")))
                        .collect(Collectors.joining(", "));
                conflicts.add(new ConflictItem(cycle.getStartDate(), empId, empName, null, rule,
                        offCount + " Weekly OFFs", expectedStr,
                        "Employee " + empName + " has " + offCount + " weekly OFF assignments in cycle (expected exactly "
                                + targetOffs + ") [" + scheduleStr + "]",
                        "CRITICAL", "Ensure exactly " + targetOffs + " Weekly OFF" + (targetOffs > 1 ? "s" : ""), false));
            }

            if (emp.getGender() == Gender.MALE && emp.isActive() && leaveCount < 7 && !emp.isDevelopmentTeam()) {
                eligibleMaleCount++;
                if (nightCount >= 1) {
                    satisfiedMaleNightCount++;
                } else if (pref != null && (pref.isShiftAvoided(ShiftType.NIGHT)
                        || (pref.hasPreferredShifts() && !pref.isShiftPreferred(ShiftType.NIGHT)))) {
                    // Exempt from mandatory minimum night allocation due to approved non-night shift preference
                    satisfiedMaleNightCount++;
                } else if (worksSundayNightBefore) {
                    // Exempt from mandatory minimum night allocation due to working Sunday night before (Monday recovery off)
                    satisfiedMaleNightCount++;
                } else if (empMap.size() <= 7) {
                    maleNightOk = false;
                    conflicts.add(new ConflictItem(cycle.getStartDate(), empId, empName, ShiftType.NIGHT,
                            "MALE_MINIMUM_NIGHT_ALLOCATION", "0 night shifts", ">= 1 night shift",
                            "Mandatory minimum night allocation not satisfied for eligible male employee "
                                    + empName + " (" + emp.getEmployeeCode() + ") with 0 night shifts",
                            "WARNING", "Assign at least 1 Night shift if rotation allows", false));
                }
            }

            int workingDays = empAssignments.size() - offCount - leaveCount;
            int metricOffDays = offCount;
            int metricWorkingDays = workingDays;
            if (expectedOffs == 1 && worksSundayNight && !worksSundayNightBefore) {
                metricOffDays += 1;
                metricWorkingDays -= 1;
            }
            double workloadScore = metricWorkingDays * 16.0 + nightCount * 5.0 + eveningCount * 2.0;
            String workloadRating = workloadScore > 100 ? "HIGH" : workloadScore >= 80 ? "BALANCED" : "LIGHT";
            workloadMetrics.add(new EmployeeWorkloadMetric(
                    empId, emp.getEmployeeCode(), empName, emp.getGender().name(),
                    empAssignments.size(), metricWorkingDays, metricOffDays, morningCount, generalCount,
                    eveningCount, nightCount, maxConsecutiveDays, maxConsecutiveNights,
                    weekendDuties, 0, 0, Math.round(workloadScore * 10.0) / 10.0, workloadRating
            ));
        }

        // BATCH 128 & 138: Global Weekly Off Invariant Check
        long totalWeeklyOffs = assignments.stream().filter(RosterAssignment::isWeeklyOff).count();
        long activeEmployeesWithoutFullLeave = empMap.values().stream()
                .filter(l -> !l.isEmpty() && l.stream().filter(RosterAssignment::isOnLeave).count() < 7)
                .count();
        int expectedOffsPerEmp = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 5) ? 2 : 1;
        long deferredOffsToNextCycle = 0;
        if (cycle != null && cycle.getEndDate() != null) {
            LocalDate cycleEnd = cycle.getEndDate();
            LocalDate satEnd = cycleEnd.minusDays(1);
            Set<Long> sundayNightBeforeIds = new HashSet<>();
            if (workedBeforeLookup != null && cycle.getStartDate() != null) {
                for (Long empId : empMap.keySet()) {
                    if (workedSundayNightBefore(empId, cycle, workedBeforeLookup)) {
                        sundayNightBeforeIds.add(empId);
                    }
                }
            }
            Set<Long> sundayNightIds = assignments.stream()
                    .filter(a -> a.getRosterDate().equals(cycleEnd) && !a.isWeeklyOff() && !a.isOnLeave()
                            && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT)
                    .map(a -> a.getEmployee().getId())
                    .collect(Collectors.toSet());
            long netSundayNightWorkers = sundayNightIds.stream()
                    .filter(id -> !sundayNightBeforeIds.contains(id))
                    .count();
            long netSaturdayNightWorkers = assignments.stream()
                    .filter(a -> a.getRosterDate().equals(satEnd) && !a.isWeeklyOff() && !a.isOnLeave()
                            && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT)
                    .map(a -> a.getEmployee().getId())
                    .distinct()
                    .filter(id -> !sundayNightBeforeIds.contains(id) && !sundayNightIds.contains(id))
                    .count();
            if (expectedOffsPerEmp == 1) {
                deferredOffsToNextCycle = netSundayNightWorkers * 1;
            } else if (expectedOffsPerEmp == 2) {
                deferredOffsToNextCycle = netSundayNightWorkers * 2 + netSaturdayNightWorkers * 1;
            } else {
                deferredOffsToNextCycle = 0;
            }
        }
        long expectedGlobalOffs = activeEmployeesWithoutFullLeave * expectedOffsPerEmp - deferredOffsToNextCycle;
        if (totalWeeklyOffs != expectedGlobalOffs && activeEmployeesWithoutFullLeave > 0) {
            conflicts.add(new ConflictItem(
                    cycle.getStartDate(), null, "Global Weekly Off Invariant", null,
                    "GLOBAL_WEEKLY_OFF_MISMATCH", totalWeeklyOffs + " total Weekly OFFs", expectedGlobalOffs + " expected Weekly OFFs",
                    "Global Weekly OFF invariant violated: Total Weekly Off assignments across workforce is "
                            + totalWeeklyOffs + " (expected exactly " + expectedGlobalOffs + ")",
                    "CRITICAL", "Ensure exactly " + expectedOffsPerEmp + " Weekly OFF per eligible employee", false
            ));
        }

        double prefScore = totalPrefOpportunities > 0 ? Math.round((satisfiedPrefPoints * 1000.0) / totalPrefOpportunities) / 10.0 : 100.0;
        String maleNightCoverageStr = eligibleMaleCount > 0
                ? (eligibleMaleCount == satisfiedMaleNightCount
                        ? satisfiedMaleNightCount + " / " + eligibleMaleCount + " satisfied"
                        : satisfiedMaleNightCount + " / " + eligibleMaleCount + " (âš  " + (eligibleMaleCount - satisfiedMaleNightCount) + " male without NIGHT)")
                : "N/A";

        int criticalCount = (int) conflicts.stream().filter(c -> "CRITICAL".equalsIgnoreCase(c.severity())).count();
        if (criticalCount > 0) {
            for (ConflictItem ci : conflicts) {
                if ("CRITICAL".equalsIgnoreCase(ci.severity())) {
                    log.warn("[CRITICAL CONFLICT EVAL] date={}, empId={}, empName={}, rule={}, reason={}",
                            ci.date(), ci.employeeId(), ci.employeeName(), ci.ruleName(), ci.reason());
                    if (ci.ruleName().startsWith("MIN_COVERAGE")) {
                        String fullSchedule = assignments.stream()
                                .sorted(Comparator.comparing(RosterAssignment::getRosterDate).thenComparing(a -> a.getEmployee().getFirstName()))
                                .map(a -> a.getRosterDate() + " " + a.getEmployee().getFirstName() + ":"
                                        + (a.isWeeklyOff() ? "OFF" : (a.getShift() != null ? a.getShift().getShiftType().name() : "NULL")))
                                .collect(Collectors.joining(", "));
                        log.warn("[CRITICAL CONFLICT EVAL] Full candidate schedule: {}", fullSchedule);
                    }
                }
            }
        }
        int warningCount = (int) conflicts.stream()
                .filter(c -> "WARNING".equalsIgnoreCase(c.severity()) || "HIGH".equalsIgnoreCase(c.severity()))
                .count();
        int infoCount = (int) conflicts.stream()
                .filter(c -> "INFO".equalsIgnoreCase(c.severity()) || "LOW".equalsIgnoreCase(c.severity()))
                .count();

        double coveragePoints = coverageOk ? 25.0 : 0.0;
        double restPoints = restOk ? 25.0 : 0.0;
        double nightPoints = (nightLimitOk && maleNightOk) ? 20.0 : (nightLimitOk ? 10.0 : 0.0);
        double healthScore;

        String overallStatus;
        if (criticalCount > 0) {
            boolean isInfeasible = conflicts.stream().anyMatch(c ->
                    "CRITICAL".equalsIgnoreCase(c.severity()) && (
                            "STAFFING_CAPACITY_DEFICIT".equals(c.ruleName())
                                    || "NO_ASSIGNMENTS".equals(c.ruleName())
                                    || "WORKFORCE_CAPACITY_SHORTAGE".equals(c.ruleName())
                                    || (c.ruleName().contains("NIGHT") && eligibleMaleStaff == 0)
                                    || (c.ruleName().contains("COVERAGE")
                                    && empMap.values().stream().filter(l -> !l.isEmpty() && l.get(0).getEmployee().isActive()).count() < 3)
                    )
            );
            if (isInfeasible || empMap.size() < 3 || eligibleMaleStaff == 0) {
                overallStatus = "ROSTER INFEASIBLE";
            } else {
                overallStatus = "INVALID";
            }
        } else {
            overallStatus = "VALID";
        }

        // Calculate Shift Continuity Score
        double totalTransitions = 0;
        double continuityPoints = 0;
        for (List<RosterAssignment> empAssignments : empMap.values()) {
            ShiftType lastType = null;
            for (RosterAssignment a : empAssignments) {
                if (a.isWeeklyOff() || a.isOnLeave() || a.getShift() == null || a.getShift().getShiftType() == ShiftType.OFF) {
                    continue;
                }
                ShiftType curType = a.getShift().getShiftType();
                if (lastType != null) {
                    totalTransitions++;
                    if (lastType == curType) {
                        continuityPoints += 100.0;
                    } else if ((lastType == ShiftType.MORNING && curType == ShiftType.GENERAL)
                            || (lastType == ShiftType.GENERAL && curType == ShiftType.MORNING)
                            || (lastType == ShiftType.GENERAL && curType == ShiftType.EVENING)
                            || (lastType == ShiftType.EVENING && curType == ShiftType.GENERAL)) {
                        continuityPoints += 75.0;
                    } else {
                        continuityPoints += 40.0;
                    }
                }
                lastType = curType;
            }
        }
        double shiftContinuityScore = totalTransitions > 0
                ? Math.round((continuityPoints / totalTransitions) * 10.0) / 10.0
                : 100.0;

        // Calculate Workload Balance Score
        List<Integer> workingDaysList = workloadMetrics.stream().map(EmployeeWorkloadMetric::workingDays).toList();
        int minWorking = workingDaysList.stream().mapToInt(Integer::intValue).min().orElse(6);
        int maxWorking = workingDaysList.stream().mapToInt(Integer::intValue).max().orElse(6);
        int spread = maxWorking - minWorking;
        double workloadBalanceScore = spread <= 1 ? 100.0 : Math.max(60.0, 100.0 - (spread - 1) * 15.0);

        double continuityComponent = Math.min(10.0, (shiftContinuityScore * 0.10));
        double workloadComponent = Math.min(10.0, (workloadBalanceScore * 0.10));
        double prefComponent = Math.min(10.0, (prefScore * 0.10));
        healthScore = Math.round((coveragePoints + restPoints + nightPoints + prefComponent + continuityComponent + workloadComponent) * 10.0) / 10.0;

        return new FinalValidationResult(
                criticalCount == 0,
                overallStatus,
                prefScore,
                maleNightCoverageStr,
                criticalCount,
                warningCount,
                infoCount,
                healthScore,
                conflicts,
                workloadMetrics,
                shiftContinuityScore,
                workloadBalanceScore
        );
    }

    private static boolean workedSundayNightBefore(
            Long empId,
            RosterCycle cycle,
            BiFunction<Long, LocalDate, List<RosterAssignment>> workedBeforeLookup) {
        if (workedBeforeLookup == null || cycle == null || cycle.getStartDate() == null) {
            return false;
        }
        List<RosterAssignment> prevW = workedBeforeLookup.apply(empId, cycle.getStartDate());
        return prevW != null && !prevW.isEmpty()
                && prevW.get(0).getRosterDate() != null
                && prevW.get(0).getRosterDate().equals(cycle.getStartDate().minusDays(1))
                && prevW.get(0).getShift() != null
                && prevW.get(0).getShift().getShiftType() == ShiftType.NIGHT;
    }

    private static boolean isWeekend(LocalDate date) {
        return date != null && (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY);
    }
}
