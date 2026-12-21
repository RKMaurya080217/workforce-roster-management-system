package com.weeklyroster.service;

import com.weeklyroster.dto.ApplicablePreference;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.Gender;
import com.weeklyroster.entity.Holiday;
import com.weeklyroster.entity.RosterAssignment;
import com.weeklyroster.entity.RosterCycle;
import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.ToIntBiFunction;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Stateless constraint-repair, coverage rebalancing, weekly-off enforcement,
 * rest-interval repair, and male evening balancing helper extracted from
 * {@link RosterService}. Holds no Spring beans or mutable state; all lookups
 * and policy checks are supplied through {@link Context}.
 */
final class RosterConstraintRepairer {

    private static final Logger log = LoggerFactory.getLogger(RosterConstraintRepairer.class);

    @FunctionalInterface
    interface EligibilityCheck {
        boolean test(Employee employee, ShiftType shiftType, ApplicablePreference pref, LocalDate date);
    }

    @FunctionalInterface
    interface RestCheck {
        boolean test(LocalDate prevDate, Shift prevShift, LocalDate currDate, Shift currShift);
    }

    @FunctionalInterface
    interface MaxNightsResolver {
        int resolve(Employee emp, int maxNightsAllowed, long nonDevMalePoolSize, int workingDays,
                Map<Long, ApplicablePreference> preferencesMap, LocalDate startDate, LocalDate endDate);
    }

    record Context(
            BiFunction<Long, LocalDate, List<RosterAssignment>> prevWorkedLookup,
            BiFunction<LocalDate, LocalDate, List<Holiday>> holidaysLookup,
            EligibilityCheck isEligible,
            RestCheck hasMinimumRest,
            ToIntFunction<LocalDate> requiredMorningMin,
            ToIntFunction<LocalDate> requiredEveningMin,
            Predicate<LocalDate> isWeekend,
            BiPredicate<ApplicablePreference, LocalDate> hasTargetWorkShift,
            BiPredicate<ApplicablePreference, LocalDate> hasTargetOffShift,
            BiPredicate<Long, LocalDate> isApprovedLeave,
            MaxNightsResolver resolveEffectiveMaxNights,
            ToIntBiFunction<List<Employee>, LocalDate> computeMaxNightsAllowed,
            BiPredicate<Long, LocalDate> isPinnedSlot
    ) {
    }

    private final Context ctx;

    RosterConstraintRepairer(Context ctx) {
        this.ctx = ctx;
    }
	boolean hasRestWithAdjacent(Long empId, LocalDate date, Shift targetShift, RosterAssignment prev, RosterAssignment next) {
		if (targetShift == null) return true;
		if (next != null && !next.isWeeklyOff() && !next.isOnLeave() && next.getShift() != null) {
			if (!ctx.hasMinimumRest().test(date, targetShift, next.getRosterDate(), next.getShift())) {
				return false;
			}
		}
		if (prev != null) {
			if (!prev.isWeeklyOff() && !prev.isOnLeave() && prev.getShift() != null) {
				return ctx.hasMinimumRest().test(prev.getRosterDate(), prev.getShift(), date, targetShift);
			}
			return true;
		}
		if (empId != null) {
			List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(empId, date);
			if (!prevWorked.isEmpty()) {
				RosterAssignment lastA = prevWorked.get(0);
				if (lastA.getRosterDate() != null && lastA.getRosterDate().equals(date.minusDays(1)) && lastA.getShift() != null) {
					return ctx.hasMinimumRest().test(lastA.getRosterDate(), lastA.getShift(), date, targetShift);
				}
			}
		}
		return true;
	}

	ShiftType pickBestWorkShiftForEmployee(Employee emp, LocalDate date, List<RosterAssignment> assignments,
			Map<ShiftType, Shift> shifts, Map<Long, ApplicablePreference> preferencesMap,
			RosterAssignment prev, RosterAssignment next) {
		ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
		if (emp.isDevelopmentTeam() && !ctx.isWeekend().test(date)) {
			return ShiftType.GENERAL;
		}
		List<ShiftType> candidates = new ArrayList<>();
		if (pref != null && pref.getTargetShiftForDate(date) != null && pref.getTargetShiftForDate(date) != ShiftType.OFF) {
			candidates.add(pref.getTargetShiftForDate(date));
		}
		if (pref != null && pref.hasPreferredShifts()) {
			List<ShiftType> order = (pref.preferredShiftOrder() != null && !pref.preferredShiftOrder().isEmpty())
					? pref.preferredShiftOrder()
					: new ArrayList<>(pref.preferredShifts());
			for (ShiftType pSt : order) {
				if (pSt != ShiftType.OFF && pSt != ShiftType.NIGHT && !candidates.contains(pSt)) {
					candidates.add(pSt);
				}
			}
		}
		for (ShiftType st : List.of(ShiftType.MORNING, ShiftType.GENERAL, ShiftType.EVENING)) {
			if (!candidates.contains(st)) candidates.add(st);
		}

		for (ShiftType st : candidates) {
			if (!ctx.isEligible().test(emp, st, pref, date)) continue;
			if (st == ShiftType.EVENING && emp.getGender() == Gender.FEMALE) continue;
			if (st == ShiftType.EVENING && emp.getPairedEmployeeId() != null
					&& !RosterScoringHelper.explicitlyPrefersShift(pref, ShiftType.EVENING, date)) {
				boolean partnerWorkingToday = assignments.stream().anyMatch(a2 -> a2.getRosterDate().equals(date) && a2.getEmployee().getId().equals(emp.getPairedEmployeeId()) && !a2.isWeeklyOff() && !a2.isOnLeave());
				if (partnerWorkingToday) continue;
			}
			Shift candidateShift = shifts.get(st);
			if (!hasRestWithAdjacent(emp.getId(), date, candidateShift, prev, next)) continue;

			int maxCap = shifts.containsKey(st) ? shifts.get(st).getCapacity() : 2;
			if (st == ShiftType.GENERAL) maxCap = Math.max(10, maxCap);
			long curCount = assignments.stream()
					.filter(x -> x.getRosterDate().equals(date) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == st)
					.count();
			if (curCount < maxCap) {
				return st;
			}
		}
		for (ShiftType st : candidates) {
			if (!ctx.isEligible().test(emp, st, pref, date)) continue;
			if (st == ShiftType.EVENING && emp.getGender() == Gender.FEMALE) continue;
			Shift candidateShift = shifts.get(st);
			if (hasRestWithAdjacent(emp.getId(), date, candidateShift, prev, next)) {
				return st;
			}
		}
		if (prev != null && !prev.isWeeklyOff() && !prev.isOnLeave() && prev.getShift() != null
				&& prev.getShift().getShiftType() == ShiftType.EVENING
				&& emp.getGender() != Gender.FEMALE && ctx.isEligible().test(emp, ShiftType.EVENING, pref, date)) {
			return ShiftType.EVENING;
		}
		return ShiftType.GENERAL;
	}

	ShiftType pickFallbackWorkShiftForDate(Employee emp, ApplicablePreference pref, LocalDate targetDate,
			boolean isWeekendDay, Map<ShiftType, Shift> shifts, List<RosterAssignment> assignments) {
		if (pref != null) {
			ShiftType target = pref.getTargetShiftForDate(targetDate);
			if (target != null && target != ShiftType.OFF && target != ShiftType.NIGHT && ctx.isEligible().test(emp, target, pref, targetDate)) {
				return target;
			}
		}
		if (isWeekendDay && ctx.isEligible().test(emp, ShiftType.MORNING, pref, targetDate)) {
			return ShiftType.MORNING;
		}
		if (isDevelopmentTeam(emp) && ctx.isEligible().test(emp, ShiftType.GENERAL, pref, targetDate)) {
			return ShiftType.GENERAL;
		}
		int maxM = shifts.containsKey(ShiftType.MORNING) ? shifts.get(ShiftType.MORNING).getCapacity() : 2;
		int maxG = shifts.containsKey(ShiftType.GENERAL) ? Math.max(10, shifts.get(ShiftType.GENERAL).getCapacity()) : 10;
		int maxE = shifts.containsKey(ShiftType.EVENING) ? shifts.get(ShiftType.EVENING).getCapacity() : 2;
		long curM = assignments.stream().filter(x -> x.getRosterDate().equals(targetDate) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.MORNING).count();
		long curG = assignments.stream().filter(x -> x.getRosterDate().equals(targetDate) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.GENERAL).count();
		long curE = assignments.stream().filter(x -> x.getRosterDate().equals(targetDate) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.EVENING).count();
		if (pref != null && pref.hasPreferredShifts()) {
			List<ShiftType> order = (pref.preferredShiftOrder() != null && !pref.preferredShiftOrder().isEmpty())
					? pref.preferredShiftOrder()
					: new ArrayList<>(pref.preferredShifts());
			for (ShiftType pSt : order) {
				if (pSt == ShiftType.OFF || pSt == ShiftType.NIGHT || !ctx.isEligible().test(emp, pSt, pref, targetDate)) continue;
				if (pSt == ShiftType.EVENING && emp.getGender() == Gender.FEMALE) continue;
				long curP = (pSt == ShiftType.MORNING) ? curM : (pSt == ShiftType.EVENING ? curE : curG);
				int maxP = (pSt == ShiftType.MORNING) ? maxM : (pSt == ShiftType.EVENING ? maxE : maxG);
				if (curP < maxP) {
					return pSt;
				}
			}
		}
		if (curM < maxM && ctx.isEligible().test(emp, ShiftType.MORNING, pref, targetDate)) {
			return ShiftType.MORNING;
		}
		if (curG < maxG && ctx.isEligible().test(emp, ShiftType.GENERAL, pref, targetDate)) {
			return ShiftType.GENERAL;
		}
		if (curE < maxE && emp.getGender() == Gender.MALE
				&& (emp.getPairedEmployeeId() == null || RosterScoringHelper.explicitlyPrefersShift(pref, ShiftType.EVENING, targetDate))
				&& ctx.isEligible().test(emp, ShiftType.EVENING, pref, targetDate)) {
			return ShiftType.EVENING;
		}
		return ctx.isEligible().test(emp, ShiftType.GENERAL, pref, targetDate) ? ShiftType.GENERAL : ShiftType.MORNING;
	}

	boolean hasAlternativeUnpreferredDonor(List<RosterAssignment> donors, RosterAssignment current,
			ShiftType donorType, ShiftType targetType, LocalDate date, Map<Long, ApplicablePreference> preferencesMap) {
		return donors.stream().anyMatch(o -> {
			if (o == current || o.isManualAssignment() || o.isOverridden()) return false;
			Employee oe = o.getEmployee();
			if (donorType == ShiftType.GENERAL && targetType != ShiftType.GENERAL && isDevelopmentTeam(oe) && !ctx.isWeekend().test(date)) {
				return false;
			}
			ApplicablePreference op = preferencesMap != null ? preferencesMap.get(oe.getId()) : null;
			if (op != null && op.hasTargetShiftForDate(date)) return false;
			if (!ctx.isEligible().test(oe, targetType, op, date)) return false;
			return op == null || !op.hasPreferredShifts() || !op.isShiftPreferred(donorType);
		});
	}

	boolean causesFragmentedRecurrence(List<RosterAssignment> empList, int idx, ShiftType oldType) {
		if (empList == null || idx < 0 || idx >= empList.size() || oldType == null || oldType == ShiftType.OFF) {
			return false;
		}
		boolean appearsBefore = false;
		for (int i = idx - 1; i >= 0; i--) {
			RosterAssignment a = empList.get(i);
			if (a.isWeeklyOff() || a.isOnLeave() || a.getShift() == null || a.getShift().getShiftType() == ShiftType.OFF) {
				break;
			}
			if (a.getShift().getShiftType() == oldType) {
				appearsBefore = true;
				break;
			}
		}
		if (!appearsBefore) return false;

		boolean appearsAfter = false;
		for (int i = idx + 1; i < empList.size(); i++) {
			RosterAssignment a = empList.get(i);
			if (a.isWeeklyOff() || a.isOnLeave() || a.getShift() == null || a.getShift().getShiftType() == ShiftType.OFF) {
				break;
			}
			if (a.getShift().getShiftType() == oldType) {
				appearsAfter = true;
				break;
			}
		}
		return appearsAfter;
	}

	boolean tryUnlockRestViaPrevDaySwap(RosterAssignment prevAssign, LocalDate todayDate, Shift targetShift,
			List<RosterAssignment> assignments, Map<Long, List<RosterAssignment>> empAssignments,
			Map<Long, ApplicablePreference> preferencesMap, LocalDate cycleStart) {
		Employee emp = prevAssign.getEmployee();
		LocalDate prevDate = prevAssign.getRosterDate();
		ShiftType prevType = prevAssign.getShift().getShiftType();
		ApplicablePreference empPref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
		if (empPref != null && empPref.hasTargetShiftForDate(prevDate)) return false;

		List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList()).stream()
				.sorted(Comparator.comparing(RosterAssignment::getRosterDate)).toList();
		int pIdx = empList.indexOf(prevAssign);
		RosterAssignment prevPrev = pIdx > 0 ? empList.get(pIdx - 1) : null;
		if (prevPrev == null && cycleStart != null && prevDate.equals(cycleStart)) {
			List<RosterAssignment> before = ctx.prevWorkedLookup().apply(emp.getId(), cycleStart);
			if (!before.isEmpty()) prevPrev = before.get(0);
		}

