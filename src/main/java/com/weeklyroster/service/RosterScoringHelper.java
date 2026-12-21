package com.weeklyroster.service;

import com.weeklyroster.dto.ApplicablePreference;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.Gender;
import com.weeklyroster.entity.RosterAssignment;
import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.service.RosterService.RosterScoringBreakdown;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

/**
 * Pure stateless roster scoring, fingerprinting, fairness breakdown, and candidate metrics helper
 * extracted from {@link RosterService}. Holds no Spring state and no repository dependencies;
 * callers supply read-only history/preference maps and lazy lookup callbacks explicitly.
 */
public final class RosterScoringHelper {

    private RosterScoringHelper() {
    }

    public static String computeRosterFingerprint(List<RosterAssignment> assignments) {
        if (assignments == null || assignments.isEmpty()) {
            return "";
        }
        List<String> entries = assignments.stream()
                .map(a -> {
                    String empCode = (a.getEmployee() != null && a.getEmployee().getEmployeeCode() != null)
                            ? a.getEmployee().getEmployeeCode()
                            : ("EMP_" + (a.getEmployee() != null ? a.getEmployee().getId() : "null"));
                    String date = String.valueOf(a.getRosterDate());
                    String shift = a.isWeeklyOff() ? "OFF"
                            : (a.isOnLeave() ? "LEAVE"
                            : (a.getShift() != null ? a.getShift().getShiftType().name() : "NONE"));
                    return empCode + "|" + date + "|" + shift;
                })
                .sorted()
                .toList();
        String normalized = String.join(";", entries);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(normalized.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            return Integer.toHexString(normalized.hashCode());
        }
    }

    public static RosterScoringBreakdown calculateSmartScore(
            List<RosterAssignment> assignments,
            Map<Long, ApplicablePreference> preferencesMap,
            Set<String> previousFingerprints,
            List<Employee> employees,
            FairnessEvaluationService.RollingHistoryContext rollingContext) {
        if (assignments == null || assignments.isEmpty()) {
            return new RosterScoringBreakdown(0, 0, 0, 0, 0);
        }

        LocalDate startDate = assignments.stream()
                .map(RosterAssignment::getRosterDate)
                .filter(Objects::nonNull)
                .min(LocalDate::compareTo)
                .orElse(LocalDate.now());

        int prefScore = 0;
        int continuityScore = 0;
        int diversityScore = 0;

        Map<Long, List<RosterAssignment>> empMap = assignments.stream()
                .filter(a -> a.getEmployee() != null)
                .collect(Collectors.groupingBy(a -> a.getEmployee().getId()));

        // 1. Preference score
        for (Map.Entry<Long, List<RosterAssignment>> entry : empMap.entrySet()) {
            Long empId = entry.getKey();
            ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(empId) : null;
            if (pref == null) {
                continue;
            }

            for (RosterAssignment a : entry.getValue()) {
                LocalDate date = a.getRosterDate();
                ShiftType datePref = pref.getDateSpecificShift(date);
                ShiftType recPref = (datePref == null && pref.hasRecurringShift(date.getDayOfWeek()))
                        ? pref.getRecurringShift(date.getDayOfWeek()) : null;

                boolean isOffOrLeave = a.isWeeklyOff() || a.isOnLeave()
                        || a.getShift() == null || a.getShift().getShiftType() == ShiftType.OFF;

                if (!isOffOrLeave && pref.isShiftAvoidedOnDate(a.getShift().getShiftType(), date)) {
                    prefScore -= 40000; // Strict penalty for assigning a DO_NOT_ASSIGN shift
                }

                if (datePref != null) {
                    if (isOffOrLeave) {
                        if (datePref == ShiftType.OFF) {
                            prefScore += 25000;
                        } else {
                            prefScore -= 35000; // Heavy penalty for assigning Weekly Off when date-specific work shift requested
                        }
                    } else {
                        ShiftType st = a.getShift().getShiftType();
                        if (st == datePref) {
                            prefScore += 25000;
                        } else {
                            prefScore -= 35000;
                        }
                    }
                    continue;
                }

                if (recPref != null) {
                    if (isOffOrLeave) {
                        if (recPref == ShiftType.OFF) {
                            prefScore += 8000;
                        } else {
                            prefScore -= 12000;
                        }
                    } else {
                        ShiftType st = a.getShift().getShiftType();
                        if (st == recPref) {
                            prefScore += 8000;
                        } else {
                            prefScore -= 12000;
                        }
                    }
                    continue;
                }

                if (isOffOrLeave) {
                    if (a.isWeeklyOff() && pref.hasPreferredOffDays() && pref.isDayPreferredOff(date.getDayOfWeek())) {
                        prefScore += 500;
                    }
                    continue;
                }

                ShiftType st = a.getShift().getShiftType();
                if (pref.hasPreferredShifts()) {
                    if (pref.isShiftPreferred(st)) {
                        int rank = pref.getShiftPreferenceRank(st);
                        if (rank == 0) prefScore += 1800;
                        else if (rank == 1) prefScore += 1400;
                        else if (rank == 2) prefScore += 900;
                        else prefScore += 450;
                    } else if (st != ShiftType.NIGHT) {
                        prefScore -= 1400;
                    } else {
                        prefScore -= 400;
                    }
                }
            }
        }

        // 2. Continuity score & Avoidable transitions penalty
        for (List<RosterAssignment> empList : empMap.values()) {
            empList.sort(Comparator.comparing(RosterAssignment::getRosterDate));

            List<LocalDate> offDates = empList.stream()
                    .filter(RosterAssignment::isWeeklyOff)
                    .map(RosterAssignment::getRosterDate)
                    .sorted()
                    .toList();
            if (offDates.size() == 2) {
                long daysDiff = ChronoUnit.DAYS.between(offDates.get(0), offDates.get(1));
                if (daysDiff == 1 || daysDiff == 6) {
                    continuityScore += 800;
                }
            }

            // Avoidable transitions penalty between consecutive working shifts
            for (int i = 0; i < empList.size() - 1; i++) {
                RosterAssignment cur = empList.get(i);
                RosterAssignment next = empList.get(i + 1);
                if (!cur.isWeeklyOff() && !cur.isOnLeave() && !next.isWeeklyOff() && !next.isOnLeave()
                        && cur.getShift() != null && next.getShift() != null) {
                    ShiftType curT = cur.getShift().getShiftType();
                    ShiftType nextT = next.getShift().getShiftType();
                    if (curT == ShiftType.MORNING && nextT == ShiftType.NIGHT) {
                        continuityScore -= 1200; // Penalize abrupt day to nocturnal jump
                    } else if (curT == ShiftType.EVENING && nextT == ShiftType.MORNING) {
                        continuityScore -= 800; // Penalize 12-hour turnaround
                    } else if (curT == ShiftType.NIGHT && nextT == ShiftType.EVENING) {
                        continuityScore -= 1000;
                    }
                }
            }

            List<ShiftType> workingSequence = empList.stream()
                    .filter(a -> !a.isWeeklyOff() && !a.isOnLeave()
                            && a.getShift() != null && a.getShift().getShiftType() != ShiftType.OFF)
                    .map(a -> a.getShift().getShiftType())
                    .toList();

            if (workingSequence.isEmpty()) {
                continue;
            }

            int blocks = 1;
            Set<ShiftType> seenShifts = new HashSet<>();
            seenShifts.add(workingSequence.get(0));
            ShiftType prev = workingSequence.get(0);

            for (int i = 1; i < workingSequence.size(); i++) {
                ShiftType cur = workingSequence.get(i);
                if (cur == prev) {
                    continuityScore += 250;
                } else {
                    blocks++;
                    if (seenShifts.contains(cur)) {
                        continuityScore -= 3000;
                    }
                    seenShifts.add(cur);
                    prev = cur;
                }
            }

            if (blocks == 1) {
                continuityScore += 1200;
            } else if (blocks == 2) {
                continuityScore += 600;
            } else {
                continuityScore -= (blocks - 2) * 400;
            }
        }

        // 3. Fairness score & Multi-dimensional balance
        int nightFairnessScore = 0;
        int eveningFairnessScore = 0;
        int workloadBalanceScore = 0;
        int weeklyOffDistributionScore = 500;
        int rollingHistoryScore = 0;

        // Strict requirement: Every calendar day must have exactly 1 Night shift!
        Map<LocalDate, Integer> dailyNightCounts = new HashMap<>();
        for (RosterAssignment a : assignments) {
            if (!a.isWeeklyOff() && !a.isOnLeave()
                    && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT) {
                if (a.getRosterDate() != null) {
                    dailyNightCounts.put(a.getRosterDate(), dailyNightCounts.getOrDefault(a.getRosterDate(), 0) + 1);
                }
            }
        }
        int dailyNightStaffingPenalty = 0;
        for (int i = 0; i < 7; i++) {
            LocalDate d = startDate.plusDays(i);
            int n = dailyNightCounts.getOrDefault(d, 0);
            if (n != 1) {
                dailyNightStaffingPenalty += 35000;
            }
        }
        nightFairnessScore -= dailyNightStaffingPenalty;

        // Calculate weekly off distribution across days of week
        Map<LocalDate, Integer> dailyOffCounts = new HashMap<>();
        for (RosterAssignment a : assignments) {
            if (a.isWeeklyOff() && a.getRosterDate() != null) {
                dailyOffCounts.put(a.getRosterDate(), dailyOffCounts.getOrDefault(a.getRosterDate(), 0) + 1);
            }
        }
        for (int count : dailyOffCounts.values()) {
            if (count > 2) {
                weeklyOffDistributionScore -= (count - 2) * 250;
            }
        }
        weeklyOffDistributionScore = Math.max(0, weeklyOffDistributionScore);

        if (employees != null && !employees.isEmpty()) {
            List<Double> maleNightBurdens = new ArrayList<>();
            List<Double> maleEveningBurdens = new ArrayList<>();
            List<Double> employeeWorkDays = new ArrayList<>();

            for (Employee emp : employees) {
                List<RosterAssignment> empAssignments = empMap.getOrDefault(emp.getId(), Collections.emptyList());
                int workingCount = (int) empAssignments.stream()
                        .filter(a -> !a.isWeeklyOff() && !a.isOnLeave()
                                && a.getShift() != null && a.getShift().getShiftType() != ShiftType.OFF)
                        .count();
                int rollWork = (rollingContext != null) ? rollingContext.getRollingWorkingShifts(emp.getId()) : 0;
                employeeWorkDays.add((double) (workingCount + rollWork));

                if (emp.getGender() == Gender.MALE && !emp.isDevelopmentTeam()) {
                    int myNights = (int) empAssignments.stream()
                            .filter(a -> !a.isWeeklyOff() && !a.isOnLeave()
                                    && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT)
                            .count();
                    int myEvenings = (int) empAssignments.stream()
                            .filter(a -> !a.isWeeklyOff() && !a.isOnLeave()
                                    && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING)
                            .count();

                    int rollNights = (rollingContext != null) ? rollingContext.getRollingNights(emp.getId()) : 0;
                    int rollEvenings = (rollingContext != null) ? rollingContext.getRollingEvenings(emp.getId()) : 0;

                    maleNightBurdens.add((double) (myNights + rollNights));
                    maleEveningBurdens.add((double) (myEvenings + rollEvenings));

                    // Rolling history score rewards
                    if (rollNights >= 4) {
                        if (myNights == 0) rollingHistoryScore += 1500;
                        else if (myNights == 1) rollingHistoryScore -= 2000;
                        else rollingHistoryScore -= 6000;
                    } else if (rollNights >= 2) {
                        if (myNights == 0) rollingHistoryScore += 800;
                        else if (myNights <= 1) rollingHistoryScore += 400;
                        else rollingHistoryScore -= 4000;
                    } else if (rollNights == 0) {
                        if (myNights >= 1) rollingHistoryScore += 1500;
                        else rollingHistoryScore -= 4500;
                    } else if (rollNights == 1) {
                        if (myNights >= 1) rollingHistoryScore += 600;
                        else rollingHistoryScore -= 1500;
                    }
                }
            }

            // Night variance scoring across eligible males (preserve dailyNightStaffingPenalty)
            if (maleNightBurdens.size() > 1) {
                double mean = maleNightBurdens.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
                double var = maleNightBurdens.stream().mapToDouble(v -> (v - mean) * (v - mean)).sum() / maleNightBurdens.size();
                nightFairnessScore = Math.max(0, 1000 - (int) (var * 2500)) - dailyNightStaffingPenalty;
            } else {
                nightFairnessScore = 800 - dailyNightStaffingPenalty;
            }

            // Evening variance scoring across eligible males
            if (maleEveningBurdens.size() > 1) {
                double mean = maleEveningBurdens.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
                double var = maleEveningBurdens.stream().mapToDouble(v -> (v - mean) * (v - mean)).sum() / maleEveningBurdens.size();
                eveningFairnessScore = Math.max(0, 800 - (int) (var * 1800));
            } else {
                eveningFairnessScore = 600;
            }
            for (Employee emp : employees) {
                if (emp.getGender() == Gender.MALE && !emp.isDevelopmentTeam()) {
                    int myEvenings = (int) empMap.getOrDefault(emp.getId(), Collections.emptyList()).stream()
                            .filter(a -> !a.isWeeklyOff() && !a.isOnLeave()
                                    && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING)
                            .count();
                    if (myEvenings > 3) {
                        ApplicablePreference ep = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
                        boolean explicitlyRequestedMany = ep != null && ep.isShiftPreferred(ShiftType.EVENING);
                        if (!explicitlyRequestedMany) {
                            eveningFairnessScore -= (myEvenings - 3) * 15000;
                        } else if (myEvenings > 4) {
                            eveningFairnessScore -= (myEvenings - 4) * 20000;
                        }
                    }
                }
            }

            // Workload variance scoring
            if (employeeWorkDays.size() > 1) {
                double mean = employeeWorkDays.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
                double var = employeeWorkDays.stream().mapToDouble(v -> (v - mean) * (v - mean)).sum() / employeeWorkDays.size();
                workloadBalanceScore = Math.max(0, 1000 - (int) (var * 600));
            } else {
                workloadBalanceScore = 800;
            }

            // Female day-shift balance scoring (encourage representation of both MORNING and GENERAL when unpreferred)
            for (Employee emp : employees) {
                if (emp.getGender() == Gender.FEMALE && emp.isActive() && !emp.isDevelopmentTeam()) {
                    ApplicablePreference ep = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
                    boolean hasExplicitShiftPref = ep != null && ep.hasPreferredShifts();
                    if (!hasExplicitShiftPref) {
                        List<RosterAssignment> fList = empMap.getOrDefault(emp.getId(), Collections.emptyList());
                        int mCount = 0;
                        int gCount = 0;
                        int wCount = 0;
                        for (RosterAssignment a : fList) {
                            if (!a.isWeeklyOff() && !a.isOnLeave()
                                    && a.getShift() != null && a.getShift().getShiftType() != ShiftType.OFF) {
                                wCount++;
                                if (a.getShift().getShiftType() == ShiftType.MORNING) mCount++;
                                else if (a.getShift().getShiftType() == ShiftType.GENERAL) gCount++;
                            }
                        }
                        if (wCount >= 4 && (mCount == 0 || gCount == 0 || Math.abs(mCount - gCount) > 4)) {
                            workloadBalanceScore -= 4500;
                        }
                    }
                }
            }

            // Development team schedule alignment scoring
            for (Employee emp : employees) {
                if (emp != null && emp.isDevelopmentTeam()) {
                    List<RosterAssignment> dList = empMap.getOrDefault(emp.getId(), Collections.emptyList());
                    for (RosterAssignment a : dList) {
                        if (a.isWeeklyOff()) {
                            if (a.getRosterDate().getDayOfWeek() == DayOfWeek.SATURDAY
                                    || a.getRosterDate().getDayOfWeek() == DayOfWeek.SUNDAY) {
                                rollingHistoryScore += 300; // Reward weekend off for Dev team
                            }
                        } else if (!a.isOnLeave() && a.getShift() != null) {
                            ShiftType st = a.getShift().getShiftType();
                            if (a.getRosterDate().getDayOfWeek() != DayOfWeek.SATURDAY
                                    && a.getRosterDate().getDayOfWeek() != DayOfWeek.SUNDAY) {
                                if (st == ShiftType.GENERAL) {
                                    rollingHistoryScore += 400; // Reward Mon-Fri General for Dev team
                                } else if (st == ShiftType.NIGHT) {
                                    rollingHistoryScore -= 3000;
                                } else if (st == ShiftType.EVENING) {
                                    rollingHistoryScore -= 1500;
                                }
                            }
                        }
                    }
                }
            }

            // Paired employee synchronization scoring
            for (Employee emp : employees) {
                if (emp.getPairedEmployeeId() != null && emp.getId() < emp.getPairedEmployeeId()) {
                    Employee pairedEmp = employees.stream()
                            .filter(e -> e.getId().equals(emp.getPairedEmployeeId()))
                            .findFirst()
                            .orElse(null);
                    if (pairedEmp != null) {
                        List<RosterAssignment> rList = empMap.getOrDefault(emp.getId(), Collections.emptyList());
                        List<RosterAssignment> pList = empMap.getOrDefault(pairedEmp.getId(), Collections.emptyList());
                        Map<LocalDate, RosterAssignment> rDateMap = rList.stream()
                                .collect(Collectors.toMap(RosterAssignment::getRosterDate, a -> a, (a1, a2) -> a1));
                        ApplicablePreference rPref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
                        ApplicablePreference pPref = preferencesMap != null ? preferencesMap.get(pairedEmp.getId()) : null;
                        for (RosterAssignment pA : pList) {
                            RosterAssignment rA = rDateMap.get(pA.getRosterDate());
                            if (rA != null) {
                                if (rA.isWeeklyOff() && pA.isWeeklyOff()) {
                                    continuityScore += 500;
                                } else if (!rA.isWeeklyOff() && !pA.isWeeklyOff() && !rA.isOnLeave() && !pA.isOnLeave()) {
                                    ShiftType rType = rA.getShift() != null ? rA.getShift().getShiftType() : null;
                                    ShiftType pType = pA.getShift() != null ? pA.getShift().getShiftType() : null;
                                    if (rType == ShiftType.MORNING && pType == ShiftType.MORNING) {
                                        continuityScore += 500;
                                    } else if ((rType == ShiftType.EVENING && pType == ShiftType.MORNING
                                            && !explicitlyPrefersShift(rPref, ShiftType.EVENING, pA.getRosterDate()))
                                            || (rType == ShiftType.MORNING && pType == ShiftType.EVENING
                                            && !explicitlyPrefersShift(pPref, ShiftType.EVENING, pA.getRosterDate()))) {
                                        continuityScore -= 25000;
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Tailored Night Target alignment scoring
            for (Employee emp : employees) {
                if (emp.getGender() == Gender.MALE) {
                    List<RosterAssignment> mList = empMap.getOrDefault(emp.getId(), Collections.emptyList());
                    int nights = (int) mList.stream()
                            .filter(a -> !a.isWeeklyOff() && !a.isOnLeave()
                                    && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT)
                            .count();
                    if (emp.isDevelopmentTeam()) {
                        if (nights == 0) nightFairnessScore += 600;
                        else if (nights == 1) nightFairnessScore += 0;
                        else nightFairnessScore -= 2500;
                    } else {
                        int maxN = emp.getMaxNightsPerWeek() != null ? emp.getMaxNightsPerWeek() : 2;
                        if (maxN == 1) {
                            if (nights == 1) nightFairnessScore += 800;
                            else if (nights == 0) nightFairnessScore -= 1200;
                            else if (nights > 1) nightFairnessScore -= 3500;
                        } else if (maxN == 2) {
                            if (nights >= 1 && nights <= 2) nightFairnessScore += 600;
                            else if (nights == 0) nightFairnessScore -= 800;
                            else if (nights > 2) nightFairnessScore -= 2500;
                        } else {
                            if (nights >= 2 && nights <= maxN) nightFairnessScore += 600;
                            else if (nights == 1) nightFairnessScore += 200;
                            else if (nights == 0) nightFairnessScore -= 800;
                            else if (nights > maxN) nightFairnessScore -= 1500;
                        }
                    }
                }
            }
        }

        int fairnessScore = nightFairnessScore + eveningFairnessScore + workloadBalanceScore
                + weeklyOffDistributionScore + rollingHistoryScore;

        // 4. Diversity score
        String candidateFp = computeRosterFingerprint(assignments);
        if (previousFingerprints != null && !previousFingerprints.contains(candidateFp)) {
            diversityScore += 500;
        }

        int totalScore = prefScore + continuityScore + fairnessScore + diversityScore;
        return new RosterScoringBreakdown(
                totalScore, prefScore, continuityScore, fairnessScore, diversityScore,
                nightFairnessScore, eveningFairnessScore, workloadBalanceScore,
                weeklyOffDistributionScore, rollingHistoryScore
        );
    }

    public static boolean explicitlyPrefersShift(ApplicablePreference pref, ShiftType shiftType, LocalDate date) {
        if (pref == null || shiftType == null) {
            return false;
        }
        if (date != null) {
            if (pref.isShiftAvoidedOnDate(shiftType, date)) {
                return false;
            }
            ShiftType target = pref.getTargetShiftForDate(date);
            if (target != null) {
                return target == shiftType;
            }
        }
        return pref.isShiftPreferred(shiftType);
    }

    public static boolean hasSingleNightUnpairedDesignation(Employee e) {
        return e != null && !e.isDevelopmentTeam() && e.getPairedEmployeeId() == null
                && e.getMaxNightsPerWeek() != null && e.getMaxNightsPerWeek() == 1;
    }

    public static int resolveEffectiveMaxNights(
            Employee emp,
            int maxNightsAllowed,
            long nonDevMalePoolSize,
            int workingDays,
            boolean hasNightPreference) {
        int base = (emp.getMaxNightsPerWeek() != null)
                ? emp.getMaxNightsPerWeek()
                : maxNightsAllowed;
        if (workingDays == 6 && nonDevMalePoolSize <= 4
                && emp.getMaxNightsPerWeek() != null && emp.getMaxNightsPerWeek() == 1
                && !emp.isDevelopmentTeam()
                && !hasNightPreference) {
            base = Math.max(base, 2);
        }
        return Math.min(2, base);
    }

    public static int computeMaxNightsAllowed(
            List<Employee> employees,
            long sundayNightBeforeCount,
            int defaultMaxNightsPerCycle) {
        if (employees == null || employees.isEmpty()) {
            return defaultMaxNightsPerCycle;
        }
        long nightEligibleMales = employees.stream()
                .filter(e -> e.getGender() == Gender.MALE && e.isActive() && !e.isDevelopmentTeam())
                .count();
        if (sundayNightBeforeCount > 0) {
            nightEligibleMales = Math.max(1, nightEligibleMales - sundayNightBeforeCount);
        }
        if (nightEligibleMales <= 2) {
            return (int) Math.ceil(7.0 / Math.max(1, nightEligibleMales));
        }
        return defaultMaxNightsPerCycle;
    }

    public static int score(
            Employee employee,
            ShiftType shiftType,
            LocalDate date,
            Map<Long, Shift> lastShiftMap,
            Map<Long, LocalDate> lastShiftDateMap,
            Map<Long, Integer> cycleNightCounts,
            Map<Long, Map<ShiftType, Integer>> shiftCountsMap,
            Map<Long, Set<LocalDate>> weeklyOffs,
            LocalDate cycleStartDate,
            ApplicablePreference pref,
            int randomSeed,
            ToLongFunction<ShiftType> priorShiftCountLookup,
            Predicate<LocalDate> isApprovedLeaveOnDate) {
        Map<ShiftType, Integer> myCounts = shiftCountsMap != null ? shiftCountsMap.get(employee.getId()) : null;
        int shiftCount = myCounts != null
                ? myCounts.getOrDefault(shiftType, 0)
                : (priorShiftCountLookup != null ? (int) priorShiftCountLookup.applyAsLong(shiftType) : 0);
        int morningCount = myCounts != null ? myCounts.getOrDefault(ShiftType.MORNING, 0) : 0;
        int generalCount = myCounts != null ? myCounts.getOrDefault(ShiftType.GENERAL, 0) : 0;
        int eveningCount = myCounts != null ? myCounts.getOrDefault(ShiftType.EVENING, 0) : 0;
        int nightCount = myCounts != null ? myCounts.getOrDefault(ShiftType.NIGHT, 0) : 0;

        int score = shiftCount * 20;

        if (shiftType == ShiftType.EVENING && employee != null && employee.getGender() == Gender.MALE) {
            boolean prefersEve = pref != null && pref.isShiftPreferred(ShiftType.EVENING);
            if (!prefersEve && eveningCount >= 3) {
                score += 30000;
            } else if (prefersEve && eveningCount >= 4) {
                score += 30000;
            } else if (prefersEve && eveningCount == 3) {
                score += 5000;
            }
        }

        // Development Team schedule rule (Mon-Fri General 09:30-18:00, Sat-Sun Off)
        if (employee != null && employee.isDevelopmentTeam()) {
            boolean isWeekend = (date != null
                    && (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY));
            if (!isWeekend) {
                if (shiftType == ShiftType.GENERAL) {
                    score -= 15000;
                } else if (shiftType == ShiftType.NIGHT) {
                    score += 35000;
                } else if (shiftType == ShiftType.EVENING) {
                    score += 25000;
                } else if (shiftType == ShiftType.MORNING) {
                    score += 25000;
                }
            } else {
                if (shiftType == ShiftType.NIGHT) {
                    score += 30000;
                } else if (shiftType == ShiftType.EVENING) {
                    score += 20000;
                }
            }
        }

        // Paired Employee Synchronization Pairing (Prefer Morning together, avoid late Evening unless explicitly preferred)
        if (employee != null && employee.getPairedEmployeeId() != null) {
            boolean prefersEvening = explicitlyPrefersShift(pref, ShiftType.EVENING, date);
            boolean prefersNonMorning = (pref != null && pref.hasPreferredShifts() && !pref.isShiftPreferred(ShiftType.MORNING))
                    || (pref != null && date != null && pref.getTargetShiftForDate(date) != null
                    && pref.getTargetShiftForDate(date) != ShiftType.MORNING);
            if (shiftType == ShiftType.MORNING && !prefersNonMorning) {
                score -= 8000;
            } else if (shiftType == ShiftType.EVENING && !prefersEvening) {
                score += 45000;
            }
        }

        // Tailored Night & Evening Absorption for employees configured with higher night allowance
        if (employee != null && employee.getMaxNightsPerWeek() != null && employee.getMaxNightsPerWeek() >= 2) {
            if (shiftType == ShiftType.NIGHT) {
                score -= 5000;
            } else if (shiftType == ShiftType.EVENING) {
                score -= 4000;
            } else if (shiftType == ShiftType.MORNING || shiftType == ShiftType.GENERAL) {
                score += 1500;
            }
        }

        // 1. Approved Employee Preferences (High Priority with deterministic priority ordering)
        if (pref != null) {
            ShiftType dateSpecificShift = (date != null) ? pref.getTargetShiftForDate(date) : null;
            if (dateSpecificShift != null) {
                if (shiftType == dateSpecificShift) {
                    score -= 30000; // Priority: Exact date-specific or recurring shift preference
                } else {
                    score += 30000; // Strong penalty to keep candidate available for target shift
                }
            } else {
                if (pref.isShiftPreferred(shiftType)) {
                    int rank = pref.getShiftPreferenceRank(shiftType);
                    if (rank == 0) {
                        score -= 25000; // Priority 1: highest preference reward (Authoritative Level 3)
                    } else if (rank == 1) {
                        score -= 15000; // Priority 2: secondary preference reward
                    } else if (rank == 2) {
                        score -= 8000; // Priority 3: tertiary preference reward
                    } else {
                        score -= 4000; // Priority 4+: fallback preference reward
                    }
                } else if (pref.hasPreferredShifts()) {
                    // Heavy penalty for non-preferred shift when employee has explicit Admin preferences
                    score += 7500;
                }
            }

            // Lookahead: protect tomorrow's preference from 12h rest violations
            if (date != null) {
                ShiftType tomorrowDatePref = pref.getTargetShiftForDate(date.plusDays(1));
                if (tomorrowDatePref != null) {
                    if (tomorrowDatePref == ShiftType.MORNING || tomorrowDatePref == ShiftType.GENERAL) {
                        if (shiftType == ShiftType.EVENING || shiftType == ShiftType.NIGHT) {
                            score += 40000; // Do not assign Evening/Night today if employee prefers Morning/General tomorrow!
                        }
                    } else if (tomorrowDatePref == ShiftType.EVENING) {
                        if (shiftType == ShiftType.NIGHT) {
                            score += 40000; // Do not assign Night today if employee prefers Evening tomorrow!
                        }
                    }
                }
            }

            if (pref.isDayPreferredOff(date.getDayOfWeek()) && shiftType != ShiftType.OFF) {
                score += 1200;
            }

            if (pref.isDayPreferredWorking(date.getDayOfWeek()) && shiftType != ShiftType.OFF) {
                score -= 500;
            }
        }

        // 2. Shift Block Continuity & Transition Scoring (Continuous Shift Blocks)
        Shift lastShiftObj = lastShiftMap != null ? lastShiftMap.get(employee.getId()) : null;
        LocalDate lastShiftDate = lastShiftDateMap != null ? lastShiftDateMap.get(employee.getId()) : null;
        boolean isConsecutiveDay = (lastShiftDate != null && date != null && lastShiftDate.equals(date.minusDays(1)));
        ShiftType lastShift = (lastShiftObj != null && isConsecutiveDay) ? lastShiftObj.getShiftType() : null;
        ShiftType lastWorkingShift = (lastShiftObj != null && lastShiftObj.getShiftType() != ShiftType.OFF)
                ? lastShiftObj.getShiftType() : null;

        if (lastWorkingShift != null) {
            if (lastWorkingShift == shiftType) {
                // Multi-day same-shift block bonus: high reward for continuity (M->M, G->G, E->E, N->N)
                score -= 2500;
                if (shiftCount <= 4) {
                    score -= 600; // Bonus to sustain continuous block
                }
            } else {
                // Check if employee already worked this shiftType earlier in the current cycle
                int timesWorkedEarlier = myCounts != null ? myCounts.getOrDefault(shiftType, 0) : 0;
                if (timesWorkedEarlier > 0) {
                    // Fragmented recurrence penalty (e.g. M -> G -> M or G -> E -> G)
                    score += 65000; // Heavy penalty to eliminate fragmented recurrence
                } else {
                    // Natural fresh shift transition
                    if ((lastWorkingShift == ShiftType.MORNING && shiftType == ShiftType.GENERAL)
                            || (lastWorkingShift == ShiftType.GENERAL && shiftType == ShiftType.MORNING)) {
                        score -= 100; // Smooth day-shift transition
                    } else if ((lastWorkingShift == ShiftType.GENERAL && shiftType == ShiftType.EVENING)
                            || (lastWorkingShift == ShiftType.EVENING && shiftType == ShiftType.GENERAL)) {
                        score -= 50; // Smooth afternoon/evening transition
                    } else if ((lastWorkingShift == ShiftType.MORNING && shiftType == ShiftType.EVENING)
                            || (lastWorkingShift == ShiftType.EVENING && shiftType == ShiftType.MORNING)) {
                        score += 500; // Sharp transition penalized
                    } else if (lastWorkingShift == ShiftType.GENERAL && shiftType == ShiftType.NIGHT) {
                        score += 200;
                    } else if (lastWorkingShift == ShiftType.EVENING && shiftType == ShiftType.NIGHT) {
                        score -= 50;
                    }
                }
            }
        }

        // 3. Female Shift Balance (Part A #3)
        if (employee.getGender() == Gender.FEMALE) {
            boolean prefersSpecificDayShift = (pref != null && pref.hasPreferredShifts()
                    && (pref.isShiftPreferred(ShiftType.MORNING) ^ pref.isShiftPreferred(ShiftType.GENERAL)));

            if (!prefersSpecificDayShift) {
                if (shiftType == ShiftType.MORNING) {
                    if (morningCount >= 4 && generalCount == 0) {
                        score += 12000;
                    } else if (morningCount > generalCount + 1) {
                        score += (morningCount - generalCount) * 350;
                    } else if (morningCount < generalCount) {
                        score -= (generalCount - morningCount) * 300;
                    }
                } else if (shiftType == ShiftType.GENERAL) {
                    if (morningCount >= 4 && generalCount == 0) {
                        score -= 12000;
                    } else if (generalCount >= 4 && morningCount == 0) {
                        score += 12000;
                    } else if (generalCount > morningCount + 1) {
                        score += (generalCount - morningCount) * 350;
                    } else if (generalCount < morningCount) {
                        score -= (morningCount - generalCount) * 300;
                    }
                }
            }
        }

        // 4. Male Shift Balance (Part A #1, #4)
        if (employee.getGender() == Gender.MALE) {
            int dayDuties = morningCount + generalCount;
            LocalDate scheduledOff = null;
            if (weeklyOffs != null && weeklyOffs.containsKey(employee.getId())) {
                Set<LocalDate> offs = weeklyOffs.get(employee.getId());
                if (offs != null) {
                    scheduledOff = offs.stream()
                            .filter(d -> !d.isBefore(date))
                            .min(LocalDate::compareTo)
                            .orElse(offs.stream().min(LocalDate::compareTo).orElse(null));
                }
            }
            int dayOffset = (cycleStartDate != null && date != null)
                    ? (int) ChronoUnit.DAYS.between(cycleStartDate, date) : 0;
            int offOffset = (scheduledOff != null && cycleStartDate != null)
                    ? (int) ChronoUnit.DAYS.between(cycleStartDate, scheduledOff) : -1;
            int daysToOff = (offOffset >= 0 && offOffset >= dayOffset) ? (offOffset - dayOffset) : 7;
            int targetNightStart = offOffset >= 0 ? Math.max(0, offOffset - 2) : 7;
            int daysToLateShift = Math.min(daysToOff, (targetNightStart >= dayOffset ? targetNightStart - dayOffset : 7));

            if (shiftType == ShiftType.EVENING) {
                boolean continuingEvening = (lastWorkingShift == ShiftType.EVENING);
                if (eveningCount >= 3 && (pref == null
                        || (pref.getTargetShiftForDate(date) != ShiftType.EVENING && !pref.isShiftPreferred(ShiftType.EVENING)))) {
                    score += 70000;
                }
                if (!continuingEvening) {
                    if (eveningCount == 1) {
                        score += 3000;
                    } else if (eveningCount == 2) {
                        score += 15000;
                    } else if (eveningCount >= 3) {
                        score += 50000;
                    }

                    if (lastShift != ShiftType.EVENING) {
                        if (dayDuties == 0 && daysToLateShift >= 3) {
                            score += 15000;
                        } else if (daysToLateShift <= 2 && daysToLateShift >= 1) {
                            score -= 1500;
                        }
                    }
                }
            }

            if (shiftType == ShiftType.NIGHT) {
                int myCurNights = cycleNightCounts != null ? cycleNightCounts.getOrDefault(employee.getId(), 0) : nightCount;
                int priorNights = priorShiftCountLookup != null ? (int) priorShiftCountLookup.applyAsLong(ShiftType.NIGHT) : 0;

                boolean wasNightYesterday = (lastShift == ShiftType.NIGHT);
                boolean prefersNonNight = (pref != null && pref.hasPreferredShifts() && !pref.isShiftPreferred(ShiftType.NIGHT));

                boolean isSmallMalePool = (shiftCountsMap != null && shiftCountsMap.size() <= 6);
                int empMaxN = employee.getMaxNightsPerWeek() != null ? employee.getMaxNightsPerWeek() : 2;
                if (prefersNonNight) {
                    score += 35000;
                } else if (empMaxN == 1) {
                    if (myCurNights == 0) score -= 5500;
                    else if (isSmallMalePool && myCurNights == 1) score -= 4000;
                    else score += 40000;
                } else if (empMaxN == 2) {
                    if (myCurNights == 0) score -= 5500;
                    else if (myCurNights == 1) score -= 4000;
                    else score += 25000;
                } else {
                    if (myCurNights == 0) score -= 6000;
                    else if (myCurNights == 1) score -= 5000;
                    else if (myCurNights == 2) score -= 2500;
                    else score += 15000;
                }

                if (employee.isDevelopmentTeam()) {
                    return 100000; // Dev team exempt from night shifts
                }

                boolean isTargetMale = employee.getGender() == Gender.MALE && !employee.isDevelopmentTeam();
                if (!isTargetMale && !employee.isDevelopmentTeam()) {
                    score += 35000;
                }

                if (wasNightYesterday) {
                    int curN = cycleNightCounts != null ? cycleNightCounts.getOrDefault(employee.getId(), 0) : nightCount;
                    int maxN = employee.getMaxNightsPerWeek() != null ? employee.getMaxNightsPerWeek() : 2;
                    if (curN == 1 && maxN >= 2) {
                        score -= 50000; // BATCH 128: Top priority: cluster consecutive night shifts (Night -> Night)!
                    } else {
                        return 100000; // Limit reached or cannot work more than 2 consecutive nights
                    }
                } else if (myCurNights == 0) {
                    if (!prefersNonNight) {
                        score -= 3500;
                        score += priorNights * 300;

                        boolean isLeaveTomorrow = (date != null
                                && isApprovedLeaveOnDate != null
                                && isApprovedLeaveOnDate.test(date.plusDays(1)));
                        if (isLeaveTomorrow) {
                            score -= 4500;
                        } else if (offOffset >= 0) {
                            if (dayOffset == offOffset - 1) {
                                score -= 8000; // Night immediately before scheduled weekly off
                                if (empMaxN == 1) {
                                    score -= 8000; // Priority for 1-night employee before their off
                                }
                            } else if (empMaxN >= 2 && dayOffset == offOffset - 2) {
                                score -= 8000; // Start of a 2-night consecutive block (Night -> Night -> Off)!
                            } else if (dayOffset == 6) {
                                score -= 6000; // Sunday night into Monday Off next cycle
                            } else if (empMaxN >= 2 && dayOffset == 5) {
                                score -= 6000; // Saturday night into Sunday night
                            } else {
                                score += 25000; // Not immediately before an off day: heavily penalize!
                            }
                        }
                    } else {
                        score += 5000; // Strong penalty: do not push non-night preferring male into night
                    }
                } else {
                    score += 5000;
                }
            }

            if (shiftType == ShiftType.MORNING || shiftType == ShiftType.GENERAL) {
                if (dayDuties == 0) {
                    score -= 1000;
                }
                if (eveningCount >= 1 && nightCount >= 1) {
                    score -= 200;
                }
            }
        }

        // 5. Controlled Non-Deterministic Tie-Breaking & Attempt Diversity Exploration
        int perturbationRange = (randomSeed != 0 && Math.abs(randomSeed) % 5 >= 3) ? 3500 : 1000;
        int attemptPerturbation = (int) (((employee.getId() * 313L + randomSeed * 7919L
                + (date != null ? date.getDayOfMonth() * 17L : 0)) % (perturbationRange * 2L + 1L)) - perturbationRange);
        score += attemptPerturbation;

        return score;
    }

    public static int calculateRosterQualityScore(List<RosterAssignment> assignments) {
        if (assignments == null || assignments.isEmpty()) {
            return 0;
        }
        int score = 1000;

        Map<Long, List<RosterAssignment>> byEmployee = assignments.stream()
                .collect(Collectors.groupingBy(a -> a.getEmployee().getId()));

        for (List<RosterAssignment> empAssignments : byEmployee.values()) {
            empAssignments.sort(Comparator.comparing(RosterAssignment::getRosterDate));
            ShiftType last = null;
            int consecutive = 0;
            for (RosterAssignment a : empAssignments) {
                if (a.isWeeklyOff() || a.isOnLeave() || a.getShift().getShiftType() == ShiftType.OFF) {
                    last = null;
                    consecutive = 0;
                    continue;
                }
                ShiftType cur = a.getShift().getShiftType();
                if (last != null) {
                    if (last == cur) {
                        consecutive++;
                        score += 25 * consecutive; // Reward multi-day shift blocks
                    } else {
                        if ((last == ShiftType.MORNING && cur == ShiftType.GENERAL)
                                || (last == ShiftType.GENERAL && cur == ShiftType.MORNING)
                                || (last == ShiftType.GENERAL && cur == ShiftType.EVENING)
                                || (last == ShiftType.EVENING && cur == ShiftType.NIGHT)) {
                            score += 5; // Smooth rotation
                        } else {
                            score -= 15; // Clashing transition
                        }
                        consecutive = 0;
                    }
                }
                last = cur;
            }
        }
        return score;
    }

    public static int calculateAssignmentDifference(List<RosterAssignment> a1, List<RosterAssignment> a2) {
        if (a1 == null || a2 == null) {
            return Integer.MAX_VALUE;
        }
        Map<String, ShiftType> map1 = new HashMap<>();
        for (RosterAssignment a : a1) {
            if (a.getEmployee() != null && a.getRosterDate() != null) {
                map1.put(a.getEmployee().getId() + "_" + a.getRosterDate(),
                        a.isWeeklyOff() ? ShiftType.OFF : (a.getShift() != null ? a.getShift().getShiftType() : ShiftType.OFF));
            }
        }
        int diff = 0;
        for (RosterAssignment a : a2) {
            if (a.getEmployee() != null && a.getRosterDate() != null) {
                String key = a.getEmployee().getId() + "_" + a.getRosterDate();
                ShiftType s1 = map1.get(key);
                ShiftType s2 = a.isWeeklyOff() ? ShiftType.OFF : (a.getShift() != null ? a.getShift().getShiftType() : ShiftType.OFF);
                if (s1 != s2) {
                    diff++;
                }
            }
        }
        return diff;
    }

    public static int computeCandidateQualityScore(
            int candidateRank,
            int criticalConflicts,
            RosterScoringBreakdown scores,
            int preferenceMatchPct) {
        if (criticalConflicts > 0) {
            return Math.max(30, 60 - criticalConflicts * 15);
        }
        int base = 92;
        if (preferenceMatchPct >= 95) base += 4;
        else if (preferenceMatchPct >= 90) base += 3;
        else if (preferenceMatchPct >= 80) base += 1;

        if (scores != null && scores.continuityScore() >= 3000) base += 2;
        if (scores != null && scores.fairnessScore() >= 1000) base += 1;

        int finalScore = base - (candidateRank * 2);
        return Math.min(98, Math.max(86, finalScore));
    }

    public static int calculatePreferenceMatchPct(
            List<RosterAssignment> assignments,
            Map<Long, ApplicablePreference> preferencesMap) {
        if (assignments == null || assignments.isEmpty()) {
            return 100;
        }
        int totalEvaluated = 0;
        int matched = 0;
        for (RosterAssignment a : assignments) {
            if (a.getEmployee() == null) {
                continue;
            }
            ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(a.getEmployee().getId()) : null;
            if (pref == null) {
                continue;
            }

            if (a.isWeeklyOff()) {
                if (pref.hasPreferredOffDays()) {
                    totalEvaluated++;
                    if (pref.isDayPreferredOff(a.getRosterDate().getDayOfWeek())) {
                        matched++;
                    }
                }
                continue;
            }
            if (a.isOnLeave()) {
                continue;
            }

            ShiftType assigned = a.getShift() != null ? a.getShift().getShiftType() : null;
            if (assigned == null || assigned == ShiftType.OFF) {
                continue;
            }

            ShiftType datePref = pref.getDateSpecificShift(a.getRosterDate());
            if (datePref != null) {
                totalEvaluated++;
                if (assigned == datePref) {
                    matched++;
                }
            } else if (pref.hasPreferredShifts()) {
                totalEvaluated++;
                if (pref.isShiftPreferred(assigned)) {
                    matched++;
                }
            }
        }
        if (totalEvaluated == 0) {
            return 96;
        }
        return Math.min(100, Math.max(70, Math.round((float) matched * 100f / totalEvaluated)));
    }

    public static Map<String, String> buildEmployeeScheduleSummary(
            List<RosterAssignment> assignments,
            List<Employee> employees) {
        Map<String, String> summary = new LinkedHashMap<>();
        if (assignments == null || employees == null) {
            return summary;
        }

        Map<Long, List<RosterAssignment>> empMap = assignments.stream()
                .filter(a -> a.getEmployee() != null)
                .collect(Collectors.groupingBy(a -> a.getEmployee().getId()));

        for (Employee emp : employees) {
            List<RosterAssignment> list = empMap.getOrDefault(emp.getId(), Collections.emptyList());
            list.sort(Comparator.comparing(RosterAssignment::getRosterDate));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < list.size(); i++) {
                RosterAssignment a = list.get(i);
                if (i > 0) {
                    sb.append(" ");
                }
                if (a.isWeeklyOff()) sb.append("O");
                else if (a.isOnLeave()) sb.append("L");
                else if (a.getShift() == null) sb.append("-");
                else {
                    switch (a.getShift().getShiftType()) {
                        case MORNING -> sb.append("M");
                        case GENERAL -> sb.append("G");
                        case EVENING -> sb.append("E");
                        case NIGHT -> sb.append("N");
                        case OFF -> sb.append("O");
                    }
                }
            }
            String name = emp.getFirstName() != null ? emp.getFirstName() : emp.getEmployeeCode();
            summary.put(name, sb.toString());
        }
        return summary;
    }
}