		for (RosterAssignment partner : assignments) {
			if (!partner.getRosterDate().equals(prevDate) || partner.getEmployee().getId().equals(emp.getId())) continue;
			if (!isWorkingShiftAssignment(partner) || partner.isManualAssignment() || partner.isOverridden()) continue;
			ShiftType partnerType = partner.getShift().getShiftType();
			if (partnerType == ShiftType.NIGHT || partnerType == prevType) continue;

			Employee pEmp = partner.getEmployee();
			ApplicablePreference pPref = preferencesMap != null ? preferencesMap.get(pEmp.getId()) : null;
			if (pPref != null && pPref.hasTargetShiftForDate(prevDate)) continue;
			if (!ctx.isEligible().test(emp, partnerType, empPref, prevDate)) continue;
			if (!ctx.isEligible().test(pEmp, prevType, pPref, prevDate)) continue;
			if (emp.isDevelopmentTeam() && !ctx.isWeekend().test(prevDate) && partnerType != ShiftType.GENERAL) continue;
			if (pEmp.isDevelopmentTeam() && !ctx.isWeekend().test(prevDate) && prevType != ShiftType.GENERAL) continue;

			Shift partnerShift = partner.getShift();
			if (!ctx.hasMinimumRest().test(prevDate, partnerShift, todayDate, targetShift)) continue;
			if (isWorkingShiftAssignment(prevPrev) && !ctx.hasMinimumRest().test(prevPrev.getRosterDate(), prevPrev.getShift(), prevDate, partnerShift)) continue;

			List<RosterAssignment> pList = empAssignments.getOrDefault(pEmp.getId(), Collections.emptyList()).stream()
					.sorted(Comparator.comparing(RosterAssignment::getRosterDate)).toList();
			int oIdx = pList.indexOf(partner);
			RosterAssignment pPrev = oIdx > 0 ? pList.get(oIdx - 1) : null;
			if (pPrev == null && cycleStart != null && prevDate.equals(cycleStart)) {
				List<RosterAssignment> before = ctx.prevWorkedLookup().apply(pEmp.getId(), cycleStart);
				if (!before.isEmpty()) pPrev = before.get(0);
			}
			RosterAssignment pNext = oIdx < pList.size() - 1 ? pList.get(oIdx + 1) : null;

			Shift prevShift = prevAssign.getShift();
			if (isWorkingShiftAssignment(pPrev) && !ctx.hasMinimumRest().test(pPrev.getRosterDate(), pPrev.getShift(), prevDate, prevShift)) continue;
			if (isWorkingShiftAssignment(pNext) && !ctx.hasMinimumRest().test(prevDate, prevShift, pNext.getRosterDate(), pNext.getShift())) continue;

			prevAssign.setShift(partnerShift);
			partner.setShift(prevShift);
			return true;
		}
		return false;
	}

	void rebalanceDailyCoverage(RosterCycle cycle, List<RosterAssignment> assignments,
			List<Employee> employees, Map<ShiftType, Shift> shifts, Map<Long, ApplicablePreference> preferencesMap) {
		Set<LocalDate> holidayDates = (cycle != null && cycle.getStartDate() != null && cycle.getEndDate() != null)
				? ctx.holidaysLookup().apply(cycle.getStartDate(), cycle.getEndDate()).stream()
						.filter(com.weeklyroster.entity.Holiday::isActive)
						.map(com.weeklyroster.entity.Holiday::getHolidayDate)
						.collect(Collectors.toSet())
				: Collections.emptySet();

		// 0. Ensure no day has fewer working staff than the absolute minimum required capacity
		if (cycle != null && cycle.getStartDate() != null && cycle.getEndDate() != null) {
			for (LocalDate date = cycle.getStartDate(); !date.isAfter(cycle.getEndDate()); date = date.plusDays(1)) {
				boolean isWk = (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY);
				LocalDate targetDate = date;
				long onLeaveToday = assignments.stream().filter(a -> a.getRosterDate().equals(targetDate) && a.isOnLeave()).count();
				long activeEligible = employees.stream().filter(e -> e.isActive() && e.isEligibleForDate(targetDate)).count();
				int minRequiredStaff = isWk ? 3 : ((cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 5) ? 5 : (activeEligible - onLeaveToday >= 7 ? 6 : 5));

				long workingToday = assignments.stream()
						.filter(a -> a.getRosterDate().equals(targetDate) && !a.isWeeklyOff() && !a.isOnLeave())
						.count();

				while (workingToday < minRequiredStaff) {
					RosterAssignment offAssign = null;
					LocalDate bestDonorDate = null;

					for (int prefPass = 0; prefPass < 2 && offAssign == null; prefPass++) {
					for (RosterAssignment a : assignments) {
						if (!a.getRosterDate().equals(targetDate) || !a.isWeeklyOff() || a.isOnLeave() || a.isManualAssignment() || a.isOverridden()) continue;
						Employee emp = a.getEmployee();
						if (isWk && isDevelopmentTeam(emp)) continue; // Dev team stays off on weekend
						if (!emp.isEligibleForDate(targetDate)) continue;

						// BATCH 138: Mandatory recovery OFF following Sunday Night before cycle start can NEVER be converted into a working shift!
						if (targetDate.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty() && prevWorked.get(0).getRosterDate() != null
									&& prevWorked.get(0).getRosterDate().equals(cycle.getStartDate().minusDays(1))
									&& prevWorked.get(0).getShift() != null && prevWorked.get(0).getShift().getShiftType() == ShiftType.NIGHT) {
								continue;
							}
						}

						ApplicablePreference empPref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
						if (prefPass == 0 && empPref != null && empPref.isDayPreferredOff(targetDate.getDayOfWeek())) {
							continue; // Preserve explicit preferred OFF day whenever another employee can cover
						}
						ShiftType workShift = pickFallbackWorkShiftForDate(emp, empPref, targetDate, isWk, shifts, assignments);
						Shift workShiftObj = shifts.get(workShift);

						// Female safety
						if (emp.getGender() == Gender.FEMALE && (workShift == ShiftType.NIGHT || workShift == ShiftType.EVENING)) {
							continue;
						}

						// Check post-night recovery & 12h rest with yesterday & tomorrow
						RosterAssignment yesterday = assignments.stream()
								.filter(x -> x.getEmployee().getId().equals(emp.getId()) && x.getRosterDate().equals(targetDate.minusDays(1)))
								.findFirst().orElse(null);
						if (yesterday == null && cycle != null && cycle.getStartDate() != null && targetDate.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) {
								yesterday = prevWorked.get(0);
							}
						}
						RosterAssignment tomorrow = assignments.stream()
								.filter(x -> x.getEmployee().getId().equals(emp.getId()) && x.getRosterDate().equals(targetDate.plusDays(1)))
								.findFirst().orElse(null);

						if (!hasRestWithAdjacent(emp.getId(), targetDate, workShiftObj, yesterday, tomorrow)) {
							continue;
						}

						if (empPref != null && empPref.getTargetShiftForDate(targetDate) == ShiftType.OFF) {
							continue;
						}

						Long currentEmpId = emp.getId();
						for (int donorPrefPass = 0; donorPrefPass < 2 && offAssign == null; donorPrefPass++) {
						for (LocalDate donorDate = cycle.getStartDate(); !donorDate.isAfter(cycle.getEndDate()); donorDate = donorDate.plusDays(1)) {
							LocalDate dDate = donorDate;
							if (dDate.equals(targetDate)) continue;
							boolean dIsPreferredOff = empPref != null && empPref.isDayPreferredOff(dDate.getDayOfWeek());
							if (donorPrefPass == 0 && !dIsPreferredOff) continue;
							boolean donorIsWk = (dDate.getDayOfWeek() == DayOfWeek.SATURDAY || dDate.getDayOfWeek() == DayOfWeek.SUNDAY);
							int donorMin = donorIsWk ? 3 : ((cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 5) ? 5 : (employees.size() >= 7 ? 6 : 5));
							long donorWorking = assignments.stream()
									.filter(x -> x.getRosterDate().equals(dDate) && !x.isWeeklyOff() && !x.isOnLeave())
									.count();
							if (donorWorking <= donorMin) continue;

							RosterAssignment donorAssign = assignments.stream()
									.filter(x -> x.getEmployee().getId().equals(currentEmpId) && x.getRosterDate().equals(dDate))
									.findFirst().orElse(null);
							if (donorAssign == null || donorAssign.isWeeklyOff() || donorAssign.isOnLeave() || donorAssign.isManualAssignment() || donorAssign.isOverridden()) continue;
							if (empPref != null && empPref.hasTargetShiftForDate(dDate)) continue;
							if (donorAssign.getShift() != null && donorAssign.getShift().getShiftType() == ShiftType.NIGHT) continue;
							// BATCH 138: Weekly Off can NEVER precede a Night shift in the same cycle!
							boolean worksNightLater = assignments.stream().anyMatch(x -> x.getEmployee().getId().equals(currentEmpId)
									&& !x.getRosterDate().isBefore(dDate) && !x.isWeeklyOff() && !x.isOnLeave()
									&& x.getShift() != null && x.getShift().getShiftType() == ShiftType.NIGHT);
							if (worksNightLater) continue;

							offAssign = a;
							bestDonorDate = dDate;
							break;
						}
						}
						if (offAssign != null) break;
					}
					}

					if (offAssign != null && bestDonorDate != null) {
						Employee emp = offAssign.getEmployee();
						LocalDate donorD = bestDonorDate;
						RosterAssignment donorAssign = assignments.stream()
								.filter(x -> x.getEmployee().getId().equals(emp.getId()) && x.getRosterDate().equals(donorD))
								.findFirst().orElse(null);

						ApplicablePreference empPref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
						ShiftType workShift = pickFallbackWorkShiftForDate(emp, empPref, targetDate, isWk, shifts, assignments);
						offAssign.setWeeklyOff(false);
						offAssign.setShift(shifts.get(workShift));

						if (donorAssign != null) {
							donorAssign.setWeeklyOff(true);
							donorAssign.setShift(shifts.get(ShiftType.OFF));
						}

						workingToday = assignments.stream()
								.filter(a -> a.getRosterDate().equals(targetDate) && !a.isWeeklyOff() && !a.isOnLeave())
								.count();
					} else {
						break;
					}
				}
			}
		}

		Map<LocalDate, Map<ShiftType, List<RosterAssignment>>> dateShiftMap = new TreeMap<>();
		Map<Long, List<RosterAssignment>> empAssignments = new HashMap<>();
		int maxNightsAllowed = ctx.computeMaxNightsAllowed().applyAsInt(employees, cycle != null ? cycle.getStartDate() : null);

		for (RosterAssignment a : assignments) {
			empAssignments.computeIfAbsent(a.getEmployee().getId(), k -> new ArrayList<>()).add(a);
			if (!a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() != ShiftType.OFF) {
				dateShiftMap.computeIfAbsent(a.getRosterDate(), k -> new EnumMap<>(ShiftType.class))
						.computeIfAbsent(a.getShift().getShiftType(), k -> new ArrayList<>()).add(a);
			}
		}
		for (List<RosterAssignment> eList : empAssignments.values()) {
			eList.sort(Comparator.comparing(RosterAssignment::getRosterDate));
		}

		for (Map.Entry<LocalDate, Map<ShiftType, List<RosterAssignment>>> dateEntry : dateShiftMap.entrySet()) {
			LocalDate date = dateEntry.getKey();
			Map<ShiftType, List<RosterAssignment>> shiftMap = dateEntry.getValue();

			int mCount = shiftMap.getOrDefault(ShiftType.MORNING, Collections.emptyList()).size();
			int gCount = shiftMap.getOrDefault(ShiftType.GENERAL, Collections.emptyList()).size();
			int eCount = shiftMap.getOrDefault(ShiftType.EVENING, Collections.emptyList()).size();
			int nCount = shiftMap.getOrDefault(ShiftType.NIGHT, Collections.emptyList()).size();
			int workingTotal = mCount + gCount + eCount + nCount;

			// If Night is unstaffed, rebalance an eligible male donor from General, Morning, or Evening
			// BATCH 138/Master: In 5-day mode, weekend nights (Saturday and Sunday) are optional and cannot accommodate
			// 2 post-night offs without having a weekly off precede the night shift, unless explicitly requested.
			// Do not force unrequested weekend night rebalancing in 5-day mode.
			boolean is5DayWeekend = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 5)
					&& (date.getDayOfWeek() == java.time.DayOfWeek.SATURDAY || date.getDayOfWeek() == java.time.DayOfWeek.SUNDAY);
			if (nCount == 0 && workingTotal >= 1 && !is5DayWeekend) {
				Shift nightShift = shifts.get(ShiftType.NIGHT);
				RosterAssignment candidateToMove = null;
				ShiftType donorShiftType = null;

				for (ShiftType donorType : List.of(ShiftType.GENERAL, ShiftType.MORNING, ShiftType.EVENING)) {
					List<RosterAssignment> donors = shiftMap.getOrDefault(donorType, Collections.emptyList());
					int minDonorKeep = (donorType == ShiftType.MORNING) ? ctx.requiredMorningMin().applyAsInt(date) : (donorType == ShiftType.EVENING ? 1 : 0);
					if (donors.size() <= minDonorKeep) continue;

					for (RosterAssignment a : donors) {
						if (a.isManualAssignment() || a.isOverridden()) continue;
						Employee emp = a.getEmployee();
						if (emp.getGender() == Gender.FEMALE) continue;
						if (emp.isDevelopmentTeam()) continue;
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (!ctx.isEligible().test(emp, ShiftType.NIGHT, pref, date)) continue;

						List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
						long empNights = empList.stream().filter(x -> !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.NIGHT).count();
						long nonDevPool = employees.stream().filter(e2 -> e2.getGender() == Gender.MALE && e2.isActive() && !e2.isDevelopmentTeam()).count();
						int rebalanceWDays = (cycle != null && cycle.getWorkingDays() != null) ? cycle.getWorkingDays() : 6;
						int empLimit = ctx.resolveEffectiveMaxNights().resolve(emp, maxNightsAllowed, nonDevPool, rebalanceWDays, preferencesMap, cycle != null ? cycle.getStartDate() : date, cycle != null ? cycle.getEndDate() : date);
						if (empNights >= empLimit || empNights >= 2) continue;

						int idx = empList.indexOf(a);
						RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
						if (prev == null && cycle != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) {
								prev = prevWorked.get(0);
							}
						}
						RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;
						if (next != null && (next.isManualAssignment() || next.isOverridden() || ctx.hasTargetWorkShift().test(pref, next.getRosterDate()))) continue;

						if (empNights > 0) {
							boolean prevIsNight = prev != null && !prev.isWeeklyOff() && !prev.isOnLeave() && prev.getShift() != null && prev.getShift().getShiftType() == ShiftType.NIGHT;
							boolean nextIsNight = next != null && !next.isWeeklyOff() && !next.isOnLeave() && next.getShift() != null && next.getShift().getShiftType() == ShiftType.NIGHT;
							if (!prevIsNight && !nextIsNight) continue;
						}

						// BATCH 135/Master: Strict invariant: Weekly Off can NEVER precede a Night shift in the same cycle!
						boolean hasOffBefore = empList.stream().anyMatch(x -> x.isWeeklyOff() && x.getRosterDate().isBefore(date));
						if (hasOffBefore) continue;

						boolean isSixDayModeEmp = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 6)
								|| empList.stream().filter(RosterAssignment::isWeeklyOff).count() <= 1;
						boolean isCycleEnd = (cycle != null && cycle.getEndDate() != null && date.equals(cycle.getEndDate()));
						if (isSixDayModeEmp && !isCycleEnd) {
							if (next == null || !next.isWeeklyOff()) continue;
							boolean hasOtherOff = empList.stream().anyMatch(x -> x.isWeeklyOff() && !x.getRosterDate().equals(date.plusDays(1)));
							if (hasOtherOff) continue;
						}

						if (hasRestWithAdjacent(emp.getId(), date, nightShift, prev, next)) {
							candidateToMove = a;
							donorShiftType = donorType;
							break;
						}
					}
					if (candidateToMove != null) break;
				}

				if (candidateToMove == null) {
					long nonDevPool = employees.stream().filter(e2 -> e2.getGender() == Gender.MALE && e2.isActive() && !e2.isDevelopmentTeam()).count();
					int rebalanceWDays = (cycle != null && cycle.getWorkingDays() != null) ? cycle.getWorkingDays() : 6;
					for (Employee male : employees) {
						if (male.getGender() != Gender.MALE || !male.isActive() || male.isDevelopmentTeam()) continue;
						int maxNights = ctx.resolveEffectiveMaxNights().resolve(male, maxNightsAllowed, nonDevPool, rebalanceWDays, preferencesMap, cycle != null ? cycle.getStartDate() : date, cycle != null ? cycle.getEndDate() : date);
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(male.getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (!ctx.isEligible().test(male, ShiftType.NIGHT, pref, date)) continue;

						List<RosterAssignment> empList = empAssignments.getOrDefault(male.getId(), Collections.emptyList());
						long empNights = empList.stream().filter(x -> !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.NIGHT).count();
						if (empNights >= maxNights || empNights >= 2) continue;

						boolean isSixDayModeEmp = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 6)
								|| empList.stream().filter(RosterAssignment::isWeeklyOff).count() <= 1;
						if (isSixDayModeEmp) continue;

						RosterAssignment todayAssign = empList.stream().filter(x -> x.getRosterDate().equals(date)).findFirst().orElse(null);
						if (todayAssign == null || !todayAssign.isWeeklyOff() || todayAssign.isOnLeave()) continue;
						if (todayAssign.isManualAssignment() || todayAssign.isOverridden()) continue;

						// BATCH 135/Master: Strict invariant: Weekly Off can NEVER precede a Night shift in the same cycle!
						boolean hasOffBefore = empList.stream().anyMatch(x -> x.isWeeklyOff() && !x.getRosterDate().equals(date) && x.getRosterDate().isBefore(date));
						if (hasOffBefore) continue;

						int idx = empList.indexOf(todayAssign);
						RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
						if (prev == null && cycle != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(male.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) {
								prev = prevWorked.get(0);
							}
						}
						RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;
						if (next != null && (next.isManualAssignment() || next.isOverridden() || ctx.hasTargetWorkShift().test(pref, next.getRosterDate()))) continue;
						// Do not steal an OFF day in 5-day mode if next day is already OFF (would drop Weekly Off count below 2)
						if (next != null && next.isWeeklyOff()) continue;

						if (empNights > 0) {
							boolean prevIsNight = prev != null && !prev.isWeeklyOff() && !prev.isOnLeave() && prev.getShift() != null && prev.getShift().getShiftType() == ShiftType.NIGHT;
							boolean nextIsNight = next != null && !next.isWeeklyOff() && !next.isOnLeave() && next.getShift() != null && next.getShift().getShiftType() == ShiftType.NIGHT;
							if (!prevIsNight && !nextIsNight) continue;
						}

						if (hasRestWithAdjacent(male.getId(), date, nightShift, prev, next)) {
							candidateToMove = todayAssign;
							donorShiftType = ShiftType.OFF;
							break;
						}
					}
				}

				if (candidateToMove != null) {
					log.info("[WRMS REBALANCE] Day {}: Reassigning {} from {} to NIGHT to satisfy mandatory night coverage",
							date, candidateToMove.getEmployee().getEmployeeCode(), donorShiftType);
					candidateToMove.setWeeklyOff(false);
					candidateToMove.setShift(nightShift);
					if (donorShiftType != ShiftType.OFF && shiftMap.get(donorShiftType) != null) {
						shiftMap.get(donorShiftType).remove(candidateToMove);
					}
					shiftMap.computeIfAbsent(ShiftType.NIGHT, k -> new ArrayList<>()).add(candidateToMove);
					nCount = shiftMap.getOrDefault(ShiftType.NIGHT, Collections.emptyList()).size();

					// CRIS Mandatory Fatigue Safety Rule: Night shift MUST be followed by WEEKLY OFF tomorrow
					if (cycle != null && cycle.getEndDate() != null && !date.equals(cycle.getEndDate())) {
						RosterAssignment nextAssign = empAssignments.getOrDefault(candidateToMove.getEmployee().getId(), Collections.emptyList()).stream()
								.filter(x -> x.getRosterDate().equals(date.plusDays(1))).findFirst().orElse(null);
						if (nextAssign != null && !nextAssign.isOnLeave()) {
							boolean nextIsNight = (nextAssign.getShift() != null && nextAssign.getShift().getShiftType() == ShiftType.NIGHT && !nextAssign.isWeeklyOff() && !nextAssign.isOnLeave());
							if (!nextIsNight) {
								nextAssign.setWeeklyOff(true);
								nextAssign.setShift(shifts.get(ShiftType.OFF));
								nextAssign.setAssignmentReason("Weekly OFF (Fatigue Safety: Follows Night Shift)");

								// BATCH 124/128: In 6-day mode, unmark any other weekly off to preserve exactly 1 weekly off
								boolean isSixDay = (cycle == null || cycle.getWorkingDays() == null || cycle.getWorkingDays() == 6);
								if (isSixDay) {
									List<RosterAssignment> empAll = empAssignments.getOrDefault(candidateToMove.getEmployee().getId(), Collections.emptyList());
									for (RosterAssignment otherA : empAll) {
										if (otherA != nextAssign && otherA.isWeeklyOff() && !otherA.isManualAssignment() && !otherA.isOverridden()) {
											otherA.setWeeklyOff(false);
											int oIdx = empAll.indexOf(otherA);
											RosterAssignment oPrev = oIdx > 0 ? empAll.get(oIdx - 1) : null;
											if (oPrev == null && cycle != null && cycle.getStartDate() != null && otherA.getRosterDate().equals(cycle.getStartDate())) {
												List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(candidateToMove.getEmployee().getId(), cycle.getStartDate());
												if (!prevWorked.isEmpty()) oPrev = prevWorked.get(0);
											}
											RosterAssignment oNext = oIdx < empAll.size() - 1 ? empAll.get(oIdx + 1) : null;
											ShiftType bestSt = pickBestWorkShiftForEmployee(candidateToMove.getEmployee(), otherA.getRosterDate(), assignments, shifts, preferencesMap, oPrev, oNext);
											otherA.setShift(shifts.get(bestSt));
											otherA.setAssignmentReason("Rebalanced to preserve single Weekly Off invariant");
											break;
										}
									}
								}
							}
						}
					}
				}
			}

			// If General is unstaffed and working staff >= 4 (or 3 on 5-day weekend when Night is optional), rebalance an eligible donor from Morning or Evening
			if (gCount == 0 && (workingTotal >= 4 || (workingTotal == 3 && is5DayWeekend && nCount == 0))) {
				Shift generalShift = shifts.get(ShiftType.GENERAL);
				RosterAssignment candidateToMove = null;
				ShiftType donorShiftType = null;
				RosterAssignment fallbackCandidate = null;
				ShiftType fallbackDonorType = null;

				int chosenTier = 3;
				for (int tier = 0; tier <= 3 && candidateToMove == null; tier++) {
					RosterAssignment tierFallback = null;
					ShiftType tierFallbackDonor = null;
					for (ShiftType donorType : List.of(ShiftType.MORNING, ShiftType.EVENING)) {
						List<RosterAssignment> donors = shiftMap.getOrDefault(donorType, Collections.emptyList());
						int minDonorKeep = (donorType == ShiftType.MORNING)
								? ((ctx.isWeekend().test(date) || workingTotal <= 5) ? 1 : ctx.requiredMorningMin().applyAsInt(date))
								: 1;
						if (donors.size() <= minDonorKeep) continue;

						for (RosterAssignment a : donors) {
							if (a.isManualAssignment() || a.isOverridden()) continue;
							Employee emp = a.getEmployee();
							ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
							if (pref != null && pref.hasTargetShiftForDate(date)) continue;
							if (rebalanceDonorTier(pref, donorType, ShiftType.GENERAL, date) != tier) continue;
							if (!ctx.isEligible().test(emp, ShiftType.GENERAL, pref, date)) continue;

							List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
							int idx = empList.indexOf(a);
							RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
							if (prev == null && cycle != null && date.equals(cycle.getStartDate())) {
								List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
								if (!prevWorked.isEmpty()) {
									prev = prevWorked.get(0);
								}
							}
							RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;

							boolean restPrev = (prev == null || prev.isWeeklyOff() || prev.isOnLeave() || prev.getShift() == null ||
									ctx.hasMinimumRest().test(prev.getRosterDate(), prev.getShift(), date, generalShift));
							boolean restNext = (next == null || next.isWeeklyOff() || next.isOnLeave() || next.getShift() == null ||
									ctx.hasMinimumRest().test(date, generalShift, next.getRosterDate(), next.getShift()));

							if (restPrev && restNext) {
								if (!causesFragmentedRecurrence(empList, idx, donorType)) {
									candidateToMove = a;
									donorShiftType = donorType;
									chosenTier = tier;
									break;
								} else if (tierFallback == null) {
									tierFallback = a;
									tierFallbackDonor = donorType;
								}
							}
						}
						if (candidateToMove != null) break;
					}
					if (candidateToMove == null && tierFallback != null) {
						candidateToMove = tierFallback;
						donorShiftType = tierFallbackDonor;
						chosenTier = tier;
					}
				}
				if (candidateToMove == null && cycle != null && cycle.getStartDate() != null && date.isAfter(cycle.getStartDate())) {
					for (int prefPass = 0; prefPass < 2 && candidateToMove == null; prefPass++) {
						for (ShiftType donorType : List.of(ShiftType.EVENING, ShiftType.MORNING)) {
							List<RosterAssignment> donors = shiftMap.getOrDefault(donorType, Collections.emptyList());
							int minDonorKeep = (donorType == ShiftType.MORNING)
									? ((ctx.isWeekend().test(date) || workingTotal <= 5) ? 1 : ctx.requiredMorningMin().applyAsInt(date))
									: 1;
							if (donors.size() <= minDonorKeep) continue;
							for (RosterAssignment a : donors) {
								if (a.isManualAssignment() || a.isOverridden()) continue;
								Employee emp = a.getEmployee();
								ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
								if (pref != null && pref.hasTargetShiftForDate(date)) continue;
								int tier = rebalanceDonorTier(pref, donorType, ShiftType.GENERAL, date);
								if (prefPass == 0 && tier >= 3) continue;
								if (!ctx.isEligible().test(emp, ShiftType.GENERAL, pref, date)) continue;
								List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
								int idx = empList.indexOf(a);
								RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
								RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;
								if (prev == null || prev.isWeeklyOff() || prev.isOnLeave() || prev.getShift() == null
										|| !prev.getRosterDate().equals(date.minusDays(1))
										|| prev.isManualAssignment() || prev.isOverridden()) continue;
								if (next != null && !ctx.hasMinimumRest().test(date, generalShift, next.getRosterDate(), next.getShift())) continue;
								if (ctx.hasMinimumRest().test(prev.getRosterDate(), prev.getShift(), date, generalShift)) continue;
								if (tryUnlockRestViaPrevDaySwap(prev, date, generalShift, assignments, empAssignments, preferencesMap, cycle.getStartDate())) {
									candidateToMove = a;
									donorShiftType = donorType;
									chosenTier = tier;
									break;
								}
							}
							if (candidateToMove != null) break;
						}
					}
				}

				if (candidateToMove != null) {
					if (chosenTier >= 3) {
						log.warn("[CRITICAL CONFLICT EVAL] rule=PREFERRED_SHIFT_OVERRIDE date={} emp={} from={} to=GENERAL reason=no_preference_compatible_donor",
								date, candidateToMove.getEmployee().getEmployeeCode(), donorShiftType);
					}
					log.info("[WRMS REBALANCE] Day {}: Reassigning {} from {} to GENERAL to satisfy mandatory coverage",
							date, candidateToMove.getEmployee().getEmployeeCode(), donorShiftType);
					candidateToMove.setShift(generalShift);
					shiftMap.get(donorShiftType).remove(candidateToMove);
					shiftMap.computeIfAbsent(ShiftType.GENERAL, k -> new ArrayList<>()).add(candidateToMove);
				}
			}

			// Ensure Morning has at least requiredMorning (2 on Mon-Fri, 1 on weekends, 1 if workingTotal <= 5)
			int requiredMorning = (ctx.isWeekend().test(date) || workingTotal <= 5) ? 1 : ctx.requiredMorningMin().applyAsInt(date);
			int updatedM = shiftMap.getOrDefault(ShiftType.MORNING, Collections.emptyList()).size();
			while (updatedM < requiredMorning && workingTotal >= (requiredMorning + 2)) {
				Shift morningShift = shifts.get(ShiftType.MORNING);
				RosterAssignment candidateToMove = null;
				ShiftType donorShiftType = null;
				RosterAssignment fallbackCandidate = null;
				ShiftType fallbackDonorType = null;

				int chosenTierM = 3;
				for (int tier = 0; tier <= 3 && candidateToMove == null; tier++) {
					RosterAssignment tierFallback = null;
					ShiftType tierFallbackDonor = null;
					for (ShiftType donorType : List.of(ShiftType.GENERAL, ShiftType.EVENING)) {
						List<RosterAssignment> donors = shiftMap.getOrDefault(donorType, Collections.emptyList());
						int minDonorKeep = (donorType == ShiftType.EVENING) ? 1 : 0;
						if (donors.size() <= minDonorKeep) continue;

						for (RosterAssignment a : donors) {
							if (a.isManualAssignment() || a.isOverridden()) continue;
							Employee emp = a.getEmployee();
							ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
							if (donorType == ShiftType.GENERAL && isDevelopmentTeam(emp) && date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY) continue;
							if (pref != null && pref.hasTargetShiftForDate(date)) continue;
							if (rebalanceDonorTier(pref, donorType, ShiftType.MORNING, date) != tier) continue;
							// Strict whitelist: do not pull an employee already on their approved shift into an unpreferred MORNING shift
							if (tier >= 3 && pref != null && pref.hasPreferredShifts() && !pref.isShiftPreferred(ShiftType.MORNING)) continue;
							if (!ctx.isEligible().test(emp, ShiftType.MORNING, pref, date)) continue;

							List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
							int idx = empList.indexOf(a);
							RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
							if (prev == null && cycle != null && date.equals(cycle.getStartDate())) {
								List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
								if (!prevWorked.isEmpty()) {
									prev = prevWorked.get(0);
								}
							}
							RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;

							if (hasRestWithAdjacent(emp.getId(), date, morningShift, prev, next)) {
								if (!causesFragmentedRecurrence(empList, idx, donorType)) {
									candidateToMove = a;
									donorShiftType = donorType;
									chosenTierM = tier;
									break;
								} else if (tierFallback == null) {
									tierFallback = a;
									tierFallbackDonor = donorType;
								}
							}
						}
						if (candidateToMove != null) break;
					}
					if (candidateToMove == null && tierFallback != null) {
						candidateToMove = tierFallback;
						donorShiftType = tierFallbackDonor;
						chosenTierM = tier;
					}
				}

				// If today's only eligible donors for MORNING are rest-blocked by yesterday's EVENING shift,
				// try swapping yesterday's EVENING with a teammate who is OFF/NIGHT/EVENING today so today's donor is rested.
				if (candidateToMove == null && cycle != null && cycle.getStartDate() != null && date.isAfter(cycle.getStartDate())) {
					for (int prefPass = 0; prefPass < 2 && candidateToMove == null; prefPass++) {
						for (ShiftType donorType : List.of(ShiftType.EVENING, ShiftType.GENERAL)) {
							List<RosterAssignment> donors = shiftMap.getOrDefault(donorType, Collections.emptyList());
							int minDonorKeep = (donorType == ShiftType.EVENING) ? 1 : 0;
							if (donors.size() <= minDonorKeep) continue;
							for (RosterAssignment a : donors) {
								if (a.isManualAssignment() || a.isOverridden()) continue;
								Employee emp = a.getEmployee();
								ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
								if (donorType == ShiftType.GENERAL && isDevelopmentTeam(emp) && !ctx.isWeekend().test(date)) continue;
								if (pref != null && pref.hasTargetShiftForDate(date)) continue;
								int tier = rebalanceDonorTier(pref, donorType, ShiftType.MORNING, date);
								if (prefPass == 0 && tier >= 3) continue;
								if (!ctx.isEligible().test(emp, ShiftType.MORNING, pref, date)) continue;
								List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
								int idx = empList.indexOf(a);
								RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
								RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;
								if (prev == null || prev.isWeeklyOff() || prev.isOnLeave() || prev.getShift() == null
										|| !prev.getRosterDate().equals(date.minusDays(1))
										|| prev.isManualAssignment() || prev.isOverridden()) continue;
								if (next != null && !ctx.hasMinimumRest().test(date, morningShift, next.getRosterDate(), next.getShift())) continue;
								if (ctx.hasMinimumRest().test(prev.getRosterDate(), prev.getShift(), date, morningShift)) continue;
								if (tryUnlockRestViaPrevDaySwap(prev, date, morningShift, assignments, empAssignments, preferencesMap, cycle.getStartDate())) {
									candidateToMove = a;
									donorShiftType = donorType;
									chosenTierM = tier;
									break;
								}
							}
							if (candidateToMove != null) break;
						}
					}
				}

				if (candidateToMove == null) {
					for (int prefPass = 0; prefPass < 2 && candidateToMove == null; prefPass++) {
					for (Employee emp : employees) {
						if (!emp.isActive() || emp.isDevelopmentTeam() || emp.getPairedEmployeeId() != null) continue;
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (prefPass == 0 && pref != null && pref.isDayPreferredOff(date.getDayOfWeek())) continue;
						if (prefPass == 0 && preferredShiftSelectionTier(pref, ShiftType.MORNING, date) >= 3) continue;
						if (!ctx.isEligible().test(emp, ShiftType.MORNING, pref, date)) continue;

						List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
						RosterAssignment todayAssign = empList.stream().filter(x -> x.getRosterDate().equals(date)).findFirst().orElse(null);
						if (todayAssign == null || !todayAssign.isWeeklyOff() || todayAssign.isOnLeave()) continue;
						if (todayAssign.isManualAssignment() || todayAssign.isOverridden()) continue;
						long curOffCount = empList.stream().filter(RosterAssignment::isWeeklyOff).count();
						int expectedOffs = (cycle != null && cycle.getWorkingDays() != null) ? Math.max(1, 7 - cycle.getWorkingDays()) : 2;
						boolean hasSurplusOff = curOffCount > expectedOffs;
						boolean canSwap = false;
						if (!hasSurplusOff) {
							LocalDate firstNightInEmp = findEarliestNightDate(empList);
							for (RosterAssignment swapCand : empList) {
								LocalDate swapDate = swapCand.getRosterDate();
								if (swapDate.equals(date) || swapCand.isWeeklyOff() || swapCand.isOnLeave() || swapCand.getShift() == null) continue;
								if (swapCand.isManualAssignment() || swapCand.isOverridden()) continue;
								if (holidayDates.contains(swapDate) || ctx.hasTargetWorkShift().test(pref, swapDate)) continue;
								if (swapCand.getShift().getShiftType() == ShiftType.NIGHT) continue;
								if (firstNightInEmp != null && swapDate.isBefore(firstNightInEmp)) continue;
								boolean isSwapWk = (swapDate.getDayOfWeek() == DayOfWeek.SATURDAY || swapDate.getDayOfWeek() == DayOfWeek.SUNDAY);
								if (isDevelopmentTeam(swapCand.getEmployee()) && !isSwapWk) continue;
								int swapMin = isSwapWk ? 3 : (employees.size() >= 7 ? 5 : 4);
								long swapDayWorking = assignments.stream()
										.filter(x -> x.getRosterDate().equals(swapDate) && !x.isWeeklyOff() && !x.isOnLeave())
										.count();
								ShiftType swapSt = swapCand.getShift().getShiftType();
								int minShiftReq = (swapSt == ShiftType.MORNING) ? ctx.requiredMorningMin().applyAsInt(swapDate) :
								                  (swapSt == ShiftType.EVENING) ? 1 : 0;
								long inShiftCount = assignments.stream()
										.filter(x -> x.getRosterDate().equals(swapDate) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == swapSt)
										.count();
								if (swapDayWorking > swapMin && inShiftCount > minShiftReq) {
									canSwap = true;
									break;
								}
							}
						}
						if (!hasSurplusOff && !canSwap) continue;
						if (holidayDates.contains(date)) continue;

						int idx = empList.indexOf(todayAssign);
						RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
						if (prev == null && cycle != null && cycle.getStartDate() != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) prev = prevWorked.get(0);
						}
						RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;

						if (hasRestWithAdjacent(emp.getId(), date, morningShift, prev, next)) {
							candidateToMove = todayAssign;
							donorShiftType = ShiftType.OFF;
							chosenTierM = preferredShiftSelectionTier(pref, ShiftType.MORNING, date);
							break;
						}
					}
					}
				}

				if (candidateToMove == null && updatedM < requiredMorning) {
					for (Employee emp : employees) {
						if (!emp.isActive() || emp.isDevelopmentTeam() || emp.getPairedEmployeeId() != null) continue;
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (!ctx.isEligible().test(emp, ShiftType.MORNING, pref, date)) continue;

						List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
						RosterAssignment todayAssign = empList.stream().filter(x -> x.getRosterDate().equals(date)).findFirst().orElse(null);
						if (todayAssign == null || !todayAssign.isWeeklyOff() || todayAssign.isOnLeave()) continue;
						if (todayAssign.isManualAssignment() || todayAssign.isOverridden()) continue;

						long curOffCount = empList.stream().filter(RosterAssignment::isWeeklyOff).count();
						int expectedOffs = (cycle != null && cycle.getWorkingDays() != null) ? Math.max(1, 7 - cycle.getWorkingDays()) : 2;
						if (curOffCount <= expectedOffs) continue;
						if (holidayDates.contains(date)) continue;

						int idx = empList.indexOf(todayAssign);
						RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
						if (prev == null && cycle != null && cycle.getStartDate() != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) prev = prevWorked.get(0);
						}
						RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;

						if (hasRestWithAdjacent(emp.getId(), date, morningShift, prev, next)) {
							candidateToMove = todayAssign;
							donorShiftType = ShiftType.OFF;
							break;
						}
					}
				}

				if (candidateToMove != null) {
					if (donorShiftType != ShiftType.OFF && chosenTierM >= 3) {
						log.warn("[CRITICAL CONFLICT EVAL] rule=PREFERRED_SHIFT_OVERRIDE date={} emp={} from={} to=MORNING reason=no_preference_compatible_donor",
								date, candidateToMove.getEmployee().getEmployeeCode(), donorShiftType);
					}
					boolean wasOff = candidateToMove.isWeeklyOff();
					Shift prevShiftObj = candidateToMove.getShift();
					long offCountBeforeMove = empAssignments.getOrDefault(candidateToMove.getEmployee().getId(), Collections.emptyList())
							.stream().filter(RosterAssignment::isWeeklyOff).count();
					int expectedOffsMove = (cycle != null && cycle.getWorkingDays() != null) ? Math.max(1, 7 - cycle.getWorkingDays()) : 2;
					log.info("[WRMS REBALANCE] Day {}: Reassigning {} from {} to MORNING to satisfy mandatory coverage (current: {}, required: {})",
							date, candidateToMove.getEmployee().getEmployeeCode(), donorShiftType, updatedM, requiredMorning);
					candidateToMove.setWeeklyOff(false);
					candidateToMove.setShift(morningShift);
					if (donorShiftType != ShiftType.OFF && shiftMap.get(donorShiftType) != null) {
						shiftMap.get(donorShiftType).remove(candidateToMove);
					}
					shiftMap.computeIfAbsent(ShiftType.MORNING, k -> new ArrayList<>()).add(candidateToMove);
					updatedM = shiftMap.getOrDefault(ShiftType.MORNING, Collections.emptyList()).size();

					if (donorShiftType == ShiftType.OFF) {
						Employee movedEmp = candidateToMove.getEmployee();
						ApplicablePreference movedPref = preferencesMap != null ? preferencesMap.get(movedEmp.getId()) : null;
						List<RosterAssignment> empList = empAssignments.getOrDefault(movedEmp.getId(), Collections.emptyList());
						LocalDate firstNightInEmp = findEarliestNightDate(empList);
						boolean replacedOff = false;
						for (RosterAssignment swapCand : empList) {
							LocalDate swapDate = swapCand.getRosterDate();
							if (swapDate.equals(date) || swapCand.isWeeklyOff() || swapCand.isOnLeave() || swapCand.getShift() == null) continue;
							if (swapCand.isManualAssignment() || swapCand.isOverridden()) continue;
							if (holidayDates.contains(swapDate) || ctx.hasTargetWorkShift().test(movedPref, swapDate)) continue;
							if (swapCand.getShift().getShiftType() == ShiftType.NIGHT) continue;
							if (firstNightInEmp != null && swapDate.isBefore(firstNightInEmp)) continue;
							boolean isSwapWk = (swapDate.getDayOfWeek() == DayOfWeek.SATURDAY || swapDate.getDayOfWeek() == DayOfWeek.SUNDAY);
							if (isDevelopmentTeam(swapCand.getEmployee()) && !isSwapWk) continue;
							int swapMin = isSwapWk ? 3 : (employees.size() >= 7 ? 5 : 4);
							long swapDayWorking = assignments.stream()
									.filter(x -> x.getRosterDate().equals(swapDate) && !x.isWeeklyOff() && !x.isOnLeave())
									.count();
							ShiftType swapSt = swapCand.getShift().getShiftType();
							int minShiftReq = (swapSt == ShiftType.MORNING) ? ctx.requiredMorningMin().applyAsInt(swapDate) :
							                  (swapSt == ShiftType.EVENING) ? 1 : 0;
							long inShiftCount = assignments.stream()
									.filter(x -> x.getRosterDate().equals(swapDate) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == swapSt)
									.count();
							if (swapDayWorking > swapMin && inShiftCount > minShiftReq) {
								swapCand.setWeeklyOff(true);
								swapCand.setShift(shifts.get(ShiftType.OFF));
								Map<ShiftType, List<RosterAssignment>> swapDayMap = dateShiftMap.get(swapDate);
								if (swapDayMap != null && swapDayMap.get(swapSt) != null) {
									swapDayMap.get(swapSt).remove(swapCand);
								}
								replacedOff = true;
								break;
							}
						}
						if (!replacedOff && offCountBeforeMove <= expectedOffsMove) {
							// Revert instead of leaving employee short of mandatory weekly OFF
							candidateToMove.setWeeklyOff(wasOff);
							candidateToMove.setShift(prevShiftObj);
							shiftMap.get(ShiftType.MORNING).remove(candidateToMove);
							break;
						}
					}
				} else {
					break;
				}
			}

			// Ensure Evening has at least 1 if workingTotal >= 2
			int updatedE = shiftMap.getOrDefault(ShiftType.EVENING, Collections.emptyList()).size();
			if (updatedE == 0 && workingTotal >= 2) {
				Shift eveningShift = shifts.get(ShiftType.EVENING);
				RosterAssignment candidateToMove = null;
				ShiftType donorShiftType = null;
				RosterAssignment fallbackCandidate = null;
				ShiftType fallbackDonorType = null;

				for (ShiftType donorType : List.of(ShiftType.GENERAL, ShiftType.MORNING)) {
					List<RosterAssignment> donors = shiftMap.getOrDefault(donorType, Collections.emptyList());
					int minDonorKeep = (donorType == ShiftType.MORNING) ? (workingTotal <= 5 ? 1 : requiredMorning) : 0;
					if (donors.size() <= minDonorKeep) continue;

					List<RosterAssignment> orderedDonors = new ArrayList<>(donors);
					orderedDonors.sort((a1, a2) -> {
						ApplicablePreference p1 = preferencesMap != null ? preferencesMap.get(a1.getEmployee().getId()) : null;
						ApplicablePreference p2 = preferencesMap != null ? preferencesMap.get(a2.getEmployee().getId()) : null;
						boolean pref1 = RosterScoringHelper.explicitlyPrefersShift(p1, ShiftType.EVENING, date);
						boolean pref2 = RosterScoringHelper.explicitlyPrefersShift(p2, ShiftType.EVENING, date);
						long c1 = empAssignments.getOrDefault(a1.getEmployee().getId(), Collections.emptyList()).stream()
								.filter(x -> !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.EVENING).count();
						long c2 = empAssignments.getOrDefault(a2.getEmployee().getId(), Collections.emptyList()).stream()
								.filter(x -> !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.EVENING).count();
						boolean over1 = c1 >= (pref1 ? 4 : 3);
						boolean over2 = c2 >= (pref2 ? 4 : 3);
						int overCmp = Boolean.compare(over1, over2);
						if (overCmp != 0) return overCmp;
						int prefCmp = Boolean.compare(!pref1, !pref2);
						if (prefCmp != 0) return prefCmp;
						return Long.compare(c1, c2);
					});
					for (RosterAssignment a : orderedDonors) {
						if (a.isManualAssignment() || a.isOverridden()) continue;
						Employee emp = a.getEmployee();
						if (emp.getGender() == Gender.FEMALE) continue;
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
						boolean isFullTeam = employees.stream().filter(Employee::isActive).count() >= 7;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (pref != null && pref.hasPreferredShifts() && !pref.isShiftPreferred(ShiftType.EVENING)) continue;
						if (!ctx.isEligible().test(emp, ShiftType.EVENING, pref, date)) continue;

						List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
						int idx = empList.indexOf(a);
						RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
						if (prev == null && cycle != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) {
								prev = prevWorked.get(0);
							}
						}
						RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;

						if (!hasRestWithAdjacent(emp.getId(), date, eveningShift, prev, next)) continue;

						if (emp.getPairedEmployeeId() != null
								&& !RosterScoringHelper.explicitlyPrefersShift(pref, ShiftType.EVENING, date)) {
							boolean partnerIsMorning = assignments.stream().anyMatch(a2 -> a2.getRosterDate().equals(date) && a2.getEmployee().getId().equals(emp.getPairedEmployeeId()) && !a2.isWeeklyOff() && !a2.isOnLeave() && a2.getShift() != null && a2.getShift().getShiftType() == ShiftType.MORNING);
							if (partnerIsMorning) {
								if (fallbackCandidate == null) {
									fallbackCandidate = a;
									fallbackDonorType = donorType;
								}
								continue;
							}
						}
						boolean isDevOnWeekday = (donorType == ShiftType.GENERAL && emp.isDevelopmentTeam() && isFullTeam && date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY);
						if (isDevOnWeekday) {
							if (fallbackCandidate == null) {
								fallbackCandidate = a;
								fallbackDonorType = donorType;
							}
							continue;
						}
						long empEveCount = empList.stream()
								.filter(x -> !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.EVENING)
								.count();
						boolean empPrefersEve = RosterScoringHelper.explicitlyPrefersShift(pref, ShiftType.EVENING, date);
						if (empEveCount >= (empPrefersEve ? 4 : 3)) {
							if (fallbackCandidate == null) {
								fallbackCandidate = a;
								fallbackDonorType = donorType;
							}
							continue;
						}
						if (!causesFragmentedRecurrence(empList, idx, donorType)) {
							candidateToMove = a;
							donorShiftType = donorType;
							break;
						} else if (fallbackCandidate == null) {
							fallbackCandidate = a;
							fallbackDonorType = donorType;
						}
					}
					if (candidateToMove != null) break;
				}
				if (candidateToMove == null && fallbackCandidate != null) {
					candidateToMove = fallbackCandidate;
					donorShiftType = fallbackDonorType;
				}

				if (candidateToMove == null) {
					for (int prefPass = 0; prefPass < 2 && candidateToMove == null; prefPass++) {
					for (Employee male : employees) {
						if (male.getGender() != Gender.MALE || !male.isActive() || male.isDevelopmentTeam()) continue;
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(male.getId()) : null;
						if (male.getPairedEmployeeId() != null
								&& !RosterScoringHelper.explicitlyPrefersShift(pref, ShiftType.EVENING, date)
								&& assignments.stream().anyMatch(a2 -> a2.getRosterDate().equals(date) && a2.getEmployee().getId().equals(male.getPairedEmployeeId()) && !a2.isWeeklyOff() && !a2.isOnLeave() && a2.getShift() != null && a2.getShift().getShiftType() == ShiftType.MORNING)) continue;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (prefPass == 0 && pref != null && pref.isDayPreferredOff(date.getDayOfWeek())) continue;
						if (prefPass == 0 && preferredShiftSelectionTier(pref, ShiftType.EVENING, date) >= 3) continue;
						if (!ctx.isEligible().test(male, ShiftType.EVENING, pref, date)) continue;

						List<RosterAssignment> empList = empAssignments.getOrDefault(male.getId(), Collections.emptyList());
						RosterAssignment todayAssign = empList.stream().filter(x -> x.getRosterDate().equals(date)).findFirst().orElse(null);
						if (todayAssign == null || !todayAssign.isWeeklyOff() || todayAssign.isOnLeave()) continue;
						if (todayAssign.isManualAssignment() || todayAssign.isOverridden()) continue;
						long curOffCount = empList.stream().filter(RosterAssignment::isWeeklyOff).count();
						int expectedOffs = (cycle != null && cycle.getWorkingDays() != null) ? Math.max(1, 7 - cycle.getWorkingDays()) : 2;
						boolean hasSurplusOff = curOffCount > expectedOffs;
						boolean canSwap = false;
						if (!hasSurplusOff) {
							LocalDate firstNightInEmp = findEarliestNightDate(empList);
							for (RosterAssignment swapCand : empList) {
								LocalDate swapDate = swapCand.getRosterDate();
								if (swapDate.equals(date) || swapCand.isWeeklyOff() || swapCand.isOnLeave() || swapCand.getShift() == null) continue;
								if (swapCand.isManualAssignment() || swapCand.isOverridden()) continue;
								if (holidayDates.contains(swapDate) || ctx.hasTargetWorkShift().test(pref, swapDate)) continue;
								if (swapCand.getShift().getShiftType() == ShiftType.NIGHT) continue;
								if (firstNightInEmp != null && swapDate.isBefore(firstNightInEmp)) continue;
								boolean isSwapWk = (swapDate.getDayOfWeek() == DayOfWeek.SATURDAY || swapDate.getDayOfWeek() == DayOfWeek.SUNDAY);
								if (isDevelopmentTeam(swapCand.getEmployee()) && !isSwapWk) continue;
								int swapMin = isSwapWk ? 3 : (employees.size() >= 7 ? 5 : 4);
								long swapDayWorking = assignments.stream()
										.filter(x -> x.getRosterDate().equals(swapDate) && !x.isWeeklyOff() && !x.isOnLeave())
										.count();
								ShiftType swapSt = swapCand.getShift().getShiftType();
								int minShiftReq = (swapSt == ShiftType.MORNING) ? ctx.requiredMorningMin().applyAsInt(swapDate) :
								                  (swapSt == ShiftType.EVENING) ? 1 : 0;
								long inShiftCount = assignments.stream()
										.filter(x -> x.getRosterDate().equals(swapDate) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == swapSt)
										.count();
								if (swapDayWorking > swapMin && inShiftCount > minShiftReq) {
									canSwap = true;
									break;
								}
							}
						}
						if (!hasSurplusOff && !canSwap) continue;
						if (holidayDates.contains(date)) continue;

						int idx = empList.indexOf(todayAssign);
						RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
						if (prev == null && cycle != null && cycle.getStartDate() != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(male.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) prev = prevWorked.get(0);
						}
						RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;

						if (hasRestWithAdjacent(male.getId(), date, eveningShift, prev, next)) {
							candidateToMove = todayAssign;
							donorShiftType = ShiftType.OFF;
							break;
						}
					}
					}
				}


				if (candidateToMove != null) {
					boolean wasOffEve = candidateToMove.isWeeklyOff();
					Shift prevShiftEve = candidateToMove.getShift();
					long offCountBeforeEve = empAssignments.getOrDefault(candidateToMove.getEmployee().getId(), Collections.emptyList())
							.stream().filter(RosterAssignment::isWeeklyOff).count();
					int expectedOffsEve = (cycle != null && cycle.getWorkingDays() != null) ? Math.max(1, 7 - cycle.getWorkingDays()) : 2;
					log.info("[WRMS REBALANCE] Day {}: Reassigning {} from {} to EVENING to satisfy mandatory coverage",
							date, candidateToMove.getEmployee().getEmployeeCode(), donorShiftType);
					candidateToMove.setWeeklyOff(false);
					candidateToMove.setShift(eveningShift);
					if (donorShiftType != ShiftType.OFF && shiftMap.get(donorShiftType) != null) {
						shiftMap.get(donorShiftType).remove(candidateToMove);
					}
					shiftMap.computeIfAbsent(ShiftType.EVENING, k -> new ArrayList<>()).add(candidateToMove);

					if (donorShiftType == ShiftType.OFF) {
						Employee movedEmp = candidateToMove.getEmployee();
						ApplicablePreference movedPref = preferencesMap != null ? preferencesMap.get(movedEmp.getId()) : null;
						List<RosterAssignment> empList = empAssignments.getOrDefault(movedEmp.getId(), Collections.emptyList());
						LocalDate firstNightInEmp = findEarliestNightDate(empList);
						boolean replacedOff = false;
						for (RosterAssignment swapCand : empList) {
							LocalDate swapDate = swapCand.getRosterDate();
							if (swapDate.equals(date) || swapCand.isWeeklyOff() || swapCand.isOnLeave() || swapCand.getShift() == null) continue;
							if (swapCand.isManualAssignment() || swapCand.isOverridden()) continue;
							if (holidayDates.contains(swapDate) || ctx.hasTargetWorkShift().test(movedPref, swapDate)) continue;
							if (swapCand.getShift().getShiftType() == ShiftType.NIGHT) continue;
							if (firstNightInEmp != null && swapDate.isBefore(firstNightInEmp)) continue;
							boolean isSwapWk = (swapDate.getDayOfWeek() == DayOfWeek.SATURDAY || swapDate.getDayOfWeek() == DayOfWeek.SUNDAY);
							if (isDevelopmentTeam(swapCand.getEmployee()) && !isSwapWk) continue;
							int swapMin = isSwapWk ? 3 : (employees.size() >= 7 ? 5 : 4);
							long swapDayWorking = assignments.stream()
									.filter(x -> x.getRosterDate().equals(swapDate) && !x.isWeeklyOff() && !x.isOnLeave())
									.count();
							ShiftType swapSt = swapCand.getShift().getShiftType();
							int minShiftReq = (swapSt == ShiftType.MORNING) ? ctx.requiredMorningMin().applyAsInt(swapDate) :
							                  (swapSt == ShiftType.EVENING) ? 1 : 0;
							long inShiftCount = assignments.stream()
									.filter(x -> x.getRosterDate().equals(swapDate) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == swapSt)
									.count();
							if (swapDayWorking > swapMin && inShiftCount > minShiftReq) {
								swapCand.setWeeklyOff(true);
								swapCand.setShift(shifts.get(ShiftType.OFF));
								Map<ShiftType, List<RosterAssignment>> swapDayMap = dateShiftMap.get(swapDate);
								if (swapDayMap != null && swapDayMap.get(swapSt) != null) {
									swapDayMap.get(swapSt).remove(swapCand);
								}
								replacedOff = true;
								break;
							}
						}
						if (!replacedOff && offCountBeforeEve <= expectedOffsEve) {
							candidateToMove.setWeeklyOff(wasOffEve);
							candidateToMove.setShift(prevShiftEve);
							shiftMap.get(ShiftType.EVENING).remove(candidateToMove);
						}
					}
				}
			}
			int maxEveningCap = shifts.containsKey(ShiftType.EVENING) ? Math.max(2, shifts.get(ShiftType.EVENING).getCapacity()) : 2;
			updatedE = shiftMap.getOrDefault(ShiftType.EVENING, Collections.emptyList()).size();
			while (updatedE > maxEveningCap) {
				RosterAssignment toMove = null;
				RosterAssignment fallbackMove = null;
				List<RosterAssignment> eveningAssigns = new ArrayList<>(shiftMap.getOrDefault(ShiftType.EVENING, Collections.emptyList()));
				eveningAssigns.sort((e1, e2) -> {
					long c1 = empAssignments.getOrDefault(e1.getEmployee().getId(), Collections.emptyList()).stream()
							.filter(x -> !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.EVENING).count();
					long c2 = empAssignments.getOrDefault(e2.getEmployee().getId(), Collections.emptyList()).stream()
							.filter(x -> !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.EVENING).count();
					return Long.compare(c2, c1);
				});
				for (int prefPass = 0; prefPass < 2 && toMove == null; prefPass++) {
					for (RosterAssignment ea : eveningAssigns) {
						if (ea.isManualAssignment() || ea.isOverridden()) continue;
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(ea.getEmployee().getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (prefPass == 0 && RosterScoringHelper.explicitlyPrefersShift(pref, ShiftType.EVENING, date)) continue;
						List<RosterAssignment> empList = empAssignments.getOrDefault(ea.getEmployee().getId(), Collections.emptyList());
						int idx = empList.indexOf(ea);
						RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
						if (prev == null && cycle != null && cycle.getStartDate() != null && ea.getRosterDate().equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(ea.getEmployee().getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) prev = prevWorked.get(0);
						}
						RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;
						if (hasRestWithAdjacent(ea.getEmployee().getId(), date, shifts.get(ShiftType.GENERAL), prev, next)) {
							if (!causesFragmentedRecurrence(empList, idx, ShiftType.EVENING)) {
								toMove = ea;
								break;
							} else if (fallbackMove == null) {
								fallbackMove = ea;
							}
						}
					}
					if (toMove == null && fallbackMove != null) {
						toMove = fallbackMove;
						break;
					}
				}
				if (toMove != null) {
					log.info("[WRMS REBALANCE] Day {}: Moving {} from EVENING to GENERAL to adhere to maximum capacity ({})",
							date, toMove.getEmployee().getEmployeeCode(), maxEveningCap);
					toMove.setShift(shifts.get(ShiftType.GENERAL));
					shiftMap.get(ShiftType.EVENING).remove(toMove);
					shiftMap.computeIfAbsent(ShiftType.GENERAL, k -> new ArrayList<>()).add(toMove);
					updatedE = shiftMap.getOrDefault(ShiftType.EVENING, Collections.emptyList()).size();
				} else {
					break;
				}
			}

			int maxMorningCap = shifts.containsKey(ShiftType.MORNING) ? Math.max(2, shifts.get(ShiftType.MORNING).getCapacity()) : 2;
			updatedM = shiftMap.getOrDefault(ShiftType.MORNING, Collections.emptyList()).size();
			while (updatedM > maxMorningCap) {
				RosterAssignment toMove = null;
				RosterAssignment fallbackMove = null;
				List<RosterAssignment> morningAssigns = shiftMap.getOrDefault(ShiftType.MORNING, Collections.emptyList());
				for (RosterAssignment ma : morningAssigns) {
					if (ma.isManualAssignment() || ma.isOverridden()) continue;
					ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(ma.getEmployee().getId()) : null;
					if (pref != null && (pref.hasTargetShiftForDate(date) || pref.isShiftPreferred(ShiftType.MORNING))) continue;
					List<RosterAssignment> empList = empAssignments.getOrDefault(ma.getEmployee().getId(), Collections.emptyList());
					int idx = empList.indexOf(ma);
					RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
					RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;
					if (hasRestWithAdjacent(ma.getEmployee().getId(), date, shifts.get(ShiftType.GENERAL), prev, next)) {
						if (!causesFragmentedRecurrence(empList, idx, ShiftType.MORNING)) {
							toMove = ma;
							break;
						} else if (fallbackMove == null) {
							fallbackMove = ma;
						}
					}
				}
				if (toMove == null) {
					for (int prefPass = 0; prefPass < 2 && toMove == null; prefPass++) {
					for (RosterAssignment ma : morningAssigns) {
						if (ma.isManualAssignment() || ma.isOverridden()) continue;
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(ma.getEmployee().getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (prefPass == 0 && preferredShiftSelectionTier(pref, ShiftType.GENERAL, date) >= 3) continue;
						List<RosterAssignment> empList = empAssignments.getOrDefault(ma.getEmployee().getId(), Collections.emptyList());
						int idx = empList.indexOf(ma);
						RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
						if (prev == null && cycle != null && cycle.getStartDate() != null && ma.getRosterDate().equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(ma.getEmployee().getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) prev = prevWorked.get(0);
						}
						RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;
						if (hasRestWithAdjacent(ma.getEmployee().getId(), date, shifts.get(ShiftType.GENERAL), prev, next)) {
							if (!causesFragmentedRecurrence(empList, idx, ShiftType.MORNING)) {
								toMove = ma;
								break;
							} else if (fallbackMove == null) {
								fallbackMove = ma;
							}
						}
					}
					if (toMove == null && fallbackMove != null) {
						toMove = fallbackMove;
						break;
					}
					}
				}
				if (toMove == null && fallbackMove != null) {
					toMove = fallbackMove;
				}
				if (toMove != null) {
					log.info("[WRMS REBALANCE] Day {}: Moving {} from MORNING to GENERAL to adhere to maximum capacity ({})",
							date, toMove.getEmployee().getEmployeeCode(), maxMorningCap);
					toMove.setShift(shifts.get(ShiftType.GENERAL));
					shiftMap.get(ShiftType.MORNING).remove(toMove);
					shiftMap.computeIfAbsent(ShiftType.GENERAL, k -> new ArrayList<>()).add(toMove);
					updatedM = shiftMap.getOrDefault(ShiftType.MORNING, Collections.emptyList()).size();
				} else {
					break;
				}
			}

			// Restore approved shift preferences via zero-impact 1-to-1 swaps when a neutral/less-preferred teammate holds the preferred shift
			List<RosterAssignment> dayWorking = assignments.stream()
					.filter(x -> x.getRosterDate().equals(date) && !x.isWeeklyOff() && !x.isOnLeave()
							&& !x.isManualAssignment() && !x.isOverridden() && x.getShift() != null)
					.toList();
			for (RosterAssignment a : dayWorking) {
				ShiftType curType = a.getShift().getShiftType();
				if (curType == ShiftType.OFF || curType == ShiftType.NIGHT) continue;
				Employee emp = a.getEmployee();
				if (isDevelopmentTeam(emp) && !ctx.isWeekend().test(date)) continue;
				ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
				if (pref == null || !pref.hasPreferredShifts()) continue;
				if (preferredShiftSelectionTier(pref, curType, date) < 3) continue;

				List<ShiftType> prefOrder = (pref.preferredShiftOrder() != null && !pref.preferredShiftOrder().isEmpty())
						? pref.preferredShiftOrder()
						: new ArrayList<>(pref.preferredShifts());
				List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
				int empIdx = empList.indexOf(a);
				RosterAssignment empPrev = empIdx > 0 ? empList.get(empIdx - 1) : null;
				RosterAssignment empNext = empIdx < empList.size() - 1 ? empList.get(empIdx + 1) : null;
				boolean swapped = false;
				for (ShiftType targetType : prefOrder) {
					if (targetType == ShiftType.OFF || targetType == ShiftType.NIGHT || targetType == curType) continue;
					if (!ctx.isEligible().test(emp, targetType, pref, date)) continue;
					Shift targetShift = shifts.get(targetType);
					if (targetShift == null || !hasRestWithAdjacent(emp.getId(), date, targetShift, empPrev, empNext)) continue;
					Shift curShift = shifts.get(curType);
					for (RosterAssignment partner : dayWorking) {
						if (partner == a || partner.getShift() == null || partner.getShift().getShiftType() != targetType) continue;
						Employee pEmp = partner.getEmployee();
						if (isDevelopmentTeam(pEmp) && !ctx.isWeekend().test(date) && curType != ShiftType.GENERAL) continue;
						ApplicablePreference pPref = preferencesMap != null ? preferencesMap.get(pEmp.getId()) : null;
						if (preferredShiftSelectionTier(pPref, targetType, date) < 2) continue;
						if (preferredShiftSelectionTier(pPref, curType, date) >= 3) continue;
						if (!ctx.isEligible().test(pEmp, curType, pPref, date)) continue;
						List<RosterAssignment> pList = empAssignments.getOrDefault(pEmp.getId(), Collections.emptyList());
						int pIdx = pList.indexOf(partner);
						RosterAssignment pPrev = pIdx > 0 ? pList.get(pIdx - 1) : null;
						RosterAssignment pNext = pIdx < pList.size() - 1 ? pList.get(pIdx + 1) : null;
						if (!hasRestWithAdjacent(pEmp.getId(), date, curShift, pPrev, pNext)) continue;

						a.setShift(targetShift);
						partner.setShift(curShift);
						shiftMap.computeIfAbsent(curType, k -> new ArrayList<>()).remove(a);
						shiftMap.computeIfAbsent(targetType, k -> new ArrayList<>()).remove(partner);
						shiftMap.computeIfAbsent(targetType, k -> new ArrayList<>()).add(a);
						shiftMap.computeIfAbsent(curType, k -> new ArrayList<>()).add(partner);
						swapped = true;
						break;
					}
					if (swapped) break;
					// 2-step slide: if current shift (e.g. MORNING) can be refilled by a surplus teammate on another shift (e.g. EVENING >= 2),
					// move emp onto their preferred shift (e.g. GENERAL) and slide the surplus teammate into current shift (keeping exact coverage).
					if (curType == ShiftType.MORNING && targetType == ShiftType.GENERAL
							&& shiftMap.getOrDefault(ShiftType.EVENING, Collections.emptyList()).size() >= 2) {
						for (RosterAssignment surplus : dayWorking) {
							if (surplus == a || surplus.getShift() == null || surplus.getShift().getShiftType() != ShiftType.EVENING) continue;
							Employee sEmp = surplus.getEmployee();
							if (isDevelopmentTeam(sEmp) && !ctx.isWeekend().test(date)) continue;
							ApplicablePreference sPref = preferencesMap != null ? preferencesMap.get(sEmp.getId()) : null;
							if (preferredShiftSelectionTier(sPref, ShiftType.EVENING, date) < 2) continue;
							if (preferredShiftSelectionTier(sPref, curType, date) >= 3) continue;
							if (!ctx.isEligible().test(sEmp, curType, sPref, date)) continue;
							List<RosterAssignment> sList = empAssignments.getOrDefault(sEmp.getId(), Collections.emptyList());
							int sIdx = sList.indexOf(surplus);
							RosterAssignment sPrev = sIdx > 0 ? sList.get(sIdx - 1) : null;
							RosterAssignment sNext = sIdx < sList.size() - 1 ? sList.get(sIdx + 1) : null;
							if (!hasRestWithAdjacent(sEmp.getId(), date, curShift, sPrev, sNext)) continue;

							a.setShift(targetShift);
							surplus.setShift(curShift);
							shiftMap.computeIfAbsent(curType, k -> new ArrayList<>()).remove(a);
							shiftMap.computeIfAbsent(ShiftType.EVENING, k -> new ArrayList<>()).remove(surplus);
							shiftMap.computeIfAbsent(targetType, k -> new ArrayList<>()).add(a);
							shiftMap.computeIfAbsent(curType, k -> new ArrayList<>()).add(surplus);
							swapped = true;
							break;
						}
						if (swapped) break;
					}
				}
			}
		}
	}

	void ensureMinimumNightAllocation(RosterCycle cycle, List<RosterAssignment> assignments,
			List<Employee> employees, Map<ShiftType, Shift> shifts, int maxNightsAllowed,
			Map<Long, Set<LocalDate>> weeklyOffs, Map<Long, ApplicablePreference> preferencesMap) {
		Map<Long, List<RosterAssignment>> empAssignments = assignments.stream()
				.collect(Collectors.groupingBy(a -> a.getEmployee().getId()));

		List<Employee> activeMales = employees.stream()
				.filter(e -> e.getGender() == Gender.MALE && e.isActive())
				.toList();

		List<Employee> prioritizedMales = new ArrayList<>(activeMales);
		prioritizedMales.sort(Comparator.comparingInt((Employee m) -> {
			return m.getMaxNightsPerWeek() != null ? m.getMaxNightsPerWeek() : 2;
		}).thenComparingLong(Employee::getId));

		Set<Long> workedSundayNightBefore = new HashSet<>();
		if (cycle != null && cycle.getStartDate() != null) {
			for (Employee m : activeMales) {
				List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(m.getId(), cycle.getStartDate());
				if (!prevWorked.isEmpty()) {
					RosterAssignment lastA = prevWorked.get(0);
					if (lastA.getRosterDate() != null && lastA.getRosterDate().equals(cycle.getStartDate().minusDays(1))
							&& lastA.getShift() != null && lastA.getShift().getShiftType() == ShiftType.NIGHT) {
						workedSundayNightBefore.add(m.getId());
					}
				}
			}
		}

		for (Employee male : prioritizedMales) {
			if (male.isDevelopmentTeam()) continue; // Dev team schedule takes precedence (0 Nights normally)
			List<RosterAssignment> maleList = empAssignments.getOrDefault(male.getId(), Collections.emptyList());
			if (maleList.isEmpty()) continue;
			maleList.sort(Comparator.comparing(RosterAssignment::getRosterDate));

			long leaveCount = maleList.stream().filter(RosterAssignment::isOnLeave).count();
			if (leaveCount >= 7) continue;

			long nightCount = maleList.stream()
					.filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT)
					.count();

			if (nightCount == 0) {
				if (workedSundayNightBefore.contains(male.getId())) {
					continue; // Already worked Sunday Night before; Monday is recovery off. Must not force night!
				}
				ApplicablePreference malePref = preferencesMap != null ? preferencesMap.get(male.getId()) : null;
				if (malePref != null && (malePref.isShiftAvoided(ShiftType.NIGHT) || (malePref.hasPreferredShifts() && !malePref.isShiftPreferred(ShiftType.NIGHT)))) {
					long eligibleOtherMales = activeMales.stream()
							.filter(o -> !o.getId().equals(male.getId()))
							.filter(o -> !o.isDevelopmentTeam())
							.filter(o -> !workedSundayNightBefore.contains(o.getId()))
							.filter(o -> {
								List<RosterAssignment> oList = empAssignments.getOrDefault(o.getId(), Collections.emptyList());
								if (oList.isEmpty()) return false;
								long oLeaveCount = oList.stream().filter(RosterAssignment::isOnLeave).count();
								return oLeaveCount < 7;
							})
							.filter(o -> {
								ApplicablePreference op = preferencesMap != null ? preferencesMap.get(o.getId()) : null;
								return op == null || (!op.isShiftAvoided(ShiftType.NIGHT) && (!op.hasPreferredShifts() || op.isShiftPreferred(ShiftType.NIGHT)));
							}).count();
					if (eligibleOtherMales >= 1) {
						continue;
					}
				}

				Set<LocalDate> scheduledOffs = weeklyOffs != null ? weeklyOffs.get(male.getId()) : null;

				// Find a night slot to swap with an eligible donor
				for (RosterAssignment maleAssign : maleList) {
					if (maleAssign.isWeeklyOff() || maleAssign.isOnLeave()) continue;
					if (maleAssign.isManualAssignment() || maleAssign.isOverridden()) continue;
					LocalDate date = maleAssign.getRosterDate();
					// BATCH 135/Master: Strict invariant: Weekly Off can NEVER precede a Night shift in the same cycle!
					boolean hasOffBefore = maleList.stream().anyMatch(a -> a.isWeeklyOff() && a.getRosterDate().isBefore(date));
					if (hasOffBefore) continue;
					if (malePref != null && malePref.hasTargetShiftForDate(date)) continue;
					if (!ctx.isEligible().test(male, ShiftType.NIGHT, malePref, date)) continue;

					// Find who is assigned NIGHT on this date
					RosterAssignment nightAssign = assignments.stream()
							.filter(a -> a.getRosterDate().equals(date) && !a.isWeeklyOff() && !a.isOnLeave()
									&& a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT)
							.findFirst().orElse(null);

					if (nightAssign == null) continue;
					if (nightAssign.isManualAssignment() || nightAssign.isOverridden()) continue;
					Employee donor = nightAssign.getEmployee();
					if (donor.getId().equals(male.getId())) continue;
					if (donor.isDevelopmentTeam()) continue; // BATCH 138: Protect dev team night assignment
					ApplicablePreference donorPref = preferencesMap != null ? preferencesMap.get(donor.getId()) : null;
					if (donorPref != null && donorPref.hasTargetShiftForDate(date)) continue;

					List<RosterAssignment> donorList = empAssignments.getOrDefault(donor.getId(), Collections.emptyList());
					donorList.sort(Comparator.comparing(RosterAssignment::getRosterDate));
					long donorNights = donorList.stream()
							.filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT)
							.count();

					boolean isSmallPool = (employees.stream().filter(e -> e.getGender() == Gender.MALE && e.isActive() && !e.isDevelopmentTeam()).count() <= 3);
					int donorMaxN = donor.getMaxNightsPerWeek() != null ? donor.getMaxNightsPerWeek() : 2;
					boolean donorEligible = (donorNights > donorMaxN)
							|| (donorNights >= 2 && donorMaxN == 1)
							|| (donorNights >= 3)
							|| (donorNights >= 2 && nightCount == 0);

					if (donorEligible) {
						// Verify donor's remaining nights do not become scattered
						List<LocalDate> donorRemainingNights = donorList.stream()
								.filter(a -> !a.equals(nightAssign) && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT)
								.map(RosterAssignment::getRosterDate)
								.sorted()
								.toList();
						if (donorRemainingNights.size() == 2) {
							if (!donorRemainingNights.get(1).equals(donorRemainingNights.get(0).plusDays(1))) {
								continue;
							}
						}

						Shift nightShift = shifts.get(ShiftType.NIGHT);
						int maleIdx = maleList.indexOf(maleAssign);
						RosterAssignment prevA = maleIdx > 0 ? maleList.get(maleIdx - 1) : null;
						RosterAssignment nextA = maleIdx < maleList.size() - 1 ? maleList.get(maleIdx + 1) : null;
						if (nextA != null && (nextA.isManualAssignment() || nextA.isOverridden() || ctx.hasTargetWorkShift().test(malePref, nextA.getRosterDate()))) {
							continue;
						}

						boolean restOkPrev = hasRestWithAdjacent(male.getId(), date, nightShift, prevA, null);
						boolean isSixDay = (cycle != null && cycle.getWorkingDays() == 6)
								|| (scheduledOffs != null && scheduledOffs.size() <= 1);
						boolean restOkNext = (nextA == null || nextA.isWeeklyOff() || nextA.isOnLeave() ||
								(scheduledOffs != null && scheduledOffs.contains(nextA.getRosterDate())) ||
								(!isSixDay && ctx.hasMinimumRest().test(date, nightShift, nextA.getRosterDate(), nextA.getShift())));

						if (!restOkPrev || !restOkNext) continue;

						boolean isCycleEnd = (cycle != null && cycle.getEndDate() != null && date.equals(cycle.getEndDate()));
						if (isSixDay && !isCycleEnd && (scheduledOffs == null || !scheduledOffs.contains(date.plusDays(1)))) {
							continue; // In 6-day mode, swapped night must lead directly into scheduled off
						}

						// Check donor rest-safe replacement shift
						int donorIdx = donorList.indexOf(nightAssign);
						RosterAssignment donorPrev = donorIdx > 0 ? donorList.get(donorIdx - 1) : null;
						RosterAssignment donorNext = donorIdx < donorList.size() - 1 ? donorList.get(donorIdx + 1) : null;

						ShiftType donorNewShift = null;
						for (ShiftType cand : List.of(maleAssign.getShift().getShiftType(), ShiftType.GENERAL, ShiftType.MORNING, ShiftType.EVENING)) {
							if (cand == ShiftType.NIGHT || cand == ShiftType.OFF) continue;
							if (cand == ShiftType.EVENING && donor.getPairedEmployeeId() != null
									&& !RosterScoringHelper.explicitlyPrefersShift(donorPref, ShiftType.EVENING, date)) {
								boolean partnerWorkingToday = assignments.stream().anyMatch(a2 -> a2.getRosterDate().equals(date) && a2.getEmployee().getId().equals(donor.getPairedEmployeeId()) && !a2.isWeeklyOff() && !a2.isOnLeave());
								if (partnerWorkingToday) continue;
							}
							if (!ctx.isEligible().test(donor, cand, donorPref, date)) continue;
							Shift cShift = shifts.get(cand);
							if (hasRestWithAdjacent(donor.getId(), date, cShift, donorPrev, donorNext)) {
								donorNewShift = cand;
								break;
							}
						}

						if (donorNewShift == null) continue;

						maleAssign.setShift(nightShift);
						nightAssign.setShift(shifts.get(donorNewShift));

						if (nextA != null && !nextA.isOnLeave() && !isCycleEnd) {
							nextA.setWeeklyOff(true);
							nextA.setShift(shifts.get(ShiftType.OFF));
							nextA.setAssignmentReason("Weekly OFF (Fatigue Safety: Follows Night Shift)");
							if (isSixDay) {
								for (RosterAssignment otherA : maleList) {
									if (otherA != nextA && otherA.isWeeklyOff() && !otherA.isManualAssignment() && !otherA.isOverridden()) {
										otherA.setWeeklyOff(false);
										int oIdx = maleList.indexOf(otherA);
										RosterAssignment oPrev = oIdx > 0 ? maleList.get(oIdx - 1) : null;
										if (oPrev == null && cycle != null && cycle.getStartDate() != null && otherA.getRosterDate().equals(cycle.getStartDate())) {
											List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(otherA.getEmployee().getId(), cycle.getStartDate());
											if (!prevWorked.isEmpty()) oPrev = prevWorked.get(0);
										}
										RosterAssignment oNext = oIdx < maleList.size() - 1 ? maleList.get(oIdx + 1) : null;
										ShiftType bestSt = pickBestWorkShiftForEmployee(otherA.getEmployee(), otherA.getRosterDate(), assignments, shifts, preferencesMap, oPrev, oNext);
										otherA.setShift(shifts.get(bestSt));
										otherA.setAssignmentReason("Rebalanced to preserve single Weekly Off invariant");
										break;
									}
								}
							}
						}
						break;
					}
				}
			}
		}
	}

	void enforceAndRepairExactWeeklyOff(RosterCycle cycle, List<RosterAssignment> assignments,
			List<Employee> employees, Map<ShiftType, Shift> shifts, int maxNightsAllowed, Map<Long, Set<LocalDate>> weeklyOffs,
			Map<Long, ApplicablePreference> preferencesMap, int workingDays) {
		Map<Long, List<RosterAssignment>> empAssignments = assignments.stream()
				.collect(Collectors.groupingBy(a -> a.getEmployee().getId()));

		int expectedOffs = Math.max(1, 7 - workingDays);

		for (Employee emp : employees) {
			List<RosterAssignment> list = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
			if (list.isEmpty()) continue;
			list.sort(Comparator.comparing(RosterAssignment::getRosterDate));
			ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;

			long leaveCount = list.stream().filter(RosterAssignment::isOnLeave).count();
			if (leaveCount >= 7) {
				continue;
			}

			// 1. If employee worked NIGHT, the day immediately following ANY night shift (if not another night shift) MUST be OFF
			Set<LocalDate> postNightOffDates = new HashSet<>();

			// Check if employee worked NIGHT on the day immediately preceding cycle start (Sunday night)
			if (cycle != null && cycle.getStartDate() != null) {
				List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
				if (!prevWorked.isEmpty()) {
					RosterAssignment lastA = prevWorked.get(0);
					if (lastA.getRosterDate() != null && lastA.getRosterDate().equals(cycle.getStartDate().minusDays(1))
							&& lastA.getShift() != null && lastA.getShift().getShiftType() == ShiftType.NIGHT) {
						if (!list.isEmpty()) {
							RosterAssignment mondayAssign = list.get(0);
							if (!mondayAssign.isOnLeave() && !mondayAssign.isManualAssignment() && !mondayAssign.isOverridden() && (mondayAssign.getShift() == null || mondayAssign.getShift().getShiftType() != ShiftType.NIGHT)) {
								postNightOffDates.add(mondayAssign.getRosterDate());
								mondayAssign.setWeeklyOff(true);
								mondayAssign.setShift(shifts.get(ShiftType.OFF));
							}
						}
					}
				}
			}

			for (int i = 0; i < list.size(); i++) {
				RosterAssignment cur = list.get(i);
				if (!cur.isWeeklyOff() && !cur.isOnLeave() && cur.getShift() != null && cur.getShift().getShiftType() == ShiftType.NIGHT) {
					if (i + 1 < list.size()) {
						RosterAssignment next = list.get(i + 1);
						boolean nextIsNight = (next.getShift() != null && next.getShift().getShiftType() == ShiftType.NIGHT && !next.isWeeklyOff() && !next.isOnLeave());
						if (nextIsNight) {
							// BATCH 128: Consecutive Night block. Recovery Weekly OFF follows the last night of the block.
							continue;
						}
						if (!next.isOnLeave()) {
							if ((next.isManualAssignment() || next.isOverridden()) && !next.isWeeklyOff()) {
								// Explicit manual lock on next day must never be overwritten by automatic off; revert prior shift to GENERAL
								if (!cur.isManualAssignment() && !cur.isOverridden()) {
									cur.setShift(shifts.get(ShiftType.GENERAL));
								}
							} else {
								postNightOffDates.add(next.getRosterDate());
								next.setWeeklyOff(true);
								next.setShift(shifts.get(ShiftType.OFF));
								next.setAssignmentReason("Mandatory Weekly OFF following Night shift");
							}
						}
					}
				}
			}

			// BATCH 135: Strict invariant repair: Weekly Off can NEVER precede a later Night shift in the same cycle
			LocalDate firstNightDate = null;
			for (RosterAssignment a : list) {
				if (!a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT) {
					firstNightDate = a.getRosterDate();
					break;
				}
			}
			if (firstNightDate != null) {
				for (RosterAssignment priorOff : list) {
					if (priorOff.getRosterDate().isBefore(firstNightDate) && priorOff.isWeeklyOff()
							&& !priorOff.isManualAssignment() && !priorOff.isOverridden()
							&& !postNightOffDates.contains(priorOff.getRosterDate())) {
						if (workingDays == 5 && (firstNightDate.getDayOfWeek() == DayOfWeek.SATURDAY || firstNightDate.getDayOfWeek() == DayOfWeek.SUNDAY)) {
							continue; // In 5-day mode, weekend night shifts require weekday offs to meet the 2-off invariant
						}
						priorOff.setWeeklyOff(false);
						ShiftType safeShift = ShiftType.GENERAL;
						ApplicablePreference empP = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
						if (empP != null && empP.getTargetShiftForDate(priorOff.getRosterDate()) != null && empP.getTargetShiftForDate(priorOff.getRosterDate()) != ShiftType.OFF) {
							safeShift = empP.getTargetShiftForDate(priorOff.getRosterDate());
						} else if (empP != null && empP.hasPreferredShifts() && !empP.preferredShifts().isEmpty()) {
							safeShift = empP.preferredShifts().stream().filter(st -> st != ShiftType.NIGHT && st != ShiftType.OFF).findFirst().orElse(ShiftType.GENERAL);
						}

						int pIdx = list.indexOf(priorOff);
						RosterAssignment pPrev = pIdx > 0 ? list.get(pIdx - 1) : null;
						if (pPrev == null && cycle != null && cycle.getStartDate() != null && priorOff.getRosterDate().equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) {
								pPrev = prevWorked.get(0);
							}
						}
						RosterAssignment pNext = pIdx < list.size() - 1 ? list.get(pIdx + 1) : null;

						// Verify minimum rest with previous shift
						if (pPrev != null && !pPrev.isWeeklyOff() && !pPrev.isOnLeave() && pPrev.getShift() != null) {
							if (!ctx.hasMinimumRest().test(pPrev.getRosterDate(), pPrev.getShift(), priorOff.getRosterDate(), shifts.get(safeShift))) {
								for (ShiftType cand : List.of(ShiftType.EVENING, ShiftType.GENERAL, ShiftType.MORNING)) {
									if (ctx.isEligible().test(emp, cand, empP, priorOff.getRosterDate())
											&& ctx.hasMinimumRest().test(pPrev.getRosterDate(), pPrev.getShift(), priorOff.getRosterDate(), shifts.get(cand))) {
										safeShift = cand;
										break;
									}
								}
							}
						}

						// Verify and resolve minimum rest with next shift
						if (pNext != null && !pNext.isWeeklyOff() && !pNext.isOnLeave() && pNext.getShift() != null) {
							if (!ctx.hasMinimumRest().test(priorOff.getRosterDate(), shifts.get(safeShift), pNext.getRosterDate(), pNext.getShift())) {
								if (!pNext.isManualAssignment() && !pNext.isOverridden() && pNext.getShift().getShiftType() != ShiftType.NIGHT) {
									RosterAssignment pNextNext = pIdx + 1 < list.size() - 1 ? list.get(pIdx + 2) : null;
									for (ShiftType nCand : List.of(ShiftType.EVENING, ShiftType.GENERAL, ShiftType.MORNING)) {
										if (ctx.isEligible().test(emp, nCand, empP, pNext.getRosterDate())
												&& ctx.hasMinimumRest().test(priorOff.getRosterDate(), shifts.get(safeShift), pNext.getRosterDate(), shifts.get(nCand))
												&& (pNextNext == null || pNextNext.isWeeklyOff() || pNextNext.isOnLeave() || pNextNext.getShift() == null || ctx.hasMinimumRest().test(pNext.getRosterDate(), shifts.get(nCand), pNextNext.getRosterDate(), pNextNext.getShift()))) {
											pNext.setShift(shifts.get(nCand));
											break;
										}
									}
								}
							}
						}

						priorOff.setShift(shifts.get(safeShift));
						priorOff.setAssignmentReason("Rebalanced to enforce Night->Off order (Weekly Off cannot precede Night)");
					}
				}
			}

			List<com.weeklyroster.entity.Holiday> cycleHolidays = (cycle != null && cycle.getStartDate() != null && cycle.getEndDate() != null)
					? ctx.holidaysLookup().apply(cycle.getStartDate(), cycle.getEndDate())
					: Collections.emptyList();
			Set<LocalDate> holidayDates = cycleHolidays.stream()
					.filter(com.weeklyroster.entity.Holiday::isActive)
					.map(com.weeklyroster.entity.Holiday::getHolidayDate)
					.collect(Collectors.toSet());

			// BATCH 124/128: Holiday must not become Weekly Off
			for (RosterAssignment a : list) {
				if (holidayDates.contains(a.getRosterDate()) && a.isWeeklyOff()) {
					a.setWeeklyOff(false);
					a.setShift(shifts.get(ShiftType.OFF));
					a.setAssignmentReason("Official Holiday");
				}
			}

			// 2. Query offList after ensuring post-night OFF and unmarking holiday weeklyOff
			List<RosterAssignment> offList = new ArrayList<>(list.stream().filter(RosterAssignment::isWeeklyOff).toList());
			Set<LocalDate> scheduledOffs = weeklyOffs != null ? weeklyOffs.get(emp.getId()) : null;

			// BATCH 128: Exactly 1 Weekly Off per employee in 6-day mode, exactly 2 in 5-day mode.
			int targetOffs = (workingDays == 6) ? 1 : 2;
			boolean worksSundayNightBefore = postNightOffDates.contains(cycle.getStartDate());
			boolean worksSundayNight = (cycle != null && cycle.getEndDate() != null) && list.stream()
					.anyMatch(a -> a.getRosterDate().equals(cycle.getEndDate()) && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT);
			boolean worksSaturdayNight = (cycle != null && cycle.getEndDate() != null) && list.stream()
					.anyMatch(a -> a.getRosterDate().equals(cycle.getEndDate().minusDays(1)) && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT);
			if (workingDays == 6) {
				if (worksSundayNight) {
					targetOffs = worksSundayNightBefore ? 1 : 0;
				} else {
					targetOffs = 1;
				}
			} else if (workingDays == 5) {
				if (worksSaturdayNight && !worksSundayNight) {
					targetOffs = worksSundayNightBefore ? 2 : 1;
				} else if (worksSundayNight) {
					targetOffs = worksSundayNightBefore ? 1 : 0;
				}
			}

			// Case 1: More than targetOffs Weekly OFFs -> Convert excess OFFs to valid working shifts with 12h rest
			if (offList.size() > targetOffs) {
				Set<RosterAssignment> keepOffs = new LinkedHashSet<>();

				// Priority 0: Explicit manual assignments, overrides, or locked pre-generation pins
				for (RosterAssignment offA : offList) {
					if (offA.isManualAssignment() || offA.isOverridden()
							|| ctx.isPinnedSlot().test(emp.getId(), offA.getRosterDate())) {
						keepOffs.add(offA);
					}
				}
				// Priority 1: Mandatory Post-Sunday-night recovery OFF on cycle start date
				if (cycle != null && cycle.getStartDate() != null && postNightOffDates.contains(cycle.getStartDate())) {
					offList.stream().filter(a -> a.getRosterDate().equals(cycle.getStartDate())).findFirst().ifPresent(keepOffs::add);
				}
				// Priority 1b: Sunday Evening rest preservation on cycle start date
				if (keepOffs.size() < targetOffs && cycle != null && cycle.getStartDate() != null && !postNightOffDates.contains(cycle.getStartDate())) {
					if (true) {
						List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
						if (!prevWorked.isEmpty() && prevWorked.get(0).getRosterDate() != null
								&& prevWorked.get(0).getRosterDate().equals(cycle.getStartDate().minusDays(1))
								&& prevWorked.get(0).getShift() != null
								&& (prevWorked.get(0).getShift().getShiftType() == ShiftType.NIGHT
								|| (prevWorked.get(0).getShift().getShiftType() == ShiftType.EVENING && (emp.isDevelopmentTeam() || !ctx.hasMinimumRest().test(prevWorked.get(0).getRosterDate(), prevWorked.get(0).getShift(), cycle.getStartDate(), shifts.get(ShiftType.GENERAL)))))) {
							offList.stream().filter(a -> a.getRosterDate().equals(cycle.getStartDate())).findFirst().ifPresent(keepOffs::add);
						}
					}
				}
				// Priority 1b: Mandatory post-night recovery OFFs within cycle (postNightOffDates)
				if (keepOffs.size() < targetOffs && !postNightOffDates.isEmpty()) {
					for (LocalDate postNightDate : postNightOffDates) {
						if (keepOffs.size() >= targetOffs) break;
						offList.stream().filter(a -> a.getRosterDate().equals(postNightDate)).findFirst().ifPresent(keepOffs::add);
					}
				}
				// Priority 1c: Offs following an Evening shift where converting to Day shift would violate 12h rest
				if (keepOffs.size() < targetOffs) {
					for (RosterAssignment offA : offList) {
						if (keepOffs.size() >= targetOffs) break;
						int idx = list.indexOf(offA);
						RosterAssignment pA = idx > 0 ? list.get(idx - 1) : null;
						if (pA != null && !pA.isWeeklyOff() && !pA.isOnLeave() && pA.getShift() != null
								&& pA.getShift().getShiftType() == ShiftType.EVENING) {
							keepOffs.add(offA);
						}
					}
				}
				// Priority 2: Explicit date-specific / recurring OFF preferences (e.g. Every SUNDAY: OFF)
				if (keepOffs.size() < targetOffs && pref != null) {
					for (RosterAssignment offA : offList) {
						if (keepOffs.size() >= targetOffs) break;
						if (ctx.hasTargetOffShift().test(pref, offA.getRosterDate())) {
							keepOffs.add(offA);
						}
					}
				}
				// Priority 2a: Explicit preferred off days (strictly ahead of holiday adjacency and generic scheduled offs)
				if (keepOffs.size() < targetOffs && pref != null && !pref.preferredOffDays().isEmpty()) {
					for (RosterAssignment offA : offList) {
						if (keepOffs.size() >= targetOffs) break;
						if (pref.isDayPreferredOff(offA.getRosterDate().getDayOfWeek())) {
							keepOffs.add(offA);
						}
					}
				}
				// Priority 2b: Consecutive rest adjacent to Holiday
				if (keepOffs.size() < targetOffs && !holidayDates.isEmpty()) {
					for (LocalDate hDate : holidayDates) {
						if (keepOffs.size() >= targetOffs) break;
						for (RosterAssignment offA : offList) {
							long diff = Math.abs(java.time.temporal.ChronoUnit.DAYS.between(hDate, offA.getRosterDate()));
							if (diff == 1) {
								keepOffs.add(offA);
								break;
							}
						}
					}
				}
				// Priority 3: Scheduled offs from weeklyOffs
				if (keepOffs.size() < targetOffs && scheduledOffs != null) {
					for (LocalDate sched : scheduledOffs) {
						if (keepOffs.size() >= targetOffs) break;
						offList.stream().filter(a -> a.getRosterDate().equals(sched)).findFirst().ifPresent(keepOffs::add);
					}
				}
				// Priority 5: For targetOffs >= 2, if 1 off is kept, prefer keeping an adjacent off (clustering)
				if (keepOffs.size() == 1 && targetOffs >= 2) {
					LocalDate keptDate = keepOffs.iterator().next().getRosterDate();
					for (RosterAssignment offA : offList) {
						if (!keepOffs.contains(offA)) {
							long diff = Math.abs(java.time.temporal.ChronoUnit.DAYS.between(keptDate, offA.getRosterDate()));
							if (diff == 1 || diff == 6) {
								keepOffs.add(offA);
								break;
							}
						}
					}
				}
				// Fill any remainder up to targetOffs
				for (RosterAssignment offA : offList) {
					if (keepOffs.size() >= targetOffs) break;
					keepOffs.add(offA);
				}

				List<RosterAssignment> excessOffs = offList.stream().filter(a -> !keepOffs.contains(a)).toList();
				for (RosterAssignment extraOff : excessOffs) {
					if (extraOff.isManualAssignment() || extraOff.isOverridden()
							|| ctx.isPinnedSlot().test(emp.getId(), extraOff.getRosterDate())) {
						continue;
					}
					int checkIdx = list.indexOf(extraOff);
					RosterAssignment prevCheck = checkIdx > 0 ? list.get(checkIdx - 1) : null;
					if (prevCheck == null && cycle != null && cycle.getStartDate() != null && extraOff.getRosterDate().equals(cycle.getStartDate())) {
						List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
						if (!prevWorked.isEmpty()) {
							prevCheck = prevWorked.get(0);
						}
					}
					if (checkIdx > 0 && prevCheck != null && !prevCheck.isWeeklyOff() && !prevCheck.isOnLeave()
							&& !prevCheck.isManualAssignment() && !prevCheck.isOverridden()
							&& !ctx.isPinnedSlot().test(emp.getId(), prevCheck.getRosterDate())
							&& prevCheck.getShift() != null && prevCheck.getShift().getShiftType() == ShiftType.NIGHT) {
						final LocalDate prevDate = prevCheck.getRosterDate();
						boolean hasPinnedOffForEmp = list.stream()
								.anyMatch(x -> x.isWeeklyOff() && ctx.isPinnedSlot().test(emp.getId(), x.getRosterDate()));
						long nightsOnPrevDate = assignments.stream()
								.filter(x -> x.getRosterDate().equals(prevDate)
										&& !x.isWeeklyOff() && !x.isOnLeave()
										&& x.getShift() != null && x.getShift().getShiftType() == ShiftType.NIGHT)
								.count();
						if (hasPinnedOffForEmp && nightsOnPrevDate <= 1) {
							// Never wipe a day's sole NIGHT shift to GENERAL when admin pinned an OFF elsewhere for this employee
							continue;
						}
						// When converting an excess post-night off, also convert the preceding night to GENERAL so night->off invariant holds
						prevCheck.setShift(shifts.get(ShiftType.GENERAL));
					}

					extraOff.setWeeklyOff(false);
					extraOff.setOnLeave(false);

					int idx = list.indexOf(extraOff);
					RosterAssignment prev = idx > 0 ? list.get(idx - 1) : null;
					if (prev == null && cycle != null && cycle.getStartDate() != null && extraOff.getRosterDate().equals(cycle.getStartDate())) {
						List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
						if (!prevWorked.isEmpty()) {
							prev = prevWorked.get(0);
						}
					}
					RosterAssignment next = idx < list.size() - 1 ? list.get(idx + 1) : null;

					ShiftType chosen = null;
					List<ShiftType> priorityCandidates = new ArrayList<>();
					if (pref != null && pref.getTargetShiftForDate(extraOff.getRosterDate()) != null && pref.getTargetShiftForDate(extraOff.getRosterDate()) != ShiftType.OFF) {
						priorityCandidates.add(pref.getTargetShiftForDate(extraOff.getRosterDate()));
					}
					if (pref != null && pref.hasPreferredShifts()) {
						for (ShiftType pSt : pref.preferredShifts()) {
							if (pSt != ShiftType.OFF && pSt != ShiftType.NIGHT && !priorityCandidates.contains(pSt)) priorityCandidates.add(pSt);
						}
					}
					if (prev != null && prev.getShift() != null && prev.getShift().getShiftType() != ShiftType.OFF && prev.getShift().getShiftType() != ShiftType.NIGHT) {
						ShiftType pType = prev.getShift().getShiftType();
						if (!priorityCandidates.contains(pType)) priorityCandidates.add(pType);
					}
					for (ShiftType std : List.of(ShiftType.MORNING, ShiftType.EVENING, ShiftType.GENERAL)) {
						if (!priorityCandidates.contains(std)) priorityCandidates.add(std);
					}

					for (ShiftType candidate : priorityCandidates) {
						if (!ctx.isEligible().test(emp, candidate, pref, extraOff.getRosterDate())) continue;
						if (candidate == ShiftType.EVENING && emp.getPairedEmployeeId() != null
								&& !RosterScoringHelper.explicitlyPrefersShift(pref, ShiftType.EVENING, extraOff.getRosterDate())) {
							boolean partnerWorkingToday = assignments.stream().anyMatch(a2 -> a2.getRosterDate().equals(extraOff.getRosterDate()) && a2.getEmployee().getId().equals(emp.getPairedEmployeeId()) && !a2.isWeeklyOff() && !a2.isOnLeave());
							if (partnerWorkingToday) continue;
						}
						if (emp.isDevelopmentTeam() && !ctx.isWeekend().test(extraOff.getRosterDate()) && candidate != ShiftType.GENERAL) {
							if (employees.size() >= 7) continue;
						}
						int maxForCand = shifts.containsKey(candidate) ? shifts.get(candidate).getCapacity() : 2;
						if (candidate == ShiftType.GENERAL) maxForCand = Math.max(10, maxForCand);
						long curCandCount = assignments.stream()
								.filter(x -> x.getRosterDate().equals(extraOff.getRosterDate()) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == candidate)
								.count();
						if (curCandCount >= maxForCand) continue;

						Shift candidateShift = shifts.get(candidate);
						boolean restPrev = (prev == null || prev.isWeeklyOff() || prev.isOnLeave() ||
								ctx.hasMinimumRest().test(prev.getRosterDate(), prev.getShift(), extraOff.getRosterDate(), candidateShift));
						boolean restNext = (next == null || next.isWeeklyOff() || next.isOnLeave() ||
								ctx.hasMinimumRest().test(extraOff.getRosterDate(), candidateShift, next.getRosterDate(), next.getShift()));
						if (restPrev && restNext) {
							chosen = candidate;
							break;
						}
					}
					if (chosen != null) {
						extraOff.setShift(shifts.get(chosen));
					} else {
						// Rest-safe fallback
						ShiftType fallback = null;
						for (ShiftType fbCandidate : priorityCandidates) {
							if (!ctx.isEligible().test(emp, fbCandidate, pref, extraOff.getRosterDate())) continue;
							if (fbCandidate == ShiftType.EVENING && emp.getPairedEmployeeId() != null
									&& !RosterScoringHelper.explicitlyPrefersShift(pref, ShiftType.EVENING, extraOff.getRosterDate())) {
								boolean partnerWorkingToday = assignments.stream().anyMatch(a2 -> a2.getRosterDate().equals(extraOff.getRosterDate()) && a2.getEmployee().getId().equals(emp.getPairedEmployeeId()) && !a2.isWeeklyOff() && !a2.isOnLeave());
								if (partnerWorkingToday) continue;
							}
							if (emp.isDevelopmentTeam() && !ctx.isWeekend().test(extraOff.getRosterDate()) && fbCandidate != ShiftType.GENERAL) {
								if (employees.size() >= 7) continue;
							}
							Shift candidateShift = shifts.get(fbCandidate);
							boolean restPrev = (prev == null || prev.isWeeklyOff() || prev.isOnLeave() ||
									ctx.hasMinimumRest().test(prev.getRosterDate(), prev.getShift(), extraOff.getRosterDate(), candidateShift));
							boolean restNext = (next == null || next.isWeeklyOff() || next.isOnLeave() ||
									ctx.hasMinimumRest().test(extraOff.getRosterDate(), candidateShift, next.getRosterDate(), next.getShift()));
							if (restPrev && restNext) {
								fallback = fbCandidate;
								break;
							}
						}
						if (fallback == null) {
							for (ShiftType fbCandidate : priorityCandidates) {
								if (!ctx.isEligible().test(emp, fbCandidate, pref, extraOff.getRosterDate())) continue;
								if (fbCandidate == ShiftType.EVENING && emp.getPairedEmployeeId() != null
										&& !RosterScoringHelper.explicitlyPrefersShift(pref, ShiftType.EVENING, extraOff.getRosterDate())) {
									boolean partnerWorkingToday = assignments.stream().anyMatch(a2 -> a2.getRosterDate().equals(extraOff.getRosterDate()) && a2.getEmployee().getId().equals(emp.getPairedEmployeeId()) && !a2.isWeeklyOff() && !a2.isOnLeave());
									if (partnerWorkingToday) continue;
								}
								if (emp.isDevelopmentTeam() && !ctx.isWeekend().test(extraOff.getRosterDate()) && fbCandidate != ShiftType.GENERAL) {
									if (employees.size() >= 7) continue;
								}
								Shift candidateShift = shifts.get(fbCandidate);
								boolean restPrev = (prev == null || prev.isWeeklyOff() || prev.isOnLeave() ||
										ctx.hasMinimumRest().test(prev.getRosterDate(), prev.getShift(), extraOff.getRosterDate(), candidateShift));
								if (restPrev) {
									boolean nextConflict = (next != null && !next.isWeeklyOff() && !next.isOnLeave() && next.getShift() != null &&
											!ctx.hasMinimumRest().test(extraOff.getRosterDate(), candidateShift, next.getRosterDate(), next.getShift()));
									if (nextConflict) {
										boolean nextProtected = next.isManualAssignment() || next.isOverridden() || ctx.hasTargetWorkShift().test(pref, next.getRosterDate());
										if (nextProtected) {
											continue;
										}
										if (ctx.isEligible().test(emp, ShiftType.EVENING, pref, next.getRosterDate())) {
											RosterAssignment nextNext = (idx + 2 < list.size()) ? list.get(idx + 2) : null;
											if (nextNext == null || nextNext.isWeeklyOff() || nextNext.isOnLeave() || nextNext.getShift() == null || ctx.hasMinimumRest().test(next.getRosterDate(), shifts.get(ShiftType.EVENING), nextNext.getRosterDate(), nextNext.getShift())) {
												next.setShift(shifts.get(ShiftType.EVENING));
												fallback = fbCandidate;
												break;
											}
										}
									} else {
										fallback = fbCandidate;
										break;
									}
								}
							}
						}
						if (fallback != null) {
							extraOff.setShift(shifts.get(fallback));
						} else {
							// If extraOff cannot safely work, swap with a keepOff that CAN safely work
							RosterAssignment swappable = null;
							ShiftType swapShift = null;
							for (RosterAssignment kept : keepOffs) {
								if (kept.isManualAssignment() || kept.isOverridden()) continue;
								if (postNightOffDates.contains(kept.getRosterDate())) continue;
								int kIdx = list.indexOf(kept);
								RosterAssignment kPrev = kIdx > 0 ? list.get(kIdx - 1) : null;
								RosterAssignment kNext = kIdx < list.size() - 1 ? list.get(kIdx + 1) : null;
								for (ShiftType cand : List.of(ShiftType.GENERAL, ShiftType.MORNING, ShiftType.EVENING)) {
									if (!ctx.isEligible().test(emp, cand, pref, kept.getRosterDate())) continue;
									if (cand == ShiftType.EVENING && emp.getGender() == Gender.FEMALE) continue;
									Shift cShift = shifts.get(cand);
									if (hasRestWithAdjacent(emp.getId(), kept.getRosterDate(), cShift, kPrev, kNext)) {
										swappable = kept;
										swapShift = cand;
										break;
									}
								}
								if (swappable != null) break;
							}
							if (swappable != null) {
								extraOff.setWeeklyOff(true);
								extraOff.setShift(shifts.get(ShiftType.OFF));
								extraOff.setAssignmentReason("Weekly OFF (Preserves 12h Rest after Evening Duty)");
								keepOffs.remove(swappable);
								keepOffs.add(extraOff);
								swappable.setWeeklyOff(false);
								swappable.setShift(shifts.get(swapShift));
								swappable.setAssignmentReason("Rebalanced from excess Weekly Off");
							} else {
								extraOff.setWeeklyOff(false);
								ShiftType safeShift = ShiftType.GENERAL;
								if (prev != null && prev.getShift() != null && prev.getShift().getShiftType() == ShiftType.EVENING
										&& ctx.isEligible().test(emp, ShiftType.EVENING, pref, extraOff.getRosterDate())) {
									safeShift = ShiftType.EVENING;
								} else if (emp.getGender() == Gender.FEMALE || emp.isDevelopmentTeam()) {
									safeShift = ShiftType.GENERAL;
								}
								extraOff.setShift(shifts.get(safeShift));
								if (safeShift == ShiftType.EVENING && next != null && !next.isWeeklyOff() && !next.isOnLeave() && next.getShift() != null) {
									if (!ctx.hasMinimumRest().test(extraOff.getRosterDate(), shifts.get(safeShift), next.getRosterDate(), next.getShift())) {
										if (!next.isManualAssignment() && !next.isOverridden() && ctx.isEligible().test(emp, ShiftType.EVENING, pref, next.getRosterDate())) {
											RosterAssignment nextNext = (idx + 2 < list.size()) ? list.get(idx + 2) : null;
											if (nextNext == null || nextNext.isWeeklyOff() || nextNext.isOnLeave() || nextNext.getShift() == null || ctx.hasMinimumRest().test(next.getRosterDate(), shifts.get(ShiftType.EVENING), nextNext.getRosterDate(), nextNext.getShift())) {
												next.setShift(shifts.get(ShiftType.EVENING));
												next.setAssignmentReason("Evening shift (Preserves 12h Rest after Evening Duty)");
											}
										}
									}
								}
							}
						}
					}
				}
			}

			// Case 2: Fewer Weekly OFFs than targetOffs -> Assign weekly OFFs until targetOffs is met
			if (offList.size() < targetOffs) {
				int needed = targetOffs - offList.size();
				List<RosterAssignment> workingAssigns = list.stream().filter(a -> !a.isWeeklyOff() && !a.isOnLeave()).toList();

				List<RosterAssignment> sortedCandidates = new ArrayList<>(workingAssigns);
				sortedCandidates.sort(Comparator.comparing((RosterAssignment a) -> {
					if (a.isManualAssignment() || a.isOverridden()) return 500;
					if (holidayDates.contains(a.getRosterDate())) return 200;
					if (ctx.hasTargetOffShift().test(pref, a.getRosterDate())) return -60;
					if (ctx.hasTargetWorkShift().test(pref, a.getRosterDate())) return 100;
					int p = 50;
					if (!holidayDates.isEmpty()) {
						for (LocalDate hDate : holidayDates) {
							if (Math.abs(java.time.temporal.ChronoUnit.DAYS.between(hDate, a.getRosterDate())) == 1) {
								p -= 25; // BATCH 124: Prefer adjacent to Holiday for consecutive rest
								break;
							}
						}
					}
					if (scheduledOffs != null && scheduledOffs.contains(a.getRosterDate())) p -= 30;
					if (pref != null && pref.isDayPreferredOff(a.getRosterDate().getDayOfWeek())) p -= 45;
					boolean adjToOff = offList.stream().anyMatch(o -> Math.abs(java.time.temporal.ChronoUnit.DAYS.between(o.getRosterDate(), a.getRosterDate())) == 1);
					if (adjToOff) p -= 15;
					if (a.getRosterDate().getDayOfWeek() == DayOfWeek.SUNDAY) p -= 10;
					if (a.getRosterDate().getDayOfWeek() == DayOfWeek.SATURDAY) p -= 8;
					if (a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT) p += 40;
					return p;
				}));

				for (RosterAssignment cand : sortedCandidates) {
					if (offList.size() >= targetOffs) break;
					if (cand.isManualAssignment() || cand.isOverridden()) continue; // Never overwrite explicit manual assignments to OFF
					if (holidayDates.contains(cand.getRosterDate())) continue; // Holiday != Weekly Off
					LocalDate cDate = cand.getRosterDate();
					if (firstNightDate != null && !cDate.isAfter(firstNightDate)) continue; // BATCH 138: Weekly Off can NEVER precede a Night shift!
					boolean isWk = (cDate.getDayOfWeek() == DayOfWeek.SATURDAY || cDate.getDayOfWeek() == DayOfWeek.SUNDAY);
					long workingOnDay = assignments.stream()
							.filter(x -> x.getRosterDate().equals(cDate) && !x.isWeeklyOff() && !x.isOnLeave())
							.count();
					if (cand.getEmployee().isDevelopmentTeam() && !isWk) continue;
					int minStaffNeeded = isWk ? 3 : ((workingDays == 5) ? 5 : (employees.size() >= 7 ? 6 : 4));
					if (workingOnDay <= minStaffNeeded) {
						continue; // preserve required coverage on this date
					}
					ShiftType st = cand.getShift() != null ? cand.getShift().getShiftType() : ShiftType.OFF;
					if (st == ShiftType.NIGHT) continue;
					int minReq = (st == ShiftType.MORNING) ? ctx.requiredMorningMin().applyAsInt(cDate) :
					             (st == ShiftType.EVENING) ? ctx.requiredEveningMin().applyAsInt(cDate) : 0;
					long currentInShift = assignments.stream()
							.filter(x -> x.getRosterDate().equals(cDate) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == st)
							.count();
					if (currentInShift <= minReq) continue;

					cand.setWeeklyOff(true);
					cand.setOnLeave(false);
					cand.setShift(shifts.get(ShiftType.OFF));
					offList.add(cand);
				}
				if (offList.size() < targetOffs) {
					for (RosterAssignment cand : sortedCandidates) {
						if (offList.size() >= targetOffs) break;
						if (holidayDates.contains(cand.getRosterDate())) continue;
						if (cand.isWeeklyOff() || cand.isManualAssignment() || cand.isOverridden()) continue;
						LocalDate cDate = cand.getRosterDate();
						if (firstNightDate != null && !cDate.isAfter(firstNightDate)) continue; // BATCH 138: Weekly Off can NEVER precede a Night shift!
						boolean isWk = (cDate.getDayOfWeek() == DayOfWeek.SATURDAY || cDate.getDayOfWeek() == DayOfWeek.SUNDAY);
						long workingOnDay = assignments.stream()
								.filter(x -> x.getRosterDate().equals(cDate) && !x.isWeeklyOff() && !x.isOnLeave())
								.count();
						if (cand.getEmployee().isDevelopmentTeam() && !isWk) continue;
						int minStaffNeeded = isWk ? 3 : ((workingDays == 5) ? 5 : (employees.size() >= 7 ? 6 : 4));
						if (workingOnDay <= minStaffNeeded) continue;
						ShiftType st = cand.getShift() != null ? cand.getShift().getShiftType() : ShiftType.OFF;
						if (st == ShiftType.NIGHT) continue;
						int minReq = (st == ShiftType.MORNING) ? ctx.requiredMorningMin().applyAsInt(cDate) :
						             (st == ShiftType.EVENING) ? ctx.requiredEveningMin().applyAsInt(cDate) : 0;
						long currentInShift = assignments.stream()
								.filter(x -> x.getRosterDate().equals(cDate) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == st)
								.count();
						if (currentInShift <= minReq) continue;

						cand.setWeeklyOff(true);
						cand.setOnLeave(false);
						cand.setShift(shifts.get(ShiftType.OFF));
						offList.add(cand);
					}
				}
				if (offList.size() < targetOffs) {
					for (RosterAssignment cand : sortedCandidates) {
						if (offList.size() >= targetOffs) break;
						if (holidayDates.contains(cand.getRosterDate())) continue;
						if (cand.isWeeklyOff() || cand.isOnLeave() || cand.isManualAssignment() || cand.isOverridden()) continue;
						LocalDate cDate = cand.getRosterDate();
						if (firstNightDate != null && !cDate.isAfter(firstNightDate)) continue; // BATCH 138: Weekly Off can NEVER precede a Night shift!
						boolean isWk = (cDate.getDayOfWeek() == DayOfWeek.SATURDAY || cDate.getDayOfWeek() == DayOfWeek.SUNDAY);
						if (cand.getEmployee().isDevelopmentTeam() && !isWk) continue;
						ShiftType st = cand.getShift() != null ? cand.getShift().getShiftType() : ShiftType.OFF;
						if (st == ShiftType.NIGHT) continue;

						int absMinStaff = isWk ? 3 : 4;
						long workingOnDay = assignments.stream()
								.filter(x -> x.getRosterDate().equals(cDate) && !x.isWeeklyOff() && !x.isOnLeave())
								.count();
						if (workingOnDay <= absMinStaff) continue;

						long currentInShift = assignments.stream()
								.filter(x -> x.getRosterDate().equals(cDate) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == st)
								.count();
						if (st == ShiftType.MORNING && currentInShift <= 1) continue;
						if (st == ShiftType.EVENING && currentInShift <= 1) continue;

						cand.setWeeklyOff(true);
						cand.setOnLeave(false);
						cand.setShift(shifts.get(ShiftType.OFF));
						offList.add(cand);
					}
				}
			}

			// Case 3: In 5-day mode (targetOffs == 2), ensure the 2 Weekly Offs are clustered consecutively (diff == 1 or cyclic diff == 6)
			if (workingDays == 5) {
				List<RosterAssignment> currentOffs = list.stream().filter(RosterAssignment::isWeeklyOff).sorted(Comparator.comparing(RosterAssignment::getRosterDate)).toList();
				if (currentOffs.size() == 2) {
					RosterAssignment offA = currentOffs.get(0);
					RosterAssignment offB = currentOffs.get(1);
					LocalDate oA = offA.getRosterDate();
					LocalDate oB = offB.getRosterDate();
					long diff = Math.abs(java.time.temporal.ChronoUnit.DAYS.between(oA, oB));
					if (diff != 1 && diff != 6) {
						boolean clustered = false;
						List<LocalDate> adjToB = new ArrayList<>();
						if (!oB.minusDays(1).isBefore(cycle.getStartDate())) adjToB.add(oB.minusDays(1));
						if (!oB.plusDays(1).isAfter(cycle.getEndDate())) adjToB.add(oB.plusDays(1));
						if (oB.equals(cycle.getStartDate())) adjToB.add(cycle.getEndDate());
						if (oB.equals(cycle.getEndDate())) adjToB.add(cycle.getStartDate());

						for (LocalDate targetAdj : adjToB) {
							if (targetAdj.equals(oA) || targetAdj.equals(oB)) continue;
							if (firstNightDate != null && !targetAdj.isAfter(firstNightDate)) continue;
							if (holidayDates.contains(targetAdj)) continue;
							if (ctx.isApprovedLeave().test(emp.getId(), targetAdj)) continue;
							RosterAssignment targetAssign = list.stream().filter(a -> a.getRosterDate().equals(targetAdj)).findFirst().orElse(null);
							if (targetAssign == null || targetAssign.isWeeklyOff() || targetAssign.isOnLeave() || targetAssign.isManualAssignment() || targetAssign.isOverridden()) continue;
							if (offA.isManualAssignment() || offA.isOverridden()) continue;

							ShiftType currentShiftOnTarget = targetAssign.getShift() != null ? targetAssign.getShift().getShiftType() : ShiftType.GENERAL;
							if (currentShiftOnTarget == ShiftType.NIGHT) continue;

							long workingOnTarget = assignments.stream()
									.filter(a -> a.getRosterDate().equals(targetAdj) && !a.isWeeklyOff() && !a.isOnLeave())
									.count();
							int minRequiredOnTarget = (targetAdj.getDayOfWeek() == DayOfWeek.SATURDAY || targetAdj.getDayOfWeek() == DayOfWeek.SUNDAY)
									? 3 : ((employees.size() >= 7) ? 4 : 3);
							if (workingOnTarget <= minRequiredOnTarget) continue;

							ShiftType fillShift = currentShiftOnTarget;
							if (emp.getGender() == Gender.FEMALE && fillShift == ShiftType.EVENING) fillShift = ShiftType.MORNING;
							Shift fillShiftObj = shifts.get(fillShift);
							int oAIdx = list.indexOf(offA);
							RosterAssignment prevA = oAIdx > 0 ? list.get(oAIdx - 1) : null;
							RosterAssignment nextA = oAIdx < list.size() - 1 ? list.get(oAIdx + 1) : null;
							if (hasRestWithAdjacent(emp.getId(), oA, fillShiftObj, prevA, nextA)) {
								offA.setWeeklyOff(false);
								offA.setShift(fillShiftObj);
								targetAssign.setWeeklyOff(true);
								targetAssign.setShift(shifts.get(ShiftType.OFF));
								clustered = true;
								break;
							}
						}
						if (!clustered) {
							List<LocalDate> adjToA = new ArrayList<>();
							if (!oA.plusDays(1).isAfter(cycle.getEndDate())) adjToA.add(oA.plusDays(1));
							if (!oA.minusDays(1).isBefore(cycle.getStartDate())) adjToA.add(oA.minusDays(1));
							if (oA.equals(cycle.getStartDate())) adjToA.add(cycle.getEndDate());
							if (oA.equals(cycle.getEndDate())) adjToA.add(cycle.getStartDate());

							for (LocalDate targetAdj : adjToA) {
								if (targetAdj.equals(oA) || targetAdj.equals(oB)) continue;
								if (firstNightDate != null && !targetAdj.isAfter(firstNightDate)) continue;
								if (holidayDates.contains(targetAdj)) continue;
								if (ctx.isApprovedLeave().test(emp.getId(), targetAdj)) continue;
								RosterAssignment targetAssign = list.stream().filter(a -> a.getRosterDate().equals(targetAdj)).findFirst().orElse(null);
								if (targetAssign == null || targetAssign.isWeeklyOff() || targetAssign.isOnLeave() || targetAssign.isManualAssignment() || targetAssign.isOverridden()) continue;
								if (offB.isManualAssignment() || offB.isOverridden()) continue;

								ShiftType currentShiftOnTarget = targetAssign.getShift() != null ? targetAssign.getShift().getShiftType() : ShiftType.GENERAL;
								if (currentShiftOnTarget == ShiftType.NIGHT) continue;

								long workingOnTarget = assignments.stream()
										.filter(a -> a.getRosterDate().equals(targetAdj) && !a.isWeeklyOff() && !a.isOnLeave())
										.count();
								int minRequiredOnTarget = (targetAdj.getDayOfWeek() == DayOfWeek.SATURDAY || targetAdj.getDayOfWeek() == DayOfWeek.SUNDAY)
										? 3 : ((employees.size() >= 7) ? 4 : 3);
								if (workingOnTarget <= minRequiredOnTarget) continue;

								ShiftType fillShift = currentShiftOnTarget;
								if (emp.getGender() == Gender.FEMALE && fillShift == ShiftType.EVENING) fillShift = ShiftType.MORNING;
								Shift fillShiftObj = shifts.get(fillShift);
								int oBIdx = list.indexOf(offB);
								RosterAssignment prevB = oBIdx > 0 ? list.get(oBIdx - 1) : null;
								RosterAssignment nextB = oBIdx < list.size() - 1 ? list.get(oBIdx + 1) : null;
								if (hasRestWithAdjacent(emp.getId(), oB, fillShiftObj, prevB, nextB)) {
									offB.setWeeklyOff(false);
									offB.setShift(fillShiftObj);
									targetAssign.setWeeklyOff(true);
									targetAssign.setShift(shifts.get(ShiftType.OFF));
									break;
								}
							}
						}
					}
				}
			}
		}
	}

	void enforceAndRepairExactWeeklyOff(RosterCycle cycle, List<RosterAssignment> assignments,
			List<Employee> employees, Map<ShiftType, Shift> shifts, int maxNightsAllowed, Map<Long, Set<LocalDate>> weeklyOffs,
			Map<Long, ApplicablePreference> preferencesMap) {
		int wDays = cycle != null && cycle.getWorkingDays() != null ? cycle.getWorkingDays() : 6;
		enforceAndRepairExactWeeklyOff(cycle, assignments, employees, shifts, maxNightsAllowed, weeklyOffs, preferencesMap, wDays);
	}

	// -------------------------------------------------------------------------
	// BATCH 93: WORKFORCE ROSTER ALGORITHM HELPERS
	// -------------------------------------------------------------------------

	private boolean isDevelopmentTeam(Employee e) {
		return e != null && e.isDevelopmentTeam();
	}

	void repairRestIntervalViolations(List<RosterAssignment> assignments, List<Employee> employees,
			Map<ShiftType, Shift> shifts, Map<Long, ApplicablePreference> preferencesMap) {
		if (assignments == null || assignments.isEmpty()) return;

		LocalDate cycleStart = assignments.stream()
				.map(RosterAssignment::getRosterDate)
				.min(LocalDate::compareTo)
				.orElse(null);
		Map<Long, RosterAssignment> prevWorkedBeforeMap = new HashMap<>();
		if (cycleStart != null) {
			for (Employee emp : employees) {
				List<RosterAssignment> before = ctx.prevWorkedLookup().apply(emp.getId(), cycleStart);
				if (!before.isEmpty()) {
					prevWorkedBeforeMap.put(emp.getId(), before.get(0));
				}
			}
		}

		Map<Long, List<RosterAssignment>> empAssignments = assignments.stream()
				.collect(Collectors.groupingBy(a -> a.getEmployee().getId()));

		// Phase 1: Strict rest-safe repairs (both adjacent neighbors remain >= 12h rested)
		for (int pass = 0; pass < 5; pass++) {
			if (!runRestRepairPass(assignments, empAssignments, employees, shifts, preferencesMap, prevWorkedBeforeMap, false, false)) {
				break;
			}
		}

		// Phase 2: Bounded forward cascade if strict single-day swaps could not eliminate a multi-day chain violation
		int baselineViolations = countRestViolations(empAssignments, employees, prevWorkedBeforeMap);
		if (baselineViolations > 0) {
			Map<RosterAssignment, Shift> snapshotShifts = new java.util.IdentityHashMap<>();
			Map<RosterAssignment, String> snapshotReasons = new java.util.IdentityHashMap<>();
			for (RosterAssignment a : assignments) {
				snapshotShifts.put(a, a.getShift());
				snapshotReasons.put(a, a.getAssignmentReason());
			}

			for (int step = 0; step < 7 && countRestViolations(empAssignments, employees, prevWorkedBeforeMap) > 0; step++) {
				if (!runRestRepairPass(assignments, empAssignments, employees, shifts, preferencesMap, prevWorkedBeforeMap, true, true)) {
					break;
				}
				for (int pass = 0; pass < 4; pass++) {
					if (!runRestRepairPass(assignments, empAssignments, employees, shifts, preferencesMap, prevWorkedBeforeMap, false, false)) {
						break;
					}
				}
			}

			int finalViolations = countRestViolations(empAssignments, employees, prevWorkedBeforeMap);
			if (finalViolations >= baselineViolations) {
				for (RosterAssignment a : assignments) {
					a.setShift(snapshotShifts.get(a));
					a.setAssignmentReason(snapshotReasons.get(a));
				}
			}
		}
	}

	private int countRestViolations(Map<Long, List<RosterAssignment>> empAssignments, List<Employee> employees,
			Map<Long, RosterAssignment> prevWorkedBeforeMap) {
		int count = 0;
		for (Employee emp : employees) {
			List<RosterAssignment> list = empAssignments.getOrDefault(emp.getId(), Collections.emptyList()).stream()
					.sorted(Comparator.comparing(RosterAssignment::getRosterDate)).toList();
			RosterAssignment prevBeforeCycle = prevWorkedBeforeMap.get(emp.getId());
			for (int i = -1; i < list.size() - 1; i++) {
				RosterAssignment curr = (i >= 0) ? list.get(i) : prevBeforeCycle;
				RosterAssignment next = list.get(i + 1);
				if (isWorkingShiftAssignment(curr) && isWorkingShiftAssignment(next)
						&& !ctx.hasMinimumRest().test(curr.getRosterDate(), curr.getShift(), next.getRosterDate(), next.getShift())) {
					count++;
				}
			}
		}
		return count;
	}

	private boolean isWorkingShiftAssignment(RosterAssignment a) {
		return a != null && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() != ShiftType.OFF;
	}

	private LocalDate findEarliestNightDate(List<RosterAssignment> empList) {
		if (empList == null) return null;
		LocalDate earliest = null;
		for (RosterAssignment a : empList) {
			if (isWorkingShiftAssignment(a) && a.getShift().getShiftType() == ShiftType.NIGHT) {
				if (earliest == null || a.getRosterDate().isBefore(earliest)) {
					earliest = a.getRosterDate();
				}
			}
		}
		return earliest;
	}

	private boolean isPairedPartnerWorkingOnDate(Employee emp, LocalDate date, List<RosterAssignment> assignments) {
		if (emp == null || emp.getPairedEmployeeId() == null || date == null || assignments == null) {
			return false;
		}
		Long partnerId = emp.getPairedEmployeeId();
		return assignments.stream().anyMatch(a ->
				a.getRosterDate().equals(date)
						&& a.getEmployee() != null
						&& partnerId.equals(a.getEmployee().getId())
						&& !a.isWeeklyOff()
						&& !a.isOnLeave());
	}

	private boolean hasPreNightWeeklyOffViolation(List<RosterAssignment> empList, LocalDate candidateNightDate,
			RosterAssignment prevBeforeCycle, LocalDate cycleStart) {
		boolean workedSundayNightBefore = prevBeforeCycle != null
				&& prevBeforeCycle.getRosterDate() != null
				&& cycleStart != null
				&& prevBeforeCycle.getRosterDate().equals(cycleStart.minusDays(1))
				&& isWorkingShiftAssignment(prevBeforeCycle)
				&& prevBeforeCycle.getShift().getShiftType() == ShiftType.NIGHT;
		for (RosterAssignment a : empList) {
			if (a.isWeeklyOff() && a.getRosterDate().isBefore(candidateNightDate)) {
				if (workedSundayNightBefore && a.getRosterDate().equals(cycleStart)) {
					continue;
				}
				return true;
			}
		}
		return false;
	}

	private boolean runRestRepairPass(List<RosterAssignment> assignments, Map<Long, List<RosterAssignment>> empAssignments,
			List<Employee> employees, Map<ShiftType, Shift> shifts, Map<Long, ApplicablePreference> preferencesMap,
			Map<Long, RosterAssignment> prevWorkedBeforeMap, boolean allowDownstreamViolation, boolean stopAfterFirst) {
		boolean anyChanged = false;
		for (Employee emp : employees) {
			List<RosterAssignment> list = empAssignments.getOrDefault(emp.getId(), Collections.emptyList()).stream()
					.sorted(Comparator.comparing(RosterAssignment::getRosterDate)).toList();
			RosterAssignment prevBeforeCycle = prevWorkedBeforeMap.get(emp.getId());

			for (int i = -1; i < list.size() - 1; i++) {
				boolean currInCycle = (i >= 0);
				RosterAssignment curr = currInCycle ? list.get(i) : prevBeforeCycle;
				RosterAssignment next = list.get(i + 1);

				if (!isWorkingShiftAssignment(curr) || !isWorkingShiftAssignment(next)) {
					continue;
				}
				if (ctx.hasMinimumRest().test(curr.getRosterDate(), curr.getShift(), next.getRosterDate(), next.getShift())) {
					continue;
				}

				RosterAssignment nextNext = (i + 2 < list.size()) ? list.get(i + 2) : null;
				RosterAssignment prevCurr = !currInCycle ? null : (i > 0 ? list.get(i - 1) : prevBeforeCycle);

				boolean resolved = false;
				// Strategy 1: Preference-preserving swap of next / curr with another employee
				if (!next.isManualAssignment() && !next.isOverridden()) {
					resolved = trySwapRestViolatingAssignment(next, curr, nextNext, assignments, empAssignments,
							preferencesMap, prevWorkedBeforeMap, allowDownstreamViolation, false);
				}
				if (!resolved && !allowDownstreamViolation && currInCycle && !curr.isManualAssignment() && !curr.isOverridden()) {
					resolved = trySwapRestViolatingAssignment(curr, prevCurr, next, assignments, empAssignments,
							preferencesMap, prevWorkedBeforeMap, false, false);
				}
				// Strategy 2: Direct reassignment when current/next shift has surplus coverage (avoids displacing teammates)
				if (!resolved && !allowDownstreamViolation && currInCycle && !curr.isManualAssignment() && !curr.isOverridden()) {
					resolved = tryDirectRestReassignment(curr, prevCurr, next, assignments, shifts, preferencesMap,
							List.of(ShiftType.GENERAL, ShiftType.MORNING, ShiftType.EVENING), false);
				}
				if (!resolved && !next.isManualAssignment() && !next.isOverridden()) {
					resolved = tryDirectRestReassignment(next, curr, nextNext, assignments, shifts, preferencesMap,
							List.of(ShiftType.EVENING, ShiftType.GENERAL, ShiftType.MORNING), allowDownstreamViolation);
				}
				// Strategy 3: Donor-backed shift move when next's (or curr's) current shift is at minimum required coverage
				if (!resolved && !next.isManualAssignment() && !next.isOverridden()) {
					resolved = tryDonorBackedRestReassignment(next, curr, nextNext, assignments, empAssignments,
							shifts, preferencesMap, prevWorkedBeforeMap, allowDownstreamViolation);
				}
				if (!resolved && !allowDownstreamViolation && currInCycle && !curr.isManualAssignment() && !curr.isOverridden()) {
					resolved = tryDonorBackedRestReassignment(curr, prevCurr, next, assignments, empAssignments,
							shifts, preferencesMap, prevWorkedBeforeMap, false);
				}
				// Strategy 4: Fallback swap allowing preference override only if Strategies 1-3 cannot resolve the 12h rest conflict
				if (!resolved && !next.isManualAssignment() && !next.isOverridden()) {
					resolved = trySwapRestViolatingAssignment(next, curr, nextNext, assignments, empAssignments,
							preferencesMap, prevWorkedBeforeMap, allowDownstreamViolation, true);
				}
				if (!resolved && !allowDownstreamViolation && currInCycle && !curr.isManualAssignment() && !curr.isOverridden()) {
					resolved = trySwapRestViolatingAssignment(curr, prevCurr, next, assignments, empAssignments,
							preferencesMap, prevWorkedBeforeMap, false, true);
				}

				if (resolved) {
					anyChanged = true;
					if (stopAfterFirst) {
						return true;
					}
				}
			}
		}
		return anyChanged;
	}

	private boolean trySwapRestViolatingAssignment(RosterAssignment target, RosterAssignment tPrev, RosterAssignment tNext,
			List<RosterAssignment> assignments, Map<Long, List<RosterAssignment>> empAssignments,
			Map<Long, ApplicablePreference> preferencesMap, Map<Long, RosterAssignment> prevWorkedBeforeMap,
			boolean allowTargetNextViolation, boolean allowPreferenceOverride) {
		Employee emp = target.getEmployee();
		LocalDate targetDate = target.getRosterDate();
		ShiftType targetShiftType = target.getShift().getShiftType();
		ApplicablePreference empPref = preferencesMap.getOrDefault(emp.getId(), ApplicablePreference.none(emp.getId()));

		int prefPass = allowPreferenceOverride ? 1 : 0;
		{
		for (RosterAssignment other : assignments) {
			if (!other.getRosterDate().equals(targetDate) || other.getEmployee().getId().equals(emp.getId())) continue;
			if (!isWorkingShiftAssignment(other) || other.isManualAssignment() || other.isOverridden()) continue;

			ShiftType otherShiftType = other.getShift().getShiftType();
			if (otherShiftType == targetShiftType) continue;
			if (otherShiftType == ShiftType.NIGHT && (tNext == null || !tNext.isWeeklyOff())) continue;

			Employee otherEmp = other.getEmployee();
			ApplicablePreference otherPref = preferencesMap.getOrDefault(otherEmp.getId(), ApplicablePreference.none(otherEmp.getId()));
			if (prefPass == 0 && (preferredShiftSelectionTier(empPref, otherShiftType, targetDate) >= 3
					|| preferredShiftSelectionTier(otherPref, targetShiftType, targetDate) >= 3)) {
				continue;
			}
			if (!ctx.isEligible().test(emp, otherShiftType, empPref, targetDate)) continue;
			if (!ctx.isEligible().test(otherEmp, targetShiftType, otherPref, targetDate)) continue;
			if (emp.isDevelopmentTeam() && !ctx.isWeekend().test(targetDate) && otherShiftType != ShiftType.GENERAL) continue;
			if (otherEmp.isDevelopmentTeam() && !ctx.isWeekend().test(targetDate) && targetShiftType != ShiftType.GENERAL) continue;
			if (otherShiftType == ShiftType.EVENING
					&& !RosterScoringHelper.explicitlyPrefersShift(empPref, ShiftType.EVENING, targetDate)
					&& isPairedPartnerWorkingOnDate(emp, targetDate, assignments)) continue;
			if (targetShiftType == ShiftType.EVENING
					&& !RosterScoringHelper.explicitlyPrefersShift(otherPref, ShiftType.EVENING, targetDate)
					&& isPairedPartnerWorkingOnDate(otherEmp, targetDate, assignments)) continue;

			List<RosterAssignment> targetList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList()).stream()
					.sorted(Comparator.comparing(RosterAssignment::getRosterDate)).toList();
			List<RosterAssignment> otherList = empAssignments.getOrDefault(otherEmp.getId(), Collections.emptyList()).stream()
					.sorted(Comparator.comparing(RosterAssignment::getRosterDate)).toList();
			LocalDate cycleStart = assignments.stream().map(RosterAssignment::getRosterDate).min(LocalDate::compareTo).orElse(null);
			if (otherShiftType == ShiftType.NIGHT) {
				int empMaxN = emp.getMaxNightsPerWeek() != null ? emp.getMaxNightsPerWeek() : 2;
				long empExistingNights = targetList.stream()
						.filter(a -> !a.getRosterDate().equals(targetDate) && isWorkingShiftAssignment(a) && a.getShift().getShiftType() == ShiftType.NIGHT)
						.count();
				if (empExistingNights >= empMaxN) continue;
				if (hasPreNightWeeklyOffViolation(targetList, targetDate, prevWorkedBeforeMap.get(emp.getId()), cycleStart)) continue;
			}
			if (targetShiftType == ShiftType.NIGHT) {
				int otherMaxN = otherEmp.getMaxNightsPerWeek() != null ? otherEmp.getMaxNightsPerWeek() : 2;
				long otherExistingNights = otherList.stream()
						.filter(a -> !a.getRosterDate().equals(targetDate) && isWorkingShiftAssignment(a) && a.getShift().getShiftType() == ShiftType.NIGHT)
						.count();
				if (otherExistingNights >= otherMaxN) continue;
				if (hasPreNightWeeklyOffViolation(otherList, targetDate, prevWorkedBeforeMap.get(otherEmp.getId()), cycleStart)) continue;
			}

			Shift candidateForEmp = other.getShift();
			if (isWorkingShiftAssignment(tPrev) && !ctx.hasMinimumRest().test(tPrev.getRosterDate(), tPrev.getShift(), targetDate, candidateForEmp)) continue;
			if (!allowTargetNextViolation && isWorkingShiftAssignment(tNext)
					&& !ctx.hasMinimumRest().test(targetDate, candidateForEmp, tNext.getRosterDate(), tNext.getShift())) continue;

			int oIdx = otherList.indexOf(other);
			RosterAssignment oPrev = oIdx > 0 ? otherList.get(oIdx - 1) : prevWorkedBeforeMap.get(otherEmp.getId());
			RosterAssignment oNext = oIdx < otherList.size() - 1 ? otherList.get(oIdx + 1) : null;
			if (targetShiftType == ShiftType.NIGHT && (oNext == null || !oNext.isWeeklyOff())) continue;

			Shift candidateForOther = target.getShift();
			if (isWorkingShiftAssignment(oNext) && !ctx.hasMinimumRest().test(targetDate, candidateForOther, oNext.getRosterDate(), oNext.getShift())) continue;
			if (isWorkingShiftAssignment(oPrev) && !ctx.hasMinimumRest().test(oPrev.getRosterDate(), oPrev.getShift(), targetDate, candidateForOther)) {
				if (oIdx <= 0 || oPrev.isManualAssignment() || oPrev.isOverridden()
						|| !tryUnlockRestViaPrevDaySwap(oPrev, targetDate, candidateForOther, assignments, empAssignments, preferencesMap, cycleStart)) {
					continue;
				}
			}

			if (prefPass > 0) {
				log.warn("[CRITICAL CONFLICT EVAL] rule=PREFERRED_SHIFT_OVERRIDE date={} swap={}:{}<->{}:{} reason=rest_interval_repair",
						targetDate, emp.getEmployeeCode(), otherShiftType, otherEmp.getEmployeeCode(), targetShiftType);
			}
			target.setShift(candidateForEmp);
			other.setShift(candidateForOther);
			target.setAssignmentReason("Rest-interval optimized swap with " + otherEmp.getFirstName());
			other.setAssignmentReason("Rest-interval optimized swap with " + emp.getFirstName());
			return true;
		}
		}
		return false;
	}

	private boolean tryDirectRestReassignment(RosterAssignment target, RosterAssignment tPrev, RosterAssignment tNext,
			List<RosterAssignment> assignments, Map<ShiftType, Shift> shifts, Map<Long, ApplicablePreference> preferencesMap,
			List<ShiftType> candidateOrder, boolean allowTargetNextViolation) {
		Employee emp = target.getEmployee();
		LocalDate targetDate = target.getRosterDate();
		ShiftType targetSt = target.getShift().getShiftType();
		ApplicablePreference empPref = preferencesMap.getOrDefault(emp.getId(), ApplicablePreference.none(emp.getId()));
		if (targetSt == ShiftType.NIGHT || ctx.hasTargetWorkShift().test(empPref, targetDate)) return false;

		long workingOnDate = countWorkingOnDate(assignments, targetDate);
		int minReq = getMinRequiredForRepair(targetDate, targetSt, workingOnDate);
		long currentCount = countShiftOnDate(assignments, targetDate, targetSt);
		if (currentCount <= minReq) return false;

		List<ShiftType> orderedCandidates = prioritizePreferredWorkShifts(candidateOrder, empPref);
		for (ShiftType cand : orderedCandidates) {
			if (cand == targetSt) continue;
			if (!ctx.isEligible().test(emp, cand, empPref, targetDate)) continue;
			if (emp.isDevelopmentTeam() && !ctx.isWeekend().test(targetDate) && cand != ShiftType.GENERAL) continue;
			if (cand == ShiftType.EVENING
					&& !RosterScoringHelper.explicitlyPrefersShift(empPref, ShiftType.EVENING, targetDate)
					&& isPairedPartnerWorkingOnDate(emp, targetDate, assignments)) continue;
			Shift candShift = shifts.get(cand);
			int maxCand = getMaxCapacityForRepair(shifts, cand);
			if (countShiftOnDate(assignments, targetDate, cand) >= maxCand) continue;

			boolean okPrev = !isWorkingShiftAssignment(tPrev)
					|| ctx.hasMinimumRest().test(tPrev.getRosterDate(), tPrev.getShift(), targetDate, candShift);
			boolean okNext = allowTargetNextViolation || !isWorkingShiftAssignment(tNext)
					|| ctx.hasMinimumRest().test(targetDate, candShift, tNext.getRosterDate(), tNext.getShift());
			if (okPrev && okNext) {
				target.setShift(candShift);
				target.setAssignmentReason("Rest-interval direct reassignment");
				return true;
			}
		}
		return false;
	}

	int preferredShiftSelectionTier(ApplicablePreference pref, ShiftType targetType, LocalDate date) {
		if (pref == null) {
			return 2;
		}
		if (date != null) {
			ShiftType target = pref.getTargetShiftForDate(date);
			if (target != null) {
				return target == targetType ? 0 : 4;
			}
		}
		if (!pref.hasPreferredShifts()) {
			return 2;
		}
		return pref.isShiftPreferred(targetType) ? 1 : 3;
	}

	int rebalanceDonorTier(ApplicablePreference pref, ShiftType donorType, ShiftType targetType, LocalDate date) {
		int targetTier = preferredShiftSelectionTier(pref, targetType, date);
		if (targetTier <= 1) {
			boolean prefersDonor = pref != null && pref.isShiftPreferred(donorType);
			return prefersDonor ? 1 : 0;
		}
		if (targetTier == 2) {
			return 2;
		}
		return 3;
	}

	void verifyAndRepairMandatoryWeeklyOffs(RosterCycle cycle, List<RosterAssignment> assignments,
			List<Employee> employees, Map<ShiftType, Shift> shifts, int maxNightsAllowed,
			Map<Long, Set<LocalDate>> weeklyOffs, Map<Long, ApplicablePreference> preferencesMap,
			int workingDays, String contextLabel) {
		if (cycle == null || assignments == null || assignments.isEmpty() || employees == null || employees.isEmpty()) {
			return;
		}
		List<Employee> missing = findEmployeesViolatingRequiredWeeklyOffs(cycle, assignments, employees, workingDays);
		if (!missing.isEmpty()) {
			enforceAndRepairExactWeeklyOff(cycle, assignments, employees, shifts, maxNightsAllowed, weeklyOffs, preferencesMap, workingDays);
			missing = findEmployeesViolatingRequiredWeeklyOffs(cycle, assignments, employees, workingDays);
			if (!missing.isEmpty()) {
				for (Employee emp : missing) {
					long actualOffs = assignments.stream()
							.filter(a -> a.getEmployee() != null && a.getEmployee().getId().equals(emp.getId()) && a.isWeeklyOff())
							.count();
					log.warn("[CRITICAL CONFLICT EVAL] rule=MANDATORY_WEEKLY_OFF context={} emp={} actualOffs={} workingDays={} reason=could_not_satisfy_without_breaking_hard_constraint",
							contextLabel, emp.getEmployeeCode(), actualOffs, workingDays);
				}
			}
		}
	}

	List<Employee> findEmployeesViolatingRequiredWeeklyOffs(RosterCycle cycle, List<RosterAssignment> assignments,
			List<Employee> employees, int workingDays) {
		Map<Long, List<RosterAssignment>> byEmp = assignments.stream()
				.filter(a -> a.getEmployee() != null)
				.collect(Collectors.groupingBy(a -> a.getEmployee().getId()));
		List<Employee> violations = new ArrayList<>();
		for (Employee emp : employees) {
			if (!emp.isActive()) continue;
			List<RosterAssignment> list = byEmp.getOrDefault(emp.getId(), Collections.emptyList());
			if (list.isEmpty()) continue;
			long leaves = list.stream().filter(RosterAssignment::isOnLeave).count();
			if (leaves >= 7) continue;

			boolean worksSundayNightBefore = false;
			if (cycle.getStartDate() != null) {
				List<RosterAssignment> prevWorked = ctx.prevWorkedLookup().apply(emp.getId(), cycle.getStartDate());
				if (!prevWorked.isEmpty() && prevWorked.get(0).getRosterDate() != null
						&& prevWorked.get(0).getRosterDate().equals(cycle.getStartDate().minusDays(1))
						&& prevWorked.get(0).getShift() != null
						&& prevWorked.get(0).getShift().getShiftType() == ShiftType.NIGHT) {
					worksSundayNightBefore = true;
				}
			}
			boolean worksSundayNight = cycle.getEndDate() != null && list.stream()
					.anyMatch(a -> a.getRosterDate().equals(cycle.getEndDate()) && !a.isWeeklyOff() && !a.isOnLeave()
							&& a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT);
			boolean worksSaturdayNight = cycle.getEndDate() != null && list.stream()
					.anyMatch(a -> a.getRosterDate().equals(cycle.getEndDate().minusDays(1)) && !a.isWeeklyOff() && !a.isOnLeave()
							&& a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT);

			int targetOffs = (workingDays == 6) ? 1 : 2;
			if (workingDays == 6) {
				targetOffs = worksSundayNight ? (worksSundayNightBefore ? 1 : 0) : 1;
			} else if (workingDays == 5) {
				if (worksSaturdayNight && !worksSundayNight) {
					targetOffs = worksSundayNightBefore ? 2 : 1;
				} else if (worksSundayNight) {
					targetOffs = worksSundayNightBefore ? 1 : 0;
				}
			}
			long actualOffs = list.stream().filter(RosterAssignment::isWeeklyOff).count();
			long pinnedOffs = list.stream()
					.filter(a -> a.isWeeklyOff() && ctx.isPinnedSlot().test(emp.getId(), a.getRosterDate()))
					.count();
			if (actualOffs < targetOffs || (actualOffs > targetOffs && actualOffs > pinnedOffs)) {
				violations.add(emp);
			}
		}
		return violations;
	}

	List<ShiftType> prioritizePreferredWorkShifts(List<ShiftType> fallbackOrder, ApplicablePreference pref) {
		List<ShiftType> ordered = new ArrayList<>();
		if (pref != null && pref.hasPreferredShifts()) {
			List<ShiftType> prefOrder = (pref.preferredShiftOrder() != null && !pref.preferredShiftOrder().isEmpty())
					? pref.preferredShiftOrder()
					: new ArrayList<>(pref.preferredShifts());
			for (ShiftType st : prefOrder) {
				if (st != ShiftType.OFF && st != ShiftType.NIGHT && !ordered.contains(st)) {
					ordered.add(st);
				}
			}
		}
		for (ShiftType st : fallbackOrder) {
			if (!ordered.contains(st)) {
				ordered.add(st);
			}
		}
		return ordered;
	}

	private boolean tryDonorBackedRestReassignment(RosterAssignment target, RosterAssignment tPrev, RosterAssignment tNext,
			List<RosterAssignment> assignments, Map<Long, List<RosterAssignment>> empAssignments,
			Map<ShiftType, Shift> shifts, Map<Long, ApplicablePreference> preferencesMap,
			Map<Long, RosterAssignment> prevWorkedBeforeMap, boolean allowTargetNextViolation) {
		Employee emp = target.getEmployee();
		LocalDate targetDate = target.getRosterDate();
		ShiftType targetSt = target.getShift().getShiftType();
		ApplicablePreference empPref = preferencesMap.getOrDefault(emp.getId(), ApplicablePreference.none(emp.getId()));
		if (targetSt == ShiftType.NIGHT || ctx.hasTargetWorkShift().test(empPref, targetDate)) return false;

		long workingOnDate = countWorkingOnDate(assignments, targetDate);
		List<ShiftType> orderedCandidates = prioritizePreferredWorkShifts(List.of(ShiftType.EVENING, ShiftType.GENERAL, ShiftType.MORNING), empPref);
		for (ShiftType cand : orderedCandidates) {
			if (cand == targetSt) continue;
			if (!ctx.isEligible().test(emp, cand, empPref, targetDate)) continue;
			if (emp.isDevelopmentTeam() && !ctx.isWeekend().test(targetDate) && cand != ShiftType.GENERAL) continue;
			if (cand == ShiftType.EVENING
					&& !RosterScoringHelper.explicitlyPrefersShift(empPref, ShiftType.EVENING, targetDate)
					&& isPairedPartnerWorkingOnDate(emp, targetDate, assignments)) continue;
			Shift candShift = shifts.get(cand);
			if (countShiftOnDate(assignments, targetDate, cand) >= getMaxCapacityForRepair(shifts, cand)) continue;
			if (isWorkingShiftAssignment(tPrev) && !ctx.hasMinimumRest().test(tPrev.getRosterDate(), tPrev.getShift(), targetDate, candShift)) continue;
			if (!allowTargetNextViolation && isWorkingShiftAssignment(tNext)
					&& !ctx.hasMinimumRest().test(targetDate, candShift, tNext.getRosterDate(), tNext.getShift())) continue;

			// Find a donor on another surplus shift who can safely take targetSt to preserve coverage
			for (int prefPass = 0; prefPass < 2; prefPass++) {
			for (RosterAssignment donor : assignments) {
				if (!donor.getRosterDate().equals(targetDate) || donor.getEmployee().getId().equals(emp.getId())) continue;
				if (!isWorkingShiftAssignment(donor) || donor.isManualAssignment() || donor.isOverridden()) continue;

				ShiftType donorSt = donor.getShift().getShiftType();
				if (donorSt == ShiftType.NIGHT || donorSt == targetSt || donorSt == cand) continue;
				long donorCount = countShiftOnDate(assignments, targetDate, donorSt);
				if (donorCount <= getMinRequiredForRepair(targetDate, donorSt, workingOnDate)) continue;

				Employee donorEmp = donor.getEmployee();
				ApplicablePreference donorPref = preferencesMap.getOrDefault(donorEmp.getId(), ApplicablePreference.none(donorEmp.getId()));
				if (prefPass == 0 && preferredShiftSelectionTier(donorPref, targetSt, targetDate) >= 3) continue;
				if (ctx.hasTargetWorkShift().test(donorPref, targetDate) || !ctx.isEligible().test(donorEmp, targetSt, donorPref, targetDate)) continue;
				if (donorEmp.isDevelopmentTeam() && !ctx.isWeekend().test(targetDate) && targetSt != ShiftType.GENERAL) continue;
				if (targetSt == ShiftType.EVENING
						&& !RosterScoringHelper.explicitlyPrefersShift(donorPref, ShiftType.EVENING, targetDate)
						&& isPairedPartnerWorkingOnDate(donorEmp, targetDate, assignments)) continue;

				List<RosterAssignment> donorList = empAssignments.getOrDefault(donorEmp.getId(), Collections.emptyList()).stream()
						.sorted(Comparator.comparing(RosterAssignment::getRosterDate)).toList();
				int dIdx = donorList.indexOf(donor);
				RosterAssignment dPrev = dIdx > 0 ? donorList.get(dIdx - 1) : prevWorkedBeforeMap.get(donorEmp.getId());
				RosterAssignment dNext = dIdx < donorList.size() - 1 ? donorList.get(dIdx + 1) : null;
				Shift fillShift = shifts.get(targetSt);
				if (isWorkingShiftAssignment(dPrev) && !ctx.hasMinimumRest().test(dPrev.getRosterDate(), dPrev.getShift(), targetDate, fillShift)) continue;
				if (isWorkingShiftAssignment(dNext) && !ctx.hasMinimumRest().test(targetDate, fillShift, dNext.getRosterDate(), dNext.getShift())) continue;

				if (prefPass > 0) {
					log.warn("[CRITICAL CONFLICT EVAL] rule=PREFERRED_SHIFT_OVERRIDE date={} emp={} from={} to={} reason=rest_interval_donor_backed_repair",
							targetDate, donorEmp.getEmployeeCode(), donorSt, targetSt);
				}
				target.setShift(candShift);
				donor.setShift(fillShift);
				target.setAssignmentReason("Rest-interval donor-backed reassignment");
				donor.setAssignmentReason("Rest-interval donor-backed coverage fill for " + emp.getFirstName());
				return true;
			}
			}
		}
		return false;
	}

	private long countWorkingOnDate(List<RosterAssignment> assignments, LocalDate date) {
		return assignments.stream().filter(a -> a.getRosterDate().equals(date) && !a.isWeeklyOff() && !a.isOnLeave()).count();
	}

	private long countShiftOnDate(List<RosterAssignment> assignments, LocalDate date, ShiftType st) {
		return assignments.stream().filter(a -> a.getRosterDate().equals(date) && isWorkingShiftAssignment(a)
				&& a.getShift().getShiftType() == st).count();
	}

	private int getMinRequiredForRepair(LocalDate date, ShiftType st, long workingCount) {
		if (st == ShiftType.MORNING) {
			return (ctx.isWeekend().test(date) || workingCount <= 5) ? 1 : ctx.requiredMorningMin().applyAsInt(date);
		}
		if (st == ShiftType.EVENING) {
			return 1;
		}
		if (st == ShiftType.NIGHT) {
			return (ctx.isWeekend().test(date) && workingCount <= 3) ? 0 : 1;
		}
		return (ctx.isWeekend().test(date) || workingCount <= 3) ? 0 : 1;
	}

	private int getMaxCapacityForRepair(Map<ShiftType, Shift> shifts, ShiftType cand) {
		if (cand == ShiftType.GENERAL) return 10;
		return shifts.containsKey(cand) ? Math.max(2, shifts.get(cand).getCapacity()) : 2;
	}

	boolean canSwapShiftsSafely(RosterAssignment a1, ShiftType newShift1, RosterAssignment a2, ShiftType newShift2, List<RosterAssignment> list1, List<RosterAssignment> list2, Map<ShiftType, Shift> shifts) {
		LocalDate d = a1.getRosterDate();
		Shift s1 = shifts.get(newShift1);
		Shift s2 = shifts.get(newShift2);

		RosterAssignment prev1 = list1.stream().filter(a -> a.getRosterDate().equals(d.minusDays(1)) && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null).findFirst().orElse(null);
		RosterAssignment next1 = list1.stream().filter(a -> a.getRosterDate().equals(d.plusDays(1)) && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null).findFirst().orElse(null);
		if (!hasRestWithAdjacent(a1.getEmployee().getId(), d, s1, prev1, next1)) return false;

		RosterAssignment prev2 = list2.stream().filter(a -> a.getRosterDate().equals(d.minusDays(1)) && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null).findFirst().orElse(null);
		RosterAssignment next2 = list2.stream().filter(a -> a.getRosterDate().equals(d.plusDays(1)) && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null).findFirst().orElse(null);
		if (!hasRestWithAdjacent(a2.getEmployee().getId(), d, s2, prev2, next2)) return false;

		return true;
	}

	void balanceMaleEveningAssignments(List<RosterAssignment> assignments, List<Employee> employees, Map<ShiftType, Shift> shifts, Map<Long, ApplicablePreference> preferencesMap) {
		Map<Long, List<RosterAssignment>> empAssignments = assignments.stream()
				.collect(Collectors.groupingBy(a -> a.getEmployee().getId()));
		List<Employee> males = employees.stream().filter(e -> e.getGender() == Gender.MALE && e.isActive()).toList();
		for (Employee male : males) {
			ApplicablePreference malePref = preferencesMap != null ? preferencesMap.get(male.getId()) : null;
			boolean malePrefersEvening = malePref != null && malePref.isShiftPreferred(ShiftType.EVENING);
			int maxAllowed = malePrefersEvening ? 4 : 3;
			List<RosterAssignment> maleList = empAssignments.getOrDefault(male.getId(), Collections.emptyList());
			List<RosterAssignment> evenings = maleList.stream().filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING).toList();
			if (evenings.size() > maxAllowed) {
				for (RosterAssignment eveningToMove : evenings) {
					if (eveningToMove.isManualAssignment() || eveningToMove.isOverridden()) continue;
					long currentEve = maleList.stream().filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING).count();
					if (currentEve <= maxAllowed) break;
					LocalDate d = eveningToMove.getRosterDate();
					if (malePref != null && (malePref.hasDateSpecificShift(d) || malePref.hasTargetShiftForDate(d))) continue;
					List<Employee> orderedRecipients = new ArrayList<>(males);
					orderedRecipients.sort((m1, m2) -> {
						ApplicablePreference p1 = preferencesMap != null ? preferencesMap.get(m1.getId()) : null;
						ApplicablePreference p2 = preferencesMap != null ? preferencesMap.get(m2.getId()) : null;
						boolean e1 = RosterScoringHelper.explicitlyPrefersShift(p1, ShiftType.EVENING, d);
						boolean e2 = RosterScoringHelper.explicitlyPrefersShift(p2, ShiftType.EVENING, d);
						int cmp = Boolean.compare(!e1, !e2);
						if (cmp != 0) return cmp;
						long c1 = empAssignments.getOrDefault(m1.getId(), Collections.emptyList()).stream()
								.filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING).count();
						long c2 = empAssignments.getOrDefault(m2.getId(), Collections.emptyList()).stream()
								.filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING).count();
						return Long.compare(c1, c2);
					});
					for (Employee otherMale : orderedRecipients) {
						if (otherMale.getId().equals(male.getId())) continue;
						if (otherMale.isDevelopmentTeam()) continue; // Dev team schedule takes precedence
						ApplicablePreference otherPref = preferencesMap != null ? preferencesMap.get(otherMale.getId()) : null;
						boolean otherPrefersEvening = RosterScoringHelper.explicitlyPrefersShift(otherPref, ShiftType.EVENING, d);
						if (otherMale.getPairedEmployeeId() != null && !otherPrefersEvening) {
							boolean partnerWorkingToday = assignments.stream().anyMatch(a -> a.getRosterDate().equals(d) && a.getEmployee().getId().equals(otherMale.getPairedEmployeeId()) && !a.isWeeklyOff() && !a.isOnLeave());
							if (partnerWorkingToday) continue;
						}
						if (otherPref != null && (otherPref.hasDateSpecificShift(d) || otherPref.hasTargetShiftForDate(d))) continue;
						if (otherPref != null && otherPref.hasPreferredShifts() && !otherPref.isShiftPreferred(ShiftType.EVENING)) continue;
						if (!ctx.isEligible().test(otherMale, ShiftType.EVENING, otherPref, d)) continue;
						List<RosterAssignment> otherList = empAssignments.getOrDefault(otherMale.getId(), Collections.emptyList());
						long otherEveCount = otherList.stream().filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING).count();
						int otherMaxAccept = otherPrefersEvening ? 3 : 2;
						if (otherEveCount <= otherMaxAccept) {
							RosterAssignment otherAssignOnDate = otherList.stream().filter(a -> a.getRosterDate().equals(d) && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && (a.getShift().getShiftType() == ShiftType.GENERAL || a.getShift().getShiftType() == ShiftType.MORNING)).findFirst().orElse(null);
							if (otherAssignOnDate != null) {
								if (otherAssignOnDate.isManualAssignment() || otherAssignOnDate.isOverridden()) continue;
								ShiftType otherShiftType = otherAssignOnDate.getShift().getShiftType();
								if (!ctx.isEligible().test(male, otherShiftType, malePref, d)) continue;
								boolean maleWouldFragment = maleList.stream().anyMatch(a -> !a.equals(eveningToMove) && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == otherShiftType);
								boolean otherWouldFragment = otherList.stream().anyMatch(a -> !a.equals(otherAssignOnDate) && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING);
								if ((maleWouldFragment || otherWouldFragment) && !otherPrefersEvening && otherEveCount > 1 && malePrefersEvening) continue;

								if (canSwapShiftsSafely(eveningToMove, otherShiftType, otherAssignOnDate, ShiftType.EVENING, maleList, otherList, shifts)) {
									eveningToMove.setShift(shifts.get(otherShiftType));
									otherAssignOnDate.setShift(shifts.get(ShiftType.EVENING));
									break;
								}
							}
						}
					}
				}
			}
		}
	}
}
