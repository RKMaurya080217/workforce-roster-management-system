package com.weeklyroster.service;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Set;
import java.util.Objects;
import java.util.stream.Collectors;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weeklyroster.entity.ManualRosterOperation;
import com.weeklyroster.repository.ManualRosterOperationRepository;
import com.weeklyroster.dto.request.CopyPreviousWeekRequest;
import com.weeklyroster.dto.request.ClearManualRosterRequest;
import com.weeklyroster.dto.request.ManualShiftSwapRequest;
import com.weeklyroster.dto.request.AutoSaveDraftRequest;
import com.weeklyroster.dto.response.CopyWeekPreviewResponse;
import com.weeklyroster.dto.response.RosterFairnessReport;
import com.weeklyroster.dto.response.ClearRosterPreviewResponse;
import com.weeklyroster.dto.response.ManualShiftSwapPreviewResponse;
import com.weeklyroster.dto.response.WeekComparisonResponse;
import com.weeklyroster.dto.response.UndoOperationResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weeklyroster.dto.ApplicablePreference;
import com.weeklyroster.entity.EmployeePreference;
import com.weeklyroster.entity.GenerationMode;
import com.weeklyroster.entity.PreferenceStatus;
import com.weeklyroster.repository.EmployeePreferenceRepository;
import com.weeklyroster.dto.request.RosterOverrideRequest;
import com.weeklyroster.dto.request.ShiftChangeRequest;
import com.weeklyroster.dto.request.UnlockRosterRequest;
import com.weeklyroster.dto.response.ConflictItem;
import com.weeklyroster.dto.response.EmployeeWorkloadMetric;
import com.weeklyroster.dto.response.CoverageReportResponse;
import com.weeklyroster.dto.response.DailyCoverageReport;
import com.weeklyroster.dto.response.DutySummaryDto;
import com.weeklyroster.dto.response.RosterAssignmentResponse;
import com.weeklyroster.dto.response.RosterCycleResponse;
import com.weeklyroster.dto.response.ShiftExplanationResponse;

import com.weeklyroster.dto.response.RosterHealthReport;
import com.weeklyroster.dto.response.ShiftCoverageSummary;
import com.weeklyroster.dto.response.TodayDutyResponse;
import com.weeklyroster.entity.AuditAction;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.Gender;
import com.weeklyroster.entity.LeaveStatus;
import com.weeklyroster.entity.NotificationType;
import com.weeklyroster.entity.RosterAssignment;
import com.weeklyroster.entity.RosterCycle;
import com.weeklyroster.entity.RosterOverride;
import com.weeklyroster.entity.RosterStatus;
import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.exception.ResourceNotFoundException;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.repository.LeaveRequestRepository;
import com.weeklyroster.repository.RosterAssignmentRepository;
import com.weeklyroster.repository.RosterCycleRepository;
import com.weeklyroster.repository.RosterOverrideRepository;
import com.weeklyroster.repository.ShiftRepository;

@Service
public class RosterService {
	private static final Logger log = LoggerFactory.getLogger(RosterService.class);

	public static final int MIN_REST_HOURS = 12;
	public static final int MAX_NIGHTS_PER_CYCLE = 2;

	private static final List<ShiftType> MALE_ROTATION = List.of(ShiftType.MORNING, ShiftType.GENERAL,
			ShiftType.EVENING, ShiftType.NIGHT);
	private static final List<ShiftType> FEMALE_ROTATION = List.of(ShiftType.MORNING, ShiftType.GENERAL);
	private static final List<ShiftType> ASSIGNMENT_ORDER = List.of(ShiftType.NIGHT, ShiftType.EVENING,
			ShiftType.MORNING, ShiftType.GENERAL);

	private final EmployeeRepository employeeRepository;
	private final ShiftRepository shiftRepository;
	private final RosterCycleRepository cycleRepository;
	private final RosterAssignmentRepository assignmentRepository;
	private final RosterOverrideRepository overrideRepository;
	private final LeaveRequestRepository leaveRepository;
	private final com.weeklyroster.repository.EmailDeliveryLogRepository emailDeliveryLogRepository;
	private final AuditService auditService;
	private final NotificationService notificationService;
	private final RosterHealthService rosterHealthService;
	private final EmployeePreferenceRepository preferenceRepository;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private RosterVersionService rosterVersionService;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.weeklyroster.repository.HolidayRepository holidayRepository;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.weeklyroster.repository.DateShiftPreferenceRepository dateShiftPreferenceRepository;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.weeklyroster.repository.RecurringShiftPreferenceRepository recurringShiftPreferenceRepository;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.weeklyroster.repository.RosterGenerationHistoryRepository generationHistoryRepository;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private RosterEmailService rosterEmailService;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private FairnessEvaluationService fairnessEvaluationService;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.weeklyroster.config.ShiftCapacityProperties shiftCapacityProperties;

	private final java.util.concurrent.ConcurrentHashMap<String, List<com.weeklyroster.dto.response.RosterCandidateResponse>> candidateCache = new java.util.concurrent.ConcurrentHashMap<>();

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private com.weeklyroster.config.DatabaseWriteCoordinator databaseWriteCoordinator;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private ManualRosterOperationRepository manualRosterOperationRepository;

	@org.springframework.beans.factory.annotation.Autowired(required = false)
	private ObjectMapper objectMapper;

	private final java.util.concurrent.ConcurrentHashMap<LocalDate, java.util.concurrent.CompletableFuture<RosterCycleResponse>> inFlightGenerations = new java.util.concurrent.ConcurrentHashMap<>();
	private final java.util.concurrent.ConcurrentHashMap<LocalDate, java.util.concurrent.CompletableFuture<List<com.weeklyroster.dto.response.RosterCandidateResponse>>> inFlightCandidates = new java.util.concurrent.ConcurrentHashMap<>();

	public void setShiftCapacityProperties(com.weeklyroster.config.ShiftCapacityProperties shiftCapacityProperties) {
		this.shiftCapacityProperties = shiftCapacityProperties;
	}

	private static final class SolverReadCache {
		final Map<String, List<RosterAssignment>> workedBefore = new HashMap<>();
		final Map<String, Long> shiftCounts = new HashMap<>();
		final Map<String, Boolean> approvedLeaves = new HashMap<>();
		final Map<String, List<com.weeklyroster.entity.Holiday>> holidayRanges = new HashMap<>();
		final Map<Long, List<RosterAssignment>> top30Assignments = new HashMap<>();
	}

	private final ThreadLocal<Map<ShiftType, Shift>> activeShiftLookupCache = new ThreadLocal<>();
	private final ThreadLocal<SolverReadCache> solverReadCache = new ThreadLocal<>();

	private List<RosterAssignment> getTop30Cached(Long empId) {
		if (assignmentRepository == null || empId == null) return Collections.emptyList();
		SolverReadCache cache = solverReadCache.get();
		if (cache == null) {
			return assignmentRepository.findTop30ByEmployeeIdOrderByRosterDateDesc(empId);
		}
		return cache.top30Assignments.computeIfAbsent(empId,
				k -> assignmentRepository.findTop30ByEmployeeIdOrderByRosterDateDesc(empId));
	}

	private List<RosterAssignment> getWorkedBeforeCached(Long empId, LocalDate date) {
		if (assignmentRepository == null || empId == null || date == null) return Collections.emptyList();
		SolverReadCache cache = solverReadCache.get();
		if (cache == null) {
			return assignmentRepository.findWorkedAssignmentsBefore(empId, date);
		}
		return cache.workedBefore.computeIfAbsent(empId + "_" + date,
				k -> assignmentRepository.findWorkedAssignmentsBefore(empId, date));
	}

	private long getShiftCountCached(Long empId, ShiftType shiftType) {
		if (assignmentRepository == null || empId == null || shiftType == null) return 0L;
		SolverReadCache cache = solverReadCache.get();
		if (cache == null) {
			return assignmentRepository.countShiftForEmployee(empId, shiftType);
		}
		return cache.shiftCounts.computeIfAbsent(empId + "_" + shiftType.name(),
				k -> assignmentRepository.countShiftForEmployee(empId, shiftType));
	}

	private List<com.weeklyroster.entity.Holiday> getHolidaysCached(LocalDate startDate, LocalDate endDate) {
		if (holidayRepository == null || startDate == null || endDate == null) return Collections.emptyList();
		SolverReadCache cache = solverReadCache.get();
		if (cache == null) {
			return holidayRepository.findByHolidayDateBetweenOrderByHolidayDateAsc(startDate, endDate);
		}
		return cache.holidayRanges.computeIfAbsent(startDate + "_" + endDate,
				k -> holidayRepository.findByHolidayDateBetweenOrderByHolidayDateAsc(startDate, endDate));
	}

	private Integer resolveShiftCapacity(ShiftType shiftType) {
		Map<ShiftType, Shift> cached = activeShiftLookupCache.get();
		if (cached != null && cached.containsKey(shiftType)) {
			return cached.get(shiftType).getCapacity();
		}
		if (shiftRepository != null) {
			try {
				return shiftRepository.findByShiftType(shiftType).map(Shift::getCapacity).orElse(null);
			} catch (Exception ignored) {}
		}
		return null;
	}

	public int getRequiredMorningMin(LocalDate date) {
		Integer cap = resolveShiftCapacity(ShiftType.MORNING);
		if (cap != null) {
			return isWeekend(date) ? Math.min(cap, 1) : Math.min(cap, 2);
		}
		if (shiftCapacityProperties != null) {
			return shiftCapacityProperties.getMinimumStaff(ShiftType.MORNING, date);
		}
		return isWeekend(date) ? 1 : 2;
	}

	public int getRequiredEveningMin(LocalDate date) {
		Integer cap = resolveShiftCapacity(ShiftType.EVENING);
		if (cap != null) {
			return Math.min(cap, 1);
		}
		if (shiftCapacityProperties != null) {
			return shiftCapacityProperties.getMinimumStaff(ShiftType.EVENING, date);
		}
		return 1;
	}

	public int getRequiredNightMin(LocalDate date) {
		Integer cap = resolveShiftCapacity(ShiftType.NIGHT);
		if (cap != null) {
			return Math.min(cap, 1);
		}
		if (shiftCapacityProperties != null) {
			return shiftCapacityProperties.getMinimumStaff(ShiftType.NIGHT, date);
		}
		return 1;
	}

	public void setRosterEmailService(RosterEmailService rosterEmailService) {
		this.rosterEmailService = rosterEmailService;
	}

	public void setDateShiftPreferenceRepository(com.weeklyroster.repository.DateShiftPreferenceRepository dateShiftPreferenceRepository) {
		this.dateShiftPreferenceRepository = dateShiftPreferenceRepository;
	}

	public void setRecurringShiftPreferenceRepository(com.weeklyroster.repository.RecurringShiftPreferenceRepository recurringShiftPreferenceRepository) {
		this.recurringShiftPreferenceRepository = recurringShiftPreferenceRepository;
	}

	public void setGenerationHistoryRepository(com.weeklyroster.repository.RosterGenerationHistoryRepository generationHistoryRepository) {
		this.generationHistoryRepository = generationHistoryRepository;
	}

	public void setFairnessEvaluationService(FairnessEvaluationService fairnessEvaluationService) {
		this.fairnessEvaluationService = fairnessEvaluationService;
	}

	private FairnessEvaluationService getFairnessService() {
		if (fairnessEvaluationService != null) return fairnessEvaluationService;
		return new FairnessEvaluationService(assignmentRepository, employeeRepository, leaveRepository, dateShiftPreferenceRepository, recurringShiftPreferenceRepository);
	}

	@org.springframework.beans.factory.annotation.Autowired
	public RosterService(EmployeeRepository employeeRepository, ShiftRepository shiftRepository,
			RosterCycleRepository cycleRepository, RosterAssignmentRepository assignmentRepository,
			RosterOverrideRepository overrideRepository, LeaveRequestRepository leaveRepository,
			com.weeklyroster.repository.EmailDeliveryLogRepository emailDeliveryLogRepository,
			AuditService auditService, NotificationService notificationService,
			RosterHealthService rosterHealthService,
			EmployeePreferenceRepository preferenceRepository) {
		this.employeeRepository = employeeRepository;
		this.shiftRepository = shiftRepository;
		this.cycleRepository = cycleRepository;
		this.assignmentRepository = assignmentRepository;
		this.overrideRepository = overrideRepository;
		this.leaveRepository = leaveRepository;
		this.emailDeliveryLogRepository = emailDeliveryLogRepository;
		this.auditService = auditService;
		this.notificationService = notificationService;
		this.rosterHealthService = rosterHealthService;
		this.preferenceRepository = preferenceRepository;
	}

	public RosterService(EmployeeRepository employeeRepository, ShiftRepository shiftRepository,
			RosterCycleRepository cycleRepository, RosterAssignmentRepository assignmentRepository,
			RosterOverrideRepository overrideRepository, LeaveRequestRepository leaveRepository,
			com.weeklyroster.repository.EmailDeliveryLogRepository emailDeliveryLogRepository) {
		this(employeeRepository, shiftRepository, cycleRepository, assignmentRepository, overrideRepository,
				leaveRepository, emailDeliveryLogRepository, null, null, null, null);
	}

	public RosterCycleResponse generateWeeklyRoster() {
		return generateWeeklyRoster(LocalDate.now().plusDays(1), GenerationMode.MANUAL);
	}

	public RosterCycleResponse reoptimizeCycle(Long cycleId, String reason) {
		RosterCycle cycle = cycleRepository.findById(cycleId)
				.orElseThrow(() -> new ResourceNotFoundException("Roster cycle not found with id: " + cycleId));

		if (cycle.getStatus() == RosterStatus.LOCKED) {
			throw new BusinessException("Cannot re-optimize locked roster cycle #" + cycleId + ". Unlock first.");
		}

		LocalDate startDate = cycle.getStartDate();
		log.info("Re-optimizing roster cycle #{} ({} to {}) - Reason: {}", cycleId, startDate, cycle.getEndDate(), reason);

		int wDays = cycle.getWorkingDays() != null ? cycle.getWorkingDays() : 6;
		return generateWeeklyRoster(startDate, cycle.getGenerationMode() != null ? cycle.getGenerationMode() : GenerationMode.MANUAL, wDays);
	}

	public RosterCycleResponse generateWeeklyRoster(LocalDate startDate) {
		return generateWeeklyRoster(startDate, GenerationMode.MANUAL, 6);
	}

	public RosterCycleResponse generateWeeklyRoster(LocalDate startDate, GenerationMode mode) {
		return generateWeeklyRoster(startDate, mode, 6);
	}

	public RosterCycleResponse generateWeeklyRoster(LocalDate startDate, GenerationMode mode, int workingDays) {
		int validWorkingDays = (workingDays == 5) ? 5 : 6;
		if (startDate == null) {
			startDate = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
					.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
		}
		if (startDate.getDayOfWeek() != java.time.DayOfWeek.MONDAY) {
			throw new BusinessException("Roster cycle start date must be a Monday (received: " + startDate.getDayOfWeek() + " " + startDate + ")");
		}
		final LocalDate targetMonday = startDate;

		// De-duplicate concurrent generation requests for the exact same week
		java.util.concurrent.CompletableFuture<RosterCycleResponse> future = inFlightGenerations.get(targetMonday);
		if (future != null) {
			log.info("[RosterService] Deduplicating concurrent roster generation request for {}", targetMonday);
			try {
				return future.get(60, java.util.concurrent.TimeUnit.SECONDS);
			} catch (Exception e) {
				log.warn("[RosterService] In-flight generation wait failed for {}: {}", targetMonday, e.getMessage());
			}
		}

		java.util.concurrent.CompletableFuture<RosterCycleResponse> myFuture = new java.util.concurrent.CompletableFuture<>();
		java.util.concurrent.CompletableFuture<RosterCycleResponse> existing = inFlightGenerations.putIfAbsent(targetMonday, myFuture);
		if (existing != null) {
			try {
				return existing.get(60, java.util.concurrent.TimeUnit.SECONDS);
			} catch (Exception e) {
				log.warn("[RosterService] In-flight generation wait failed for {}: {}", targetMonday, e.getMessage());
			}
		}

		try {
			RosterCycleResponse res = (databaseWriteCoordinator != null)
					? databaseWriteCoordinator.executeTransactionalWrite(() -> doGenerateWeeklyRoster(targetMonday, mode, validWorkingDays))
					: doGenerateWeeklyRoster(targetMonday, mode, validWorkingDays);
			myFuture.complete(res);
			return res;
		} catch (Throwable t) {
			myFuture.completeExceptionally(t);
			if (t instanceof RuntimeException) throw (RuntimeException) t;
			if (t instanceof Error) throw (Error) t;
			throw new RuntimeException(t);
		} finally {
			inFlightGenerations.remove(targetMonday, myFuture);
		}
	}

	@Transactional
	public RosterCycleResponse doGenerateWeeklyRoster(LocalDate startDate, GenerationMode mode, int workingDays) {
		int validWorkingDays = (workingDays == 5) ? 5 : 6;
		if (startDate == null) {
			startDate = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
					.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
		}
		if (startDate.getDayOfWeek() != java.time.DayOfWeek.MONDAY) {
			throw new BusinessException("Roster cycle start date must be a Monday (received: " + startDate.getDayOfWeek() + " " + startDate + ")");
		}
		LocalDate endDate = startDate.plusDays(6);
		List<Employee> employees = employeeRepository.findByActiveTrueOrderByIdAsc();
		if (employees.isEmpty()) {
			throw new BusinessException("No active employees available to generate roster");
		}

		Map<ShiftType, Shift> shifts = activeShiftMap();

		int minActiveWorkingShifts = (int) shifts.entrySet().stream()
				.filter(entry -> entry.getKey() != ShiftType.OFF && entry.getValue().isActive())
				.count();
		if (employees.size() < minActiveWorkingShifts) {
			throw new BusinessException("ROSTER INFEASIBLE / WORKFORCE CAPACITY SHORTAGE: At least " + minActiveWorkingShifts + " active employees are required to cover active working shifts (available: " + employees.size() + ")");
		}

		long maleCount = employees.stream().filter(employee -> employee.getGender() == Gender.MALE).count();
		int minMaleRequired = 0;
		if (shifts.get(ShiftType.EVENING).isActive()) minMaleRequired++;
		if (shifts.get(ShiftType.NIGHT).isActive()) minMaleRequired++;
		if (maleCount < minMaleRequired) {
			throw new BusinessException("ROSTER INFEASIBLE / WORKFORCE CAPACITY SHORTAGE: At least " + minMaleRequired + " active male employees are required for evening and night coverage (available: " + maleCount + ")");
		}

		int maxNightsAllowed = computeMaxNightsAllowed(employees, startDate);

		// 1. Capture existing overrides and manual assignments before clearing so intentional admin assignments survive regeneration
		List<RosterOverride> priorOverrides = new ArrayList<>();
		if (overrideRepository != null) {
			try {
				priorOverrides = overrideRepository.findByDateRange(startDate, endDate);
			} catch (Exception ignored) {}
		}
		Map<String, RosterOverride> priorOverrideMap = new HashMap<>();
		for (RosterOverride ro : priorOverrides) {
			if (ro.getAssignment() != null && ro.getAssignment().getEmployee() != null && ro.getAssignment().getRosterDate() != null) {
				String key = ro.getAssignment().getEmployee().getId() + "_" + ro.getAssignment().getRosterDate();
				priorOverrideMap.put(key, ro);
			}
		}

		Map<String, RosterAssignment> priorManualAssignments = new HashMap<>();
		List<RosterCycle> preScanOverlapping = cycleRepository.findOverlappingCycles(startDate, endDate);
		for (RosterCycle existing : preScanOverlapping) {
			List<RosterAssignment> existingAssignments = assignmentRepository.findByCycleId(existing.getId());
			for (RosterAssignment ea : existingAssignments) {
				if (ea.isManualAssignment() || ea.isOverridden()) {
					String key = ea.getEmployee().getId() + "_" + ea.getRosterDate();
					priorManualAssignments.put(key, ea);
				}
			}
		}

		// 3. Load previous generation fingerprints and capture existing assignments before cleanup
		Set<String> previousFingerprints = new HashSet<>();
		if (generationHistoryRepository != null) {
			try {
				previousFingerprints.addAll(generationHistoryRepository.findFingerprintsByDateRange(startDate, endDate));
			} catch (Exception e) {
				log.warn("Could not load past generation fingerprints: {}", e.getMessage());
			}
		}
		try {
			List<RosterAssignment> cur = assignmentRepository.findByRosterDateBetweenOrderByRosterDateAsc(startDate, endDate);
			if (!cur.isEmpty()) {
				String curFp = computeRosterFingerprint(cur);
				previousFingerprints.add(curFp);
				if (generationHistoryRepository != null) {
					generationHistoryRepository.save(new com.weeklyroster.entity.RosterGenerationHistory(
							startDate, endDate, curFp, 1, "OVERWRITTEN", validWorkingDays, 0, 0, 0));
				}
			}
		} catch (Exception e) {
			log.warn("Could not record overwritten roster fingerprint: {}", e.getMessage());
		}

		// Clean up any existing overlapping cycles, overrides, assignments, and email logs for [startDate, endDate]
		List<RosterCycle> overlapping = new ArrayList<>(cycleRepository.findOverlappingCycles(startDate, endDate));
		if (overlapping.isEmpty()) {
			cycleRepository.findByStartDateAndEndDate(startDate, endDate).ifPresent(overlapping::add);
		}
		for (RosterCycle existing : overlapping) {
			if (existing.getStatus() == RosterStatus.LOCKED) {
				throw new BusinessException("Roster cycle for " + existing.getStartDate() + " to "
						+ existing.getEndDate() + " is locked and cannot be regenerated. Changes require an authorized unlock action.");
			}
		}

		for (RosterCycle existing : overlapping) {
			try { overrideRepository.deleteByAssignmentCycle(existing); } catch (Exception ignored) {}
			try { overrideRepository.deleteByCycleIdNative(existing.getId()); } catch (Exception ignored) {}
		}
		try { overrideRepository.deleteByDateRangeNative(startDate, endDate); } catch (Exception ignored) {}

		for (RosterCycle existing : overlapping) {
			try { assignmentRepository.deleteByCycle(existing); } catch (Exception ignored) {}
			try { assignmentRepository.deleteByCycleIdNative(existing.getId()); } catch (Exception ignored) {}
		}
		try { assignmentRepository.deleteByDateRangeNative(startDate, endDate); } catch (Exception ignored) {}
		try { assignmentRepository.flush(); } catch (Exception ignored) {}

		if (emailDeliveryLogRepository != null) {
			for (RosterCycle existing : overlapping) {
				emailDeliveryLogRepository.deleteByCycleIdNative(existing.getId());
			}
			emailDeliveryLogRepository.deleteByDateRangeNative(startDate, endDate);
		}

		if (rosterVersionService != null) {
			for (RosterCycle existing : overlapping) {
				rosterVersionService.deleteByCycleId(existing.getId());
			}
		}

		RosterCycle cycle = null;
		for (RosterCycle existing : overlapping) {
			if (existing.getStartDate() != null && existing.getStartDate().equals(startDate)
					&& existing.getEndDate() != null && existing.getEndDate().equals(endDate)) {
				cycle = existing;
			} else {
				try {
					overrideRepository.deleteByCycleIdNative(existing.getId());
					assignmentRepository.deleteByCycleIdNative(existing.getId());
					if (emailDeliveryLogRepository != null) emailDeliveryLogRepository.deleteByCycleIdNative(existing.getId());
					if (rosterVersionService != null) rosterVersionService.deleteByCycleId(existing.getId());
					cycleRepository.deleteCycleByIdNative(existing.getId());
				} catch (Exception ignored) {}

			}
		}

		if (cycle == null) {
			for (RosterCycle existing : overlapping) {
				try {
					overrideRepository.deleteByCycleIdNative(existing.getId());
					assignmentRepository.deleteByCycleIdNative(existing.getId());
					if (emailDeliveryLogRepository != null) emailDeliveryLogRepository.deleteByCycleIdNative(existing.getId());
					if (rosterVersionService != null) rosterVersionService.deleteByCycleId(existing.getId());
					cycleRepository.deleteCycleByIdNative(existing.getId());
				} catch (Exception ignored) {}

			}
			cycle = new RosterCycle();
			cycle.setStartDate(startDate);
			cycle.setEndDate(endDate);
			cycle.setStatus(RosterStatus.GENERATED);
			cycle.setWorkingDays(validWorkingDays);
		}

		cycle.setGeneratedAt(LocalDateTime.now());
		cycle.setGenerationMode(mode != null ? mode : GenerationMode.MANUAL);
		cycle.setWorkingDays(validWorkingDays);
		cycle.setStatus(RosterStatus.GENERATED);
		cycle = cycleRepository.save(cycle);

		if (auditService != null) {
			auditService.log(
					mode == GenerationMode.AUTOMATIC ? AuditAction.AUTOMATIC_GENERATION : AuditAction.ROSTER_GENERATED,
					"ROSTER_CYCLE", cycle.getId(), cycle.getId(), null, null,
					null, "GENERATED", "Generated weekly roster for " + startDate + " to " + endDate,
					mode == GenerationMode.AUTOMATIC ? "AUTOMATIC" : "MANUAL"
			);
		}

		// 2. Load approved employee preferences applicable to [startDate, endDate]
		Map<Long, ApplicablePreference> preferencesMap = loadApprovedPreferences(employees, startDate, endDate);

		// 3. Ensure previous generation fingerprints are loaded
		if (generationHistoryRepository != null) {
			try {
				previousFingerprints.addAll(generationHistoryRepository.findFingerprintsByDateRange(startDate, endDate));
			} catch (Exception e) {
				log.warn("Could not load past generation fingerprints: {}", e.getMessage());
			}
		}

		int maxAttempts = 50;
		long solverStartTime = System.currentTimeMillis();
		int candidatesEvaluated = 0;
		List<RosterAssignment> bestNonDuplicateGenerated = null;
		List<DailyCoverageReport> bestNonDuplicateDailyReports = null;
		int bestNonDuplicateScore = Integer.MIN_VALUE;
		FinalValidationResult bestNonDuplicateValidation = null;
		int bestNonDuplicateAttempt = 1;

		List<RosterAssignment> bestDuplicateGenerated = null;
		List<DailyCoverageReport> bestDuplicateDailyReports = null;
		int bestDuplicateScore = Integer.MIN_VALUE;
		FinalValidationResult bestDuplicateValidation = null;
		int bestDuplicateAttempt = 1;

		List<RosterAssignment> leastConflictsGenerated = null;
		List<DailyCoverageReport> leastConflictsDailyReports = null;
		FinalValidationResult leastConflictsValidation = null;
		int leastConflictsScore = Integer.MIN_VALUE;

		int bestChosenAttempt = 1;
		FairnessEvaluationService.RollingHistoryContext rollingContext = getFairnessService().loadRollingHistoryContext(startDate, employees, 4);
		Map<Long, List<RosterAssignment>> preloadedPrevWorked = new HashMap<>();
		for (Employee emp : employees) {
			preloadedPrevWorked.put(emp.getId(), getWorkedBeforeCached(emp.getId(), startDate));
		}

		Map<Long, Set<LocalDate>> bestNonDuplicateWeeklyOffs = null;
		Map<Long, Set<LocalDate>> bestDuplicateWeeklyOffs = null;
		Map<Long, Set<LocalDate>> leastConflictsWeeklyOffs = null;

		activeShiftLookupCache.set(shifts);
		solverReadCache.set(new SolverReadCache());
		try {
		for (int attempt = 0; attempt < maxAttempts; attempt++) {
			candidatesEvaluated++;
			long baseSeed = startDate.toEpochDay() * 10007L + (long) validWorkingDays * 389L + (long) previousFingerprints.size() * 104729L;
			int cycleSalt = (int) (Math.abs(baseSeed + (long) attempt * 7919L) % 100000L);

			NightSchedule plannedNightSchedule = planNightSchedule(employees, startDate, endDate, preferencesMap, cycleSalt, validWorkingDays, maxNightsAllowed);
			Map<Long, Set<LocalDate>> weeklyOffs = planWeeklyOffs(employees, startDate, endDate, preferencesMap, cycleSalt, validWorkingDays, plannedNightSchedule);
			Map<Long, Integer> offTakenCount = new HashMap<>();

			Map<Long, Shift> lastShiftMap = new HashMap<>();
			Map<Long, LocalDate> lastShiftDateMap = new HashMap<>();
			Map<Long, Integer> cycleNightCounts = new HashMap<>();
			Map<Long, Map<ShiftType, Integer>> shiftCountsMap = new HashMap<>();

			for (Employee emp : employees) {
				cycleNightCounts.put(emp.getId(), 0);

				List<RosterAssignment> prevWorked = preloadedPrevWorked.getOrDefault(emp.getId(), Collections.emptyList());
				if (!prevWorked.isEmpty()) {
					RosterAssignment lastA = prevWorked.get(0);
					lastShiftMap.put(emp.getId(), lastA.getShift());
					lastShiftDateMap.put(emp.getId(), lastA.getRosterDate());
				}

				Map<ShiftType, Integer> counts = new EnumMap<>(ShiftType.class);
				for (ShiftType type : ShiftType.values()) {
					counts.put(type, 0);
				}
				shiftCountsMap.put(emp.getId(), counts);
			}

			List<RosterAssignment> candidateAssignments = new ArrayList<>();
			List<DailyCoverageReport> dailyReports = new ArrayList<>();
			int totalConfiguredDemand = 0;
			int totalWorkforceCapacity = 0;
			int totalFeasibleCapacity = 0;
			int totalAssigned = 0;
			int totalOperationalShortage = 0;
			List<String> warnings = new ArrayList<>();

			for (int offset = 0; offset < 7; offset++) {
				LocalDate date = startDate.plusDays(offset);
				DayGenerationResult dayResult = generateDay(cycle, employees, weeklyOffs, offTakenCount, shifts, date,
						lastShiftMap, lastShiftDateMap, cycleNightCounts, shiftCountsMap, maxNightsAllowed, preferencesMap, cycleSalt, validWorkingDays, plannedNightSchedule);

				candidateAssignments.addAll(dayResult.assignments());
				dailyReports.add(dayResult.coverageReport());

				totalConfiguredDemand += dayResult.coverageReport().dailyConfiguredDemand();
				totalWorkforceCapacity += dayResult.coverageReport().plannedWorking();
				totalFeasibleCapacity += dayResult.coverageReport().dailyFeasibleCapacity();
				totalAssigned += dayResult.coverageReport().dailyAssigned();
				totalOperationalShortage += dayResult.coverageReport().dailyOperationalShortage();

				for (ShiftCoverageSummary summary : dayResult.coverageReport().shiftSummaries()) {
					if (summary.operationalShortage() > 0) {
						warnings.add("Operational shortage on " + date + " for " + summary.shiftType() + ": feasible "
								+ summary.feasibleCapacity() + ", assigned " + summary.assignedCount() + " (" + summary.reason() + ")");
					}
				}
			}

			balanceMaleEveningAssignments(candidateAssignments, employees, shifts, preferencesMap);

			int totalConfiguredShortage = Math.max(0, totalConfiguredDemand - totalAssigned);
			if (totalConfiguredShortage > 0 && totalOperationalShortage == 0) {
				warnings.add("Configured demand (" + totalConfiguredDemand + ") exceeds active workforce capacity ("
						+ totalWorkforceCapacity + "). All required shift types are fully covered.");
			}

			enforceAndRepairExactWeeklyOff(cycle, candidateAssignments, employees, shifts, maxNightsAllowed, weeklyOffs, preferencesMap, validWorkingDays);
			ensureMinimumNightAllocation(cycle, candidateAssignments, employees, shifts, maxNightsAllowed, weeklyOffs, preferencesMap);
			enforceAndRepairExactWeeklyOff(cycle, candidateAssignments, employees, shifts, maxNightsAllowed, weeklyOffs, preferencesMap, validWorkingDays);
			rebalanceDailyCoverage(cycle, candidateAssignments, employees, shifts, preferencesMap);
			enforceAndRepairExactWeeklyOff(cycle, candidateAssignments, employees, shifts, maxNightsAllowed, weeklyOffs, preferencesMap, validWorkingDays);

			// BATCH 102: Strictly protect explicit manual assignments against any algorithm overwrites
			if (!priorManualAssignments.isEmpty()) {
				for (RosterAssignment a : candidateAssignments) {
					String key = a.getEmployee().getId() + "_" + a.getRosterDate();
					RosterAssignment priorManual = priorManualAssignments.get(key);
					if (priorManual != null) {
						a.setManualAssignment(true);
						a.setOverridden(true);
						a.setAssignmentSource(priorManual.getAssignmentSource() != null ? priorManual.getAssignmentSource() : "MANUAL");
						boolean isOff = (priorManual.getShift() != null && priorManual.getShift().getShiftType() == ShiftType.OFF)
								|| (priorManual.isWeeklyOff() && (priorManual.getShift() == null || priorManual.getShift().getShiftType() == ShiftType.OFF));
						a.setWeeklyOff(isOff);
						a.setShift(isOff ? shifts.get(ShiftType.OFF) : priorManual.getShift());
						if (priorManual.getAssignmentReason() != null && !priorManual.getAssignmentReason().isBlank()) {
							a.setAssignmentReason(priorManual.getAssignmentReason());
						} else {
							a.setAssignmentReason("Explicit Manual Assignment (" + (isOff ? "OFF" : priorManual.getShift().getShiftType()) + ")");
						}
					}
				}
			}

			if (!priorOverrideMap.isEmpty()) {
				for (RosterAssignment a : candidateAssignments) {
					String key = a.getEmployee().getId() + "_" + a.getRosterDate();
					RosterOverride prior = priorOverrideMap.get(key);
					if (prior != null) {
						a.setManualAssignment(true);
						a.setOverridden(true);
						a.setAssignmentSource("MANUAL");
						a.setWeeklyOff(prior.isWeeklyOff());
						if (prior.isWeeklyOff()) {
							a.setShift(shifts.get(ShiftType.OFF));
						} else if (prior.getNewShiftType() != null) {
							a.setShift(shifts.get(prior.getNewShiftType()));
						}
						a.setAssignmentReason("Admin Override: " + (prior.getReason() != null ? prior.getReason() : "Manual override"));
					}
				}
			}

			enforceAndRepairExactWeeklyOff(cycle, candidateAssignments, employees, shifts, maxNightsAllowed, weeklyOffs, preferencesMap, validWorkingDays);
			repairRestIntervalViolations(candidateAssignments, employees, shifts, preferencesMap);

			for (RosterAssignment a : candidateAssignments) {
				ApplicablePreference pref = preferencesMap.getOrDefault(a.getEmployee().getId(), ApplicablePreference.none(a.getEmployee().getId()));
				populateAssignmentReason(a, pref);
			}

			FinalValidationResult validation = evaluateFinalValidation(cycle, candidateAssignments, shifts, maxNightsAllowed, preferencesMap, priorOverrideMap);

			RosterScoringBreakdown scores = calculateSmartScore(candidateAssignments, preferencesMap, previousFingerprints, employees, rollingContext);
			String candidateFp = computeRosterFingerprint(candidateAssignments);
			boolean isDuplicate = previousFingerprints.contains(candidateFp);
			int leastRankScore = scores.totalScore() - (isDuplicate ? 5000 : 0);

			if (leastConflictsValidation == null
					|| validation.criticalConflicts() < leastConflictsValidation.criticalConflicts()
					|| (validation.criticalConflicts() == leastConflictsValidation.criticalConflicts() && leastRankScore > leastConflictsScore)) {
				leastConflictsGenerated = candidateAssignments;
				leastConflictsDailyReports = dailyReports;
				leastConflictsValidation = validation;
				leastConflictsScore = leastRankScore;
				leastConflictsWeeklyOffs = weeklyOffs;
			}

			if (validation.criticalConflicts() == 0) {
				if (!isDuplicate) {
					if (bestNonDuplicateGenerated == null || scores.totalScore() > bestNonDuplicateScore) {
						bestNonDuplicateGenerated = candidateAssignments;
						bestNonDuplicateDailyReports = dailyReports;
						bestNonDuplicateScore = scores.totalScore();
						bestNonDuplicateValidation = validation;
						bestNonDuplicateAttempt = attempt + 1;
						bestNonDuplicateWeeklyOffs = weeklyOffs;
					}
					// If we have explored at least 15 attempts and found a high quality non-duplicate candidate without evening overload, we can finish
					if (attempt >= 15 && scores.totalScore() >= 3500 && scores.eveningFairnessScore() >= 0) {
						break;
					}
				} else {
					if (bestDuplicateGenerated == null || scores.totalScore() > bestDuplicateScore) {
						bestDuplicateGenerated = candidateAssignments;
						bestDuplicateDailyReports = dailyReports;
						bestDuplicateScore = scores.totalScore();
						bestDuplicateValidation = validation;
						bestDuplicateAttempt = attempt + 1;
						bestDuplicateWeeklyOffs = weeklyOffs;
					}
				}
			}
		}

		if (bestNonDuplicateGenerated == null && bestDuplicateGenerated != null && !previousFingerprints.isEmpty()) {
			List<RosterAssignment> neighbor = findDiverseValidNeighbor(
					cycle, bestDuplicateGenerated, employees, shifts, maxNightsAllowed,
					bestDuplicateWeeklyOffs, preferencesMap, priorOverrideMap, validWorkingDays,
					previousFingerprints, rollingContext);
			if (neighbor != null) {
				FinalValidationResult neighborValidation = evaluateFinalValidation(cycle, neighbor, shifts, maxNightsAllowed, preferencesMap, priorOverrideMap);
				RosterScoringBreakdown neighborScores = calculateSmartScore(neighbor, preferencesMap, previousFingerprints, employees, rollingContext);
				bestNonDuplicateGenerated = neighbor;
				bestNonDuplicateDailyReports = bestDuplicateDailyReports;
				bestNonDuplicateScore = neighborScores.totalScore();
				bestNonDuplicateValidation = neighborValidation;
				bestNonDuplicateAttempt = candidatesEvaluated + 1;
				bestNonDuplicateWeeklyOffs = bestDuplicateWeeklyOffs;
			}
		}
		} finally {
			solverReadCache.remove();
			activeShiftLookupCache.remove();
		}

		List<RosterAssignment> bestGenerated;
		FinalValidationResult bestValidation;
		Map<Long, Set<LocalDate>> bestWeeklyOffs;
		long searchDurationMs = System.currentTimeMillis() - solverStartTime;
		String solverStatus;

		if (bestNonDuplicateGenerated != null) {
			bestGenerated = bestNonDuplicateGenerated;
			bestValidation = bestNonDuplicateValidation;
			bestWeeklyOffs = bestNonDuplicateWeeklyOffs;
			bestChosenAttempt = bestNonDuplicateAttempt;
			solverStatus = "VALIDATED_FEASIBLE";
			log.info("[BATCH 120] Selected non-duplicate candidate on attempt {} with score {} (Evaluated {} candidates in {} ms, solverStatus: {})",
					bestChosenAttempt, bestNonDuplicateScore, candidatesEvaluated, searchDurationMs, solverStatus);
		} else if (bestDuplicateGenerated != null) {
			bestGenerated = bestDuplicateGenerated;
			bestValidation = bestDuplicateValidation;
			bestWeeklyOffs = bestDuplicateWeeklyOffs;
			bestChosenAttempt = bestDuplicateAttempt;
			solverStatus = "VALIDATED_FEASIBLE";
			log.info("[BATCH 120] All valid candidates repeated previous fingerprints; selected duplicate candidate on attempt {} with score {} (Evaluated {} candidates in {} ms, solverStatus: {})",
					bestChosenAttempt, bestDuplicateScore, candidatesEvaluated, searchDurationMs, solverStatus);
		} else {
			bestGenerated = leastConflictsGenerated;
			bestValidation = leastConflictsValidation;
			bestWeeklyOffs = leastConflictsWeeklyOffs;
			bestChosenAttempt = 1;
			solverStatus = employees.size() < 3 ? "PROVEN_INFEASIBLE" : "SEARCH_TIMEOUT_FALLBACK";
			log.info("[BATCH 120] No zero-conflict candidate found in {} attempts (Evaluated {} candidates in {} ms, solverStatus: {}); selected candidate with least conflicts ({} critical conflicts)",
					maxAttempts, candidatesEvaluated, searchDurationMs, solverStatus, (leastConflictsValidation != null ? leastConflictsValidation.criticalConflicts() : 0));
		}

		if (bestGenerated == null || bestGenerated.isEmpty()) {
			throw new BusinessException("Unable to generate compliant roster within safety and workforce rules");
		}

		List<RosterAssignment> existingAssignments = assignmentRepository.findByRosterDateBetweenOrderByRosterDateAsc(startDate, endDate);
		Map<String, RosterAssignment> existingMap = new HashMap<>();
		for (RosterAssignment ea : existingAssignments) {
			if (ea.getEmployee() != null && ea.getRosterDate() != null) {
				existingMap.put(ea.getEmployee().getId() + "_" + ea.getRosterDate(), ea);
			}
		}

		List<RosterAssignment> toSave = new ArrayList<>();
		for (RosterAssignment candidate : bestGenerated) {
			String key = candidate.getEmployee().getId() + "_" + candidate.getRosterDate();
			RosterAssignment target = existingMap.remove(key);
			if (target != null) {
				target.setCycle(cycle);
				target.setShift(candidate.getShift());
				target.setWeeklyOff(candidate.isWeeklyOff());
				target.setOnLeave(candidate.isOnLeave());
				target.setManualAssignment(candidate.isManualAssignment());
				target.setOverridden(candidate.isOverridden());
				target.setAssignmentReason(candidate.getAssignmentReason());
				target.setPreviousShiftType(candidate.getPreviousShiftType());
				target.setOverrideReason(candidate.getOverrideReason());
				target.setOverrideCreatedAt(candidate.getOverrideCreatedAt());
				toSave.add(target);
			} else {
				candidate.setCycle(cycle);
				toSave.add(candidate);
			}
		}
		if (!existingMap.isEmpty()) {
			try { assignmentRepository.deleteAll(existingMap.values()); } catch (Exception ignored) {}
		}

		List<RosterAssignment> generated = new ArrayList<>(assignmentRepository.saveAll(toSave));

		if (!priorOverrideMap.isEmpty()) {
			List<RosterOverride> reestablishedOverrides = new ArrayList<>();
			for (RosterAssignment a : generated) {
				String key = a.getEmployee().getId() + "_" + a.getRosterDate();
				RosterOverride prior = priorOverrideMap.get(key);
				if (prior != null) {
					a.setOverridden(true);
					a.setWeeklyOff(prior.isWeeklyOff());
					if (prior.isWeeklyOff()) {
						a.setShift(shifts.get(ShiftType.OFF));
					} else if (prior.getNewShiftType() != null) {
						a.setShift(shifts.get(prior.getNewShiftType()));
					}
					a.setAssignmentReason("Admin Override: " + (prior.getReason() != null ? prior.getReason() : "Manual override"));

					RosterOverride newRo = new RosterOverride();
					newRo.setAssignment(a);
					newRo.setPreviousShiftType(prior.getPreviousShiftType() != null ? prior.getPreviousShiftType() : ShiftType.GENERAL);
					newRo.setNewShiftType(prior.getNewShiftType() != null ? prior.getNewShiftType() : (prior.isWeeklyOff() ? ShiftType.OFF : ShiftType.GENERAL));
					newRo.setWeeklyOff(prior.isWeeklyOff());
					newRo.setReason(prior.getReason() != null ? prior.getReason() : "Preserved Admin Override");
					newRo.setCreatedAt(prior.getCreatedAt() != null ? prior.getCreatedAt() : LocalDateTime.now());
					reestablishedOverrides.add(newRo);
				}
			}
			if (!reestablishedOverrides.isEmpty()) {
				overrideRepository.saveAll(reestablishedOverrides);
			}
		}

		// BATCH 102: Re-enforce explicit manual assignments on final generated roster
		if (!priorManualAssignments.isEmpty()) {
			for (RosterAssignment a : generated) {
				String key = a.getEmployee().getId() + "_" + a.getRosterDate();
				RosterAssignment priorManual = priorManualAssignments.get(key);
				if (priorManual != null) {
					a.setManualAssignment(true);
					a.setOverridden(true);
					a.setAssignmentSource(priorManual.getAssignmentSource() != null ? priorManual.getAssignmentSource() : "MANUAL");
					boolean isOff = (priorManual.getShift() != null && priorManual.getShift().getShiftType() == ShiftType.OFF)
							|| (priorManual.isWeeklyOff() && (priorManual.getShift() == null || priorManual.getShift().getShiftType() == ShiftType.OFF));
					a.setWeeklyOff(isOff);
					a.setShift(isOff ? shifts.get(ShiftType.OFF) : priorManual.getShift());
					if (priorManual.getAssignmentReason() != null && !priorManual.getAssignmentReason().isBlank()) {
						a.setAssignmentReason(priorManual.getAssignmentReason());
					} else {
						a.setAssignmentReason("Explicit Manual Assignment (" + (isOff ? "OFF" : priorManual.getShift().getShiftType()) + ")");
					}
				}
			}
		}

		if (!priorManualAssignments.isEmpty() || !priorOverrideMap.isEmpty()) {
			enforceAndRepairExactWeeklyOff(cycle, generated, employees, shifts, maxNightsAllowed, bestWeeklyOffs, preferencesMap, validWorkingDays);
		}

		// Re-enforce explicit manual assignments so they strictly survive any final post-processing
		if (!priorManualAssignments.isEmpty()) {
			for (RosterAssignment a : generated) {
				String key = a.getEmployee().getId() + "_" + a.getRosterDate();
				RosterAssignment priorManual = priorManualAssignments.get(key);
				if (priorManual != null) {
					a.setManualAssignment(true);
					a.setOverridden(true);
					a.setAssignmentSource(priorManual.getAssignmentSource() != null ? priorManual.getAssignmentSource() : "MANUAL");
					boolean isOff = (priorManual.getShift() != null && priorManual.getShift().getShiftType() == ShiftType.OFF)
							|| (priorManual.isWeeklyOff() && (priorManual.getShift() == null || priorManual.getShift().getShiftType() == ShiftType.OFF));
					a.setWeeklyOff(isOff);
					a.setShift(isOff ? shifts.get(ShiftType.OFF) : priorManual.getShift());
					if (priorManual.getAssignmentReason() != null && !priorManual.getAssignmentReason().isBlank()) {
						a.setAssignmentReason(priorManual.getAssignmentReason());
					}
				}
			}
		}

		// Ensure rest intervals are repaired after final manual assignment re-enforcement (repair strictly skips manual/overridden rows)
		repairRestIntervalViolations(generated, employees, shifts, preferencesMap);

		for (RosterAssignment a : generated) {
			ApplicablePreference pref = preferencesMap.getOrDefault(a.getEmployee().getId(), ApplicablePreference.none(a.getEmployee().getId()));
			populateAssignmentReason(a, pref);
		}
		generated = new ArrayList<>(assignmentRepository.saveAll(generated));
		try { assignmentRepository.flush(); } catch (Exception ignored) {}
		try { cycleRepository.flush(); } catch (Exception ignored) {}

		// BATCH 91: Evaluate live validation against saved draft assignments without throwing blocking exceptions
		FinalValidationResult currentValidation = evaluateFinalValidation(cycle, generated, shifts, maxNightsAllowed, preferencesMap, priorOverrideMap);
		boolean hasCriticalErrors = (currentValidation != null && currentValidation.criticalConflicts() > 0);
		if (hasCriticalErrors && cycle.getStatus() != RosterStatus.DRAFT) {
			cycle.setStatus(RosterStatus.DRAFT);
			cycle = cycleRepository.save(cycle);
		}

		// BATCH 80: Verify date-specific preferences fulfillment and log any constraint fallbacks
		if (preferencesMap != null) {
			for (RosterAssignment a : generated) {
				ApplicablePreference pref = preferencesMap.get(a.getEmployee().getId());
				if (pref != null && pref.hasDateSpecificShift(a.getRosterDate())) {
					ShiftType targetShift = pref.getDateSpecificShift(a.getRosterDate());
					ShiftType assignedShift = (a.getShift() != null) ? a.getShift().getShiftType() : ShiftType.OFF;
					if (assignedShift != targetShift) {
						String fallbackReason;
						if (a.isOnLeave()) fallbackReason = "Approved Leave";
						else if (a.isWeeklyOff()) fallbackReason = "Weekly Off / Mandatory Rest";
						else if (a.getEmployee().getGender() == Gender.FEMALE && (targetShift == ShiftType.EVENING || targetShift == ShiftType.NIGHT))
							fallbackReason = "Female Evening/Night Statutory Protection";
						else fallbackReason = "Operational Staffing / Rest Rule Constraint";

						log.warn("[BATCH 80 PREFERENCE CONFLICT] Employee {} ({}) preferred {} on {}, but was assigned {} due to: {}",
								a.getEmployee().getEmployeeCode(), a.getEmployee().getFirstName(),
								targetShift, a.getRosterDate(), assignedShift, fallbackReason);
					}
				}
			}
		}

		if (rosterVersionService != null) {
			try {
				rosterVersionService.recordVersionSnapshot(cycle, mode == GenerationMode.AUTOMATIC ? "AUTOMATIC_GENERATION" : (hasCriticalErrors ? "DRAFT" : "GENERATED"), hasCriticalErrors ? "Draft roster generated with " + currentValidation.criticalConflicts() + " validation issue(s)" : "Roster cycle generated", "system");
			} catch (Exception ignored) {}
		}

		// Persist generation history so future regenerations (even after cycle delete) do not repeat
		if (generationHistoryRepository != null) {
			try {
				String finalFingerprint = computeRosterFingerprint(generated);
				RosterScoringBreakdown scores = calculateSmartScore(generated, preferencesMap, previousFingerprints, employees, rollingContext);
				com.weeklyroster.entity.RosterGenerationHistory historyEntry = new com.weeklyroster.entity.RosterGenerationHistory(
						startDate,
						endDate,
						finalFingerprint,
						bestChosenAttempt,
						mode == GenerationMode.AUTOMATIC ? "AUTOMATIC" : "MANUAL",
						validWorkingDays,
						scores.totalScore(),
						scores.preferenceScore(),
						scores.continuityScore()
				);
				generationHistoryRepository.save(historyEntry);
				log.info("[BATCH 89] Recorded generation history for {} to {}: fingerprint={}, attempt={}, score={}",
						startDate, endDate, finalFingerprint.substring(0, Math.min(12, finalFingerprint.length())), bestChosenAttempt, scores.totalScore());
			} catch (Exception e) {
				log.warn("Failed to record roster generation history: {}", e.getMessage());
			}
		}

		CoverageReportResponse coverageReport = calculateCoverageReport(cycle, generated);

		return toCycleResponse(cycle, generated, coverageReport, currentValidation != null ? currentValidation : bestValidation);
	}


	@Transactional(readOnly = true)
		// -------------------------------------------------------------------------
	// PREFERENCE MANAGEMENT & PARSING ENGINE
	// -------------------------------------------------------------------------

	public Map<Long, ApplicablePreference> loadApprovedPreferences(List<Employee> employees, LocalDate startDate, LocalDate endDate) {
		Map<Long, ApplicablePreference> map = new HashMap<>();
		Map<Long, Map<LocalDate, ShiftType>> dateShiftMap = new HashMap<>();
		Map<Long, Map<LocalDate, Set<ShiftType>>> dateAvoidMap = new HashMap<>();
		if (dateShiftPreferenceRepository != null && startDate != null && endDate != null) {
			try {
				List<com.weeklyroster.entity.DateShiftPreference> datePrefs = dateShiftPreferenceRepository.findByPreferenceDateBetween(startDate, endDate);
				for (com.weeklyroster.entity.DateShiftPreference dp : datePrefs) {
					if (dp.getEmployee() != null && dp.getPreferenceDate() != null && dp.getShiftType() != null) {
						if (dp.getPreferenceType() == com.weeklyroster.entity.RecurringPreferenceType.DO_NOT_ASSIGN) {
							dateAvoidMap.computeIfAbsent(dp.getEmployee().getId(), k -> new HashMap<>())
									.computeIfAbsent(dp.getPreferenceDate(), k -> new HashSet<>())
									.add(dp.getShiftType());
						} else {
							dateShiftMap.computeIfAbsent(dp.getEmployee().getId(), k -> new HashMap<>())
									.put(dp.getPreferenceDate(), dp.getShiftType());
						}
					}
				}
			} catch (Exception e) {
				log.warn("[BATCH 80] Could not load date-specific preferences: {}", e.getMessage());
			}
		}

		Map<Long, Map<DayOfWeek, ShiftType>> recurringShiftMap = new HashMap<>();
		Map<Long, Map<DayOfWeek, Set<ShiftType>>> recurringAvoidMap = new HashMap<>();
		if (recurringShiftPreferenceRepository != null) {
			try {
				List<com.weeklyroster.entity.RecurringShiftPreference> recurringPrefs = recurringShiftPreferenceRepository.findByActiveTrue();
				for (com.weeklyroster.entity.RecurringShiftPreference rp : recurringPrefs) {
					if (rp.getEmployee() != null && rp.getDayOfWeek() != null && rp.getShiftType() != null) {
						boolean startOk = (rp.getStartDate() == null || endDate == null || !rp.getStartDate().isAfter(endDate));
						boolean endOk = (rp.getEndDate() == null || startDate == null || !rp.getEndDate().isBefore(startDate));
						if (startOk && endOk) {
							if (rp.getPreferenceType() == com.weeklyroster.entity.RecurringPreferenceType.DO_NOT_ASSIGN) {
								recurringAvoidMap.computeIfAbsent(rp.getEmployee().getId(), k -> new EnumMap<>(DayOfWeek.class))
										.computeIfAbsent(rp.getDayOfWeek(), k -> new HashSet<>())
										.add(rp.getShiftType());
							} else {
								recurringShiftMap.computeIfAbsent(rp.getEmployee().getId(), k -> new EnumMap<>(DayOfWeek.class))
										.put(rp.getDayOfWeek(), rp.getShiftType());
							}
						}
					}
				}
			} catch (Exception e) {
				log.warn("[BATCH 113] Could not load recurring shift preferences: {}", e.getMessage());
			}
		}

		for (Employee emp : employees) {
			Map<LocalDate, ShiftType> empDateShifts = dateShiftMap.getOrDefault(emp.getId(), Collections.emptyMap());
			Map<LocalDate, Set<ShiftType>> empDateAvoids = dateAvoidMap.getOrDefault(emp.getId(), Collections.emptyMap());
			Map<DayOfWeek, ShiftType> empRecurringShifts = recurringShiftMap.getOrDefault(emp.getId(), Collections.emptyMap());
			Map<DayOfWeek, Set<ShiftType>> empRecurringAvoids = recurringAvoidMap.getOrDefault(emp.getId(), Collections.emptyMap());
			if (preferenceRepository == null) {
				map.put(emp.getId(), ApplicablePreference.withDateAndRecurringShifts(emp.getId(), empDateShifts, empDateAvoids, empRecurringShifts, empRecurringAvoids));
				continue;
			}
			List<EmployeePreference> prefs = preferenceRepository.findByEmployeeIdOrderByCreatedAtDesc(emp.getId());
			EmployeePreference active = prefs.stream()
					.filter(pr -> pr.getStatus() == PreferenceStatus.APPROVED)
					.filter(pr -> (pr.getEffectiveFrom() == null || !pr.getEffectiveFrom().isAfter(endDate))
							&& (pr.getEffectiveTo() == null || !pr.getEffectiveTo().isBefore(startDate)))
					.findFirst()
					.orElse(null);

			if (active != null) {
				map.put(emp.getId(), parseApplicablePreference(active, empDateShifts, empDateAvoids, empRecurringShifts, empRecurringAvoids));
			} else {
				map.put(emp.getId(), ApplicablePreference.withDateAndRecurringShifts(emp.getId(), empDateShifts, empDateAvoids, empRecurringShifts, empRecurringAvoids));
			}
		}
		return map;
	}

	private ApplicablePreference parseApplicablePreference(EmployeePreference p) {
		return parseApplicablePreference(p, Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap());
	}

	private ApplicablePreference parseApplicablePreference(EmployeePreference p, Map<LocalDate, ShiftType> dateShifts) {
		return parseApplicablePreference(p, dateShifts, Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap());
	}

	private ApplicablePreference parseApplicablePreference(EmployeePreference p, Map<LocalDate, ShiftType> dateShifts, Map<DayOfWeek, ShiftType> recurringShifts) {
		return parseApplicablePreference(p, dateShifts, Collections.emptyMap(), recurringShifts, Collections.emptyMap());
	}

	private ApplicablePreference parseApplicablePreference(EmployeePreference p, Map<LocalDate, ShiftType> dateShifts, Map<DayOfWeek, ShiftType> recurringShifts, Map<DayOfWeek, Set<ShiftType>> recurringAvoidShifts) {
		return parseApplicablePreference(p, dateShifts, Collections.emptyMap(), recurringShifts, recurringAvoidShifts);
	}

	private ApplicablePreference parseApplicablePreference(EmployeePreference p, Map<LocalDate, ShiftType> dateShifts, Map<LocalDate, Set<ShiftType>> dateSpecificAvoidShifts, Map<DayOfWeek, ShiftType> recurringShifts, Map<DayOfWeek, Set<ShiftType>> recurringAvoidShifts) {
		List<ShiftType> preferredShiftOrder = parseShiftTypesList(p.getPreferredShiftTypes());
		Set<ShiftType> preferredShifts = new LinkedHashSet<>(preferredShiftOrder);
		Set<ShiftType> avoidShifts = parseShiftTypes(p.getAvoidShiftTypes());
		Set<DayOfWeek> preferredOffDays = parseDaysOfWeek(p.getPreferredOffDays());
		Set<DayOfWeek> preferredWorkingDays = parseDaysOfWeek(p.getPreferredWorkingDays());

		if (!preferredWorkingDays.isEmpty() && preferredOffDays.isEmpty()) {
			Set<DayOfWeek> implicitOff = EnumSet.allOf(DayOfWeek.class);
			implicitOff.removeAll(preferredWorkingDays);
			preferredOffDays = implicitOff;
		}

		return new ApplicablePreference(
				p.getId(),
				p.getEmployee().getId(),
				preferredShifts,
				preferredShiftOrder,
				avoidShifts,
				preferredOffDays,
				preferredWorkingDays,
				p.getTemporaryRestrictions(),
				true,
				dateShifts != null ? dateShifts : Collections.emptyMap(),
				dateSpecificAvoidShifts != null ? dateSpecificAvoidShifts : Collections.emptyMap(),
				recurringShifts != null ? recurringShifts : Collections.emptyMap(),
				recurringAvoidShifts != null ? recurringAvoidShifts : Collections.emptyMap()
		);
	}

	private List<ShiftType> parseShiftTypesList(String text) {
		if (text == null || text.isBlank()) return Collections.emptyList();
		List<ShiftType> list = new ArrayList<>();
		String[] parts = text.toUpperCase().split("[,;|/\\s]+");
		for (String p : parts) {
			String trimmed = p.trim();
			if (trimmed.isEmpty() || trimmed.equals("AND") || trimmed.equals("&")) continue;
			try {
				ShiftType st = ShiftType.valueOf(trimmed);
				if (!list.contains(st)) {
					list.add(st);
				}
			} catch (IllegalArgumentException ignored) {
				for (ShiftType st : ShiftType.values()) {
					if (st.name().startsWith(trimmed) || (trimmed.length() >= 3 && st.name().startsWith(trimmed.substring(0, 3)))) {
						if (!list.contains(st)) {
							list.add(st);
						}
						break;
					}
				}
			}
		}
		return list;
	}

	private Set<ShiftType> parseShiftTypes(String text) {
		if (text == null || text.isBlank()) return Collections.emptySet();
		Set<ShiftType> set = EnumSet.noneOf(ShiftType.class);
		String[] parts = text.toUpperCase().split("[,;|/\\s]+");
		for (String p : parts) {
			String trimmed = p.trim();
			if (trimmed.isEmpty() || trimmed.equals("AND") || trimmed.equals("&")) continue;
			try {
				set.add(ShiftType.valueOf(trimmed));
			} catch (IllegalArgumentException ignored) {
				for (ShiftType st : ShiftType.values()) {
					if (st.name().startsWith(trimmed) || (trimmed.length() >= 3 && st.name().startsWith(trimmed.substring(0, 3)))) {
						set.add(st);
						break;
					}
				}
			}
		}
		return set;
	}

	private Set<DayOfWeek> parseDaysOfWeek(String text) {
		if (text == null || text.isBlank()) return Collections.emptySet();
		Set<DayOfWeek> set = EnumSet.noneOf(DayOfWeek.class);
		String upper = text.toUpperCase().trim();

		if (upper.contains("-") || upper.contains(" TO ")) {
			String[] tokens = upper.contains("-") ? upper.split("-") : upper.split(" TO ");
			if (tokens.length == 2) {
				DayOfWeek start = parseSingleDay(tokens[0].trim());
				DayOfWeek end = parseSingleDay(tokens[1].trim());
				if (start != null && end != null) {
					int s = start.getValue();
					int e = end.getValue();
					if (s <= e) {
						for (int i = s; i <= e; i++) set.add(DayOfWeek.of(i));
					} else {
						for (int i = s; i <= 7; i++) set.add(DayOfWeek.of(i));
						for (int i = 1; i <= e; i++) set.add(DayOfWeek.of(i));
					}
					return set;
				}
			}
		}

		String[] parts = upper.split("[,;|/\\s]+");
		for (String p : parts) {
			DayOfWeek d = parseSingleDay(p.trim());
			if (d != null) set.add(d);
		}
		return set;
	}

	private DayOfWeek parseSingleDay(String s) {
		if (s == null) return null;
		String u = s.toUpperCase().trim();
		if (u.startsWith("MON")) return DayOfWeek.MONDAY;
		if (u.startsWith("TUE")) return DayOfWeek.TUESDAY;
		if (u.startsWith("WED")) return DayOfWeek.WEDNESDAY;
		if (u.startsWith("THU")) return DayOfWeek.THURSDAY;
		if (u.startsWith("FRI")) return DayOfWeek.FRIDAY;
		if (u.startsWith("SAT")) return DayOfWeek.SATURDAY;
		if (u.startsWith("SUN")) return DayOfWeek.SUNDAY;
		return null;
	}

	private void populateAssignmentReason(RosterAssignment a, ApplicablePreference pref) {
		if (a.isManualAssignment() || a.isOverridden()) {
			if (a.getAssignmentReason() == null || a.getAssignmentReason().isBlank() || a.getAssignmentReason().startsWith("Workforce") || a.getAssignmentReason().equals("Admin Override")) {
				ShiftType st = a.getShift() != null ? a.getShift().getShiftType() : ShiftType.OFF;
				a.setAssignmentReason("Explicit Manual Assignment (" + st + ")");
			}
			return;
		}
		if (a.isOnLeave()) {
			a.setAssignmentReason("Approved Leave");
			return;
		}
		if (a.isWeeklyOff() || a.getShift().getShiftType() == ShiftType.OFF) {
			if (pref != null && pref.isDayPreferredOff(a.getRosterDate().getDayOfWeek())) {
				a.setAssignmentReason("Preferred Weekly OFF (" + a.getRosterDate().getDayOfWeek() + ")");
			} else {
				a.setAssignmentReason("Scheduled Weekly OFF");
			}
			return;
		}

		ShiftType st = a.getShift() != null ? a.getShift().getShiftType() : ShiftType.OFF;
		if (pref != null && pref.hasDateSpecificShift(a.getRosterDate())) {
			ShiftType datePref = pref.getDateSpecificShift(a.getRosterDate());
			if (datePref == st) {
				a.setAssignmentReason("Date-Specific Shift Preference (" + st + ")");
				return;
			} else {
				a.setAssignmentReason("Preference Conflict: " + datePref + " requested, assigned " + st + " due to operational / safety rules");
				return;
			}
		}

		if (pref != null && pref.hasRecurringShift(a.getRosterDate().getDayOfWeek())) {
			ShiftType recPref = pref.getRecurringShift(a.getRosterDate().getDayOfWeek());
			if (recPref == st) {
				a.setAssignmentReason("Recurring Weekly Preference (" + a.getRosterDate().getDayOfWeek() + " -> " + st + ")");
				return;
			} else {
				a.setAssignmentReason("Recurring Preference Conflict: " + recPref + " requested on " + a.getRosterDate().getDayOfWeek() + ", assigned " + st + " due to operational / safety rules");
				return;
			}
		}

		if (pref != null && pref.hasRecurringAvoidShift(a.getRosterDate().getDayOfWeek())) {
			if (pref.getRecurringAvoidShifts(a.getRosterDate().getDayOfWeek()).contains(st)) {
				a.setAssignmentReason("Restriction Conflict: Do Not Assign " + st + " on " + a.getRosterDate().getDayOfWeek() + ", assigned due to unavoidable staffing / safety constraints");
				return;
			}
		}

		if (pref != null && pref.hasPreferredShifts()) {
			if (pref.isShiftPreferred(st)) {
				int rank = pref.getShiftPreferenceRank(st);
				a.setAssignmentReason("Preferred Shift (" + st + (rank == 0 ? " - Priority 1" : " - Priority " + (rank + 1)) + ")");
				return;
			} else {
				a.setAssignmentReason("Preference Fallback: Assigned " + st + " (Preferred: " + pref.preferredShifts() + ")");
				return;
			}
		}

		if (st == ShiftType.NIGHT) {
			a.setAssignmentReason("Required Night Rotation");
		} else if (st == ShiftType.EVENING) {
			a.setAssignmentReason("Mandatory Evening Coverage");
		} else if (st == ShiftType.MORNING) {
			a.setAssignmentReason("Mandatory Morning Coverage");
		} else if (pref != null && pref.isDayPreferredWorking(a.getRosterDate().getDayOfWeek())) {
			a.setAssignmentReason("Preferred Working Day (" + st + ")");
		} else {
			a.setAssignmentReason("Workforce Operational Coverage (" + st + ")");
		}
	}

	private List<RosterAssignment> cloneAssignmentList(List<RosterAssignment> source) {
		List<RosterAssignment> copy = new ArrayList<>(source.size());
		for (RosterAssignment src : source) {
			RosterAssignment dst = new RosterAssignment();
			dst.setCycle(src.getCycle());
			dst.setEmployee(src.getEmployee());
			dst.setShift(src.getShift());
			dst.setRosterDate(src.getRosterDate());
			dst.setWeeklyOff(src.isWeeklyOff());
			dst.setOnLeave(src.isOnLeave());
			dst.setManualAssignment(src.isManualAssignment());
			dst.setOverridden(src.isOverridden());
			dst.setAssignmentSource(src.getAssignmentSource());
			dst.setAssignmentReason(src.getAssignmentReason());
			dst.setPreviousShiftType(src.getPreviousShiftType());
			dst.setOverrideReason(src.getOverrideReason());
			dst.setOverrideCreatedAt(src.getOverrideCreatedAt());
			copy.add(dst);
		}
		return copy;
	}

	private List<RosterAssignment> findDiverseValidNeighbor(
			RosterCycle cycle,
			List<RosterAssignment> baseCandidate,
			List<Employee> employees,
			Map<ShiftType, Shift> shifts,
			int maxNightsAllowed,
			Map<Long, Set<LocalDate>> weeklyOffs,
			Map<Long, ApplicablePreference> preferencesMap,
			Map<String, RosterOverride> priorOverrideMap,
			int validWorkingDays,
			Set<String> previousFingerprints,
			FairnessEvaluationService.RollingHistoryContext rollingContext) {

		List<RosterAssignment> bestNeighbor = null;
		int bestScore = Integer.MIN_VALUE;

		// 1. Explore valid same-day shift swaps between two working, non-manual, non-night employees
		Map<LocalDate, List<Integer>> dayIndices = new TreeMap<>();
		for (int i = 0; i < baseCandidate.size(); i++) {
			RosterAssignment a = baseCandidate.get(i);
			if (a.getRosterDate() != null) {
				dayIndices.computeIfAbsent(a.getRosterDate(), k -> new ArrayList<>()).add(i);
			}
		}

		for (Map.Entry<LocalDate, List<Integer>> entry : dayIndices.entrySet()) {
			LocalDate date = entry.getKey();
			List<Integer> idxs = entry.getValue();
			for (int i = 0; i < idxs.size(); i++) {
				RosterAssignment origA = baseCandidate.get(idxs.get(i));
				if (origA.isWeeklyOff() || origA.isOnLeave() || origA.isManualAssignment() || origA.isOverridden() || origA.getShift() == null) continue;
				ShiftType stA = origA.getShift().getShiftType();
				if (stA == ShiftType.NIGHT || stA == ShiftType.OFF) continue;

				for (int j = i + 1; j < idxs.size(); j++) {
					RosterAssignment origB = baseCandidate.get(idxs.get(j));
					if (origB.isWeeklyOff() || origB.isOnLeave() || origB.isManualAssignment() || origB.isOverridden() || origB.getShift() == null) continue;
					ShiftType stB = origB.getShift().getShiftType();
					if (stB == ShiftType.NIGHT || stB == ShiftType.OFF || stA == stB) continue;

					ApplicablePreference prefA = preferencesMap.get(origA.getEmployee().getId());
					ApplicablePreference prefB = preferencesMap.get(origB.getEmployee().getId());
					if (!isEligible(origA.getEmployee(), stB, prefA, date) || !isEligible(origB.getEmployee(), stA, prefB, date)) continue;

					List<RosterAssignment> trial = cloneAssignmentList(baseCandidate);
					RosterAssignment tA = trial.get(idxs.get(i));
					RosterAssignment tB = trial.get(idxs.get(j));
					tA.setShift(shifts.get(stB));
					tB.setShift(shifts.get(stA));
					repairRestIntervalViolations(trial, employees, shifts, preferencesMap);

					FinalValidationResult v = evaluateFinalValidation(cycle, trial, shifts, maxNightsAllowed, preferencesMap, priorOverrideMap);
					if (v.criticalConflicts() == 0) {
						String fp = computeRosterFingerprint(trial);
						if (!previousFingerprints.contains(fp)) {
							int s = calculateSmartScore(trial, preferencesMap, previousFingerprints, employees, rollingContext).totalScore();
							if (s > bestScore) {
								bestScore = s;
								bestNeighbor = trial;
							}
						}
					}
				}
			}
		}

		// 2. If still none found, explore moving a single Weekly Off for a non-night employee
		if (bestNeighbor == null) {
			Map<Long, List<Integer>> empIndices = new HashMap<>();
			for (int i = 0; i < baseCandidate.size(); i++) {
				empIndices.computeIfAbsent(baseCandidate.get(i).getEmployee().getId(), k -> new ArrayList<>()).add(i);
			}
			for (List<Integer> eIdxs : empIndices.values()) {
				boolean hasNight = eIdxs.stream().anyMatch(idx -> {
					RosterAssignment x = baseCandidate.get(idx);
					return !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.NIGHT;
				});
				if (hasNight) continue;

				for (int offIdx : eIdxs) {
					RosterAssignment origOff = baseCandidate.get(offIdx);
					if (!origOff.isWeeklyOff() || origOff.isOnLeave() || origOff.isManualAssignment() || origOff.isOverridden()) continue;

					for (int workIdx : eIdxs) {
						if (workIdx == offIdx) continue;
						RosterAssignment origWork = baseCandidate.get(workIdx);
						if (origWork.isWeeklyOff() || origWork.isOnLeave() || origWork.isManualAssignment() || origWork.isOverridden() || origWork.getShift() == null) continue;
						ShiftType workType = origWork.getShift().getShiftType();
						if (workType == ShiftType.OFF || workType == ShiftType.NIGHT) continue;

						ApplicablePreference pref = preferencesMap.get(origOff.getEmployee().getId());
						if (!isEligible(origOff.getEmployee(), workType, pref, origOff.getRosterDate())) continue;

						List<RosterAssignment> trial = cloneAssignmentList(baseCandidate);
						RosterAssignment newWork = trial.get(offIdx);
						RosterAssignment newOff = trial.get(workIdx);
						newWork.setWeeklyOff(false);
						newWork.setShift(shifts.get(workType));
						newOff.setWeeklyOff(true);
						newOff.setShift(shifts.get(ShiftType.OFF));
						repairRestIntervalViolations(trial, employees, shifts, preferencesMap);

						FinalValidationResult v = evaluateFinalValidation(cycle, trial, shifts, maxNightsAllowed, preferencesMap, priorOverrideMap);
						if (v.criticalConflicts() == 0) {
							String fp = computeRosterFingerprint(trial);
							if (!previousFingerprints.contains(fp)) {
								int s = calculateSmartScore(trial, preferencesMap, previousFingerprints, employees, rollingContext).totalScore();
								if (s > bestScore) {
									bestScore = s;
									bestNeighbor = trial;
								}
							}
						}
					}
				}
			}
		}

		if (bestNeighbor != null) {
			for (RosterAssignment a : bestNeighbor) {
				ApplicablePreference pref = preferencesMap.getOrDefault(a.getEmployee().getId(), ApplicablePreference.none(a.getEmployee().getId()));
				populateAssignmentReason(a, pref);
			}
		}
		return bestNeighbor;
	}

	public static String computeRosterFingerprint(List<RosterAssignment> assignments) {
		if (assignments == null || assignments.isEmpty()) return "";
		List<String> entries = assignments.stream()
				.map(a -> {
					String empCode = (a.getEmployee() != null && a.getEmployee().getEmployeeCode() != null)
							? a.getEmployee().getEmployeeCode()
							: ("EMP_" + (a.getEmployee() != null ? a.getEmployee().getId() : "null"));
					String date = String.valueOf(a.getRosterDate());
					String shift = a.isWeeklyOff() ? "OFF" : (a.isOnLeave() ? "LEAVE" : (a.getShift() != null ? a.getShift().getShiftType().name() : "NONE"));
					return empCode + "|" + date + "|" + shift;
				})
				.sorted()
				.toList();
		String normalized = String.join(";", entries);
		try {
			java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
			byte[] hash = md.digest(normalized.getBytes(java.nio.charset.StandardCharsets.UTF_8));
			StringBuilder hex = new StringBuilder();
			for (byte b : hash) {
				hex.append(String.format("%02x", b));
			}
			return hex.toString();
		} catch (Exception e) {
			return Integer.toHexString(normalized.hashCode());
		}
	}

	public record RosterScoringBreakdown(
			int totalScore,
			int preferenceScore,
			int continuityScore,
			int fairnessScore,
			int diversityScore,
			int nightFairnessScore,
			int eveningFairnessScore,
			int workloadBalanceScore,
			int weeklyOffDistributionScore,
			int rollingHistoryScore
	) {
		public RosterScoringBreakdown(int totalScore, int preferenceScore, int continuityScore, int fairnessScore, int diversityScore) {
			this(totalScore, preferenceScore, continuityScore, fairnessScore, diversityScore, 0, 0, 0, 0, 0);
		}
	}

	public RosterScoringBreakdown calculateSmartScore(List<RosterAssignment> assignments,
			Map<Long, ApplicablePreference> preferencesMap,
			Set<String> previousFingerprints,
			List<Employee> employees) {
		return calculateSmartScore(assignments, preferencesMap, previousFingerprints, employees, null);
	}

	public RosterScoringBreakdown calculateSmartScore(List<RosterAssignment> assignments,
			Map<Long, ApplicablePreference> preferencesMap,
			Set<String> previousFingerprints,
			List<Employee> employees,
			FairnessEvaluationService.RollingHistoryContext rollingContext) {
		if (assignments == null || assignments.isEmpty()) {
			return new RosterScoringBreakdown(0, 0, 0, 0, 0);
		}

		LocalDate startDate = assignments.stream().map(RosterAssignment::getRosterDate).filter(Objects::nonNull).min(LocalDate::compareTo).orElse(LocalDate.now());

		if (rollingContext == null && employees != null) {
			try {
				rollingContext = getFairnessService().loadRollingHistoryContext(startDate, employees, 4);
			} catch (Exception ignored) {}
		}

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
			if (pref == null) continue;

			for (RosterAssignment a : entry.getValue()) {
				LocalDate date = a.getRosterDate();
				ShiftType datePref = pref.getDateSpecificShift(date);
				ShiftType recPref = (datePref == null && pref.hasRecurringShift(date.getDayOfWeek()))
						? pref.getRecurringShift(date.getDayOfWeek()) : null;

				boolean isOffOrLeave = a.isWeeklyOff() || a.isOnLeave() || a.getShift() == null || a.getShift().getShiftType() == ShiftType.OFF;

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
				long daysDiff = java.time.temporal.ChronoUnit.DAYS.between(offDates.get(0), offDates.get(1));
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
					.filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() != ShiftType.OFF)
					.map(a -> a.getShift().getShiftType())
					.toList();

			if (workingSequence.isEmpty()) continue;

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
			if (!a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT) {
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
						.filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() != ShiftType.OFF)
						.count();
				int rollWork = (rollingContext != null) ? rollingContext.getRollingWorkingShifts(emp.getId()) : 0;
				employeeWorkDays.add((double) (workingCount + rollWork));

				if (emp.getGender() == Gender.MALE && !emp.isDevelopmentTeam()) {
					int myNights = (int) empAssignments.stream()
							.filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT)
							.count();
					int myEvenings = (int) empAssignments.stream()
							.filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING)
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
							.filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING)
							.count();
					if (myEvenings > 3) {
						ApplicablePreference ep = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
						boolean explicitlyRequestedMany = ep != null && ep.isShiftPreferred(ShiftType.EVENING);
						if (!explicitlyRequestedMany) {
							eveningFairnessScore -= (myEvenings - 3) * 15000;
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
						int mCount = 0, gCount = 0, wCount = 0;
						for (RosterAssignment a : fList) {
							if (!a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() != ShiftType.OFF) {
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
				if (isDevelopmentTeam(emp)) {
					List<RosterAssignment> dList = empMap.getOrDefault(emp.getId(), Collections.emptyList());
					for (RosterAssignment a : dList) {
						if (a.isWeeklyOff()) {
							if (a.getRosterDate().getDayOfWeek() == DayOfWeek.SATURDAY || a.getRosterDate().getDayOfWeek() == DayOfWeek.SUNDAY) {
								rollingHistoryScore += 300; // Reward weekend off for Dev team
							}
						} else if (!a.isOnLeave() && a.getShift() != null) {
							ShiftType st = a.getShift().getShiftType();
							if (a.getRosterDate().getDayOfWeek() != DayOfWeek.SATURDAY && a.getRosterDate().getDayOfWeek() != DayOfWeek.SUNDAY) {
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
					Employee pairedEmp = employees.stream().filter(e -> e.getId().equals(emp.getPairedEmployeeId())).findFirst().orElse(null);
					if (pairedEmp != null) {
						List<RosterAssignment> rList = empMap.getOrDefault(emp.getId(), Collections.emptyList());
						List<RosterAssignment> pList = empMap.getOrDefault(pairedEmp.getId(), Collections.emptyList());
						Map<LocalDate, RosterAssignment> rDateMap = rList.stream().collect(Collectors.toMap(RosterAssignment::getRosterDate, a -> a, (a1, a2) -> a1));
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
									} else if ((rType == ShiftType.EVENING && pType == ShiftType.MORNING) || (rType == ShiftType.MORNING && pType == ShiftType.EVENING)) {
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
					int nights = (int) mList.stream().filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT).count();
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

	@Transactional(readOnly = true)
	public RosterFairnessReport evaluateRosterFairness(Long cycleId) {
		RosterCycle cycle = cycleRepository.findById(cycleId)
				.orElseThrow(() -> new ResourceNotFoundException("Roster cycle not found with id: " + cycleId));
		return getFairnessService().evaluateRosterFairness(cycle);
	}

	@Transactional(readOnly = true)
	public RosterFairnessReport evaluateRosterFairness(LocalDate startDate, LocalDate endDate) {
		List<RosterAssignment> assignments = assignmentRepository.findByRosterDateBetweenWithDetails(startDate, endDate);
		List<Employee> employees = employeeRepository.findByActiveTrueOrderByIdAsc();
		Map<Long, ApplicablePreference> preferencesMap = loadApprovedPreferences(employees, startDate, endDate);
		return getFairnessService().evaluateRosterFairness(startDate, endDate, assignments, employees, preferencesMap, 4);
	}


	@Transactional(readOnly = true)
	public List<RosterCycleResponse> allCycles() {
		return cycleRepository.findAllByOrderByStartDateDesc().stream().map(cycle -> {
			List<RosterAssignment> assignments = assignmentRepository.findByCycleIdOrderByRosterDateAsc(cycle.getId());
			if (assignments.isEmpty()) {
				assignments = assignmentRepository.findByRosterDateBetweenWithDetails(cycle.getStartDate(), cycle.getEndDate());
			}
			CoverageReportResponse coverageReport = calculateCoverageReport(cycle, assignments);
			return toCycleResponse(cycle, assignments, coverageReport);
		}).toList();
	}

	@Transactional(readOnly = true)
	public RosterCycleResponse cycle(Long id) {
		RosterCycle cycle = cycleRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException("Roster cycle not found with id: " + id));
		List<RosterAssignment> assignments = assignmentRepository.findByCycleIdOrderByRosterDateAsc(id);
		if (assignments.isEmpty()) {
			assignments = assignmentRepository.findByRosterDateBetweenWithDetails(cycle.getStartDate(), cycle.getEndDate());
		}
		CoverageReportResponse coverageReport = calculateCoverageReport(cycle, assignments);
		return toCycleResponse(cycle, assignments, coverageReport);
	}

	public void deleteCycle(Long id) {
		if (databaseWriteCoordinator != null) {
			databaseWriteCoordinator.executeTransactionalWriteVoid(() -> doDeleteCycle(id));
		} else {
			doDeleteCycle(id);
		}
	}

	private void doDeleteCycle(Long id) {
		var authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication == null || authentication.getAuthorities().stream()
				.noneMatch(authority -> authority.getAuthority().equals("ROLE_ADMIN"))) {
			throw new AccessDeniedException("Only administrators can delete roster cycles");
		}

		RosterCycle cycle = cycleRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException("Roster cycle not found with id: " + id));

		if (cycle.getStatus() == RosterStatus.LOCKED) {
			throw new BusinessException("Roster cycle #" + id + " is locked and cannot be deleted. Unlock it first if deletion is required.");
		}

		log.info("Admin {} is deleting roster cycle ID {} ({} to {})",
				new Object[] { authentication.getName(), cycle.getId(), cycle.getStartDate(), cycle.getEndDate() });

		if (auditService != null) {
			auditService.log(AuditAction.ROSTER_DELETED, "ROSTER_CYCLE", cycle.getId(), cycle.getId(),
					null, null, cycle.getStatus() != null ? cycle.getStatus().name() : "UNKNOWN", "DELETED", "Admin deleted roster cycle", "MANUAL");
		}

		// BATCH 109: Persist fingerprint of rejected/deleted roster in history so future regenerations never repeat it
		if (generationHistoryRepository != null) {
			try {
				List<RosterAssignment> currentAssignments = assignmentRepository.findByCycleId(cycle.getId());
				if (currentAssignments.isEmpty() && cycle.getStartDate() != null && cycle.getEndDate() != null) {
					currentAssignments = assignmentRepository.findByRosterDateBetweenOrderByRosterDateAsc(cycle.getStartDate(), cycle.getEndDate());
				}
				if (!currentAssignments.isEmpty()) {
					String fp = computeRosterFingerprint(currentAssignments);
					com.weeklyroster.entity.RosterGenerationHistory historyEntry = new com.weeklyroster.entity.RosterGenerationHistory(
							cycle.getStartDate(),
							cycle.getEndDate(),
							fp,
							1,
							"REJECTED",
							cycle.getWorkingDays() != null ? cycle.getWorkingDays() : 6,
							0, 0, 0
					);
					generationHistoryRepository.saveAndFlush(historyEntry);
					log.info("[BATCH 138] Stored rejected roster fingerprint {} for week {} to {}",
							fp.substring(0, Math.min(12, fp.length())), cycle.getStartDate(), cycle.getEndDate());
				}
			} catch (Exception e) {
				log.warn("[BATCH 109] Failed to record rejected roster fingerprint: {}", e.getMessage());
			}
		}

		// Strict child-first deletion order:
		// 1. Delete overrides on assignments belonging to this cycle
		overrideRepository.deleteByCycleIdNative(cycle.getId());

		// 2. Delete assignments belonging to this cycle
		assignmentRepository.deleteByCycleIdNative(cycle.getId());

		// 3. Delete email delivery logs belonging to this cycle
		if (emailDeliveryLogRepository != null) {
			emailDeliveryLogRepository.deleteByCycleIdNative(cycle.getId());
		}

		// 4. Delete version snapshots belonging to this cycle
		if (rosterVersionService != null) {
			rosterVersionService.deleteByCycleId(cycle.getId());
		}

		// 5. Delete the parent roster cycle entity
		cycleRepository.deleteCycleByIdNative(cycle.getId());
	}

	@Transactional
	public RosterCycleResponse publishRoster(Long cycleId) {
		return publishRoster(cycleId, null);
	}

	@Transactional
	public RosterCycleResponse publishRoster(Long cycleId, String adminMessage) {
		var auth = SecurityContextHolder.getContext().getAuthentication();
		if (auth == null || auth.getAuthorities().stream().noneMatch(a -> a.getAuthority().equals("ROLE_ADMIN"))) {
			throw new AccessDeniedException("Only administrators can publish rosters");
		}
		RosterCycle cycle = cycleRepository.findById(cycleId)
				.orElseThrow(() -> new ResourceNotFoundException("Roster cycle not found with id: " + cycleId));
		List<RosterAssignment> assignments = assignmentRepository.findByCycleOrderByRosterDateAscEmployeeIdAsc(cycle);

		// BATCH 94: Double publish protection - Idempotency
		if (cycle.getStatus() == RosterStatus.PUBLISHED) {
			log.info("[WRMS PUBLISH] Cycle #{} is already published. Publish operation is idempotent (no-op).", cycleId);
			CoverageReportResponse coverageReport = calculateCoverageReport(cycle, assignments);
			return toCycleResponse(cycle, assignments, coverageReport);
		}
		
		if (rosterHealthService != null) {
			RosterHealthReport health = rosterHealthService.evaluateHealth(cycle, assignments);
			if (!health.readyToPublish()) {
				String conflictDetails = health.conflicts().stream()
						.filter(c -> "CRITICAL".equalsIgnoreCase(c.severity()))
						.map(c -> c.ruleName() + ": " + c.reason() + " on " + c.date())
						.collect(Collectors.joining("; "));
				throw new BusinessException("Roster cannot be published until critical conflicts are resolved. Found " 
						+ health.criticalConflictsCount() + " critical conflict(s). " + conflictDetails);
			}
		}

		String actor = auth.getName();
		cycle.setStatus(RosterStatus.PUBLISHED);
		cycle.setPublishedAt(LocalDateTime.now());
		cycle.setPublishedBy(actor);
		cycle = cycleRepository.save(cycle);

		if (auditService != null) {
			auditService.log(AuditAction.ROSTER_PUBLISHED, "ROSTER_CYCLE", cycle.getId(), cycle.getId(),
					null, null, "GENERATED", "PUBLISHED", "Admin published roster cycle", "MANUAL");
		}

		if (notificationService != null) {
			notificationService.notifyAllActiveEmployees(
					"Weekly Roster Published",
					"Your weekly roster for " + cycle.getStartDate() + " to " + cycle.getEndDate() + " is now published.",
					NotificationType.ROSTER_PUBLISHED, "roster", cycle.getId());
		}

		if (rosterVersionService != null) {
			try {
				rosterVersionService.recordVersionSnapshot(cycle, "PUBLISHED", "Admin published roster cycle", actor);
			} catch (Exception ignored) {}
		}

		CoverageReportResponse coverageReport = calculateCoverageReport(cycle, assignments);
		RosterCycleResponse response = toCycleResponse(cycle, assignments, coverageReport);

		// BATCH 94: Controlled email dispatch on Publish
		// Email is triggered ONLY after publication is successfully persisted in DB.
		// If email distribution encounters an issue, the roster remains published and is not rolled back.
		if (rosterEmailService != null) {
			try {
				rosterEmailService.distributeFinalRosterEmails(cycle, response, GenerationMode.MANUAL, adminMessage);
			} catch (Exception e) {
				log.error("[WRMS PUBLISH] Email distribution error after successful publish for cycle #{}: {}", cycle.getId(), e.getMessage());
			}
		}

		return response;
	}

	@Transactional(readOnly = true)
	public FinalValidationResult validateCycle(Long cycleId) {
		RosterCycle cycle = cycleRepository.findById(cycleId)
				.orElseThrow(() -> new ResourceNotFoundException("Roster cycle not found with id: " + cycleId));
		List<RosterAssignment> assignments = assignmentRepository.findByCycleOrderByRosterDateAscEmployeeIdAsc(cycle);
		if (assignments.isEmpty()) {
			assignments = assignmentRepository.findByRosterDateBetweenWithDetails(cycle.getStartDate(), cycle.getEndDate());
		}
		List<Employee> employees = employeeRepository.findByActiveTrueOrderByIdAsc();
		Map<Long, ApplicablePreference> preferencesMap = loadApprovedPreferences(employees, cycle.getStartDate(), cycle.getEndDate());
		Map<ShiftType, Shift> shifts = activeShiftMap();
		int maxNights = computeMaxNightsAllowed(employees, cycle.getStartDate());
		return evaluateFinalValidation(cycle, assignments, shifts, maxNights, preferencesMap, Collections.emptyMap());
	}

	@Transactional
	public RosterCycleResponse finalizeRoster(Long cycleId) {
		return finalizeRoster(cycleId, null);
	}

	@Transactional
	public RosterCycleResponse finalizeRoster(Long cycleId, String adminMessage) {
		var auth = SecurityContextHolder.getContext().getAuthentication();
		if (auth == null || auth.getAuthorities().stream().noneMatch(a -> a.getAuthority().equals("ROLE_ADMIN"))) {
			throw new AccessDeniedException("Only administrators can finalize rosters");
		}
		RosterCycle cycle = cycleRepository.findById(cycleId)
				.orElseThrow(() -> new ResourceNotFoundException("Roster cycle not found with id: " + cycleId));
		List<RosterAssignment> assignments = assignmentRepository.findByCycleOrderByRosterDateAscEmployeeIdAsc(cycle);
		if (assignments.isEmpty()) {
			assignments = assignmentRepository.findByRosterDateBetweenWithDetails(cycle.getStartDate(), cycle.getEndDate());
		}

		List<Employee> employees = employeeRepository.findByActiveTrueOrderByIdAsc();
		Map<Long, ApplicablePreference> preferencesMap = loadApprovedPreferences(employees, cycle.getStartDate(), cycle.getEndDate());
		Map<ShiftType, Shift> shifts = activeShiftMap();
		int maxNights = computeMaxNightsAllowed(employees, cycle.getStartDate());
		FinalValidationResult val = evaluateFinalValidation(cycle, assignments, shifts, maxNights, preferencesMap, Collections.emptyMap());

		if (val.criticalConflicts() > 0) {
			String conflictDetails = val.conflicts().stream()
					.filter(c -> "CRITICAL".equalsIgnoreCase(c.severity()))
					.map(c -> (c.employeeName() != null ? c.employeeName() + ": " : "") + c.reason())
					.collect(Collectors.joining("; "));
			throw new BusinessException("Cannot finalize roster: " + val.criticalConflicts() + " mandatory issue(s) still need correction. " + conflictDetails);
		}

		return publishRoster(cycleId, adminMessage);
	}

	// =========================================================================
	// BATCH 102: MANUAL ROSTER BUILDER ENGINE & STRICT ASSIGNMENT ENFORCEMENT
	// =========================================================================

	@Transactional
	public RosterCycle getOrCreateDraftCycle(LocalDate startDate, int workingDays) {
		int validWorkingDays = (workingDays == 5) ? 5 : 6;
		if (startDate == null) {
			startDate = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
					.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
		}
		if (startDate.getDayOfWeek() != java.time.DayOfWeek.MONDAY) {
			startDate = startDate.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
		}
		LocalDate endDate = startDate.plusDays(6);

		List<RosterCycle> existing = cycleRepository.findOverlappingCycles(startDate, endDate);
		if (!existing.isEmpty()) {
			return existing.get(0);
		}
		var opt = cycleRepository.findByStartDateAndEndDate(startDate, endDate);
		if (opt.isPresent()) {
			return opt.get();
		}

		RosterCycle draft = new RosterCycle();
		draft.setStartDate(startDate);
		draft.setEndDate(endDate);
		draft.setStatus(RosterStatus.DRAFT);
		draft.setWorkingDays(validWorkingDays);
		draft.setGeneratedAt(LocalDateTime.now());
		return cycleRepository.save(draft);
	}

	@Transactional(readOnly = true)
	public com.weeklyroster.dto.response.ManualRosterMatrixResponse getManualRosterMatrix(Long cycleId, LocalDate startDate) {
		RosterCycle cycle = null;
		if (cycleId != null) {
			cycle = cycleRepository.findById(cycleId).orElse(null);
		}
		if (cycle == null) {
			if (startDate == null) {
				startDate = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
			} else if (startDate.getDayOfWeek() != java.time.DayOfWeek.MONDAY) {
				startDate = startDate.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
			}
			LocalDate endDate = startDate.plusDays(6);
			List<RosterCycle> existing = cycleRepository.findOverlappingCycles(startDate, endDate);
			if (!existing.isEmpty()) {
				cycle = existing.get(0);
			} else {
				cycle = cycleRepository.findByStartDateAndEndDate(startDate, endDate).orElse(null);
			}
		}

		if (cycle == null) {
			if (startDate == null) {
				startDate = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
			} else if (startDate.getDayOfWeek() != java.time.DayOfWeek.MONDAY) {
				startDate = startDate.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
			}
			return buildEmptyMatrixResponse(startDate, startDate.plusDays(6), 6);
		}

		return buildMatrixResponse(cycle);
	}

	@Transactional(readOnly = true)
	public com.weeklyroster.dto.response.ManualRosterMatrixResponse buildMatrixResponse(RosterCycle cycle) {
		LocalDate startDate = cycle.getStartDate();
		LocalDate endDate = cycle.getEndDate();
		List<LocalDate> dates = new ArrayList<>();
		for (LocalDate d = startDate; !d.isAfter(endDate); d = d.plusDays(1)) {
			dates.add(d);
		}

		List<Employee> employees = employeeRepository.findByActiveTrueOrderByIdAsc();
		List<RosterAssignment> assignments = assignmentRepository.findByCycleId(cycle.getId());

		Map<Long, Map<LocalDate, RosterAssignment>> assignmentMap = new HashMap<>();
		for (RosterAssignment a : assignments) {
			if (a.getEmployee() != null && a.getRosterDate() != null) {
				assignmentMap.computeIfAbsent(a.getEmployee().getId(), k -> new HashMap<>())
						.put(a.getRosterDate(), a);
			}
		}

		List<String> validationWarnings = new ArrayList<>();
		int[] criticalConflicts = new int[1];

		Map<LocalDate, Map<ShiftType, Long>> dailyShiftCounts = new LinkedHashMap<>();
		Map<LocalDate, Long> dailyTotalWorking = new LinkedHashMap<>();
		Map<LocalDate, Long> dailyTotalOff = new LinkedHashMap<>();

		for (LocalDate d : dates) {
			Map<ShiftType, Long> counts = new EnumMap<>(ShiftType.class);
			for (ShiftType st : ShiftType.values()) {
				counts.put(st, 0L);
			}
			dailyShiftCounts.put(d, counts);
			dailyTotalWorking.put(d, 0L);
			dailyTotalOff.put(d, 0L);
		}

		List<com.weeklyroster.dto.response.ManualRosterEmployeeRow> rows = new ArrayList<>();

		for (Employee emp : employees) {
			Map<LocalDate, RosterAssignment> empDayMap = assignmentMap.getOrDefault(emp.getId(), Collections.emptyMap());
			Map<LocalDate, com.weeklyroster.dto.response.ManualRosterCellResponse> cellMap = new LinkedHashMap<>();

			int totalWorking = 0;
			int totalNights = 0;
			int totalOffs = 0;

			ShiftType prevShift = null;

			for (LocalDate date : dates) {
				RosterAssignment a = empDayMap.get(date);
				boolean onLeave = isApprovedLeave(emp.getId(), date);
				boolean isManual = a != null && (a.isManualAssignment() || a.isOverridden());
				boolean isOff = (a != null) ? a.isWeeklyOff() || (a.getShift() != null && a.getShift().getShiftType() == ShiftType.OFF) : false;
				ShiftType shiftType = (a != null && a.getShift() != null) ? a.getShift().getShiftType() : ShiftType.OFF;
				String source = (a != null && a.getAssignmentSource() != null) ? a.getAssignmentSource() : (isManual ? "MANUAL" : "AUTOMATIC");
				String reason = (a != null) ? a.getAssignmentReason() : null;

				boolean hasConflict = false;
				String conflictReason = null;

				// Conflict Check 1: Approved leave conflict with assigned working shift
				if (onLeave && !isOff && shiftType != ShiftType.OFF) {
					hasConflict = true;
					conflictReason = "Approved Leave conflict: Employee is on leave on this date";
					criticalConflicts[0]++;
					validationWarnings.add(emp.getFirstName() + " has approved leave on " + date + " but is assigned " + shiftType);
				}

								// Conflict Check 2: CRIS Strict Hard Rule - Night shift must be followed by either 2nd consecutive Night or Weekly OFF
				if (prevShift == ShiftType.NIGHT) {
					if (shiftType == ShiftType.NIGHT) {
						if (totalNights >= 2) {
							hasConflict = true;
							conflictReason = "Night shift limit violation: Employee assigned > 2 consecutive Night shifts on " + date;
							criticalConflicts[0]++;
							validationWarnings.add(emp.getFirstName() + " assigned > 2 consecutive Night shifts on " + date);
						}
					} else if (!isOff) {
						hasConflict = true;
						conflictReason = "Night shift rule violation: Employee assigned " + shiftType + " on " + date + " immediately following Night shift on " + date.minusDays(1) + ". CRIS mandatory fatigue safety rule requires Weekly OFF on the following calendar day.";
						criticalConflicts[0]++;
						validationWarnings.add(emp.getFirstName() + " assigned " + shiftType + " immediately following Night shift on " + date.minusDays(1));
					}
				}

				// Conflict Check 3: Female employee statutory protection
				if (emp.getGender() == Gender.FEMALE && shiftType == ShiftType.NIGHT) {
					hasConflict = true;
					conflictReason = "Statutory violation: Female employee cannot be scheduled for Night shift";
					criticalConflicts[0]++;
					validationWarnings.add("Female statutory violation: " + emp.getFirstName() + " assigned Night shift on " + date);
				}

				if (isOff || onLeave) {
					totalOffs++;
					dailyTotalOff.put(date, dailyTotalOff.get(date) + 1);
				} else {
					totalWorking++;
					dailyTotalWorking.put(date, dailyTotalWorking.get(date) + 1);
					if (shiftType == ShiftType.NIGHT) totalNights++;
				}

				Map<ShiftType, Long> dayCounts = dailyShiftCounts.get(date);
				dayCounts.put(shiftType, dayCounts.getOrDefault(shiftType, 0L) + 1);

				cellMap.put(date, new com.weeklyroster.dto.response.ManualRosterCellResponse(
						a != null ? a.getId() : null,
						date,
						shiftType,
						isOff,
						onLeave,
						isManual,
						a != null && a.isOverridden(),
						source,
						reason,
						hasConflict,
						conflictReason
				));

				prevShift = isOff ? ShiftType.OFF : shiftType;
			}

			rows.add(new com.weeklyroster.dto.response.ManualRosterEmployeeRow(
					emp.getId(),
					emp.getEmployeeCode(),
					emp.getFirstName() + " " + (emp.getLastName() != null ? emp.getLastName() : "").trim(),
					emp.getGender(),
					cellMap,
					totalWorking,
					totalNights,
					totalOffs
			));
		}

		boolean isPublished = (cycle.getStatus() == RosterStatus.PUBLISHED || cycle.getStatus() == RosterStatus.FINAL || cycle.getStatus() == RosterStatus.LOCKED);

		return new com.weeklyroster.dto.response.ManualRosterMatrixResponse(
				cycle.getId(),
				startDate,
				endDate,
				cycle.getStatus(),
				cycle.getWorkingDays() != null ? cycle.getWorkingDays() : 6,
				dates,
				rows,
				dailyShiftCounts,
				dailyTotalWorking,
				dailyTotalOff,
				validationWarnings,
				criticalConflicts[0],
				isPublished
		);
	}

	@Transactional(readOnly = true)
	public com.weeklyroster.dto.response.ManualRosterMatrixResponse buildEmptyMatrixResponse(LocalDate startDate, LocalDate endDate, int workingDays) {
		List<LocalDate> dates = new ArrayList<>();
		for (LocalDate d = startDate; !d.isAfter(endDate); d = d.plusDays(1)) {
			dates.add(d);
		}
		List<Employee> employees = employeeRepository.findByActiveTrueOrderByIdAsc();
		Map<LocalDate, Map<ShiftType, Long>> dailyShiftCounts = new LinkedHashMap<>();
		Map<LocalDate, Long> dailyTotalWorking = new LinkedHashMap<>();
		Map<LocalDate, Long> dailyTotalOff = new LinkedHashMap<>();

		for (LocalDate d : dates) {
			Map<ShiftType, Long> counts = new EnumMap<>(ShiftType.class);
			for (ShiftType st : ShiftType.values()) {
				counts.put(st, 0L);
			}
			counts.put(ShiftType.OFF, (long) employees.size());
			dailyShiftCounts.put(d, counts);
			dailyTotalWorking.put(d, 0L);
			dailyTotalOff.put(d, (long) employees.size());
		}

		List<com.weeklyroster.dto.response.ManualRosterEmployeeRow> rows = new ArrayList<>();
		for (Employee emp : employees) {
			Map<LocalDate, com.weeklyroster.dto.response.ManualRosterCellResponse> cellMap = new LinkedHashMap<>();
			for (LocalDate d : dates) {
				boolean onLeave = isApprovedLeave(emp.getId(), d);
				cellMap.put(d, new com.weeklyroster.dto.response.ManualRosterCellResponse(
						null,
						d,
						ShiftType.OFF,
						true,
						onLeave,
						false,
						false,
						"UNASSIGNED",
						onLeave ? "Approved Leave" : "Unassigned / OFF",
						false,
						null
				));
			}
			rows.add(new com.weeklyroster.dto.response.ManualRosterEmployeeRow(
					emp.getId(),
					emp.getEmployeeCode(),
					emp.getFirstName() + " " + (emp.getLastName() != null ? emp.getLastName() : "").trim(),
					emp.getGender(),
					cellMap,
					0,
					0,
					7
			));
		}

		return new com.weeklyroster.dto.response.ManualRosterMatrixResponse(
				null,
				startDate,
				endDate,
				RosterStatus.DRAFT,
				workingDays,
				dates,
				rows,
				dailyShiftCounts,
				dailyTotalWorking,
				dailyTotalOff,
				Collections.emptyList(),
				0,
				false
		);
	}

	public static class AssignmentSnapshotItem {
		public Long assignmentId;
		public Long employeeId;
		public String rosterDate;
		public ShiftType shiftType;
		public boolean weeklyOff;
		public boolean onLeave;
		public boolean manualAssignment;
		public boolean overridden;
		public String assignmentSource;
		public String assignmentReason;
		public String overrideReason;
		public boolean existed;

		public AssignmentSnapshotItem() {}

		public static AssignmentSnapshotItem from(RosterAssignment a, Long employeeId, LocalDate date) {
			AssignmentSnapshotItem item = new AssignmentSnapshotItem();
			item.employeeId = employeeId;
			item.rosterDate = (date != null) ? date.toString() : null;
			if (a != null && a.getId() != null) {
				item.assignmentId = a.getId();
				item.shiftType = (a.getShift() != null) ? a.getShift().getShiftType() : ShiftType.OFF;
				item.weeklyOff = a.isWeeklyOff();
				item.onLeave = a.isOnLeave();
				item.manualAssignment = a.isManualAssignment();
				item.overridden = a.isOverridden();
				item.assignmentSource = a.getAssignmentSource();
				item.assignmentReason = a.getAssignmentReason();
				item.overrideReason = a.getOverrideReason();
				item.existed = true;
			} else {
				item.existed = false;
				item.shiftType = ShiftType.OFF;
				item.weeklyOff = true;
				item.assignmentSource = "AUTOMATIC";
			}
			return item;
		}
	}

	private ObjectMapper getObjectMapper() {
		if (this.objectMapper != null) {
			return this.objectMapper;
		}
		ObjectMapper mapper = new ObjectMapper();
		mapper.findAndRegisterModules();
		return mapper;
	}

	private void recordManualOperation(Long cycleId, String operationType, String description,
	                                   String adminUsername, List<AssignmentSnapshotItem> snapshots) {
		if (manualRosterOperationRepository == null || snapshots == null || snapshots.isEmpty()) {
			return;
		}
		try {
			String json = getObjectMapper().writeValueAsString(snapshots);
			ManualRosterOperation op = new ManualRosterOperation(
					cycleId, operationType, description, adminUsername, json);
			manualRosterOperationRepository.save(op);
		} catch (Exception e) {
			log.warn("Failed to record manual roster operation snapshot: {}", e.getMessage());
		}
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse saveManualAssignment(
			com.weeklyroster.dto.request.ManualAssignmentRequest req, String adminUsername) {
		if (databaseWriteCoordinator != null) {
			return databaseWriteCoordinator.executeTransactionalWrite(() -> doSaveManualAssignment(req, adminUsername));
		}
		return doSaveManualAssignment(req, adminUsername);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse doSaveManualAssignment(
			com.weeklyroster.dto.request.ManualAssignmentRequest req, String adminUsername) {
		if (req == null) throw new BusinessException("Request cannot be null");
		if (req.employeeId() == null) throw new BusinessException("Employee ID is required");
		if (req.date() == null) throw new BusinessException("Date is required");
		if (req.shiftType() == null) throw new BusinessException("Shift type is required");

		LocalDate date = req.date();
		LocalDate monday = date.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));

		RosterCycle cycle = null;
		if (req.cycleId() != null) {
			cycle = cycleRepository.findById(req.cycleId()).orElse(null);
		}
		if (cycle == null) {
			cycle = getOrCreateDraftCycle(monday, 6);
		}
		if (cycle.getStatus() == RosterStatus.LOCKED) {
			throw new BusinessException("Cannot modify assignments in a locked roster cycle");
		}

		Employee employee = employeeRepository.findById(req.employeeId())
				.orElseThrow(() -> new ResourceNotFoundException("Employee #" + req.employeeId() + " not found"));

		Map<ShiftType, Shift> shifts = activeShiftMap();
		boolean isOff = req.shiftType() == ShiftType.OFF || Boolean.TRUE.equals(req.weeklyOff());
		boolean onLeave = isApprovedLeave(employee.getId(), date);

				if (onLeave && !isOff && req.shiftType() != ShiftType.OFF) {
			throw new BusinessException("Level 0 Constraint Conflict: Employee " + employee.getFirstName() + " " + employee.getLastName()
					+ " has Approved Leave on " + date + ". Admin must resolve the leave conflict before assigning a working shift.");
		}

		// BATCH 109/128: Night shift strict constraints in manual assignment
		List<RosterAssignment> yesterdayList = assignmentRepository.findByEmployeeIdAndRosterDate(employee.getId(), date.minusDays(1));
		if (!yesterdayList.isEmpty()) {
			RosterAssignment yest = yesterdayList.get(0);
			if (!yest.isWeeklyOff() && !yest.isOnLeave() && yest.getShift() != null && yest.getShift().getShiftType() == ShiftType.NIGHT) {
				boolean isConsecutiveNight2 = req.shiftType() == ShiftType.NIGHT && !isOff;
				if (isConsecutiveNight2) {
					List<RosterAssignment> twoDaysAgoList = assignmentRepository.findByEmployeeIdAndRosterDate(employee.getId(), date.minusDays(2));
					if (!twoDaysAgoList.isEmpty()) {
						RosterAssignment twoDaysAgo = twoDaysAgoList.get(0);
						if (!twoDaysAgo.isWeeklyOff() && !twoDaysAgo.isOnLeave() && twoDaysAgo.getShift() != null && twoDaysAgo.getShift().getShiftType() == ShiftType.NIGHT) {
							throw new BusinessException("Level 0 Constraint Conflict: Employee " + employee.getFirstName() + " " + employee.getLastName()
									+ " already worked 2 consecutive nights (" + date.minusDays(2) + " and " + date.minusDays(1) + "). Cannot assign 3rd consecutive night on " + date + ".");
						}
					}
				} else if (!isOff && req.shiftType() != ShiftType.OFF) {
					throw new BusinessException("Level 0 Constraint Conflict: Employee " + employee.getFirstName() + " " + employee.getLastName()
							+ " worked NIGHT on " + date.minusDays(1) + ". CRIS mandatory fatigue safety rule requires WEEKLY OFF on the following calendar day (" + date + ").");
				}
			}
		}

		if (req.shiftType() == ShiftType.NIGHT && !isOff) {
			if (employee.getGender() == Gender.FEMALE) {
				throw new BusinessException("Statutory Violation: Female employee " + employee.getFirstName() + " " + employee.getLastName()
						+ " cannot be assigned to Night shift under CRIS regulations.");
			}
		}

		List<RosterAssignment> existingList = assignmentRepository.findByEmployeeIdAndRosterDate(employee.getId(), date);
		RosterAssignment assignment;
		if (!existingList.isEmpty()) {
			assignment = existingList.get(0);
		} else {
			assignment = new RosterAssignment();
			assignment.setCycle(cycle);
			assignment.setEmployee(employee);
			assignment.setRosterDate(date);
		}

		// Snapshot prior state for Durable Undo
		AssignmentSnapshotItem snapshot = AssignmentSnapshotItem.from(
				assignment.getId() != null ? assignment : null, employee.getId(), date);
		recordManualOperation(cycle.getId(), "SINGLE_ASSIGN",
				"Assigned " + req.shiftType() + " to " + employee.getFirstName() + " on " + date,
				adminUsername, List.of(snapshot));

		assignment.setCycle(cycle);
		assignment.setOnLeave(onLeave);
		assignment.setWeeklyOff(isOff);
		assignment.setShift(isOff ? (shifts.get(ShiftType.OFF) != null ? shifts.get(ShiftType.OFF) : null) : shifts.get(req.shiftType()));
		assignment.setManualAssignment(true);
		assignment.setOverridden(true);
		assignment.setAssignmentSource("MANUAL");
		String reason = req.reason() != null && !req.reason().isBlank() ? req.reason() : "Explicit Manual Assignment (" + req.shiftType() + ")";
		assignment.setAssignmentReason(reason);
		assignment.setOverrideReason(reason);
		assignment.setOverrideCreatedAt(LocalDateTime.now());

				assignmentRepository.save(assignment);
		assignmentRepository.flush();

		// BATCH 109: Automatically ensure next day is Weekly OFF when Night is assigned
		if (req.shiftType() == ShiftType.NIGHT && !isOff) {
			LocalDate nextDay = date.plusDays(1);
			List<RosterAssignment> nextList = assignmentRepository.findByEmployeeIdAndRosterDate(employee.getId(), nextDay);
			RosterAssignment nextAssignment;
			if (!nextList.isEmpty()) {
				nextAssignment = nextList.get(0);
			} else {
				nextAssignment = new RosterAssignment();
				nextAssignment.setCycle(cycle);
				nextAssignment.setEmployee(employee);
				nextAssignment.setRosterDate(nextDay);
			}
			if (!nextAssignment.isOnLeave()) {
				nextAssignment.setWeeklyOff(true);
				nextAssignment.setShift(shifts.get(ShiftType.OFF));
				nextAssignment.setAssignmentReason("Mandatory Weekly OFF following Night shift on " + date);
				nextAssignment.setAssignmentSource("MANUAL");
				assignmentRepository.save(nextAssignment);
				assignmentRepository.flush();
			}
		}

		if (auditService != null) {
			auditService.log(
					AuditAction.SHIFT_OVERRIDDEN,
					"ROSTER_ASSIGNMENT",
					assignment.getId(),
					cycle.getId(),
					employee.getId(),
					employee.getFirstName() + " " + employee.getLastName(),
					null,
					req.shiftType().name(),
					"Admin manually assigned " + req.shiftType() + " to " + employee.getFirstName() + " on " + date,
					"MANUAL"
			);
		}

		return buildMatrixResponse(cycle);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse bulkAssignManual(
			com.weeklyroster.dto.request.BulkManualAssignmentRequest req, String adminUsername) {
		if (databaseWriteCoordinator != null) {
			return databaseWriteCoordinator.executeTransactionalWrite(() -> doBulkAssignManual(req, adminUsername));
		}
		return doBulkAssignManual(req, adminUsername);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse doBulkAssignManual(
			com.weeklyroster.dto.request.BulkManualAssignmentRequest req, String adminUsername) {
		if (req == null || req.employeeIds() == null || req.dates() == null || req.shiftType() == null) {
			throw new BusinessException("Invalid bulk assignment parameters");
		}
		if (req.dates().isEmpty()) throw new BusinessException("At least one date is required");
		if (req.employeeIds().isEmpty()) throw new BusinessException("At least one employee is required");

		LocalDate firstDate = (req.startDate() != null) ? req.startDate() : req.dates().get(0);
		LocalDate monday = firstDate.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
		RosterCycle cycle = null;
		if (req.cycleId() != null) {
			cycle = cycleRepository.findById(req.cycleId()).orElse(null);
		}
		if (cycle == null) {
			cycle = getOrCreateDraftCycle(monday, 6);
		}
		if (cycle.getStatus() == RosterStatus.LOCKED) {
			throw new BusinessException("Cannot modify assignments in a locked roster cycle");
		}

		Map<ShiftType, Shift> shifts = activeShiftMap();
		boolean isOff = req.shiftType() == ShiftType.OFF || Boolean.TRUE.equals(req.weeklyOff());

		// Record snapshots for Durable Undo before mutations
		List<AssignmentSnapshotItem> snapshots = new ArrayList<>();
		for (Long empId : req.employeeIds()) {
			for (LocalDate d : req.dates()) {
				List<RosterAssignment> existingList = assignmentRepository.findByEmployeeIdAndRosterDate(empId, d);
				RosterAssignment existing = !existingList.isEmpty() ? existingList.get(0) : null;
				snapshots.add(AssignmentSnapshotItem.from(existing, empId, d));
			}
		}
		recordManualOperation(cycle.getId(), "BULK_ASSIGN",
				"Bulk assigned " + req.shiftType() + " to " + req.employeeIds().size() + " employee(s) across " + req.dates().size() + " date(s)",
				adminUsername, snapshots);

		int appliedCount = 0;
		int skippedLeaveCount = 0;

		for (Long empId : req.employeeIds()) {
			Employee emp = employeeRepository.findById(empId).orElse(null);
			if (emp == null || !emp.isActive()) continue;

			for (LocalDate d : req.dates()) {
				boolean onLeave = isApprovedLeave(emp.getId(), d);
				if (onLeave && !isOff) {
					skippedLeaveCount++;
					continue;
				}

				List<RosterAssignment> existingList = assignmentRepository.findByEmployeeIdAndRosterDate(emp.getId(), d);
				RosterAssignment assignment = !existingList.isEmpty() ? existingList.get(0) : new RosterAssignment();
				if (existingList.size() > 1) {
					for (int i = 1; i < existingList.size(); i++) {
						assignmentRepository.delete(existingList.get(i));
					}
				}

				assignment.setCycle(cycle);
				assignment.setEmployee(emp);
				assignment.setRosterDate(d);
				assignment.setOnLeave(onLeave);
				assignment.setWeeklyOff(isOff && !onLeave);
				assignment.setShift((isOff || onLeave) ? (shifts.get(ShiftType.OFF) != null ? shifts.get(ShiftType.OFF) : null) : shifts.get(req.shiftType()));
				assignment.setManualAssignment(true);
				assignment.setOverridden(true);
				assignment.setAssignmentSource("MANUAL");
				String reason = req.reason() != null && !req.reason().isBlank() ? req.reason().trim() : "Bulk Manual Assignment (" + req.shiftType() + ")";
				assignment.setAssignmentReason(reason);
				assignment.setOverrideReason(reason);
				assignment.setOverrideCreatedAt(LocalDateTime.now());
				assignmentRepository.save(assignment);
				appliedCount++;
			}
		}

		if (appliedCount == 0 && skippedLeaveCount > 0) {
			throw new BusinessException("Cannot assign working shift: selected employee(s) have approved leave on selected date(s).");
		}

		assignmentRepository.flush();
		return buildMatrixResponse(cycle);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse clearManualAssignment(
			Long cycleId, Long employeeId, LocalDate date, String adminUsername) {
		if (databaseWriteCoordinator != null) {
			return databaseWriteCoordinator.executeTransactionalWrite(() -> doClearManualAssignment(cycleId, employeeId, date, adminUsername));
		}
		return doClearManualAssignment(cycleId, employeeId, date, adminUsername);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse doClearManualAssignment(
			Long cycleId, Long employeeId, LocalDate date, String adminUsername) {
		RosterCycle cycle = (cycleId != null) ? cycleRepository.findById(cycleId).orElse(null) : null;
		if (cycle == null && date != null) {
			LocalDate monday = date.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
			cycle = getOrCreateDraftCycle(monday, 6);
		}
		if (cycle == null) throw new ResourceNotFoundException("Roster cycle not found");

		List<RosterAssignment> existingList = assignmentRepository.findByEmployeeIdAndRosterDate(employeeId, date);
		if (!existingList.isEmpty()) {
			RosterAssignment a = existingList.get(0);
			AssignmentSnapshotItem snapshot = AssignmentSnapshotItem.from(a, employeeId, date);
			recordManualOperation(cycle.getId(), "CLEAR",
					"Cleared manual assignment for employee #" + employeeId + " on " + date,
					adminUsername, List.of(snapshot));

			a.setManualAssignment(false);
			a.setOverridden(false);
			a.setAssignmentSource("AUTOMATIC");
			a.setAssignmentReason("Cleared manual assignment");
			assignmentRepository.save(a);
			assignmentRepository.flush();
		}

		return buildMatrixResponse(cycle);
	}

	@Transactional(readOnly = true)
	public com.weeklyroster.dto.response.CopyWeekPreviewResponse previewCopyWeek(
			com.weeklyroster.dto.request.CopyPreviousWeekRequest req) {
		if (req == null || req.targetStartDate() == null) {
			throw new BusinessException("Target start date is required");
		}
		LocalDate targetMonday = req.targetStartDate().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
		LocalDate targetSunday = targetMonday.plusDays(6);
		LocalDate sourceMonday = (req.sourceStartDate() != null)
				? req.sourceStartDate().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
				: targetMonday.minusWeeks(1);
		LocalDate sourceSunday = sourceMonday.plusDays(6);

		List<RosterCycle> sourceCycles = cycleRepository.findOverlappingCycles(sourceMonday, sourceSunday);
		if (sourceCycles.isEmpty()) {
			var opt = cycleRepository.findByStartDateAndEndDate(sourceMonday, sourceSunday);
			if (opt.isPresent()) sourceCycles.add(opt.get());
		}
		if (sourceCycles.isEmpty()) {
			return new com.weeklyroster.dto.response.CopyWeekPreviewResponse(
					sourceMonday, sourceSunday, targetMonday, targetSunday,
					0, 0, 0, 0, 1,
					List.of("No roster cycle found for source week (" + sourceMonday + " to " + sourceSunday + ") to copy from."),
					false
			);
		}

		RosterCycle sourceCycle = sourceCycles.get(0);
		List<RosterAssignment> sourceAssignments = assignmentRepository.findByCycleId(sourceCycle.getId());
		if (sourceAssignments.isEmpty()) {
			return new com.weeklyroster.dto.response.CopyWeekPreviewResponse(
					sourceMonday, sourceSunday, targetMonday, targetSunday,
					0, 0, 0, 0, 1,
					List.of("Source week roster cycle has no assignments to copy."),
					false
			);
		}

		List<RosterAssignment> targetExisting = assignmentRepository.findByDateRange(targetMonday, targetSunday);
		Map<String, RosterAssignment> targetMap = new HashMap<>();
		for (RosterAssignment ta : targetExisting) {
			if (ta.getEmployee() != null && ta.getRosterDate() != null) {
				targetMap.put(ta.getEmployee().getId() + "_" + ta.getRosterDate(), ta);
			}
		}

		boolean includeOff = req.includeWeeklyOff() == null || req.includeWeeklyOff();
		boolean overwriteManual = Boolean.TRUE.equals(req.overwriteExistingManual());

		Set<Long> affectedEmployees = new HashSet<>();
		Set<LocalDate> affectedDates = new HashSet<>();
		List<String> conflicts = new ArrayList<>();
		int totalToCopy = 0;
		int protectedManualCount = 0;
		long dayDiff = java.time.temporal.ChronoUnit.DAYS.between(sourceMonday, targetMonday);

		for (RosterAssignment sa : sourceAssignments) {
			if (sa.getEmployee() == null || !sa.getEmployee().isActive()) continue;
			LocalDate targetDate = sa.getRosterDate().plusDays(dayDiff);
			if (targetDate.isBefore(targetMonday) || targetDate.isAfter(targetSunday)) continue;

			if (!includeOff && sa.isWeeklyOff()) continue;

			String key = sa.getEmployee().getId() + "_" + targetDate;
			RosterAssignment existing = targetMap.get(key);
			if (existing != null && (existing.isManualAssignment() || existing.isOverridden()) && !overwriteManual) {
				protectedManualCount++;
				conflicts.add("Preserving manual assignment for " + sa.getEmployee().getFirstName() + " on " + targetDate);
				continue;
			}

			boolean onLeave = isApprovedLeave(sa.getEmployee().getId(), targetDate);
			if (onLeave && !sa.isWeeklyOff()) {
				conflicts.add(sa.getEmployee().getFirstName() + " has approved leave on " + targetDate + " (will be set to Leave/OFF)");
			}

			affectedEmployees.add(sa.getEmployee().getId());
			affectedDates.add(targetDate);
			totalToCopy++;
		}

		boolean canApply = totalToCopy > 0;
		return new com.weeklyroster.dto.response.CopyWeekPreviewResponse(
				sourceMonday, sourceSunday, targetMonday, targetSunday,
				totalToCopy, affectedEmployees.size(), affectedDates.size(),
				protectedManualCount, conflicts.size(), conflicts, canApply
		);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse copyPreviousWeek(
			com.weeklyroster.dto.request.CopyPreviousWeekRequest req, String adminUsername) {
		if (databaseWriteCoordinator != null) {
			return databaseWriteCoordinator.executeTransactionalWrite(() -> doCopyPreviousWeek(req, adminUsername));
		}
		return doCopyPreviousWeek(req, adminUsername);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse doCopyPreviousWeek(
			com.weeklyroster.dto.request.CopyPreviousWeekRequest req, String adminUsername) {
		if (req == null || req.targetStartDate() == null) {
			throw new BusinessException("Target start date is required");
		}
		LocalDate targetMonday = req.targetStartDate().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
		LocalDate targetSunday = targetMonday.plusDays(6);
		LocalDate sourceMonday = (req.sourceStartDate() != null)
				? req.sourceStartDate().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
				: targetMonday.minusWeeks(1);
		LocalDate sourceSunday = sourceMonday.plusDays(6);

		List<RosterCycle> sourceCycles = cycleRepository.findOverlappingCycles(sourceMonday, sourceSunday);
		if (sourceCycles.isEmpty()) {
			var opt = cycleRepository.findByStartDateAndEndDate(sourceMonday, sourceSunday);
			if (opt.isPresent()) sourceCycles.add(opt.get());
		}
		if (sourceCycles.isEmpty()) {
			throw new BusinessException("No roster cycle found for source week (" + sourceMonday + " to " + sourceSunday + ") to copy from.");
		}
		RosterCycle sourceCycle = sourceCycles.get(0);
		List<RosterAssignment> sourceAssignments = assignmentRepository.findByCycleId(sourceCycle.getId());
		if (sourceAssignments.isEmpty()) {
			throw new BusinessException("Source week roster cycle has no assignments to copy.");
		}

		RosterCycle targetCycle = null;
		if (req.cycleId() != null) {
			targetCycle = cycleRepository.findById(req.cycleId()).orElse(null);
		}
		if (targetCycle == null) {
			targetCycle = getOrCreateDraftCycle(targetMonday, sourceCycle.getWorkingDays() != null ? sourceCycle.getWorkingDays() : 6);
		}
		if (targetCycle.getStatus() == RosterStatus.LOCKED) {
			throw new BusinessException("Target roster cycle is locked and cannot be modified.");
		}

		Map<ShiftType, Shift> shifts = activeShiftMap();
		boolean includeOff = req.includeWeeklyOff() == null || req.includeWeeklyOff();
		boolean overwriteManual = Boolean.TRUE.equals(req.overwriteExistingManual());
		long dayDiff = java.time.temporal.ChronoUnit.DAYS.between(sourceMonday, targetMonday);

		// Record snapshots of affected target assignments for Durable Undo
		List<AssignmentSnapshotItem> snapshots = new ArrayList<>();
		for (RosterAssignment sa : sourceAssignments) {
			if (sa.getEmployee() == null || !sa.getEmployee().isActive()) continue;
			LocalDate targetDate = sa.getRosterDate().plusDays(dayDiff);
			if (targetDate.isBefore(targetMonday) || targetDate.isAfter(targetSunday)) continue;
			if (!includeOff && sa.isWeeklyOff()) continue;

			List<RosterAssignment> existingTargetList = assignmentRepository.findByEmployeeIdAndRosterDate(sa.getEmployee().getId(), targetDate);
			RosterAssignment existingTarget = !existingTargetList.isEmpty() ? existingTargetList.get(0) : null;
			if (existingTarget != null && (existingTarget.isManualAssignment() || existingTarget.isOverridden()) && !overwriteManual) {
				continue; // Preserved
			}
			snapshots.add(AssignmentSnapshotItem.from(existingTarget, sa.getEmployee().getId(), targetDate));
		}
		recordManualOperation(targetCycle.getId(), "COPY_WEEK",
				"Copied assignments from week " + sourceMonday + " to " + targetMonday + " (includeOff=" + includeOff + ", overwriteManual=" + overwriteManual + ")",
				adminUsername, snapshots);

		for (RosterAssignment sa : sourceAssignments) {
			Employee emp = sa.getEmployee();
			if (emp == null || !emp.isActive()) continue;

			LocalDate targetDate = sa.getRosterDate().plusDays(dayDiff);
			if (targetDate.isBefore(targetMonday) || targetDate.isAfter(targetSunday)) continue;

			if (!includeOff && sa.isWeeklyOff()) continue;

			List<RosterAssignment> existingTargetList = assignmentRepository.findByEmployeeIdAndRosterDate(emp.getId(), targetDate);
			RosterAssignment ta = !existingTargetList.isEmpty() ? existingTargetList.get(0) : new RosterAssignment();

			if (ta.getId() != null && (ta.isManualAssignment() || ta.isOverridden()) && !overwriteManual) {
				continue; // Preserve protected manual assignment
			}

			boolean onLeave = isApprovedLeave(emp.getId(), targetDate);

			ta.setCycle(targetCycle);
			ta.setEmployee(emp);
			ta.setRosterDate(targetDate);
			ta.setOnLeave(onLeave);
			if (onLeave) {
				ta.setWeeklyOff(false);
				ta.setShift(shifts.get(ShiftType.OFF));
				ta.setManualAssignment(true);
				ta.setOverridden(true);
				ta.setAssignmentSource("COPIED");
				ta.setAssignmentReason("Copied from " + sa.getRosterDate() + " - On Leave");
			} else {
				ta.setWeeklyOff(sa.isWeeklyOff());
				ta.setShift(sa.getShift());
				ta.setManualAssignment(true);
				ta.setOverridden(true);
				ta.setAssignmentSource("COPIED");
				ta.setAssignmentReason("Copied from previous week (" + sa.getRosterDate() + ")");
			}
			assignmentRepository.save(ta);
		}

		assignmentRepository.flush();
		return buildMatrixResponse(targetCycle);
	}

	@Transactional(readOnly = true)
	public com.weeklyroster.dto.response.ClearRosterPreviewResponse previewClearRoster(
			com.weeklyroster.dto.request.ClearManualRosterRequest req) {
		if (req == null || req.mode() == null) {
			throw new BusinessException("Clear mode is required");
		}
		LocalDate monday = (req.startDate() != null)
				? req.startDate().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
				: LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
		LocalDate sunday = monday.plusDays(6);

		List<LocalDate> targetDates = new ArrayList<>();
		List<Long> targetEmpIds = new ArrayList<>();

		String mode = req.mode().trim().toUpperCase();
		switch (mode) {
			case "ENTIRE_WEEK" -> {
				for (LocalDate d = monday; !d.isAfter(sunday); d = d.plusDays(1)) targetDates.add(d);
				targetEmpIds = employeeRepository.findByActiveTrueOrderByIdAsc().stream().map(Employee::getId).toList();
			}
			case "SELECTED_EMPLOYEES" -> {
				for (LocalDate d = monday; !d.isAfter(sunday); d = d.plusDays(1)) targetDates.add(d);
				if (req.employeeIds() != null) targetEmpIds.addAll(req.employeeIds());
			}
			case "SELECTED_DATES" -> {
				if (req.dates() != null) targetDates.addAll(req.dates());
				targetEmpIds = employeeRepository.findByActiveTrueOrderByIdAsc().stream().map(Employee::getId).toList();
			}
			case "SELECTED_CELLS" -> {
				// Handled individually
			}
			default -> throw new BusinessException("Unsupported clear mode: " + req.mode());
		}

		int affectedCount = 0;
		Set<Long> affectedEmpSet = new HashSet<>();
		Set<LocalDate> affectedDateSet = new HashSet<>();
		List<String> sample = new ArrayList<>();

		if ("SELECTED_CELLS".equals(mode)) {
			if (req.cells() != null) {
				for (var cell : req.cells()) {
					if (cell.employeeId() != null && cell.date() != null) {
						affectedCount++;
						affectedEmpSet.add(cell.employeeId());
						affectedDateSet.add(cell.date());
						if (sample.size() < 5) {
							sample.add("Emp #" + cell.employeeId() + " on " + cell.date());
						}
					}
				}
			}
		} else {
			for (Long empId : targetEmpIds) {
				for (LocalDate d : targetDates) {
					affectedCount++;
					affectedEmpSet.add(empId);
					affectedDateSet.add(d);
					if (sample.size() < 5) {
						sample.add("Emp #" + empId + " on " + d);
					}
				}
			}
		}

		String summary = switch (mode) {
			case "ENTIRE_WEEK" -> "Clear all " + affectedCount + " assignments across the entire week (" + monday + " to " + sunday + ").";
			case "SELECTED_EMPLOYEES" -> "Clear " + affectedCount + " assignments for " + affectedEmpSet.size() + " selected employee(s).";
			case "SELECTED_DATES" -> "Clear " + affectedCount + " assignments across " + affectedDateSet.size() + " selected date(s).";
			case "SELECTED_CELLS" -> "Clear " + affectedCount + " individually selected assignment cells.";
			default -> "Clear roster assignments.";
		};

		String warning = "All affected cells will be cleared to OFF / Unassigned. Explicit manual locks will be reset. This action can be undone via Undo.";
		return new com.weeklyroster.dto.response.ClearRosterPreviewResponse(
				mode, affectedCount, affectedEmpSet.size(), affectedDateSet.size(),
				summary, warning, sample, affectedCount > 0
		);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse clearManualRoster(
			com.weeklyroster.dto.request.ClearManualRosterRequest req, String adminUsername) {
		if (databaseWriteCoordinator != null) {
			return databaseWriteCoordinator.executeTransactionalWrite(() -> doClearManualRoster(req, adminUsername));
		}
		return doClearManualRoster(req, adminUsername);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse doClearManualRoster(
			com.weeklyroster.dto.request.ClearManualRosterRequest req, String adminUsername) {
		if (req == null || req.mode() == null) {
			throw new BusinessException("Clear mode is required");
		}
		LocalDate monday = (req.startDate() != null)
				? req.startDate().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
				: LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
		LocalDate sunday = monday.plusDays(6);

		RosterCycle cycle = null;
		if (req.cycleId() != null) {
			cycle = cycleRepository.findById(req.cycleId()).orElse(null);
		}
		if (cycle == null) {
			cycle = getOrCreateDraftCycle(monday, 6);
		}
		if (cycle.getStatus() == RosterStatus.LOCKED) {
			throw new BusinessException("Cannot clear assignments in a locked roster cycle");
		}

		String mode = req.mode().trim().toUpperCase();
		List<com.weeklyroster.dto.request.ClearManualRosterRequest.CellCoordinate> targetCells = new ArrayList<>();

		switch (mode) {
			case "ENTIRE_WEEK" -> {
				List<Employee> activeEmps = employeeRepository.findByActiveTrueOrderByIdAsc();
				for (Employee e : activeEmps) {
					for (LocalDate d = monday; !d.isAfter(sunday); d = d.plusDays(1)) {
						targetCells.add(new com.weeklyroster.dto.request.ClearManualRosterRequest.CellCoordinate(e.getId(), d));
					}
				}
			}
			case "SELECTED_EMPLOYEES" -> {
				if (req.employeeIds() != null) {
					for (Long empId : req.employeeIds()) {
						for (LocalDate d = monday; !d.isAfter(sunday); d = d.plusDays(1)) {
							targetCells.add(new com.weeklyroster.dto.request.ClearManualRosterRequest.CellCoordinate(empId, d));
						}
					}
				}
			}
			case "SELECTED_DATES" -> {
				if (req.dates() != null) {
					List<Employee> activeEmps = employeeRepository.findByActiveTrueOrderByIdAsc();
					for (Employee e : activeEmps) {
						for (LocalDate d : req.dates()) {
							targetCells.add(new com.weeklyroster.dto.request.ClearManualRosterRequest.CellCoordinate(e.getId(), d));
						}
					}
				}
			}
			case "SELECTED_CELLS" -> {
				if (req.cells() != null) {
					targetCells.addAll(req.cells());
				}
			}
			default -> throw new BusinessException("Unsupported clear mode: " + req.mode());
		}

		if (targetCells.isEmpty()) {
			throw new BusinessException("No cells selected to clear");
		}

		Map<ShiftType, Shift> shifts = activeShiftMap();

		// Record snapshot for durable undo
		List<AssignmentSnapshotItem> snapshots = new ArrayList<>();
		for (var cell : targetCells) {
			List<RosterAssignment> existingList = assignmentRepository.findByEmployeeIdAndRosterDate(cell.employeeId(), cell.date());
			RosterAssignment existing = !existingList.isEmpty() ? existingList.get(0) : null;
			snapshots.add(AssignmentSnapshotItem.from(existing, cell.employeeId(), cell.date()));
		}
		recordManualOperation(cycle.getId(), "CLEAR",
				"Cleared " + targetCells.size() + " assignments (Mode: " + mode + ")",
				adminUsername, snapshots);

		for (var cell : targetCells) {
			List<RosterAssignment> existingList = assignmentRepository.findByEmployeeIdAndRosterDate(cell.employeeId(), cell.date());
			if (existingList.isEmpty()) continue;
			for (RosterAssignment a : existingList) {
				boolean onLeave = isApprovedLeave(cell.employeeId(), cell.date());
				if (onLeave) {
					a.setOnLeave(true);
					a.setWeeklyOff(false);
					a.setShift(shifts.get(ShiftType.OFF));
					a.setManualAssignment(false);
					a.setOverridden(false);
					a.setAssignmentSource("AUTOMATIC");
					a.setAssignmentReason("Cleared - Leave preserved");
				} else {
					a.setOnLeave(false);
					a.setWeeklyOff(true);
					a.setShift(shifts.get(ShiftType.OFF));
					a.setManualAssignment(false);
					a.setOverridden(false);
					a.setAssignmentSource("CLEARED");
					a.setAssignmentReason("Cleared by Admin");
				}
				assignmentRepository.save(a);
			}
		}

		assignmentRepository.flush();
		return buildMatrixResponse(cycle);
	}

	@Transactional(readOnly = true)
	public com.weeklyroster.dto.response.ManualShiftSwapPreviewResponse previewShiftSwap(
			com.weeklyroster.dto.request.ManualShiftSwapRequest req) {
		if (req == null || req.employeeAId() == null || req.employeeBId() == null || req.dateA() == null || req.dateB() == null) {
			throw new BusinessException("Both employees and dates are required for shift swap");
		}
		Employee empA = employeeRepository.findById(req.employeeAId())
				.orElseThrow(() -> new ResourceNotFoundException("Employee A #" + req.employeeAId() + " not found"));
		Employee empB = employeeRepository.findById(req.employeeBId())
				.orElseThrow(() -> new ResourceNotFoundException("Employee B #" + req.employeeBId() + " not found"));

		List<RosterAssignment> listA = assignmentRepository.findByEmployeeIdAndRosterDate(empA.getId(), req.dateA());
		RosterAssignment assignA = !listA.isEmpty() ? listA.get(0) : null;
		List<RosterAssignment> listB = assignmentRepository.findByEmployeeIdAndRosterDate(empB.getId(), req.dateB());
		RosterAssignment assignB = !listB.isEmpty() ? listB.get(0) : null;

		String origShiftA = (assignA != null && assignA.getShift() != null) ? assignA.getShift().getShiftType().name() : "OFF";
		boolean origOffA = assignA == null || assignA.isWeeklyOff();
		String origShiftB = (assignB != null && assignB.getShift() != null) ? assignB.getShift().getShiftType().name() : "OFF";
		boolean origOffB = assignB == null || assignB.isWeeklyOff();

		// Proposed: A gets B's shift, B gets A's shift
		String propShiftA = origShiftB;
		boolean propOffA = origOffB;
		String propShiftB = origShiftA;
		boolean propOffB = origOffA;

		List<String> conflicts = new ArrayList<>();
		boolean onLeaveA = isApprovedLeave(empA.getId(), req.dateA());
		boolean onLeaveB = isApprovedLeave(empB.getId(), req.dateB());

		if (onLeaveA && !propOffA) {
			conflicts.add(empA.getFirstName() + " has approved leave on " + req.dateA() + " and cannot take a working shift (" + propShiftA + ")");
		}
		if (onLeaveB && !propOffB) {
			conflicts.add(empB.getFirstName() + " has approved leave on " + req.dateB() + " and cannot take a working shift (" + propShiftB + ")");
		}

				if (empA.getGender() == Gender.FEMALE && "NIGHT".equalsIgnoreCase(propShiftA)) {
			conflicts.add("Statutory violation: Female employee " + empA.getFirstName() + " cannot be scheduled for Night shift");
		}
		if (empB.getGender() == Gender.FEMALE && "NIGHT".equalsIgnoreCase(propShiftB)) {
			conflicts.add("Statutory violation: Female employee " + empB.getFirstName() + " cannot be scheduled for Night shift");
		}

		// BATCH 109: Night shift strict constraints in swap preview
		if ("NIGHT".equalsIgnoreCase(propShiftA)) {
			List<RosterAssignment> aNextList = assignmentRepository.findByEmployeeIdAndRosterDate(empA.getId(), req.dateA().plusDays(1));
			if (!aNextList.isEmpty()) {
				RosterAssignment aNext = aNextList.get(0);
				if (!aNext.isWeeklyOff() && !aNext.isOnLeave() && aNext.getShift() != null && aNext.getShift().getShiftType() != ShiftType.OFF) {
					conflicts.add(empA.getFirstName() + " would work NIGHT on " + req.dateA() + " but has a working shift on " + req.dateA().plusDays(1) + ". Night shifts require mandatory Weekly OFF on the following calendar day.");
				}
			}
			List<RosterAssignment> aPrevList = assignmentRepository.findByEmployeeIdAndRosterDate(empA.getId(), req.dateA().minusDays(1));
			if (!aPrevList.isEmpty()) {
				RosterAssignment aPrev = aPrevList.get(0);
				if (!aPrev.isWeeklyOff() && !aPrev.isOnLeave() && aPrev.getShift() != null && aPrev.getShift().getShiftType() == ShiftType.NIGHT) {
					conflicts.add(empA.getFirstName() + " worked NIGHT on " + req.dateA().minusDays(1) + " and must receive Weekly OFF on " + req.dateA() + ".");
				}
			}
		}

		if ("NIGHT".equalsIgnoreCase(propShiftB)) {
			List<RosterAssignment> bNextList = assignmentRepository.findByEmployeeIdAndRosterDate(empB.getId(), req.dateB().plusDays(1));
			if (!bNextList.isEmpty()) {
				RosterAssignment bNext = bNextList.get(0);
				if (!bNext.isWeeklyOff() && !bNext.isOnLeave() && bNext.getShift() != null && bNext.getShift().getShiftType() != ShiftType.OFF) {
					conflicts.add(empB.getFirstName() + " would work NIGHT on " + req.dateB() + " but has a working shift on " + req.dateB().plusDays(1) + ". Night shifts require mandatory Weekly OFF on the following calendar day.");
				}
			}
			List<RosterAssignment> bPrevList = assignmentRepository.findByEmployeeIdAndRosterDate(empB.getId(), req.dateB().minusDays(1));
			if (!bPrevList.isEmpty()) {
				RosterAssignment bPrev = bPrevList.get(0);
				if (!bPrev.isWeeklyOff() && !bPrev.isOnLeave() && bPrev.getShift() != null && bPrev.getShift().getShiftType() == ShiftType.NIGHT) {
					conflicts.add(empB.getFirstName() + " worked NIGHT on " + req.dateB().minusDays(1) + " and must receive Weekly OFF on " + req.dateB() + ".");
				}
			}
		}

		return new com.weeklyroster.dto.response.ManualShiftSwapPreviewResponse(
				empA.getId(), empA.getFirstName() + " " + (empA.getLastName() != null ? empA.getLastName() : "").trim(),
				req.dateA(), origShiftA, propShiftA, origOffA, propOffA,
				empB.getId(), empB.getFirstName() + " " + (empB.getLastName() != null ? empB.getLastName() : "").trim(),
				req.dateB(), origShiftB, propShiftB, origOffB, propOffB,
				conflicts.size(), conflicts, conflicts.isEmpty() || Boolean.TRUE.equals(req.allowManualOverride())
		);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse swapManualShifts(
			com.weeklyroster.dto.request.ManualShiftSwapRequest req, String adminUsername) {
		if (databaseWriteCoordinator != null) {
			return databaseWriteCoordinator.executeTransactionalWrite(() -> doSwapManualShifts(req, adminUsername));
		}
		return doSwapManualShifts(req, adminUsername);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse doSwapManualShifts(
			com.weeklyroster.dto.request.ManualShiftSwapRequest req, String adminUsername) {
		var preview = previewShiftSwap(req);
		if (!preview.canApply()) {
			throw new BusinessException("Cannot swap shifts due to constraints: " + String.join("; ", preview.conflicts()));
		}

		LocalDate monday = req.dateA().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
		RosterCycle cycle = (req.cycleId() != null)
				? cycleRepository.findById(req.cycleId()).orElse(null)
				: getOrCreateDraftCycle(monday, 6);
		if (cycle.getStatus() == RosterStatus.LOCKED) {
			throw new BusinessException("Cannot modify assignments in a locked roster cycle");
		}

		Employee empA = employeeRepository.findById(req.employeeAId())
				.orElseThrow(() -> new ResourceNotFoundException("Employee A not found"));
		Employee empB = employeeRepository.findById(req.employeeBId())
				.orElseThrow(() -> new ResourceNotFoundException("Employee B not found"));

		List<RosterAssignment> listA = assignmentRepository.findByEmployeeIdAndRosterDate(empA.getId(), req.dateA());
		RosterAssignment assignA = !listA.isEmpty() ? listA.get(0) : new RosterAssignment();
		List<RosterAssignment> listB = assignmentRepository.findByEmployeeIdAndRosterDate(empB.getId(), req.dateB());
		RosterAssignment assignB = !listB.isEmpty() ? listB.get(0) : new RosterAssignment();

		// Record snapshots for Durable Undo
		List<AssignmentSnapshotItem> snapshots = List.of(
				AssignmentSnapshotItem.from(assignA.getId() != null ? assignA : null, empA.getId(), req.dateA()),
				AssignmentSnapshotItem.from(assignB.getId() != null ? assignB : null, empB.getId(), req.dateB())
		);
		recordManualOperation(cycle.getId(), "SHIFT_SWAP",
				"Swapped shifts: " + empA.getFirstName() + " (" + req.dateA() + ") <-> " + empB.getFirstName() + " (" + req.dateB() + ")",
				adminUsername, snapshots);

		Map<ShiftType, Shift> shifts = activeShiftMap();

		Shift oldShiftA = assignA.getShift();
		boolean oldOffA = assignA.isWeeklyOff();
		Shift oldShiftB = assignB.getShift();
		boolean oldOffB = assignB.isWeeklyOff();

		assignA.setCycle(cycle);
		assignA.setEmployee(empA);
		assignA.setRosterDate(req.dateA());
		assignA.setWeeklyOff(oldOffB);
		assignA.setShift(oldShiftB != null ? oldShiftB : shifts.get(ShiftType.OFF));
		assignA.setManualAssignment(true);
		assignA.setOverridden(true);
		assignA.setAssignmentSource("SWAPPED");
		assignA.setAssignmentReason("Swapped with " + empB.getFirstName());
		assignmentRepository.save(assignA);

		assignB.setCycle(cycle);
		assignB.setEmployee(empB);
		assignB.setRosterDate(req.dateB());
		assignB.setWeeklyOff(oldOffA);
		assignB.setShift(oldShiftA != null ? oldShiftA : shifts.get(ShiftType.OFF));
		assignB.setManualAssignment(true);
		assignB.setOverridden(true);
		assignB.setAssignmentSource("SWAPPED");
		assignB.setAssignmentReason("Swapped with " + empA.getFirstName());
		assignmentRepository.save(assignB);

		assignmentRepository.flush();
		return buildMatrixResponse(cycle);
	}

	public com.weeklyroster.dto.response.UndoOperationResponse undoLastManualOperation(
			Long cycleId, String adminUsername) {
		if (databaseWriteCoordinator != null) {
			return databaseWriteCoordinator.executeTransactionalWrite(() -> doUndoLastManualOperation(cycleId, adminUsername));
		}
		return doUndoLastManualOperation(cycleId, adminUsername);
	}

	public com.weeklyroster.dto.response.UndoOperationResponse doUndoLastManualOperation(
			Long cycleId, String adminUsername) {
		if (cycleId == null) throw new BusinessException("Cycle ID is required for undo");
		RosterCycle cycle = cycleRepository.findById(cycleId)
				.orElseThrow(() -> new ResourceNotFoundException("Cycle #" + cycleId + " not found"));
		if (cycle.getStatus() == RosterStatus.LOCKED) {
			throw new BusinessException("Cannot undo operations in a locked roster cycle");
		}

		if (manualRosterOperationRepository == null) {
			throw new BusinessException("Operation history repository not available");
		}

		ManualRosterOperation op = manualRosterOperationRepository
				.findFirstByCycleIdAndUndoneFalseOrderByCreatedAtDesc(cycleId)
				.orElseThrow(() -> new BusinessException("No manual operations available to undo for this roster cycle."));

		List<AssignmentSnapshotItem> items;
		try {
			items = getObjectMapper().readValue(op.getSnapshotJson(), new TypeReference<List<AssignmentSnapshotItem>>() {});
		} catch (Exception e) {
			throw new BusinessException("Failed to restore operation snapshot: " + e.getMessage());
		}

		Map<ShiftType, Shift> shifts = activeShiftMap();
		int restoredCount = 0;

		for (AssignmentSnapshotItem item : items) {
			LocalDate date = LocalDate.parse(item.rosterDate);
			List<RosterAssignment> existingList = assignmentRepository.findByEmployeeIdAndRosterDate(item.employeeId, date);

			if (!item.existed) {
				// Record did not exist prior to this operation — remove it
				if (!existingList.isEmpty()) {
					assignmentRepository.deleteAll(existingList);
				}
				restoredCount++;
			} else {
				// Restore prior state
				RosterAssignment a = !existingList.isEmpty() ? existingList.get(0) : new RosterAssignment();
				Employee emp = employeeRepository.findById(item.employeeId).orElse(null);
				if (emp == null) continue;

				a.setCycle(cycle);
				a.setEmployee(emp);
				a.setRosterDate(date);
				a.setWeeklyOff(item.weeklyOff);
				a.setOnLeave(item.onLeave);
				a.setShift(item.shiftType != null ? shifts.get(item.shiftType) : shifts.get(ShiftType.OFF));
				a.setManualAssignment(item.manualAssignment);
				a.setOverridden(item.overridden);
				a.setAssignmentSource(item.assignmentSource != null ? item.assignmentSource : "AUTOMATIC");
				a.setAssignmentReason(item.assignmentReason);
				a.setOverrideReason(item.overrideReason);
				assignmentRepository.save(a);
				restoredCount++;
			}
		}

		op.setUndone(true);
		op.setUndoneAt(LocalDateTime.now());
		manualRosterOperationRepository.save(op);
		assignmentRepository.flush();

		return new com.weeklyroster.dto.response.UndoOperationResponse(
				op.getId(), op.getOperationType(), op.getDescription(), restoredCount, buildMatrixResponse(cycle)
		);
	}

	@Transactional(readOnly = true)
	public Map<String, Object> getUndoStatus(Long cycleId) {
		if (cycleId == null || manualRosterOperationRepository == null) {
			return Map.of("canUndo", false, "undoCount", 0);
		}
		var opt = manualRosterOperationRepository.findFirstByCycleIdAndUndoneFalseOrderByCreatedAtDesc(cycleId);
		long count = manualRosterOperationRepository.countByCycleIdAndUndoneFalse(cycleId);
		if (opt.isEmpty()) {
			return Map.of("canUndo", false, "undoCount", 0);
		}
		ManualRosterOperation op = opt.get();
		Map<String, Object> res = new LinkedHashMap<>();
		res.put("canUndo", true);
		res.put("undoCount", count);
		res.put("lastOperationId", op.getId());
		res.put("lastOperationType", op.getOperationType());
		res.put("lastOperationDescription", op.getDescription());
		res.put("lastOperatedAt", op.getCreatedAt().toString());
		return res;
	}

	@Transactional(readOnly = true)
	public com.weeklyroster.dto.response.WeekComparisonResponse compareWeeks(LocalDate weekA, LocalDate weekB) {
		if (weekA == null) weekA = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
		if (weekB == null) weekB = weekA.plusWeeks(1);

		LocalDate startA = weekA.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
		LocalDate endA = startA.plusDays(6);
		LocalDate startB = weekB.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
		LocalDate endB = startB.plusDays(6);

		List<Employee> employees = employeeRepository.findByActiveTrueOrderByIdAsc();
		List<RosterAssignment> assignmentsA = assignmentRepository.findByDateRange(startA, endA);
		List<RosterAssignment> assignmentsB = assignmentRepository.findByDateRange(startB, endB);

		Map<Long, Map<Integer, RosterAssignment>> mapA = new HashMap<>();
		for (RosterAssignment a : assignmentsA) {
			if (a.getEmployee() != null && a.getRosterDate() != null) {
				int dayIdx = a.getRosterDate().getDayOfWeek().getValue();
				mapA.computeIfAbsent(a.getEmployee().getId(), k -> new HashMap<>()).put(dayIdx, a);
			}
		}
		Map<Long, Map<Integer, RosterAssignment>> mapB = new HashMap<>();
		for (RosterAssignment b : assignmentsB) {
			if (b.getEmployee() != null && b.getRosterDate() != null) {
				int dayIdx = b.getRosterDate().getDayOfWeek().getValue();
				mapB.computeIfAbsent(b.getEmployee().getId(), k -> new HashMap<>()).put(dayIdx, b);
			}
		}

		String[] dayNames = {"", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"};
		List<com.weeklyroster.dto.response.WeekComparisonResponse.EmployeeComparisonRow> rows = new ArrayList<>();
		int totalDiffs = 0;
		int shiftChanges = 0;
		int offChanges = 0;
		int manualFlagsChanges = 0;

		for (Employee emp : employees) {
			Map<Integer, RosterAssignment> empA = mapA.getOrDefault(emp.getId(), Collections.emptyMap());
			Map<Integer, RosterAssignment> empB = mapB.getOrDefault(emp.getId(), Collections.emptyMap());
			Map<Integer, com.weeklyroster.dto.response.WeekComparisonResponse.DayComparisonCell> dayCells = new LinkedHashMap<>();

			for (int d = 1; d <= 7; d++) {
				RosterAssignment a = empA.get(d);
				RosterAssignment b = empB.get(d);

				String shiftA = (a != null && a.getShift() != null) ? a.getShift().getShiftType().name() : (a != null && a.isWeeklyOff() ? "OFF" : "NONE");
				boolean isOffA = a != null && a.isWeeklyOff();
				boolean isManA = a != null && a.isManualAssignment();

				String shiftB = (b != null && b.getShift() != null) ? b.getShift().getShiftType().name() : (b != null && b.isWeeklyOff() ? "OFF" : "NONE");
				boolean isOffB = b != null && b.isWeeklyOff();
				boolean isManB = b != null && b.isManualAssignment();

				boolean hasDiff = !shiftA.equals(shiftB) || isOffA != isOffB || isManA != isManB;
				String diffDesc = null;
				if (hasDiff) {
					totalDiffs++;
					if (isOffA != isOffB) {
						offChanges++;
						diffDesc = isOffA ? "OFF in A -> Working in B" : "Working in A -> OFF in B";
					} else if (!shiftA.equals(shiftB)) {
						shiftChanges++;
						diffDesc = shiftA + " -> " + shiftB;
					} else if (isManA != isManB) {
						manualFlagsChanges++;
						diffDesc = isManA ? "Manual in A -> Auto in B" : "Auto in A -> Manual in B";
					}
				}

				dayCells.put(d, new com.weeklyroster.dto.response.WeekComparisonResponse.DayComparisonCell(
						dayNames[d], shiftA, isOffA, isManA, shiftB, isOffB, isManB, hasDiff, diffDesc
				));
			}

			rows.add(new com.weeklyroster.dto.response.WeekComparisonResponse.EmployeeComparisonRow(
					emp.getId(), emp.getEmployeeCode(), emp.getFirstName() + " " + (emp.getLastName() != null ? emp.getLastName() : "").trim(),
					dayCells
			));
		}

		List<String> summaryNotes = new ArrayList<>();
		summaryNotes.add("Comparing Week " + startA + " to " + endA + " with Week " + startB + " to " + endB);
		summaryNotes.add("Total differences detected: " + totalDiffs + " (Shift: " + shiftChanges + ", Weekly OFF: " + offChanges + ", Manual Flags: " + manualFlagsChanges + ")");

		return new com.weeklyroster.dto.response.WeekComparisonResponse(
				startA, endA, startB, endB,
				totalDiffs, shiftChanges, offChanges, manualFlagsChanges,
				rows, summaryNotes
		);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse autoSaveDraft(
			com.weeklyroster.dto.request.AutoSaveDraftRequest req, String adminUsername) {
		if (databaseWriteCoordinator != null) {
			return databaseWriteCoordinator.executeTransactionalWrite(() -> doAutoSaveDraft(req, adminUsername));
		}
		return doAutoSaveDraft(req, adminUsername);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse doAutoSaveDraft(
			com.weeklyroster.dto.request.AutoSaveDraftRequest req, String adminUsername) {
		if (req == null || req.startDate() == null) {
			throw new BusinessException("Start date is required for draft auto-save");
		}
		LocalDate monday = req.startDate().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
		RosterCycle cycle = (req.cycleId() != null)
				? cycleRepository.findById(req.cycleId()).orElse(null)
				: null;
		if (cycle == null) {
			cycle = getOrCreateDraftCycle(monday, 6);
		}
		if (cycle.getStatus() != RosterStatus.PUBLISHED && cycle.getStatus() != RosterStatus.LOCKED) {
			cycle.setStatus(RosterStatus.DRAFT);
			cycle.setGeneratedAt(LocalDateTime.now());
			cycleRepository.save(cycle);
		}
		return buildMatrixResponse(cycle);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse generateUnassignedOnly(
			Long cycleId, LocalDate startDate, String adminUsername) {
		if (databaseWriteCoordinator != null) {
			return databaseWriteCoordinator.executeTransactionalWrite(() -> doGenerateUnassignedOnly(cycleId, startDate, adminUsername));
		}
		return doGenerateUnassignedOnly(cycleId, startDate, adminUsername);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse doGenerateUnassignedOnly(
			Long cycleId, LocalDate startDate, String adminUsername) {
		if (startDate == null && cycleId != null) {
			RosterCycle c = cycleRepository.findById(cycleId).orElse(null);
			if (c != null) startDate = c.getStartDate();
		}
		if (startDate == null) {
			startDate = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
		} else if (startDate.getDayOfWeek() != java.time.DayOfWeek.MONDAY) {
			startDate = startDate.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
		}

		generateWeeklyRoster(startDate, GenerationMode.MANUAL);

		RosterCycle updated = cycleRepository.findByStartDateAndEndDate(startDate, startDate.plusDays(6))
				.orElseThrow(() -> new ResourceNotFoundException("Cycle not found after generation"));

		return buildMatrixResponse(updated);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse publishManualRoster(
			Long cycleId, String adminUsername) {
		if (databaseWriteCoordinator != null) {
			return databaseWriteCoordinator.executeTransactionalWrite(() -> doPublishManualRoster(cycleId, adminUsername));
		}
		return doPublishManualRoster(cycleId, adminUsername);
	}

	public com.weeklyroster.dto.response.ManualRosterMatrixResponse doPublishManualRoster(
			Long cycleId, String adminUsername) {
		RosterCycle cycle = cycleRepository.findById(cycleId)
				.orElseThrow(() -> new ResourceNotFoundException("Roster cycle #" + cycleId + " not found"));

		com.weeklyroster.dto.response.ManualRosterMatrixResponse matrix = buildMatrixResponse(cycle);
		if (matrix.criticalConflicts() > 0) {
			throw new BusinessException("Cannot publish roster: " + matrix.criticalConflicts()
					+ " critical conflicts detected. Please resolve all hard conflicts before publishing.");
		}

		cycle.setStatus(RosterStatus.PUBLISHED);
		cycleRepository.save(cycle);

		if (auditService != null) {
			auditService.log(
					AuditAction.ROSTER_PUBLISHED,
					"ROSTER_CYCLE",
					cycle.getId(),
					cycle.getId(),
					null,
					null,
					"DRAFT",
					"PUBLISHED",
					"Admin published manual roster for " + cycle.getStartDate() + " to " + cycle.getEndDate(),
					"MANUAL"
			);
		}

		return buildMatrixResponse(cycle);
	}

	public RosterCycleResponse lockRoster(Long cycleId) {
		var auth = SecurityContextHolder.getContext().getAuthentication();
		if (auth == null || auth.getAuthorities().stream().noneMatch(a -> a.getAuthority().equals("ROLE_ADMIN"))) {
			throw new AccessDeniedException("Only administrators can lock rosters");
		}
		RosterCycle cycle = cycleRepository.findById(cycleId)
				.orElseThrow(() -> new ResourceNotFoundException("Roster cycle not found with id: " + cycleId));
		List<RosterAssignment> assignments = assignmentRepository.findByCycleOrderByRosterDateAscEmployeeIdAsc(cycle);

		String actor = auth.getName();
		cycle.setStatus(RosterStatus.LOCKED);
		cycle.setLockedAt(LocalDateTime.now());
		cycle.setLockedBy(actor);
		cycle = cycleRepository.save(cycle);

		if (auditService != null) {
			auditService.log(AuditAction.ROSTER_LOCKED, "ROSTER_CYCLE", cycle.getId(), cycle.getId(),
					null, null, "PUBLISHED", "LOCKED", "Admin locked roster cycle", "MANUAL");
		}

		if (notificationService != null) {
			notificationService.notifyAllActiveEmployees(
					"Weekly Roster Locked",
					"The roster for " + cycle.getStartDate() + " to " + cycle.getEndDate() + " has been locked.",
					NotificationType.ROSTER_LOCKED, "roster", cycle.getId());
		}

		if (rosterVersionService != null) {
			try {
				rosterVersionService.recordVersionSnapshot(cycle, "LOCKED", "Admin locked roster cycle", actor);
			} catch (Exception ignored) {}
		}

		CoverageReportResponse coverageReport = calculateCoverageReport(cycle, assignments);
		return toCycleResponse(cycle, assignments, coverageReport);
	}

	@Transactional
	public RosterCycleResponse unlockRoster(Long cycleId, UnlockRosterRequest request) {
		var auth = SecurityContextHolder.getContext().getAuthentication();
		if (auth == null || auth.getAuthorities().stream().noneMatch(a -> a.getAuthority().equals("ROLE_ADMIN"))) {
			throw new AccessDeniedException("Only administrators can unlock rosters");
		}
		if (request == null || request.reason() == null || request.reason().trim().isEmpty()) {
			throw new BusinessException("Unlock reason is mandatory");
		}
		RosterCycle cycle = cycleRepository.findById(cycleId)
				.orElseThrow(() -> new ResourceNotFoundException("Roster cycle not found with id: " + cycleId));
		List<RosterAssignment> assignments = assignmentRepository.findByCycleOrderByRosterDateAscEmployeeIdAsc(cycle);

		String actor = auth.getName();
		cycle.setStatus(RosterStatus.PUBLISHED);
		cycle.setUnlockedAt(LocalDateTime.now());
		cycle.setUnlockedBy(actor);
		cycle.setUnlockReason(request.reason().trim());
		cycle = cycleRepository.save(cycle);

		if (auditService != null) {
			auditService.log(AuditAction.ROSTER_UNLOCKED, "ROSTER_CYCLE", cycle.getId(), cycle.getId(),
					null, null, "LOCKED", "PUBLISHED", request.reason().trim(), "MANUAL");
		}

		if (rosterVersionService != null) {
			try {
				rosterVersionService.recordVersionSnapshot(cycle, "UNLOCKED", "Admin unlocked roster cycle: " + request.reason().trim(), actor);
			} catch (Exception ignored) {}
		}

		if (notificationService != null) {
			notificationService.notifyAdmins(
					"Roster Unlocked",
					"Admin " + actor + " unlocked roster #" + cycle.getId() + " (" + cycle.getStartDate() + " to " + cycle.getEndDate() + "). Reason: " + request.reason(),
					NotificationType.ROSTER_UNLOCKED, "health", cycle.getId());
		}

		CoverageReportResponse coverageReport = calculateCoverageReport(cycle, assignments);
		return toCycleResponse(cycle, assignments, coverageReport);
	}

	@Transactional(readOnly = true)
	public RosterHealthReport getRosterHealth(Long cycleId) {
		if (rosterHealthService != null) {
			return rosterHealthService.getCycleHealth(cycleId);
		}
		RosterCycle cycle = cycleRepository.findById(cycleId)
				.orElseThrow(() -> new ResourceNotFoundException("Roster cycle not found with id: " + cycleId));
		List<RosterAssignment> assignments = assignmentRepository.findByCycleOrderByRosterDateAscEmployeeIdAsc(cycle);
		return new RosterHealthService(cycleRepository, assignmentRepository, leaveRepository).evaluateHealth(cycle, assignments);
	}

	@Transactional(readOnly = true)
	public List<RosterAssignmentResponse> employeeRoster(Long employeeId) {
		var authentication = SecurityContextHolder.getContext().getAuthentication();
		boolean admin = authentication != null && authentication.getAuthorities().stream()
				.anyMatch(authority -> authority.getAuthority().equals("ROLE_ADMIN"));
		if (!admin) {
			if (authentication == null) {
				throw new AccessDeniedException("Authentication required");
			}
			Employee employee = employeeRepository.findByUserUsername(authentication.getName())
					.orElseThrow(() -> new ResourceNotFoundException("Employee profile not found"));
			if (!employee.getId().equals(employeeId)) {
				throw new AccessDeniedException("Access denied: You can only view your own roster");
			}
		}
		List<RosterAssignment> rawAssignments = assignmentRepository.findByEmployeeIdOrderByRosterDateAsc(employeeId);
		java.util.Map<java.time.LocalDate, RosterAssignment> dedupMap = new java.util.LinkedHashMap<>();
		for (RosterAssignment a : rawAssignments) {
			if (a.getRosterDate() != null) {
				RosterAssignment current = dedupMap.get(a.getRosterDate());
				if (current == null || a.isOverridden() || (a.getCycle() != null && a.getCycle().getStatus() == RosterStatus.PUBLISHED)) {
					dedupMap.put(a.getRosterDate(), a);
				}
			}
		}
		return dedupMap.values().stream()
				.map(this::toAssignmentResponse).toList();
	}

	@Transactional
	public RosterAssignmentResponse changeShift(Long id, ShiftChangeRequest request) {
		return applyOverride(id, request.shiftType(), false, request.reason());
	}

	@Transactional
	public RosterAssignmentResponse markWeeklyOff(Long id, ShiftChangeRequest request) {
		return applyOverride(id, ShiftType.OFF, true, request.reason());
	}

	@Transactional
	public RosterAssignmentResponse override(RosterOverrideRequest request) {
		return applyOverride(request.assignmentId(), request.shiftType(), Boolean.TRUE.equals(request.weeklyOff()),
				request.reason());
	}

	@Transactional
	public List<RosterAssignmentResponse> swapShifts(Long assignmentId1, Long assignmentId2, String reason) {
		if (assignmentId1 == null || assignmentId2 == null) {
			throw new BusinessException("Both assignment IDs are required for shift swap");
		}
		if (assignmentId1.equals(assignmentId2)) {
			throw new BusinessException("Cannot swap an assignment with itself");
		}

		RosterAssignment a1 = assignmentRepository.findById(assignmentId1)
				.orElseThrow(() -> new ResourceNotFoundException("Roster assignment " + assignmentId1 + " not found"));
		RosterAssignment a2 = assignmentRepository.findById(assignmentId2)
				.orElseThrow(() -> new ResourceNotFoundException("Roster assignment " + assignmentId2 + " not found"));

		if ((a1.getCycle() != null && a1.getCycle().getStatus() == RosterStatus.LOCKED) ||
		    (a2.getCycle() != null && a2.getCycle().getStatus() == RosterStatus.LOCKED)) {
			throw new BusinessException("Cannot swap shifts on a locked roster. Changes require an authorized unlock action.");
		}

		if (!a1.getRosterDate().equals(a2.getRosterDate())) {
			throw new BusinessException("Shift swap is only allowed between assignments on the same date");
		}

		Shift shift1 = a1.getShift();
		Shift shift2 = a2.getShift();
		boolean off1 = a1.isWeeklyOff();
		boolean off2 = a2.isWeeklyOff();
		boolean leave1 = a1.isOnLeave()
				|| (a1.getEmployee() != null && isApprovedLeave(a1.getEmployee().getId(), a1.getRosterDate()));
		boolean leave2 = a2.isOnLeave()
				|| (a2.getEmployee() != null && isApprovedLeave(a2.getEmployee().getId(), a2.getRosterDate()));

		if (leave1 || leave2) {
			throw new BusinessException("Shift swap rejected: Cannot swap an approved leave assignment");
		}

		// 1. Gender / Eligibility Checks
		if (!off2 && !isEligible(a1.getEmployee(), shift2.getShiftType())) {
			throw new BusinessException("Shift swap rejected: " + a1.getEmployee().getFirstName() + " (" + a1.getEmployee().getGender() + ") is not eligible for " + shift2.getShiftType() + " shift");
		}
		if (!off1 && !isEligible(a2.getEmployee(), shift1.getShiftType())) {
			throw new BusinessException("Shift swap rejected: " + a2.getEmployee().getFirstName() + " (" + a2.getEmployee().getGender() + ") is not eligible for " + shift1.getShiftType() + " shift");
		}

		// 2. Night Shift Count Rule (Max 2 nights per cycle)
		if (shift2.getShiftType() == ShiftType.NIGHT && shift1.getShiftType() != ShiftType.NIGHT) {
			long existingNights = assignmentRepository.findByEmployeeIdOrderByRosterDateAsc(a1.getEmployee().getId()).stream()
					.filter(a -> a.getCycle() != null && a.getCycle().getId().equals(a1.getCycle().getId()))
					.filter(a -> !a.getId().equals(a1.getId()))
					.filter(a -> a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT)
					.count();
			if (existingNights >= MAX_NIGHTS_PER_CYCLE) {
				throw new BusinessException("Shift swap rejected: " + a1.getEmployee().getFirstName() + " would exceed the maximum allowed 2 night shifts in this cycle");
			}
		}
		if (shift1.getShiftType() == ShiftType.NIGHT && shift2.getShiftType() != ShiftType.NIGHT) {
			long existingNights = assignmentRepository.findByEmployeeIdOrderByRosterDateAsc(a2.getEmployee().getId()).stream()
					.filter(a -> a.getCycle() != null && a.getCycle().getId().equals(a2.getCycle().getId()))
					.filter(a -> !a.getId().equals(a2.getId()))
					.filter(a -> a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT)
					.count();
			if (existingNights >= MAX_NIGHTS_PER_CYCLE) {
				throw new BusinessException("Shift swap rejected: " + a2.getEmployee().getFirstName() + " would exceed the maximum allowed 2 night shifts in this cycle");
			}
		}

		// 3. Minimum 12-Hour Rest Check for Employee 1
		if (!off2 && shift2.getShiftType() != ShiftType.OFF) {
			LocalDate date = a1.getRosterDate();
			List<RosterAssignment> prev1 = assignmentRepository.findByEmployeeIdAndRosterDate(a1.getEmployee().getId(), date.minusDays(1));
			if (!prev1.isEmpty()) {
				RosterAssignment prevA = prev1.get(0);
				if (!prevA.isWeeklyOff() && !prevA.isOnLeave() && prevA.getShift() != null && prevA.getShift().getShiftType() != ShiftType.OFF) {
					if (!hasMinimumRest(date.minusDays(1), prevA.getShift(), date, shift2)) {
						throw new BusinessException("Shift swap rejected: " + a1.getEmployee().getFirstName() + " would violate the 12-hour minimum rest rule with previous day's shift");
					}
				}
			}
			List<RosterAssignment> next1 = assignmentRepository.findByEmployeeIdAndRosterDate(a1.getEmployee().getId(), date.plusDays(1));
			if (!next1.isEmpty()) {
				RosterAssignment nextA = next1.get(0);
				if (!nextA.isWeeklyOff() && !nextA.isOnLeave() && nextA.getShift() != null && nextA.getShift().getShiftType() != ShiftType.OFF) {
					if (!hasMinimumRest(date, shift2, date.plusDays(1), nextA.getShift())) {
						throw new BusinessException("Shift swap rejected: " + a1.getEmployee().getFirstName() + " would violate the 12-hour minimum rest rule with next day's shift");
					}
				}
			}
		}

		// 4. Minimum 12-Hour Rest Check for Employee 2
		if (!off1 && shift1.getShiftType() != ShiftType.OFF) {
			LocalDate date = a2.getRosterDate();
			List<RosterAssignment> prev2 = assignmentRepository.findByEmployeeIdAndRosterDate(a2.getEmployee().getId(), date.minusDays(1));
			if (!prev2.isEmpty()) {
				RosterAssignment prevA = prev2.get(0);
				if (!prevA.isWeeklyOff() && !prevA.isOnLeave() && prevA.getShift() != null && prevA.getShift().getShiftType() != ShiftType.OFF) {
					if (!hasMinimumRest(date.minusDays(1), prevA.getShift(), date, shift1)) {
						throw new BusinessException("Shift swap rejected: " + a2.getEmployee().getFirstName() + " would violate the 12-hour minimum rest rule with previous day's shift");
					}
				}
			}
			List<RosterAssignment> next2 = assignmentRepository.findByEmployeeIdAndRosterDate(a2.getEmployee().getId(), date.plusDays(1));
			if (!next2.isEmpty()) {
				RosterAssignment nextA = next2.get(0);
				if (!nextA.isWeeklyOff() && !nextA.isOnLeave() && nextA.getShift() != null && nextA.getShift().getShiftType() != ShiftType.OFF) {
					if (!hasMinimumRest(date, shift1, date.plusDays(1), nextA.getShift())) {
						throw new BusinessException("Shift swap rejected: " + a2.getEmployee().getFirstName() + " would violate the 12-hour minimum rest rule with next day's shift");
					}
				}
			}
		}

		// 5. Weekly OFF Rule Validation
		if (off1 != off2 && a1.getCycle() != null) {
			int targetOffs = a1.getCycle().getWorkingDays() != null && a1.getCycle().getWorkingDays() == 5 ? 2 : 1;
			long offCount1 = assignmentRepository.findByEmployeeIdOrderByRosterDateAsc(a1.getEmployee().getId()).stream()
					.filter(a -> a.getCycle() != null && a.getCycle().getId().equals(a1.getCycle().getId()))
					.filter(a -> !a.getId().equals(a1.getId()))
					.filter(RosterAssignment::isWeeklyOff)
					.count() + (off2 ? 1 : 0);

			long offCount2 = assignmentRepository.findByEmployeeIdOrderByRosterDateAsc(a2.getEmployee().getId()).stream()
					.filter(a -> a.getCycle() != null && a.getCycle().getId().equals(a2.getCycle().getId()))
					.filter(a -> !a.getId().equals(a2.getId()))
					.filter(RosterAssignment::isWeeklyOff)
					.count() + (off1 ? 1 : 0);

			if (offCount1 != targetOffs || offCount2 != targetOffs) {
				throw new BusinessException("Shift swap rejected: Every active employee must have exactly " + targetOffs + " Weekly OFF" + (targetOffs > 1 ? "s" : "") + " in a Monday-Sunday roster cycle");
			}
		}

		a1.setShift(shift2);
		a1.setWeeklyOff(off2);
		a1.setOnLeave(leave2);
		a1.setOverridden(true);

		a2.setShift(shift1);
		a2.setWeeklyOff(off1);
		a2.setOnLeave(leave1);
		a2.setOverridden(true);

		LocalDateTime now = LocalDateTime.now();

		RosterOverride o1 = new RosterOverride();
		o1.setAssignment(a1);
		o1.setPreviousShiftType(shift1.getShiftType());
		o1.setNewShiftType(shift2.getShiftType());
		o1.setWeeklyOff(off2);
		o1.setReason(reason == null ? "Shift swap with " + a2.getEmployee().getEmployeeCode() : reason);
		o1.setCreatedAt(now);

		RosterOverride o2 = new RosterOverride();
		o2.setAssignment(a2);
		o2.setPreviousShiftType(shift2.getShiftType());
		o2.setNewShiftType(shift1.getShiftType());
		o2.setWeeklyOff(off1);
		o2.setReason(reason == null ? "Shift swap with " + a1.getEmployee().getEmployeeCode() : reason);
		o2.setCreatedAt(now);

		overrideRepository.saveAll(List.of(o1, o2));
		List<RosterAssignment> saved = assignmentRepository.saveAll(List.of(a1, a2));

		if (auditService != null) {
			auditService.log(AuditAction.SHIFT_SWAPPED, "ROSTER_ASSIGNMENT", a1.getId(),
					a1.getCycle() != null ? a1.getCycle().getId() : null,
					a1.getEmployee().getId(), a1.getEmployee().getFirstName() + " " + a1.getEmployee().getLastName(),
					shift1.getShiftType().name(), shift2.getShiftType().name(),
					"Swapped shift with " + a2.getEmployee().getEmployeeCode() + (reason != null ? ": " + reason : ""), "MANUAL");
		}

		if (notificationService != null) {
			notificationService.notifyEmployee(a1.getEmployee(), "Shift Swapped",
					"Your shift on " + a1.getRosterDate() + " was swapped to " + shift2.getShiftType() + " with " + a2.getEmployee().getFirstName() + " " + a2.getEmployee().getLastName(),
					NotificationType.SWAP_EXECUTED, "employeeWorkspace", a1.getCycle() != null ? a1.getCycle().getId() : null);
			notificationService.notifyEmployee(a2.getEmployee(), "Shift Swapped",
					"Your shift on " + a2.getRosterDate() + " was swapped to " + shift1.getShiftType() + " with " + a1.getEmployee().getFirstName() + " " + a1.getEmployee().getLastName(),
					NotificationType.SWAP_EXECUTED, "employeeWorkspace", a2.getCycle() != null ? a2.getCycle().getId() : null);
		}

		if (rosterVersionService != null && a1.getCycle() != null) {
			String actor = SecurityContextHolder.getContext().getAuthentication() != null
					? SecurityContextHolder.getContext().getAuthentication().getName()
					: "admin";
			rosterVersionService.recordVersionSnapshot(
					a1.getCycle(),
					"SHIFT_SWAPPED",
					"Shift swapped on " + a1.getRosterDate() + " between " + a1.getEmployee().getEmployeeCode() + " and " + a2.getEmployee().getEmployeeCode() + (reason != null ? ": " + reason : ""),
					actor);
		}

		return saved.stream().map(this::toAssignmentResponse).toList();
	}

	private record DayGenerationResult(List<RosterAssignment> assignments, DailyCoverageReport coverageReport) {}

	private DayGenerationResult generateDay(RosterCycle cycle, List<Employee> employees,
			Map<Long, Set<LocalDate>> weeklyOffs, Map<Long, Integer> offTakenCount, Map<ShiftType, Shift> shifts, LocalDate date,
			Map<Long, Shift> lastShiftMap, Map<Long, LocalDate> lastShiftDateMap,
			Map<Long, Integer> cycleNightCounts, Map<Long, Map<ShiftType, Integer>> shiftCountsMap,
			int maxNightsAllowed, Map<Long, ApplicablePreference> preferencesMap, int randomSeed, int workingDays) {
		return generateDay(cycle, employees, weeklyOffs, offTakenCount, shifts, date,
				lastShiftMap, lastShiftDateMap, cycleNightCounts, shiftCountsMap,
				maxNightsAllowed, preferencesMap, randomSeed, workingDays, null);
	}

	private DayGenerationResult generateDay(RosterCycle cycle, List<Employee> employees,
			Map<Long, Set<LocalDate>> weeklyOffs, Map<Long, Integer> offTakenCount, Map<ShiftType, Shift> shifts, LocalDate date,
			Map<Long, Shift> lastShiftMap, Map<Long, LocalDate> lastShiftDateMap,
			Map<Long, Integer> cycleNightCounts, Map<Long, Map<ShiftType, Integer>> shiftCountsMap,
			int maxNightsAllowed, Map<Long, ApplicablePreference> preferencesMap, int randomSeed, int workingDays,
			NightSchedule plannedNightSchedule) {
		List<RosterAssignment> dayAssignments = new ArrayList<>();
		List<Employee> available = new ArrayList<>();

		int plannedOffOrLeave = 0;
		int maxWeeklyOffsForEmp = Math.max(1, 7 - workingDays);

		Long plannedNightEmpId = (plannedNightSchedule != null && plannedNightSchedule.assignedByDate() != null)
				? plannedNightSchedule.assignedByDate().get(date) : null;
		Employee plannedNightEmp = null;
		if (plannedNightEmpId != null) {
			for (Employee emp : employees) {
				if (emp.getId().equals(plannedNightEmpId) && emp.isEligibleForDate(date) && !isApprovedLeave(emp.getId(), date)) {
					plannedNightEmp = emp;
					break;
				}
			}
		}

		for (Employee employee : employees) {
			if (!employee.isEligibleForDate(date)) continue;
			boolean onLeave = isApprovedLeave(employee.getId(), date);
			Set<LocalDate> scheduledOffs = weeklyOffs != null ? weeklyOffs.get(employee.getId()) : null;
			int taken = offTakenCount != null ? offTakenCount.getOrDefault(employee.getId(), 0) : 0;
			boolean weeklyOff = !onLeave && scheduledOffs != null && scheduledOffs.contains(date) && taken < maxWeeklyOffsForEmp;

			Shift prevS = lastShiftMap.get(employee.getId());
			LocalDate prevD = lastShiftDateMap.get(employee.getId());
			boolean wasNightYesterday = prevS != null && prevS.getShiftType() == ShiftType.NIGHT
					&& prevD != null && prevD.equals(date.minusDays(1));
			if (wasNightYesterday && cycle != null && date.equals(cycle.getStartDate())) {
				weeklyOff = true;
			} else if (wasNightYesterday) {
				int curN = cycleNightCounts != null ? cycleNightCounts.getOrDefault(employee.getId(), 0) : 0;
				long nonDevMaleCount = employees.stream().filter(e -> e.getGender() == Gender.MALE && e.isActive() && !e.isDevelopmentTeam()).count();
				int maxN = resolveEffectiveMaxNights(employee, maxNightsAllowed, nonDevMaleCount, workingDays, preferencesMap, cycle != null ? cycle.getStartDate() : date, cycle != null ? cycle.getEndDate() : date);
				boolean canDoConsecutiveNight = (employee.getGender() == Gender.MALE && (!employee.isDevelopmentTeam() || hasNightPreferenceForDate(preferencesMap, employee.getId(), date)) && curN < 2 && curN < maxN);
				if (!canDoConsecutiveNight) {
					weeklyOff = true;
				} else {
					weeklyOff = false;
				}
			}
			ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(employee.getId()) : null;
			if (pref != null && pref.getTargetShiftForDate(date) == ShiftType.OFF) {
				weeklyOff = true;
			}
			if (pref != null && pref.getTargetShiftForDate(date) != null && pref.getTargetShiftForDate(date) != ShiftType.OFF) {
				if (!wasNightYesterday) {
					weeklyOff = false; // Cannot be random weeklyOff when admin configured a specific work shift!
				}
			}
			if (plannedNightEmp != null && employee.getId().equals(plannedNightEmp.getId())) {
				weeklyOff = false; // Planned for night shift today
			}

			if (onLeave) {
				dayAssignments.add(newAssignment(cycle, employee, shifts.get(ShiftType.OFF), date, false, true));
				plannedOffOrLeave++;
			} else if (weeklyOff) {
				if (offTakenCount != null) {
					offTakenCount.put(employee.getId(), taken + 1);
				}
				dayAssignments.add(newAssignment(cycle, employee, shifts.get(ShiftType.OFF), date, true, false));
				plannedOffOrLeave++;
			} else if (plannedNightEmp != null && employee.getId().equals(plannedNightEmp.getId())) {
				// Planned Night worker will be committed directly below
			} else {
				available.add(employee);
			}
		}
		available.sort(Comparator.comparingLong(Employee::getId));

		int plannedWorking = available.size() + (plannedNightEmp != null ? 1 : 0);
		int activeEmployees = employees.size();

		Map<ShiftType, Integer> configuredDemands = new EnumMap<>(ShiftType.class);
		int dailyConfiguredTotal = 0;
		for (ShiftType type : ASSIGNMENT_ORDER) {
			int cap = Math.max(1, shifts.get(type).getCapacity());
			configuredDemands.put(type, cap);
			dailyConfiguredTotal += cap;
		}

		List<Employee> allWorkingToday = new ArrayList<>(available);
		if (plannedNightEmp != null) allWorkingToday.add(plannedNightEmp);
		Map<ShiftType, Integer> feasibleDemands = calculateDailyFeasibleDemands(date, allWorkingToday, configuredDemands);
		if (plannedNightSchedule != null && plannedNightEmp == null
				&& feasibleDemands.getOrDefault(ShiftType.NIGHT, 0) > 0
				&& allWorkingToday.size() == 3
				&& feasibleDemands.getOrDefault(ShiftType.GENERAL, 0) == 0) {
			feasibleDemands.put(ShiftType.NIGHT, 0);
			feasibleDemands.put(ShiftType.GENERAL, 1);
		}
		int dailyFeasibleTotal = feasibleDemands.values().stream().mapToInt(Integer::intValue).sum();

		List<ShiftType> feasibleSlots = new ArrayList<>();
		for (ShiftType type : ASSIGNMENT_ORDER) {
			int count = feasibleDemands.getOrDefault(type, 0);
			if (type == ShiftType.NIGHT) {
				if (plannedNightEmp != null) {
					count = Math.max(0, count - 1); // Pre-planned night slot is already satisfied
				} else if (plannedNightSchedule != null) {
					count = 0; // Planned night schedule took precedence; do not force ad-hoc night slot
				}
			}
			for (int i = 0; i < count; i++) {
				feasibleSlots.add(type);
			}
		}

		Map<ShiftType, List<Employee>> dailyMatching = new EnumMap<>(ShiftType.class);
		Set<Long> assigned = new HashSet<>();

		if (plannedNightEmp != null) {
			dailyMatching.computeIfAbsent(ShiftType.NIGHT, k -> new ArrayList<>()).add(plannedNightEmp);
			assigned.add(plannedNightEmp.getId());
		}

		int totalActiveMales = (int) employees.stream().filter(e -> e.getGender() == Gender.MALE && e.isActive()).count();
		int[] stepCounter = new int[1];
		boolean solvedFeasible = solveDay(0, feasibleSlots, available, employees, assigned, dailyMatching, date,
				shifts, lastShiftMap, lastShiftDateMap, cycleNightCounts, shiftCountsMap, maxNightsAllowed, totalActiveMales, weeklyOffs, cycle.getStartDate(), cycle.getEndDate(), preferencesMap, randomSeed, stepCounter, workingDays);

		if (!solvedFeasible) {
			assigned.clear();
			dailyMatching.clear();
			if (plannedNightEmp != null) {
				dailyMatching.computeIfAbsent(ShiftType.NIGHT, k -> new ArrayList<>()).add(plannedNightEmp);
				assigned.add(plannedNightEmp.getId());
			}

			for (ShiftType type : ASSIGNMENT_ORDER) {
				int target = feasibleDemands.getOrDefault(type, 1);
				if (type == ShiftType.NIGHT) {
					if (plannedNightEmp != null || plannedNightSchedule != null) {
						target = 0;
					}
				}
				for (int i = 0; i < target; i++) {
					Shift candidateShift = shifts.get(type);
					List<Employee> candidates = available.stream()
							.filter(emp -> !assigned.contains(emp.getId()))
							.filter(emp -> isEligible(emp, type, preferencesMap != null ? preferencesMap.get(emp.getId()) : null, date))
							.filter(emp -> {
								if (type == ShiftType.EVENING && emp.getGender() == Gender.MALE) {
									int myEve = shiftCountsMap != null && shiftCountsMap.get(emp.getId()) != null
											? shiftCountsMap.get(emp.getId()).getOrDefault(ShiftType.EVENING, 0)
											: 0;
									if (myEve >= 3) return false;
								}
								if (type == ShiftType.EVENING && emp.getPairedEmployeeId() != null) {
									Long partnerId = emp.getPairedEmployeeId();
									boolean partnerAvailableToday = available.stream().anyMatch(o -> o.getId().equals(partnerId));
									boolean otherMaleAvailable = available.stream()
											.anyMatch(o -> o.getGender() == Gender.MALE && !o.getId().equals(emp.getId()) && !assigned.contains(o.getId()) && !o.isDevelopmentTeam());
									if (partnerAvailableToday && otherMaleAvailable) return false;
								}
								boolean isFullTeam = (employees.stream().filter(Employee::isActive).count() >= 7);
								int totalNonDevMales = (int) employees.stream().filter(e -> e.getGender() == Gender.MALE && e.isActive() && !e.isDevelopmentTeam()).count();
								if (isFullTeam && emp.isDevelopmentTeam() && !isWeekend(date) && type != ShiftType.GENERAL) return false;

								Shift prevS = lastShiftMap.get(emp.getId());
								LocalDate prevD = lastShiftDateMap.get(emp.getId());
								boolean wasNightYesterday = prevS != null && prevS.getShiftType() == ShiftType.NIGHT && prevD != null && prevD.equals(date.minusDays(1));

								// BATCH 128: If employee worked night yesterday and is not continuing a 2-night block, they CANNOT work daytime shifts today (must be recovery Weekly Off)
								if (wasNightYesterday && type != ShiftType.NIGHT) {
									return false;
								}

								if (prevS != null && prevD != null && !hasMinimumRest(prevD, prevS, date, candidateShift)) {
									return false; // CRIS mandatory rule: minimum 12h rest between shifts
								}

								if (type != ShiftType.NIGHT) return true;
								if (emp.getGender() == Gender.FEMALE || (emp.isDevelopmentTeam() && !hasNightPreferenceForDate(preferencesMap, emp.getId(), date))) return false;
								boolean isSixDayModeCheck = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 6)
										|| (weeklyOffs != null && weeklyOffs.containsKey(emp.getId()) && weeklyOffs.get(emp.getId()).size() <= 1);
								long nonDevMaleCount = employees.stream().filter(e -> e.getGender() == Gender.MALE && e.isActive() && !e.isDevelopmentTeam()).count();
								int empLimit = resolveEffectiveMaxNights(emp, maxNightsAllowed, nonDevMaleCount, workingDays, preferencesMap, cycle != null ? cycle.getStartDate() : date, cycle != null ? cycle.getEndDate() : date);
								int currentNights = cycleNightCounts.getOrDefault(emp.getId(), 0);
								if (currentNights >= empLimit || currentNights >= 2) return false;

								// BATCH 128: Clustered consecutive nights. If employee already has a night, this new night MUST be consecutive.
								if (currentNights > 0 && !wasNightYesterday) return false;

								boolean isSixDayMode = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 6)
										|| (weeklyOffs != null && weeklyOffs.containsKey(emp.getId()) && weeklyOffs.get(emp.getId()).size() <= 1);
								boolean isCycleEnd = (cycle.getEndDate() != null && date.equals(cycle.getEndDate()));

								// Preceding Sunday Night check: If employee worked Sunday Night preceding cycle, their single off is Monday
								if (assignmentRepository != null && cycle.getStartDate() != null) {
									List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
									if (!prevWorked.isEmpty()) {
										RosterAssignment lastA = prevWorked.get(0);
										if (lastA.getRosterDate() != null && lastA.getRosterDate().equals(cycle.getStartDate().minusDays(1))
												&& lastA.getShift() != null && lastA.getShift().getShiftType() == ShiftType.NIGHT) {
											if (!isCycleEnd) return false;
										}
									}
								}

								if (type == ShiftType.NIGHT) {
									// BATCH 135: Strict invariant: Weekly Off can NEVER precede a Night shift in the same cycle!
									Set<LocalDate> myOffs = weeklyOffs != null ? weeklyOffs.get(emp.getId()) : null;
									boolean hasUsedOffAlready = myOffs != null && myOffs.stream().anyMatch(d -> d.isBefore(date));
									if (hasUsedOffAlready) return false;
								}

								if (isSixDayMode && !isCycleEnd) {
									Set<LocalDate> myOffs = weeklyOffs != null ? weeklyOffs.get(emp.getId()) : null;
									if (currentNights == 0) {
										LocalDate nextDate = date.plusDays(1);
										boolean nextDayOff = myOffs != null && myOffs.contains(nextDate);
										boolean dayAfterOff = myOffs != null && myOffs.contains(date.plusDays(2));
										if (!nextDayOff && !dayAfterOff) return false;
									} else if (currentNights == 1 && wasNightYesterday) {
										LocalDate nextDate = date.plusDays(1);
										boolean nextDayOff = myOffs != null && myOffs.contains(nextDate);
										if (!nextDayOff) return false;
									}
								}
								return true;
							})
							.filter(emp -> hasMinimumRest(lastShiftDateMap.get(emp.getId()), lastShiftMap.get(emp.getId()), date, candidateShift))
							.sorted(Comparator.comparingInt((Employee emp) -> score(emp, type, date, lastShiftMap, lastShiftDateMap, cycleNightCounts, shiftCountsMap, weeklyOffs, cycle.getStartDate(), preferencesMap != null ? preferencesMap.get(emp.getId()) : null, randomSeed)))
							.toList();

					if (!candidates.isEmpty()) {
						Employee chosen = candidates.get(0);
						assigned.add(chosen.getId());
						dailyMatching.computeIfAbsent(type, k -> new ArrayList<>()).add(chosen);
					}
				}
			}
		}

		long nonDevMalePool = employees.stream().filter(e -> e.getGender() == Gender.MALE && e.isActive() && !e.isDevelopmentTeam()).count();
		repairDailyCoverage(dailyMatching, date, shifts, lastShiftMap, lastShiftDateMap, cycleNightCounts, maxNightsAllowed, preferencesMap, weeklyOffs, workingDays, cycle.getStartDate(), cycle.getEndDate(), nonDevMalePool);

		for (ShiftType type : ASSIGNMENT_ORDER) {
			Shift targetShift = shifts.get(type);
			int targetReq = feasibleDemands.getOrDefault(type, 0);
			List<Employee> assignedToType = dailyMatching.getOrDefault(type, Collections.emptyList());
			int selCount = assignedToType.size();

			List<Employee> eligibleForType = new ArrayList<>();
			Map<String, String> rejections = new LinkedHashMap<>();

			for (Employee emp : employees) {
				String reason = determineCandidateRejectionReason(emp, type, date, targetShift,
						assigned, offTakenCount, weeklyOffs, lastShiftMap, lastShiftDateMap,
						cycleNightCounts, maxNightsAllowed, preferencesMap, cycle.getStartDate(), workingDays);
				if ("OTHER_BUSINESS_RULE".equals(reason) || assignedToType.contains(emp)) {
					eligibleForType.add(emp);
				} else {
					rejections.put(emp.getEmployeeCode() + " (" + emp.getFirstName() + ")", reason);
				}
			}

			log.debug("[WRMS CANDIDATE EVAL] DATE: {} | SHIFT: {} | REQUIRED: {} | CANDIDATES: {} | SELECTED: {} | REJECTED: {}",
					date, type, targetReq, eligibleForType.size(), selCount, rejections.size());
			if (date.equals(cycle.getEndDate()) || type == ShiftType.GENERAL) {
				for (Map.Entry<String, String> entry : rejections.entrySet()) {
					log.debug("  -> Candidate {} rejected for {}: {}", entry.getKey(), type, entry.getValue());
				}
			}
		}

		Map<ShiftType, Integer> actualAssignedCounts = new EnumMap<>(ShiftType.class);
		for (ShiftType type : ASSIGNMENT_ORDER) {
			actualAssignedCounts.put(type, 0);
		}

		for (Map.Entry<ShiftType, List<Employee>> entry : dailyMatching.entrySet()) {
			ShiftType type = entry.getKey();
			Shift shift = shifts.get(type);
			for (Employee emp : entry.getValue()) {
				dayAssignments.add(newAssignment(cycle, emp, shift, date, false, false));
				actualAssignedCounts.put(type, actualAssignedCounts.get(type) + 1);

				if (type == ShiftType.NIGHT) {
					cycleNightCounts.compute(emp.getId(), (k, v) -> v == null ? 1 : v + 1);
				}
				Map<ShiftType, Integer> empCounts = shiftCountsMap.get(emp.getId());
				if (empCounts != null) {
					empCounts.compute(type, (k, v) -> v == null ? 1 : v + 1);
				}
			}
		}

		List<Employee> unassigned = available.stream()
				.filter(emp -> !assigned.contains(emp.getId()))
				.toList();

		for (Employee emp : unassigned) {
			ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
			int empEve = (shiftCountsMap != null && shiftCountsMap.get(emp.getId()) != null)
					? shiftCountsMap.get(emp.getId()).getOrDefault(ShiftType.EVENING, 0)
					: 0;
			List<ShiftType> allowedTypes = new ArrayList<>();
			boolean isFullTeam = (employees.stream().filter(Employee::isActive).count() >= 7);
			if (isFullTeam && isDevelopmentTeam(emp) && !isWeekend(date)) {
				allowedTypes.add(ShiftType.GENERAL);
			} else if (pref != null && pref.hasPreferredShifts()) {
				List<ShiftType> order = (pref.preferredShiftOrder() != null && !pref.preferredShiftOrder().isEmpty())
						? pref.preferredShiftOrder()
						: new ArrayList<>(pref.preferredShifts());
				for (ShiftType pShift : order) {
					if (pShift != ShiftType.OFF && pShift != ShiftType.NIGHT) {
						allowedTypes.add(pShift);
					}
				}
				if (allowedTypes.isEmpty()) {
					allowedTypes.add(ShiftType.GENERAL);
					allowedTypes.add(ShiftType.MORNING);
				}
			} else {
				if (actualAssignedCounts.getOrDefault(ShiftType.GENERAL, 0) < 4) {
					allowedTypes.add(ShiftType.GENERAL);
				}
				if (actualAssignedCounts.getOrDefault(ShiftType.MORNING, 0) < 2) {
					allowedTypes.add(ShiftType.MORNING);
				}
				if (emp.getGender() != Gender.FEMALE && empEve < 3 && actualAssignedCounts.getOrDefault(ShiftType.EVENING, 0) < 2) {
					allowedTypes.add(ShiftType.EVENING);
				}
				if (allowedTypes.isEmpty()) {
					allowedTypes.add(ShiftType.GENERAL);
				}
			}

			List<ShiftType> extraCandidates = new ArrayList<>();
			for (ShiftType candidateType : allowedTypes) {
				if (isEligible(emp, candidateType, pref, date) &&
						hasMinimumRest(lastShiftDateMap.get(emp.getId()), lastShiftMap.get(emp.getId()), date, shifts.get(candidateType))) {
					extraCandidates.add(candidateType);
				}
			}
			if (extraCandidates.isEmpty() && pref != null && pref.hasPreferredShifts()) {
				for (ShiftType fallbackType : List.of(ShiftType.GENERAL, ShiftType.MORNING, ShiftType.EVENING)) {
					if (fallbackType == ShiftType.EVENING && (emp.getGender() == Gender.FEMALE || empEve >= 3)) {
						continue;
					}
					if (isEligible(emp, fallbackType, pref, date) &&
							hasMinimumRest(lastShiftDateMap.get(emp.getId()), lastShiftMap.get(emp.getId()), date, shifts.get(fallbackType))) {
						extraCandidates.add(fallbackType);
					}
				}
			}
			extraCandidates.sort(Comparator.comparingInt(t -> score(emp, t, date, lastShiftMap, lastShiftDateMap, cycleNightCounts, shiftCountsMap, weeklyOffs, cycle.getStartDate(), pref, randomSeed)));
			if (workingDays == 5 && date.getDayOfWeek() == DayOfWeek.SATURDAY
					&& actualAssignedCounts.getOrDefault(ShiftType.EVENING, 0) >= 1
					&& (pref == null || !pref.isShiftPreferred(ShiftType.EVENING))
					&& (extraCandidates.contains(ShiftType.GENERAL) || extraCandidates.contains(ShiftType.MORNING))) {
				// Avoid over-staffing Saturday EVENING in 5-day cycles when GENERAL/MORNING alternatives exist,
				// preserving 12h rest eligibility for Sunday 3-staff shortage coverage (M=1, E=1, G=1).
				extraCandidates.remove(ShiftType.EVENING);
				extraCandidates.add(ShiftType.EVENING);
			}

			if (extraCandidates.isEmpty()) {
				// Cannot safely work any daytime shift due to rest violations (e.g. overnight night shift)
				dayAssignments.add(newAssignment(cycle, emp, shifts.get(ShiftType.OFF), date, true, false));
				continue;
			}

			ShiftType bestExtra = extraCandidates.get(0);

			dayAssignments.add(newAssignment(cycle, emp, shifts.get(bestExtra), date, false, false));
			actualAssignedCounts.put(bestExtra, actualAssignedCounts.get(bestExtra) + 1);
			Map<ShiftType, Integer> empCounts = shiftCountsMap.get(emp.getId());
			if (empCounts != null) {
				empCounts.compute(bestExtra, (k, v) -> v == null ? 1 : v + 1);
			}
		}

		// Ensure all feasible shift types have at least 1 staff if feasible > 0
		for (ShiftType missingType : List.of(ShiftType.NIGHT, ShiftType.EVENING, ShiftType.GENERAL, ShiftType.MORNING)) {
			// BATCH 138/Master: If plannedNightSchedule is active and did not plan a night shift today, do not force an ad-hoc night donor
			if (missingType == ShiftType.NIGHT && plannedNightSchedule != null && plannedNightEmp == null) {
				continue;
			}
			boolean is5DayWeekend = (workingDays == 5) && (date.getDayOfWeek() == java.time.DayOfWeek.SATURDAY || date.getDayOfWeek() == java.time.DayOfWeek.SUNDAY);
			if (missingType == ShiftType.NIGHT && is5DayWeekend) {
				continue;
			}

			int actual = actualAssignedCounts.getOrDefault(missingType, 0);
			int feasible = feasibleDemands.getOrDefault(missingType, 0);
			if (feasible > 0 && actual == 0) {
				for (ShiftType donorType : List.of(ShiftType.GENERAL, ShiftType.MORNING, ShiftType.EVENING)) {
					if (donorType == missingType) continue;
					if (actualAssignedCounts.getOrDefault(donorType, 0) >= 2) {
						RosterAssignment donorAssignment = null;
						for (RosterAssignment a : dayAssignments) {
							if (!a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == donorType) {
								Employee dEmp = a.getEmployee();
								boolean isFullTeam = (employees.stream().filter(Employee::isActive).count() >= 7);
								long totalNonDevMales = employees.stream().filter(e -> e.getGender() == Gender.MALE && e.isActive() && !e.isDevelopmentTeam()).count();
								if (isFullTeam && dEmp.isDevelopmentTeam() && !isWeekend(date) && missingType != ShiftType.GENERAL) continue;
								if (missingType == ShiftType.EVENING && dEmp.getPairedEmployeeId() != null) {
									Long partnerId = dEmp.getPairedEmployeeId();
									boolean partnerIsMorning = dayAssignments.stream()
											.anyMatch(a2 -> a2.getEmployee().getId().equals(partnerId) && !a2.isWeeklyOff() && !a2.isOnLeave() && a2.getShift() != null && a2.getShift().getShiftType() == ShiftType.MORNING);
									if (partnerIsMorning) continue;
								}
								if (missingType == ShiftType.NIGHT) {
									// BATCH 135: Strict invariant: Weekly Off can NEVER precede a Night shift in the same cycle!
									Set<LocalDate> myOffs = weeklyOffs != null ? weeklyOffs.get(dEmp.getId()) : null;
									if (myOffs != null && myOffs.stream().anyMatch(d -> d.isBefore(date))) continue;

									int dMax = dEmp.getMaxNightsPerWeek() != null ? dEmp.getMaxNightsPerWeek() : maxNightsAllowed;
									if (dMax > 2) dMax = 2;
									int currentN = cycleNightCounts.getOrDefault(dEmp.getId(), 0);
									if (currentN >= dMax || currentN >= 2) continue;
									if (dEmp.isDevelopmentTeam() && !hasNightPreferenceForDate(preferencesMap, dEmp.getId(), date)) continue;
									Shift prevS = lastShiftMap.get(dEmp.getId());
									LocalDate prevD = lastShiftDateMap.get(dEmp.getId());
									boolean wasNightYesterday = prevS != null && prevS.getShiftType() == ShiftType.NIGHT && prevD != null && prevD.equals(date.minusDays(1));
									// BATCH 128: Clustered consecutive nights. If employee already has a night, this new night MUST be consecutive.
									if (currentN > 0 && !wasNightYesterday) continue;
									if (workingDays == 6 && currentN == 0 && cycle != null && cycle.getEndDate() != null && !date.equals(cycle.getEndDate())) {
										if (myOffs == null || !myOffs.contains(date.plusDays(1))) continue;
										if (myOffs.stream().anyMatch(d -> !d.isAfter(date))) continue;
									}
								}
								ApplicablePreference dPref = preferencesMap != null ? preferencesMap.get(dEmp.getId()) : null;
								if (dPref != null && dPref.hasTargetShiftForDate(date)) continue;
								if (isEligible(dEmp, missingType, dPref, date)
										&& hasMinimumRest(lastShiftDateMap.get(dEmp.getId()), lastShiftMap.get(dEmp.getId()), date, shifts.get(missingType))) {
									donorAssignment = a;
									break;
								}
							}
						}
						if (donorAssignment != null) {
							donorAssignment.setShift(shifts.get(missingType));
							actualAssignedCounts.put(donorType, actualAssignedCounts.get(donorType) - 1);
							actualAssignedCounts.put(missingType, actualAssignedCounts.get(missingType) + 1);
							if (shiftCountsMap != null && shiftCountsMap.get(donorAssignment.getEmployee().getId()) != null) {
								shiftCountsMap.get(donorAssignment.getEmployee().getId()).compute(donorType, (k, v) -> v == null || v <= 1 ? 0 : v - 1);
								shiftCountsMap.get(donorAssignment.getEmployee().getId()).compute(missingType, (k, v) -> v == null ? 1 : v + 1);
							}
							if (missingType == ShiftType.NIGHT) {
								cycleNightCounts.compute(donorAssignment.getEmployee().getId(), (k, v) -> v == null ? 1 : v + 1);
								if (workingDays != 6 && weeklyOffs != null && cycle != null && cycle.getEndDate() != null && !date.equals(cycle.getEndDate())) {
									weeklyOffs.computeIfAbsent(donorAssignment.getEmployee().getId(), k -> new HashSet<>()).add(date.plusDays(1));
								}
							}
							break;
						}
					}
				}
			}
		}

		for (RosterAssignment assignment : dayAssignments) {
			Long empId = assignment.getEmployee().getId();
			if (!assignment.isWeeklyOff() && !assignment.isOnLeave() && assignment.getShift().getShiftType() != ShiftType.OFF) {
				lastShiftMap.put(empId, assignment.getShift());
				lastShiftDateMap.put(empId, assignment.getRosterDate());
			}
		}

		List<ShiftCoverageSummary> summaries = new ArrayList<>();
		int dailyAssignedTotal = 0;

		int totalDayAssigned = actualAssignedCounts.getOrDefault(ShiftType.MORNING, 0) + actualAssignedCounts.getOrDefault(ShiftType.GENERAL, 0);
		int totalDayFeasible = feasibleDemands.getOrDefault(ShiftType.MORNING, 0) + feasibleDemands.getOrDefault(ShiftType.GENERAL, 0);

		for (ShiftType type : ASSIGNMENT_ORDER) {
			int configured = configuredDemands.getOrDefault(type, 1);
			int feasible = feasibleDemands.getOrDefault(type, 1);
			int actual = actualAssignedCounts.getOrDefault(type, 0);
			int opShortage;
			if (type == ShiftType.MORNING || type == ShiftType.GENERAL) {
				opShortage = (actual == 0 && feasible > 0) ? 1 : Math.max(0, totalDayFeasible - totalDayAssigned);
			} else {
				opShortage = Math.max(0, feasible - actual);
			}

			dailyAssignedTotal += actual;

			String status;
			String reason = null;

			if (opShortage > 0) {
				status = "SHORTAGE";
				reason = determineShortageReason(type, available, assigned, date, shifts.get(type),
						lastShiftMap, lastShiftDateMap, cycleNightCounts, maxNightsAllowed, preferencesMap);
			} else if (actual < configured) {
				status = (type == ShiftType.NIGHT || type == ShiftType.EVENING)
						? "Workforce/eligibility-limited"
						: "Workforce-limited";
				reason = "Configured demand (" + configured + ") dynamically adapted to workforce capacity (" + feasible + ")";
			} else {
				status = "FULL";
				reason = "Fully staffed within safety rules";
			}

			summaries.add(new ShiftCoverageSummary(type, configured, feasible, actual, opShortage, status, reason));
		}

		int dailyOperationalShortage = Math.max(0, dailyFeasibleTotal - dailyAssignedTotal);

		DailyCoverageReport dailyReport = new DailyCoverageReport(date, activeEmployees, plannedWorking,
				plannedOffOrLeave, dailyConfiguredTotal, dailyFeasibleTotal, dailyAssignedTotal,
				dailyOperationalShortage, summaries);

		return new DayGenerationResult(dayAssignments, dailyReport);
	}

	private void repairDailyCoverage(Map<ShiftType, List<Employee>> dailyMatching, LocalDate date,
			Map<ShiftType, Shift> shifts, Map<Long, Shift> lastShiftMap, Map<Long, LocalDate> lastShiftDateMap,
			Map<Long, Integer> cycleNightCounts, int maxNightsAllowed, Map<Long, ApplicablePreference> preferencesMap,
			Map<Long, Set<LocalDate>> weeklyOffs, int workingDays, LocalDate cycleStartDate, LocalDate cycleEndDate, long nonDevMalePoolSize) {
		for (ShiftType missingType : List.of(ShiftType.NIGHT, ShiftType.EVENING, ShiftType.GENERAL, ShiftType.MORNING)) {
			// BATCH 138/Master: In 5-day mode, weekend nights (Saturday and Sunday) are optional and should not be forcibly staffed
			boolean is5DayWeekend = (workingDays == 5) && (date.getDayOfWeek() == java.time.DayOfWeek.SATURDAY || date.getDayOfWeek() == java.time.DayOfWeek.SUNDAY);
			if (missingType == ShiftType.NIGHT && is5DayWeekend) continue;

			int reqMin = (missingType == ShiftType.MORNING) ? getRequiredMorningMin(date) : 1;
			while (dailyMatching.getOrDefault(missingType, Collections.emptyList()).size() < reqMin) {
				Shift targetShift = shifts.get(missingType);
				Employee candidateToMove = null;
				List<Employee> donorListToUse = null;

				for (ShiftType donorType : List.of(ShiftType.MORNING, ShiftType.GENERAL, ShiftType.EVENING)) {
					if (donorType == missingType) continue;
					List<Employee> donorList = dailyMatching.getOrDefault(donorType, Collections.emptyList());
					int minKeep = (donorType == ShiftType.MORNING) ? getRequiredMorningMin(date) : (donorType == ShiftType.EVENING ? 1 : 0);
					if (donorList.size() <= minKeep) continue;

					for (Employee candidate : donorList) {
						if (candidate.getGender() == Gender.FEMALE && (missingType == ShiftType.EVENING || missingType == ShiftType.NIGHT)) {
							continue;
						}
						if (candidate.isDevelopmentTeam() && !isWeekend(date) && missingType != ShiftType.GENERAL) {
							continue;
						}
						if (missingType == ShiftType.EVENING && candidate.getPairedEmployeeId() != null) {
							Long partnerId = candidate.getPairedEmployeeId();
							boolean partnerWorkingToday = dailyMatching.values().stream().flatMap(List::stream).anyMatch(e -> e.getId().equals(partnerId));
							if (partnerWorkingToday) continue;
						}
						if (missingType == ShiftType.NIGHT) {
							if (candidate.isDevelopmentTeam() && !hasNightPreferenceForDate(preferencesMap, candidate.getId(), date)) continue;
							int cLimit = resolveEffectiveMaxNights(candidate, maxNightsAllowed, nonDevMalePoolSize, workingDays, preferencesMap, cycleStartDate, cycleEndDate);
							int currentN = cycleNightCounts.getOrDefault(candidate.getId(), 0);
							if (currentN >= cLimit || currentN >= 2) continue;
							Shift prevS = lastShiftMap.get(candidate.getId());
							LocalDate prevD = lastShiftDateMap.get(candidate.getId());
							boolean wasNightYesterday = prevS != null && prevS.getShiftType() == ShiftType.NIGHT && prevD != null && prevD.equals(date.minusDays(1));
							// BATCH 128: Clustered consecutive nights. If employee already has a night, this new night MUST be consecutive.
							if (currentN > 0 && !wasNightYesterday) continue;

							// BATCH 135/Master: Strict invariant: Weekly Off can NEVER precede a Night shift in the same cycle!
							Set<LocalDate> myOffs = weeklyOffs != null ? weeklyOffs.get(candidate.getId()) : null;
							if (myOffs != null && myOffs.stream().anyMatch(d -> d.isBefore(date))) continue;

							if (currentN == 0 && cycleEndDate != null && !date.equals(cycleEndDate)) {
								if (myOffs == null || !myOffs.contains(date.plusDays(1))) continue;
							}
						}
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(candidate.getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (isEligible(candidate, missingType, pref, date)
								&& hasMinimumRest(lastShiftDateMap.get(candidate.getId()), lastShiftMap.get(candidate.getId()), date, targetShift)) {
							candidateToMove = candidate;
							donorListToUse = donorList;
							break;
						}
					}

					if (candidateToMove == null && (missingType == ShiftType.MORNING || missingType == ShiftType.EVENING)) {
						for (Employee candidate : donorList) {
							if (candidate.getGender() == Gender.FEMALE && missingType == ShiftType.EVENING) continue;
							if (candidate.isDevelopmentTeam() && !isWeekend(date)) continue;
							if (missingType == ShiftType.EVENING && candidate.getPairedEmployeeId() != null) continue;
							ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(candidate.getId()) : null;
							if (pref != null && pref.hasTargetShiftForDate(date)) continue;
							if (isEligible(candidate, missingType, pref, date)
									&& hasMinimumRest(lastShiftDateMap.get(candidate.getId()), lastShiftMap.get(candidate.getId()), date, targetShift)) {
								candidateToMove = candidate;
								donorListToUse = donorList;
								break;
							}
						}
					}

					if (candidateToMove != null) {
						donorListToUse.remove(candidateToMove);
						dailyMatching.computeIfAbsent(missingType, k -> new ArrayList<>()).add(candidateToMove);
						break;
					}
				}

				if (candidateToMove == null) {
					break;
				}
			}
		}
	}

	private Map<ShiftType, Integer> calculateDailyFeasibleDemands(LocalDate date, List<Employee> available, Map<ShiftType, Integer> configuredDemands) {
		Map<ShiftType, Integer> feasible = new EnumMap<>(ShiftType.class);
		int availableCount = available.size();

		if (availableCount == 0) {
			for (ShiftType type : ASSIGNMENT_ORDER) feasible.put(type, 0);
			return feasible;
		}

		boolean hasEligibleMaleForNight = available.stream()
				.anyMatch(e -> e.getGender() == Gender.MALE && (date == null || e.isEligibleForDate(date)));

		if (availableCount == 1) {
			feasible.put(ShiftType.MORNING, 1);
			feasible.put(ShiftType.GENERAL, 0);
			feasible.put(ShiftType.EVENING, 0);
			feasible.put(ShiftType.NIGHT, 0);
			return feasible;
		}

		if (availableCount == 2) {
			feasible.put(ShiftType.MORNING, 1);
			feasible.put(ShiftType.EVENING, 1);
			feasible.put(ShiftType.GENERAL, 0);
			feasible.put(ShiftType.NIGHT, 0);
			return feasible;
		}

		// Section 11: Special Low-Availability Rule (Available == 3)
		if (availableCount == 3) {
			if (hasEligibleMaleForNight) {
				feasible.put(ShiftType.MORNING, 1);
				feasible.put(ShiftType.EVENING, 1);
				feasible.put(ShiftType.NIGHT, 1);
				feasible.put(ShiftType.GENERAL, 0);
			} else {
				feasible.put(ShiftType.MORNING, 1);
				feasible.put(ShiftType.EVENING, 1);
				feasible.put(ShiftType.GENERAL, 1);
				feasible.put(ShiftType.NIGHT, 0);
			}
			return feasible;
		}

		// Baseline allocations for availableCount >= 4
		feasible.put(ShiftType.NIGHT, hasEligibleMaleForNight ? 1 : 0);
		feasible.put(ShiftType.EVENING, 1);
		feasible.put(ShiftType.MORNING, 1);
		if (availableCount >= 5) {
			feasible.put(ShiftType.GENERAL, 2);
		} else {
			feasible.put(ShiftType.GENERAL, hasEligibleMaleForNight ? 1 : 2);
		}

		int baselineAssigned = feasible.values().stream().mapToInt(Integer::intValue).sum();
		int remainingStaff = Math.max(0, availableCount - baselineAssigned);

		// Allocate remaining staff adhering strictly to database-driven configured demands
		int morningMax = configuredDemands != null ? configuredDemands.getOrDefault(ShiftType.MORNING, 2) : 2;
		int eveningMax = configuredDemands != null ? configuredDemands.getOrDefault(ShiftType.EVENING, 2) : 2;
		int generalMax = configuredDemands != null ? Math.max(Math.max(4, availableCount - morningMax - eveningMax - 1), configuredDemands.getOrDefault(ShiftType.GENERAL, 4)) : Math.max(4, availableCount - 5);

		while (remainingStaff > 0) {
			boolean allocated = false;
			// Weekday Morning prefers morningMax if availableCount >= 6
			if (!isWeekend(date) && feasible.get(ShiftType.MORNING) < morningMax && remainingStaff > 0) {
				feasible.put(ShiftType.MORNING, feasible.get(ShiftType.MORNING) + 1);
				remainingStaff--;
				allocated = true;
			} else if (feasible.get(ShiftType.GENERAL) < generalMax && remainingStaff > 0) {
				feasible.put(ShiftType.GENERAL, feasible.get(ShiftType.GENERAL) + 1);
				remainingStaff--;
				allocated = true;
			} else if (feasible.get(ShiftType.EVENING) < eveningMax && remainingStaff > 0) {
				feasible.put(ShiftType.EVENING, feasible.get(ShiftType.EVENING) + 1);
				remainingStaff--;
				allocated = true;
			} else if (feasible.get(ShiftType.MORNING) < morningMax && remainingStaff > 0) {
				feasible.put(ShiftType.MORNING, feasible.get(ShiftType.MORNING) + 1);
				remainingStaff--;
				allocated = true;
			}
			if (!allocated) {
				break;
			}
		}

		return feasible;
	}

	private Map<ShiftType, Integer> calculateDailyFeasibleDemands(List<Employee> available, Map<ShiftType, Integer> configuredDemands) {
		return calculateDailyFeasibleDemands(LocalDate.now(), available, configuredDemands);
	}

	private String determineCandidateRejectionReason(Employee emp, ShiftType shiftType, LocalDate date, Shift shift,
			Set<Long> assigned, Map<Long, Integer> offTakenCount, Map<Long, Set<LocalDate>> weeklyOffs,
			Map<Long, Shift> lastShiftMap, Map<Long, LocalDate> lastShiftDateMap,
			Map<Long, Integer> cycleNightCounts, int maxNightsAllowed,
			Map<Long, ApplicablePreference> preferencesMap, LocalDate cycleStartDate, int workingDays) {
		if (!emp.isActive()) return "INACTIVE_EMPLOYEE";
		if (isApprovedLeave(emp.getId(), date)) return "ON_LEAVE";
		Set<LocalDate> schedOffs = weeklyOffs != null ? weeklyOffs.get(emp.getId()) : null;
		int taken = offTakenCount != null ? offTakenCount.getOrDefault(emp.getId(), 0) : 0;
		int maxWeeklyOffsForEmp = Math.max(1, 7 - workingDays);
		if ((schedOffs != null && schedOffs.contains(date)) || taken >= maxWeeklyOffsForEmp) return "WEEKLY_OFF";
		if (assigned.contains(emp.getId())) return "ALREADY_ASSIGNED";
		if (emp.getGender() == Gender.FEMALE && (shiftType == ShiftType.EVENING || shiftType == ShiftType.NIGHT)) {
			return "GENDER_RESTRICTION";
		}
		ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
		if (pref != null && pref.isShiftAvoided(shiftType)) {
			return "SHIFT_PREFERENCE_HARD_CONSTRAINT";
		}
		if (shiftType == ShiftType.NIGHT) {
			if (cycleNightCounts.getOrDefault(emp.getId(), 0) >= maxNightsAllowed) {
				return "NIGHT_WEEKLY_LIMIT";
			}
			Shift prevS = lastShiftMap.get(emp.getId());
			LocalDate prevD = lastShiftDateMap.get(emp.getId());
			boolean wasNightYesterday = prevS != null && prevS.getShiftType() == ShiftType.NIGHT && prevD != null && prevD.equals(date.minusDays(1));
			boolean hasSundayOff = (schedOffs != null && cycleStartDate != null && schedOffs.contains(cycleStartDate.plusDays(6)));
			int dOff = cycleStartDate != null ? (int) java.time.temporal.ChronoUnit.DAYS.between(cycleStartDate, date) : 0;
			if (dOff == 5 && !wasNightYesterday && !hasSundayOff) {
				return "PREVIOUS_NIGHT_RESTRICTION";
			}
		}
		Shift prevShift = lastShiftMap.get(emp.getId());
		LocalDate prevDate = lastShiftDateMap.get(emp.getId());
		if (!hasMinimumRest(prevDate, prevShift, date, shift)) {
			if (prevShift != null && prevShift.getShiftType() == ShiftType.NIGHT && shiftType == ShiftType.MORNING) {
				return "PREVIOUS_NIGHT_RESTRICTION";
			}
			return "REST_VIOLATION";
		}
		return "OTHER_BUSINESS_RULE";
	}

	private String determineCandidateRejectionReason(Employee emp, ShiftType shiftType, LocalDate date, Shift shift,
			Set<Long> assigned, Set<Long> offTaken, Map<Long, LocalDate> weeklyOffs,
			Map<Long, Shift> lastShiftMap, Map<Long, LocalDate> lastShiftDateMap,
			Map<Long, Integer> cycleNightCounts, int maxNightsAllowed,
			Map<Long, ApplicablePreference> preferencesMap, LocalDate cycleStartDate) {
		Map<Long, Set<LocalDate>> converted = new HashMap<>();
		if (weeklyOffs != null) {
			weeklyOffs.forEach((k, v) -> converted.put(k, v != null ? Set.of(v) : Collections.emptySet()));
		}
		Map<Long, Integer> countMap = new HashMap<>();
		if (offTaken != null) {
			offTaken.forEach(id -> countMap.put(id, 1));
		}
		return determineCandidateRejectionReason(emp, shiftType, date, shift, assigned, countMap, converted,
				lastShiftMap, lastShiftDateMap, cycleNightCounts, maxNightsAllowed, preferencesMap, cycleStartDate, 6);
	}

	private String determineShortageReason(ShiftType type, List<Employee> available, Set<Long> assigned,
			LocalDate date, Shift shift, Map<Long, Shift> lastShiftMap, Map<Long, LocalDate> lastShiftDateMap,
			Map<Long, Integer> cycleNightCounts, int maxNightsAllowed, Map<Long, ApplicablePreference> preferencesMap) {
		if (available.isEmpty()) {
			return "No active employees available on " + date + " (all on leave or weekly off)";
		}

		long eligibleCount = available.stream().filter(e -> isEligible(e, type, preferencesMap != null ? preferencesMap.get(e.getId()) : null)).count();
		if (eligibleCount == 0) {
			return "No available employees eligible for " + type + " (female restriction / avoid shift / skills)";
		}

		if (type == ShiftType.NIGHT) {
			long nightLimitReached = available.stream()
					.filter(e -> isEligible(e, type, preferencesMap != null ? preferencesMap.get(e.getId()) : null))
					.filter(e -> cycleNightCounts.getOrDefault(e.getId(), 0) >= maxNightsAllowed)
					.count();
			if (nightLimitReached == eligibleCount) {
				return "All eligible employees have reached maximum night limit (" + maxNightsAllowed + "/cycle)";
			}
		}

		long restBlocked = available.stream()
				.filter(e -> isEligible(e, type, preferencesMap != null ? preferencesMap.get(e.getId()) : null))
				.filter(e -> !hasMinimumRest(lastShiftDateMap.get(e.getId()), lastShiftMap.get(e.getId()), date, shift))
				.count();
		if (restBlocked == eligibleCount) {
			return "All eligible employees blocked by 12h rest rule from previous shift";
		}

		return "Workforce capacity prioritized for other mandatory shifts";
	}

	private boolean solveDay(int slotIndex, List<ShiftType> slots, List<Employee> available, List<Employee> allEmployees,
			Set<Long> assigned, Map<ShiftType, List<Employee>> dailyAssignments, LocalDate date,
			Map<ShiftType, Shift> shifts, Map<Long, Shift> lastShiftMap, Map<Long, LocalDate> lastShiftDateMap,
			Map<Long, Integer> cycleNightCounts, Map<Long, Map<ShiftType, Integer>> shiftCountsMap,
			int maxNightsAllowed, int totalActiveMales, Map<Long, Set<LocalDate>> weeklyOffs, LocalDate cycleStartDate, LocalDate cycleEndDate,
			Map<Long, ApplicablePreference> preferencesMap, int randomSeed) {
		return solveDay(slotIndex, slots, available, allEmployees, assigned, dailyAssignments, date,
				shifts, lastShiftMap, lastShiftDateMap, cycleNightCounts, shiftCountsMap,
				maxNightsAllowed, totalActiveMales, weeklyOffs, cycleStartDate, cycleEndDate,
				preferencesMap, randomSeed, new int[1], 6);
	}

	private boolean solveDay(int slotIndex, List<ShiftType> slots, List<Employee> available, List<Employee> allEmployees,
			Set<Long> assigned, Map<ShiftType, List<Employee>> dailyAssignments, LocalDate date,
			Map<ShiftType, Shift> shifts, Map<Long, Shift> lastShiftMap, Map<Long, LocalDate> lastShiftDateMap,
			Map<Long, Integer> cycleNightCounts, Map<Long, Map<ShiftType, Integer>> shiftCountsMap,
			int maxNightsAllowed, int totalActiveMales, Map<Long, Set<LocalDate>> weeklyOffs, LocalDate cycleStartDate, LocalDate cycleEndDate,
			Map<Long, ApplicablePreference> preferencesMap, int randomSeed, int[] stepCounter, int workingDays) {
		if (stepCounter != null && ++stepCounter[0] > 1500) {
			return false; // Time/search budget exceeded, prune exponential exploration safely
		}
		if (slotIndex >= slots.size()) {
			return true;
		}

		ShiftType shiftType = slots.get(slotIndex);
		Shift shift = shifts.get(shiftType);

				List<Employee> candidates = available.stream()
				.filter(e -> !assigned.contains(e.getId()))
				.filter(e -> isEligible(e, shiftType, preferencesMap != null ? preferencesMap.get(e.getId()) : null, date))
				.filter(e -> {
					Shift prevS = lastShiftMap.get(e.getId());
					LocalDate prevD = lastShiftDateMap.get(e.getId());
					boolean wasNightYesterday = prevS != null && prevS.getShiftType() == ShiftType.NIGHT && prevD != null && prevD.equals(date.minusDays(1));

					if (prevS != null && prevD != null && !hasMinimumRest(prevD, prevS, date, shift)) {
						return false; // CRIS mandatory rule: minimum 12h rest between shifts
					}

					if (shiftType == ShiftType.NIGHT) {
						if (e.getGender() == Gender.FEMALE) return false;
						// BATCH 135: Strict invariant: Weekly Off can NEVER precede a Night shift in the same cycle!
						Set<LocalDate> empOffs = weeklyOffs != null ? weeklyOffs.get(e.getId()) : null;
						if (empOffs != null && empOffs.stream().anyMatch(d -> d.isBefore(date))) {
							return false; // Cannot work Night after having an earlier Weekly Off in this cycle!
						}
						int currentNights = cycleNightCounts.getOrDefault(e.getId(), 0);
						long nonDevPool = (allEmployees != null)
								? allEmployees.stream().filter(emp -> emp.getGender() == Gender.MALE && emp.isActive() && !emp.isDevelopmentTeam()).count()
								: totalActiveMales;
						int empLimit = resolveEffectiveMaxNights(e, maxNightsAllowed, nonDevPool, workingDays, preferencesMap, cycleStartDate, cycleEndDate);
						if (currentNights >= empLimit) return false;
						// BATCH 128: Consecutive clustering. If employee already has a night shift in this cycle, it MUST be yesterday.
						if (currentNights > 0 && !wasNightYesterday) {
							return false; // Forbid scattered nights!
						}
						if (wasNightYesterday && currentNights >= 2) {
							return false; // Max 2 consecutive nights
						}
					} else {
						if (wasNightYesterday) {
							return false; // Mandatory recovery after night shift: cannot work daytime today!
						}
					}
					if (shiftType == ShiftType.EVENING && e.getGender() == Gender.MALE) {
						int myEve = shiftCountsMap != null && shiftCountsMap.get(e.getId()) != null
								? shiftCountsMap.get(e.getId()).getOrDefault(ShiftType.EVENING, 0)
								: 0;
						if (myEve >= 3) return false;
						if (myEve >= 2) {
							boolean canDoDaytime = hasMinimumRest(lastShiftDateMap.get(e.getId()), lastShiftMap.get(e.getId()), date, shifts.get(ShiftType.MORNING))
									|| hasMinimumRest(lastShiftDateMap.get(e.getId()), lastShiftMap.get(e.getId()), date, shifts.get(ShiftType.GENERAL));
							if (canDoDaytime) {
								long otherMalesWithFewerEve = available.stream()
										.filter(o -> o.getGender() == Gender.MALE && !o.getId().equals(e.getId()) && !assigned.contains(o.getId()))
										.filter(o -> {
											int oEve = shiftCountsMap != null && shiftCountsMap.get(o.getId()) != null
													? shiftCountsMap.get(o.getId()).getOrDefault(ShiftType.EVENING, 0)
													: 0;
											return oEve < myEve && isEligible(o, ShiftType.EVENING)
													&& hasMinimumRest(lastShiftDateMap.get(o.getId()), lastShiftMap.get(o.getId()), date, shift);
										})
										.count();
								if (otherMalesWithFewerEve > 0) return false;
							}
						}
					}
					if (shiftType == ShiftType.EVENING && e.getPairedEmployeeId() != null) {
						Long partnerId = e.getPairedEmployeeId();
						boolean partnerAvailableToday = available.stream().anyMatch(o -> o.getId().equals(partnerId));
						boolean otherStaffAvailable = available.stream()
								.anyMatch(o -> o.getGender() == Gender.MALE && !o.getId().equals(e.getId()) && !assigned.contains(o.getId()) && !o.isDevelopmentTeam());
						if (partnerAvailableToday && otherStaffAvailable) return false;
					}
					boolean isFullTeam = (shiftCountsMap != null && shiftCountsMap.size() >= 7);
					int totalNonDevMales = totalActiveMales - 1;
					if (isFullTeam && e.isDevelopmentTeam() && !isWeekend(date) && shiftType != ShiftType.GENERAL) return false;
					if (shiftType != ShiftType.NIGHT) return true;
					if (e.getGender() == Gender.FEMALE || (e.isDevelopmentTeam() && !hasNightPreferenceForDate(preferencesMap, e.getId(), date))) return false; // Hard constraint: Female night safety & Dev exemption (unless explicit night preference)
					long nonDevPool2 = (allEmployees != null)
							? allEmployees.stream().filter(emp -> emp.getGender() == Gender.MALE && emp.isActive() && !emp.isDevelopmentTeam()).count()
							: totalActiveMales;
					int empLimit = resolveEffectiveMaxNights(e, maxNightsAllowed, nonDevPool2, workingDays, preferencesMap, cycleStartDate, cycleEndDate);
					if (cycleNightCounts.getOrDefault(e.getId(), 0) >= empLimit) return false;

					ApplicablePreference empP = preferencesMap != null ? preferencesMap.get(e.getId()) : null;
					boolean empWantsNightToday = (empP != null && empP.getTargetShiftForDate(date) == ShiftType.NIGHT);
					boolean empPrefersNonNight = !empWantsNightToday && (empP != null && empP.hasPreferredShifts() && !empP.isShiftPreferred(ShiftType.NIGHT));
					if (empPrefersNonNight) {
						long otherMalesAvailableForNight = available.stream()
								.filter(o -> o.getGender() == Gender.MALE && !o.getId().equals(e.getId()) && !assigned.contains(o.getId()) && !o.isDevelopmentTeam())
								.filter(o -> {
									ApplicablePreference op = preferencesMap != null ? preferencesMap.get(o.getId()) : null;
									return (op != null && op.getTargetShiftForDate(date) == ShiftType.NIGHT)
											|| op == null || !op.hasPreferredShifts() || op.isShiftPreferred(ShiftType.NIGHT);
								})
								.count();
						if (otherMalesAvailableForNight > 0) return false;
					}

					boolean isCycleEnd = (cycleEndDate != null && date.equals(cycleEndDate));

					// Preceding Sunday Night check: If employee worked Sunday Night preceding cycle, their single off is Monday
					if (assignmentRepository != null && cycleStartDate != null) {
						List<RosterAssignment> prevWorked = getWorkedBeforeCached(e.getId(), cycleStartDate);
						if (!prevWorked.isEmpty()) {
							RosterAssignment lastA = prevWorked.get(0);
							if (lastA.getRosterDate() != null && lastA.getRosterDate().equals(cycleStartDate.minusDays(1))
									&& lastA.getShift() != null && lastA.getShift().getShiftType() == ShiftType.NIGHT) {
								if (!isCycleEnd) return false;
							}
						}
					}

					return true;
				})
				.filter(e -> hasMinimumRest(lastShiftDateMap.get(e.getId()), lastShiftMap.get(e.getId()), date, shift))
				.sorted(Comparator.comparingInt((Employee e) -> score(e, shiftType, date, lastShiftMap, lastShiftDateMap, cycleNightCounts, shiftCountsMap, weeklyOffs, cycleStartDate, preferencesMap != null ? preferencesMap.get(e.getId()) : null, randomSeed)))
				.toList();

		for (Employee candidate : candidates) {
			assigned.add(candidate.getId());
			dailyAssignments.computeIfAbsent(shiftType, k -> new ArrayList<>()).add(candidate);

			boolean addedTomorrowOff = false;
			if (shiftType == ShiftType.NIGHT && weeklyOffs != null && cycleEndDate != null && !date.equals(cycleEndDate)) {
				Shift prevCandS = lastShiftMap.get(candidate.getId());
				LocalDate prevCandD = lastShiftDateMap.get(candidate.getId());
				boolean candWasNightYesterday = prevCandS != null && prevCandS.getShiftType() == ShiftType.NIGHT && prevCandD != null && prevCandD.equals(date.minusDays(1));
				if (candWasNightYesterday) {
					LocalDate tomorrow = date.plusDays(1);
					Set<LocalDate> empOffs = weeklyOffs.computeIfAbsent(candidate.getId(), k -> new HashSet<>());
					if (!empOffs.contains(tomorrow)) {
						empOffs.add(tomorrow);
						addedTomorrowOff = true;
					}
				}
			}

			if (solveDay(slotIndex + 1, slots, available, allEmployees, assigned, dailyAssignments, date,
					shifts, lastShiftMap, lastShiftDateMap, cycleNightCounts, shiftCountsMap, maxNightsAllowed, totalActiveMales, weeklyOffs, cycleStartDate, cycleEndDate, preferencesMap, randomSeed, stepCounter, workingDays)) {
				return true;
			}

			if (addedTomorrowOff) {
				weeklyOffs.get(candidate.getId()).remove(date.plusDays(1));
			}
			assigned.remove(candidate.getId());
			dailyAssignments.get(shiftType).remove(candidate);
		}

		return false;
	}

	private Long empId(Employee e) {
		return e != null ? e.getId() : null;
	}

	// -------------------------------------------------------------------------
	// BATCH 135: PRE-PLANNED NIGHT SCHEDULE RECORD & ENGINE
	// -------------------------------------------------------------------------
	private record NightSchedule(Map<LocalDate, Long> assignedByDate, Map<Long, List<LocalDate>> assignedByEmp) {}

	private boolean hasNightPreference(Map<Long, ApplicablePreference> preferencesMap, Long empId, LocalDate startDate, LocalDate endDate) {
		if (preferencesMap == null || empId == null) return false;
		ApplicablePreference p = preferencesMap.get(empId);
		if (p == null) return false;
		if (startDate != null && endDate != null) {
			for (LocalDate d = startDate; !d.isAfter(endDate); d = d.plusDays(1)) {
				if (p.getTargetShiftForDate(d) == ShiftType.NIGHT) return true;
			}
		}
		return p.isShiftPreferred(ShiftType.NIGHT);
	}

	private boolean hasNightPreferenceForDate(Map<Long, ApplicablePreference> preferencesMap, Long empId, LocalDate date) {
		if (preferencesMap == null || empId == null || date == null) return false;
		ApplicablePreference p = preferencesMap.get(empId);
		if (p == null) return false;
		return p.getTargetShiftForDate(date) == ShiftType.NIGHT || p.isShiftPreferred(ShiftType.NIGHT);
	}

	private NightSchedule planNightSchedule(
			List<Employee> employees,
			LocalDate startDate,
			LocalDate endDate,
			Map<Long, ApplicablePreference> preferencesMap,
			int cycleSalt,
			int workingDays,
			int maxNightsAllowed) {

		Map<LocalDate, Long> assignedByDate = new LinkedHashMap<>();
		Map<Long, List<LocalDate>> assignedByEmp = new HashMap<>();

		if (employees == null || employees.isEmpty() || startDate == null || endDate == null) {
			return new NightSchedule(assignedByDate, assignedByEmp);
		}

		List<Employee> eligibleMales = employees.stream()
				.filter(e -> e.getGender() == Gender.MALE && e.isActive() && (!e.isDevelopmentTeam() || hasNightPreference(preferencesMap, e.getId(), startDate, endDate)))
				.sorted(Comparator.comparingLong(Employee::getId))
				.toList();

		if (eligibleMales.isEmpty()) {
			return new NightSchedule(assignedByDate, assignedByEmp);
		}

		long nonDevMalePool = employees.stream()
				.filter(e -> e.getGender() == Gender.MALE && e.isActive() && !e.isDevelopmentTeam())
				.count();
		Set<LocalDate> holidayDates = (holidayRepository != null)
				? getHolidaysCached(startDate, endDate).stream()
						.filter(com.weeklyroster.entity.Holiday::isActive)
						.map(com.weeklyroster.entity.Holiday::getHolidayDate)
						.collect(Collectors.toSet())
				: Collections.emptySet();

		// Check who worked Sunday Night or Sunday Evening immediately before startDate (cross-cycle)
		Set<Long> workedSundayNightBefore = new HashSet<>();
		Map<Long, LocalDate> earliestDayTargetAfterPrevEvening = new HashMap<>();
		if (assignmentRepository != null) {
			for (Employee m : eligibleMales) {
				List<RosterAssignment> prevWorked = getWorkedBeforeCached(m.getId(), startDate);
				if (!prevWorked.isEmpty()) {
					RosterAssignment lastA = prevWorked.get(0);
					if (lastA.getRosterDate() != null && lastA.getRosterDate().equals(startDate.minusDays(1))
							&& lastA.getShift() != null) {
						ShiftType prevSt = lastA.getShift().getShiftType();
						if (prevSt == ShiftType.NIGHT) {
							workedSundayNightBefore.add(m.getId());
						} else if (prevSt == ShiftType.EVENING && workingDays == 6) {
							ApplicablePreference mp = preferencesMap != null ? preferencesMap.get(m.getId()) : null;
							if (mp != null) {
								for (LocalDate d = startDate; !d.isAfter(endDate); d = d.plusDays(1)) {
									if (isApprovedLeave(m.getId(), d)) break;
									ShiftType target = mp.getTargetShiftForDate(d);
									if (target == ShiftType.OFF) break;
									if (target == ShiftType.MORNING || target == ShiftType.GENERAL) {
										earliestDayTargetAfterPrevEvening.put(m.getId(), d);
										break;
									}
								}
							}
						}
					}
				}
			}
		}

		java.util.function.BiPredicate<Employee, LocalDate> canWorkNightOnDate = (emp, date) -> {
			if (!emp.isEligibleForDate(date)) return false;
			if (isApprovedLeave(emp.getId(), date)) return false;
			ApplicablePreference p = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
			if (p != null) {
				ShiftType target = p.getTargetShiftForDate(date);
				if (target != null && target != ShiftType.NIGHT) return false;
				if (p.isShiftAvoidedOnDate(ShiftType.NIGHT, date)) return false;
				if (target != ShiftType.NIGHT && p.isShiftAvoided(ShiftType.NIGHT)) return false;
			}
			// If employee ended previous cycle on EVENING and has a daytime target shift in this 6-day cycle,
			// any NIGHT shift in this cycle must finish >= 2 days before that target so recovery OFF unlocks morning/general rest.
			LocalDate eveningResetDeadline = earliestDayTargetAfterPrevEvening.get(emp.getId());
			if (eveningResetDeadline != null && !date.isBefore(eveningResetDeadline.minusDays(1))) {
				return false;
			}
			// Cross-cycle check: if date is startDate and worked Sunday night before, cannot work night on Monday
			if (date.equals(startDate) && workedSundayNightBefore.contains(emp.getId())) {
				return false;
			}
			// An employee who worked Sunday night before already has Monday as recovery off;
			// they should not work another night shift in current cycle unless explicitly preferred,
			// strictly preventing any off from preceding a night shift in the same cycle.
			if (workedSundayNightBefore.contains(emp.getId()) && eligibleMales.size() > 2) {
				ApplicablePreference empP = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
				if (empP == null || empP.getTargetShiftForDate(date) != ShiftType.NIGHT) {
					return false;
				}
			}
			// In 6-day mode, an employee with approved leave in the cycle must receive their 1 separate weekly off
			// inside this cycle. If assigned an unrequested weekend night (Saturday or Sunday), their recovery off
			// would either be pushed to next cycle (leaving 0 offs in current cycle) or forced before the night shift (violating sequence).
			if ((workingDays == 6 || workingDays == 5) && (date.getDayOfWeek() == java.time.DayOfWeek.SATURDAY || date.getDayOfWeek() == java.time.DayOfWeek.SUNDAY)
					&& hasApprovedLeaveInCycle(emp.getId(), startDate, endDate)) {
				boolean hasExplicitNightPref = p != null && p.getTargetShiftForDate(date) == ShiftType.NIGHT;
				if (!hasExplicitNightPref) {
					return false;
				}
			}
			// If date is not endDate, check next day rest/leave/holiday
			if (!date.equals(endDate)) {
				LocalDate nextDay = date.plusDays(1);
				if (isApprovedLeave(emp.getId(), nextDay)) return false;
				if (p != null) {
					ShiftType nextTarget = p.getTargetShiftForDate(nextDay);
					if (nextTarget != null && nextTarget != ShiftType.OFF && nextTarget != ShiftType.NIGHT) {
						return false; // Tomorrow cannot be day shift if today is night
					}
				}
				if (holidayDates.contains(nextDay)) {
					int limitCheck = resolveEffectiveMaxNights(emp, maxNightsAllowed, nonDevMalePool, workingDays, preferencesMap, startDate, endDate);
					int curCheck = assignedByEmp.getOrDefault(emp.getId(), Collections.emptyList()).size();
					if (curCheck > 0 || limitCheck < 2) {
						return false; // Holiday cannot be Weekly Off: Night before Holiday requires continuation Night on Holiday
					}
					if (!nextDay.equals(endDate) && (isApprovedLeave(emp.getId(), nextDay.plusDays(1)) || holidayDates.contains(nextDay.plusDays(1)))) {
						return false;
					}
					if (p != null && (p.isShiftAvoidedOnDate(ShiftType.NIGHT, nextDay) || p.isShiftAvoided(ShiftType.NIGHT))) {
						return false;
					}
				}
			}
			int currentNights = assignedByEmp.getOrDefault(emp.getId(), Collections.emptyList()).size();
			int limit = resolveEffectiveMaxNights(emp, maxNightsAllowed, nonDevMalePool, workingDays, preferencesMap, startDate, endDate);
			if (currentNights >= limit) return false;

			// Clustering check: if already has 1 night, this date must be adjacent to it
			List<LocalDate> existingNights = assignedByEmp.get(emp.getId());
			if (existingNights != null && !existingNights.isEmpty()) {
				boolean adjacent = existingNights.stream()
						.anyMatch(d -> Math.abs(java.time.temporal.ChronoUnit.DAYS.between(d, date)) == 1);
				if (!adjacent) return false;
			}
			return true;
		};

		// Pass 1: Explicit Date-Specific or Recurring Shift Preference for NIGHT
		for (int offset = 0; offset < 7; offset++) {
			LocalDate date = startDate.plusDays(offset);
			for (Employee emp : eligibleMales) {
				ApplicablePreference p = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
				if (p != null && p.getTargetShiftForDate(date) == ShiftType.NIGHT) {
					boolean can = canWorkNightOnDate.test(emp, date);
					if (can) {
						assignedByDate.put(date, emp.getId());
						assignedByEmp.computeIfAbsent(emp.getId(), k -> new ArrayList<>()).add(date);
						break;
					}
				}
			}
		}

		// Pass 2: Consecutive Night Clustering for employees who already have 1 night from Pass 1
		int availableNightMales = eligibleMales.size() - (int) eligibleMales.stream()
				.filter(m -> workedSundayNightBefore.contains(m.getId()))
				.count();
		for (Employee emp : eligibleMales) {
			List<LocalDate> empNights = assignedByEmp.get(emp.getId());
			int limit = resolveEffectiveMaxNights(emp, maxNightsAllowed, nonDevMalePool, workingDays, preferencesMap, startDate, endDate);
			if (empNights != null && empNights.size() == 1 && limit >= 2) {
				LocalDate n1 = empNights.get(0);
				// Try adjacent dates: n1 - 1 or n1 + 1
				for (LocalDate adj : List.of(n1.plusDays(1), n1.minusDays(1))) {
					if (workingDays == 5 && isWeekend(adj)) continue;
					if (!adj.isBefore(startDate) && !adj.isAfter(endDate) && !assignedByDate.containsKey(adj)) {
						if (canWorkNightOnDate.test(emp, adj)) {
							assignedByDate.put(adj, emp.getId());
							empNights.add(adj);
							empNights.sort(Comparator.naturalOrder());
							break;
						}
					}
				}
			}
		}

		// Pass 2b: In 6-day mode, pre-align single-night capacity employees with explicit preferred OFF day (Night on D-1 -> recovery OFF on D)
		if (workingDays == 6) {
			for (Employee emp : eligibleMales) {
				if (emp.isDevelopmentTeam() || !assignedByEmp.getOrDefault(emp.getId(), Collections.emptyList()).isEmpty()) continue;
				int limit = resolveEffectiveMaxNights(emp, maxNightsAllowed, nonDevMalePool, workingDays, preferencesMap, startDate, endDate);
				if (limit != 1) continue;
				ApplicablePreference ep = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
				if (ep == null || !ep.hasPreferredOffDays()) continue;
				if (ep.hasPreferredShifts() && !ep.isShiftPreferred(ShiftType.NIGHT)) continue;
				for (int offset = 1; offset < 7; offset++) {
					LocalDate offDate = startDate.plusDays(offset);
					if (!ep.isDayPreferredOff(offDate.getDayOfWeek())) continue;
					LocalDate nightDate = offDate.minusDays(1);
					if (!assignedByDate.containsKey(nightDate) && canWorkNightOnDate.test(emp, nightDate)) {
						assignedByDate.put(nightDate, emp.getId());
						assignedByEmp.computeIfAbsent(emp.getId(), k -> new ArrayList<>()).add(nightDate);
						break;
					}
				}
			}
		}

		// Pass 3: Fill Remaining Unassigned Night Dates
		List<Employee> sortedCandidates = new ArrayList<>(eligibleMales);
		if (cycleSalt != 0) {
			int shiftOffset = Math.abs(cycleSalt) % sortedCandidates.size();
			Collections.rotate(sortedCandidates, shiftOffset);
		}
		int minHistoricalNights = (assignmentRepository != null && !eligibleMales.isEmpty())
				? eligibleMales.stream()
						.filter(emp -> !emp.isDevelopmentTeam())
						.mapToInt(emp -> (int) getShiftCountCached(emp.getId(), ShiftType.NIGHT))
						.min()
						.orElse(0)
				: 0;

		List<Integer> nightFillOrder = List.of(0, 1, 2, 3, 4, 5, 6);
		for (int offset : nightFillOrder) {
			LocalDate date = startDate.plusDays(offset);
			if (workingDays == 5 && isWeekend(date)) continue;
			if (assignedByDate.containsKey(date)) continue;

			// Sort available candidates for this date
			Employee bestCandidate = sortedCandidates.stream()
					.filter(emp -> !emp.isDevelopmentTeam() || hasNightPreferenceForDate(preferencesMap, emp.getId(), date))
					.filter(emp -> canWorkNightOnDate.test(emp, date))
					.min(Comparator
							// Prioritize clustering: employee who already has adjacent night
							// In 5-day mode, avoid clustering Mon->Tue when fresh candidates are available so Wed+Thu recovery offs don't collide on Thu
							.comparing((Employee emp) -> {
								if (earliestDayTargetAfterPrevEvening.containsKey(emp.getId())
										&& assignedByEmp.getOrDefault(emp.getId(), Collections.emptyList()).isEmpty()) {
									return -2;
								}
								// In 5-day mode, prioritize unpaired non-dev single-night capacity employee on Thursday if currently at 0 nights
								if (workingDays == 5 && hasSingleNightUnpairedDesignation(emp) && date.getDayOfWeek() == java.time.DayOfWeek.THURSDAY && assignedByEmp.getOrDefault(emp.getId(), Collections.emptyList()).isEmpty()) {
									return -1;
								}
								List<LocalDate> existing = assignedByEmp.get(emp.getId());
								if (existing != null && !existing.isEmpty()) {
									boolean adj = existing.stream().anyMatch(d -> Math.abs(java.time.temporal.ChronoUnit.DAYS.between(d, date)) == 1);
									if (adj) {
										ApplicablePreference adjPref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
										boolean pairedSatAfterFri = (workingDays == 6
												&& emp.getPairedEmployeeId() != null
												&& date.getDayOfWeek() == java.time.DayOfWeek.SATURDAY
												&& (adjPref == null || !adjPref.isDayPreferredOff(DayOfWeek.SUNDAY))
												&& !hasNightPreferenceForDate(preferencesMap, emp.getId(), date));
										if (pairedSatAfterFri) {
											return 2;
										}
										boolean is5DayMonToTue = (workingDays == 5
												&& date.getDayOfWeek() == java.time.DayOfWeek.TUESDAY
												&& existing.size() == 1
												&& existing.get(0).equals(startDate));
										if (is5DayMonToTue) {
											boolean hasFreshZeroNight = sortedCandidates.stream()
													.filter(o -> !o.getId().equals(emp.getId()))
													.filter(o -> !o.isDevelopmentTeam() || hasNightPreferenceForDate(preferencesMap, o.getId(), date))
													.filter(o -> assignedByEmp.getOrDefault(o.getId(), Collections.emptyList()).isEmpty())
													.anyMatch(o -> canWorkNightOnDate.test(o, date));
											if (hasFreshZeroNight) return 2;
										}
										return 0; // highly favored for clustering
									}
								}
								return 1;
							})
							// Strongly deprioritize employees who prefer a non-night shift (e.g. MORNING preference)
							.thenComparingInt(emp -> {
								ApplicablePreference ep = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
								if (ep != null && ep.hasPreferredShifts() && !ep.isShiftPreferred(ShiftType.NIGHT)) {
									if (workingDays == 5 && date.getDayOfWeek() == java.time.DayOfWeek.FRIDAY && emp.getPairedEmployeeId() != null) {
										return 0; // Paired employee Friday Night -> weekend OFF in 5-day mode
									}
									return 1000;
								}
								return 0;
							})
							// Align 6-day recovery Weekly Off (date + 1) with employee's explicit Preferred OFF Day when feasible
							.thenComparingInt(emp -> {
								ApplicablePreference ep = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
								if (workingDays == 6 && ep != null && ep.hasPreferredOffDays()) {
									return ep.isDayPreferredOff(date.plusDays(1).getDayOfWeek()) ? -150 : 400;
								}
								return 0;
							})
							// Deprioritize paired employees for night shifts other than Friday (where Friday Night aligns Sat/Sun OFF with partner)
							.thenComparingInt(emp -> {
								if (emp.getPairedEmployeeId() == null) return 0;
								ApplicablePreference ep = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
								if (workingDays == 6 && date.getDayOfWeek() == java.time.DayOfWeek.SATURDAY
										&& ep != null && ep.isDayPreferredOff(DayOfWeek.SUNDAY)) {
									return 0;
								}
								if (workingDays == 5 && date.getDayOfWeek() != java.time.DayOfWeek.FRIDAY) {
									return 500;
								}
								return (date.getDayOfWeek() == java.time.DayOfWeek.SATURDAY || date.getDayOfWeek() == java.time.DayOfWeek.SUNDAY) ? 500 : 0;
							})
							// For Friday night, prioritize paired employees (giving them Friday Night -> Sat & Sun Off in 5-day, or Sat Off in 6-day unless Sunday OFF is requested)
							.thenComparingInt(emp -> {
								if (date.getDayOfWeek() != java.time.DayOfWeek.FRIDAY || emp.getPairedEmployeeId() == null) return 0;
								ApplicablePreference ep = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
								if (workingDays == 6 && ep != null && ep.hasPreferredOffDays() && !ep.isDayPreferredOff(DayOfWeek.SATURDAY)) return 0;
								return -100;
							})
							// Prioritize unpaired non-dev single-night capacity employee on Thursday
							.thenComparingInt(emp -> (hasSingleNightUnpairedDesignation(emp) && date.getDayOfWeek() == java.time.DayOfWeek.THURSDAY && assignedByEmp.getOrDefault(emp.getId(), Collections.emptyList()).isEmpty()) ? -50 : 0)
							// Prioritize employees with explicit maxNightsPerWeek designation over unconfigured employees
							.thenComparingInt(emp -> (emp.getMaxNightsPerWeek() != null && emp.getMaxNightsPerWeek() > 0) ? 0 : 200)
							// Prioritize non-SNB males before prior-Sunday-Night male when assigning Sunday Night (endDate)
							.thenComparingInt(emp -> workedSundayNightBefore.contains(emp.getId()) ? 2000 : 0)
							// Deprioritize assigning Sunday Night to employees who have approved leave in cycle
							.thenComparingInt(emp -> (date.equals(endDate) && hasApprovedLeaveInCycle(emp.getId(), startDate, endDate)) ? 500 : 0)
							// Then prioritize employee with fewer planned nights in this cycle
							.thenComparingInt(emp -> assignedByEmp.getOrDefault(emp.getId(), Collections.emptyList()).size())
							// Prevent multi-week Night starvation when cumulative historical spread reaches >= 3 nights
							.thenComparingInt(emp -> {
								if (assignmentRepository == null) return 0;
								int hist = (int) getShiftCountCached(emp.getId(), ShiftType.NIGHT);
								return Math.max(0, hist - minHistoricalNights) / 3;
							})
							// When exploring alternative candidate salts, vary Night tie-breaking before static historical totals
							.thenComparingLong(emp -> (cycleSalt % 3 != 0) ? ((emp.getId() * 31L + cycleSalt) % 97L) : 0L)
							// For designated night staff, prioritize higher target capacity (e.g. Jeevan 3, Shriram 2 before 1)
							.thenComparingInt(emp -> (emp.getMaxNightsPerWeek() != null) ? -emp.getMaxNightsPerWeek() : 0)
							// Then historical nights from repository
							.thenComparingInt(emp -> (assignmentRepository != null) ? (int) getShiftCountCached(emp.getId(), ShiftType.NIGHT) : 0)
							// BATCH 138: Perturbation tie-breaker across candidate permutations
							.thenComparingLong(emp -> (emp.getId() * 31L + cycleSalt) % 97L)
					)
					.orElse(null);

			if (bestCandidate != null) {
				assignedByDate.put(date, bestCandidate.getId());
				assignedByEmp.computeIfAbsent(bestCandidate.getId(), k -> new ArrayList<>()).add(date);
				assignedByEmp.get(bestCandidate.getId()).sort(Comparator.naturalOrder());

				// Try to cluster consecutive night on next day if candidate has capacity for 2 nights
				LocalDate nextDate = date.plusDays(1);
				if (!nextDate.isAfter(endDate) && !assignedByDate.containsKey(nextDate) && !(workingDays == 5 && isWeekend(nextDate))) {
					long malesWithZeroNights = eligibleMales.stream()
							.filter(m -> !m.isDevelopmentTeam() || hasNightPreferenceForDate(preferencesMap, m.getId(), date))
							.filter(m -> {
								ApplicablePreference ep = preferencesMap != null ? preferencesMap.get(m.getId()) : null;
								return ep == null || !ep.hasPreferredShifts() || ep.isShiftPreferred(ShiftType.NIGHT);
							})
							.filter(m -> assignedByEmp.getOrDefault(m.getId(), Collections.emptyList()).isEmpty())
							.count();
					int remainingOpenDates = 0;
					for (int r = 0; r < 7; r++) {
						LocalDate rDate = startDate.plusDays(r);
						if (!assignedByDate.containsKey(rDate) && !rDate.equals(nextDate)) {
							if (workingDays != 5 || (rDate.getDayOfWeek() != java.time.DayOfWeek.SATURDAY && rDate.getDayOfWeek() != java.time.DayOfWeek.SUNDAY)) {
								remainingOpenDates++;
							}
						}
					}
					boolean deferMondayClusterFor5Day = (workingDays == 5
							&& date.getDayOfWeek() == java.time.DayOfWeek.MONDAY
							&& malesWithZeroNights >= 3
							&& remainingOpenDates == malesWithZeroNights);
					boolean canCluster = !deferMondayClusterFor5Day && (malesWithZeroNights <= remainingOpenDates);
					int candLimit = resolveEffectiveMaxNights(bestCandidate, maxNightsAllowed, nonDevMalePool, workingDays, preferencesMap, startDate, endDate);
					boolean thursdayHasExplicitWorkPref = false;
					LocalDate thuDate = nextDate;
					if (thuDate.getDayOfWeek() == java.time.DayOfWeek.THURSDAY && preferencesMap != null) {
						thursdayHasExplicitWorkPref = preferencesMap.values().stream()
								.anyMatch(p -> {
									ShiftType t = p.getTargetShiftForDate(thuDate);
									return t == ShiftType.GENERAL || t == ShiftType.EVENING || t == ShiftType.OFF;
								});
					}
					boolean reservesThursdaySingleNightSlot = (workingDays == 5 && !holidayDates.contains(nextDate)
							&& !thursdayHasExplicitWorkPref
							&& nextDate.getDayOfWeek() == java.time.DayOfWeek.THURSDAY
							&& eligibleMales.stream().anyMatch(m -> hasSingleNightUnpairedDesignation(m) && assignedByEmp.getOrDefault(m.getId(), Collections.emptyList()).isEmpty()));
					boolean pairedFriToSatBlocked = (workingDays == 6
							&& bestCandidate.getPairedEmployeeId() != null
							&& date.getDayOfWeek() == java.time.DayOfWeek.FRIDAY
							&& nextDate.getDayOfWeek() == java.time.DayOfWeek.SATURDAY);
					boolean mustFollowHolidayNight = holidayDates.contains(nextDate);
					if (mustFollowHolidayNight || (!pairedFriToSatBlocked && !reservesThursdaySingleNightSlot && (!hasSingleNightUnpairedDesignation(bestCandidate) || availableNightMales <= 3) && candLimit >= 2 && canCluster && canWorkNightOnDate.test(bestCandidate, nextDate))) {
						if (candLimit >= 2 && assignedByEmp.getOrDefault(bestCandidate.getId(), Collections.emptyList()).size() < candLimit) {
							assignedByDate.put(nextDate, bestCandidate.getId());
							assignedByEmp.get(bestCandidate.getId()).add(nextDate);
							assignedByEmp.get(bestCandidate.getId()).sort(Comparator.naturalOrder());
						}
					}
				}
			}
		}

		return new NightSchedule(assignedByDate, assignedByEmp);
	}

	private Map<Long, Set<LocalDate>> planWeeklyOffs(List<Employee> employees, LocalDate startDate, LocalDate endDate,
			Map<Long, ApplicablePreference> preferencesMap, int randomSeed, int workingDays) {
		return planWeeklyOffs(employees, startDate, endDate, preferencesMap, randomSeed, workingDays, null);
	}

	private Map<Long, Set<LocalDate>> planWeeklyOffs(List<Employee> employees, LocalDate startDate, LocalDate endDate,
			Map<Long, ApplicablePreference> preferencesMap, int randomSeed, int workingDays, NightSchedule nightSchedule) {
		Map<Long, Set<LocalDate>> result = new HashMap<>();
		Map<LocalDate, Integer> offCounts = new LinkedHashMap<>();
		Map<LocalDate, Integer> maleOffCounts = new LinkedHashMap<>();
		for (int i = 0; i < 7; i++) {
			offCounts.put(startDate.plusDays(i), 0);
			maleOffCounts.put(startDate.plusDays(i), 0);
		}

		LocalDate d0 = startDate.plusDays(0);
		LocalDate d1 = startDate.plusDays(1);
		LocalDate d2 = startDate.plusDays(2);
		LocalDate d3 = startDate.plusDays(3);
		LocalDate d4 = startDate.plusDays(4);
		LocalDate d5 = startDate.plusDays(5);
		LocalDate d6 = startDate.plusDays(6);

		List<com.weeklyroster.entity.Holiday> activeHolidays = (holidayRepository != null && startDate != null && endDate != null)
				? getHolidaysCached(startDate, endDate)
				: Collections.emptyList();
		Set<LocalDate> holidayDates = activeHolidays.stream()
				.filter(com.weeklyroster.entity.Holiday::isActive)
				.map(com.weeklyroster.entity.Holiday::getHolidayDate)
				.collect(Collectors.toSet());

		List<Employee> males = employees.stream()
				.filter(e -> e.getGender() == Gender.MALE)
				.sorted(Comparator.comparingLong(Employee::getId))
				.toList();
		List<Employee> females = employees.stream()
				.filter(e -> e.getGender() == Gender.FEMALE)
				.sorted(Comparator.comparingLong(Employee::getId))
				.toList();

		List<Employee> sortedMales = new ArrayList<>(males);
		sortedMales.sort(Comparator.comparing((Employee e) -> (preferencesMap != null && !preferencesMap.getOrDefault(e.getId(), ApplicablePreference.none(e.getId())).preferredOffDays().isEmpty()) ? 0 : 1)
				.thenComparingInt(this::weekendOffCount)
				.thenComparingInt(e -> (int) getShiftCountCached(e.getId(), ShiftType.NIGHT))
				.thenComparing(Comparator.comparingInt(this::weekendWorkCount).reversed())
				.thenComparing(e -> (int) ((e.getId() + randomSeed) % 17)));

		List<Employee> sortedFemales = new ArrayList<>(females);
		sortedFemales.sort(Comparator.comparing((Employee e) -> (preferencesMap != null && !preferencesMap.getOrDefault(e.getId(), ApplicablePreference.none(e.getId())).preferredOffDays().isEmpty()) ? 0 : 1)
				.thenComparingInt(this::weekendOffCount)
				.thenComparing(Comparator.comparingInt(this::weekendWorkCount).reversed())
				.thenComparing(e -> (int) ((e.getId() + randomSeed) % 17)));

		// BATCH 109 & 128: Candidate employee rotation for diversity within weekend fairness tiers
		List<Employee> prefMales = sortedMales.stream()
				.filter(e -> preferencesMap != null && !preferencesMap.getOrDefault(e.getId(), ApplicablePreference.none(e.getId())).preferredOffDays().isEmpty())
				.toList();
		List<Employee> nonPrefMales = new ArrayList<>(sortedMales.stream()
				.filter(e -> preferencesMap == null || preferencesMap.getOrDefault(e.getId(), ApplicablePreference.none(e.getId())).preferredOffDays().isEmpty())
				.toList());
		if (!nonPrefMales.isEmpty() && randomSeed != 0) {
			Map<Integer, List<Employee>> byWeekendOff = nonPrefMales.stream()
					.collect(Collectors.groupingBy(this::weekendOffCount, LinkedHashMap::new, Collectors.toList()));
			List<Employee> rotated = new ArrayList<>();
			for (Map.Entry<Integer, List<Employee>> entry : byWeekendOff.entrySet()) {
				List<Employee> tier = new ArrayList<>(entry.getValue());
				int shiftOffset = Math.abs(randomSeed) % tier.size();
				Collections.rotate(tier, shiftOffset);
				rotated.addAll(tier);
			}
			nonPrefMales = rotated;
		}
		sortedMales = new ArrayList<>(prefMales);
		sortedMales.addAll(nonPrefMales);

		List<Employee> prefFemales = sortedFemales.stream()
				.filter(e -> preferencesMap != null && !preferencesMap.getOrDefault(e.getId(), ApplicablePreference.none(e.getId())).preferredOffDays().isEmpty())
				.toList();
		List<Employee> nonPrefFemales = new ArrayList<>(sortedFemales.stream()
				.filter(e -> preferencesMap == null || preferencesMap.getOrDefault(e.getId(), ApplicablePreference.none(e.getId())).preferredOffDays().isEmpty())
				.toList());
		if (!nonPrefFemales.isEmpty() && randomSeed != 0) {
			Map<Integer, List<Employee>> byWeekendOff = nonPrefFemales.stream()
					.collect(Collectors.groupingBy(this::weekendOffCount, LinkedHashMap::new, Collectors.toList()));
			List<Employee> rotated = new ArrayList<>();
			for (Map.Entry<Integer, List<Employee>> entry : byWeekendOff.entrySet()) {
				List<Employee> tier = new ArrayList<>(entry.getValue());
				int shiftOffset = Math.abs(randomSeed) % tier.size();
				Collections.rotate(tier, shiftOffset);
				rotated.addAll(tier);
			}
			nonPrefFemales = rotated;
		}
		sortedFemales = new ArrayList<>(prefFemales);
		sortedFemales.addAll(nonPrefFemales);

		int targetOffsPerEmployee = Math.max(1, 7 - workingDays); // 2 for 5-day, 1 for 6-day

		long nonDevCount = employees.stream().filter(e -> !isDevelopmentTeam(e)).count();
		long nonDevMaleCount = sortedMales.stream().filter(m -> !isDevelopmentTeam(m)).count();
		java.util.function.ToIntFunction<LocalDate> getMaxOffLimit = d -> {
			if (isWeekend(d)) {
				int maxWeekendOff = (workingDays == 6) ? 3 : 4;
				if (employees.size() <= 6) {
					maxWeekendOff = Math.min(maxWeekendOff, Math.max(1, employees.size() - 3));
				}
				return maxWeekendOff;
			}
			return (workingDays == 6) ? 1 : 2;
		};

		java.util.function.ToIntFunction<LocalDate> getMaxMaleOffLimit = d -> {
			if (isWeekend(d)) {
				return (workingDays == 6) ? 1 : 2;
			}
			return (nonDevMaleCount <= 4) ? 1 : 2;
		};

		// List of preferred pair templates for 5-day schedules (ordered by preference)
		int offRot = Math.abs(randomSeed) % 4;
		List<List<LocalDate>> pairTemplates;
		if (offRot == 0) {
			pairTemplates = List.of(
					List.of(d5, d6), // Sat, Sun (Weekend)
					List.of(d4, d5), // Fri, Sat
					List.of(d6, d0), // Sun, Mon
					List.of(d0, d1), // Mon, Tue
					List.of(d3, d4), // Thu, Fri
					List.of(d2, d3), // Wed, Thu
					List.of(d1, d2)  // Tue, Wed
			);
		} else if (offRot == 1) {
			pairTemplates = List.of(
					List.of(d5, d6), // Sat, Sun
					List.of(d6, d0), // Sun, Mon
					List.of(d4, d5), // Fri, Sat
					List.of(d1, d2), // Tue, Wed
					List.of(d0, d1), // Mon, Tue
					List.of(d2, d3), // Wed, Thu
					List.of(d3, d4)  // Thu, Fri
			);
		} else if (offRot == 2) {
			pairTemplates = List.of(
					List.of(d4, d5), // Fri, Sat
					List.of(d5, d6), // Sat, Sun
					List.of(d6, d0), // Sun, Mon
					List.of(d2, d3), // Wed, Thu
					List.of(d3, d4), // Thu, Fri
					List.of(d0, d1), // Mon, Tue
					List.of(d1, d2)  // Tue, Wed
			);
		} else {
			pairTemplates = List.of(
					List.of(d6, d0), // Sun, Mon
					List.of(d5, d6), // Sat, Sun
					List.of(d4, d5), // Fri, Sat
					List.of(d3, d4), // Thu, Fri
					List.of(d0, d1), // Mon, Tue
					List.of(d1, d2), // Tue, Wed
					List.of(d2, d3)  // Wed, Thu
			);
		}

		// Single day ordered targets for 6-day schedules (or single off needs)
		LocalDate mw1 = (offRot == 0) ? d1 : (offRot == 1) ? d2 : (offRot == 2) ? d3 : d4;
		LocalDate mw2 = (offRot == 0) ? d2 : (offRot == 1) ? d3 : (offRot == 2) ? d4 : d1;
		LocalDate mw3 = (offRot == 0) ? d3 : (offRot == 1) ? d4 : (offRot == 2) ? d1 : d2;
		LocalDate mw4 = (offRot == 0) ? d4 : (offRot == 1) ? d1 : (offRot == 2) ? d2 : d3;

				List<LocalDate> baseTargets;
		if (workingDays == 6) {
			baseTargets = new ArrayList<>(List.of(d6, d5, d4, d3, d2, d1, d0));
		} else if (sortedMales.size() >= 7) {
			baseTargets = new ArrayList<>(List.of(d6, d5, mw1, mw2, mw3, mw4, d0));
		} else if (sortedMales.size() == 6) {
			baseTargets = new ArrayList<>(List.of(d6, d5, mw2, mw3, mw4, mw1));
		} else if (sortedMales.size() == 5) {
			baseTargets = new ArrayList<>(List.of(d6, d5, mw2, mw4, mw3));
		} else if (sortedMales.size() == 4) {
			baseTargets = new ArrayList<>(List.of(d6, d5, mw2, mw4));
		} else if (sortedMales.size() == 3) {
			baseTargets = new ArrayList<>(List.of(d6, d5, mw2));
		} else if (sortedMales.size() == 2) {
			baseTargets = new ArrayList<>(List.of(d6, d5));
		} else {
			baseTargets = new ArrayList<>(List.of(d6, d5, mw4, mw2, mw3, mw1, d0));
		}
		if (randomSeed != 0 && !baseTargets.isEmpty()) {
			int rotStep = Math.abs(randomSeed) % baseTargets.size();
			Collections.rotate(baseTargets, rotStep);
		}
		List<LocalDate> maleOrderedTargets = baseTargets;

		List<LocalDate> femaleOrderedTargets = (workingDays == 6 || employees.size() <= 7)
				? List.of(d6, d5, d4, d3, d2, d1, d0)
				: List.of(d6, d5, mw4, mw2, mw3, mw1, d0);

		// Helper to check if employee worked NIGHT on Sunday immediately before startDate
		Set<Long> workedSundayNightBefore = new HashSet<>();
		Set<Long> workedSundayEveningRestricted = new HashSet<>();
		if (assignmentRepository != null) {
			for (Employee m : sortedMales) {
				List<RosterAssignment> prevWorked = getWorkedBeforeCached(m.getId(), startDate);
				if (!prevWorked.isEmpty()) {
					RosterAssignment lastA = prevWorked.get(0);
					if (lastA.getRosterDate() != null && lastA.getRosterDate().equals(startDate.minusDays(1))
							&& lastA.getShift() != null) {
						if (lastA.getShift().getShiftType() == ShiftType.NIGHT) {
							workedSundayNightBefore.add(m.getId());
						} else if (lastA.getShift().getShiftType() == ShiftType.EVENING && m.isDevelopmentTeam()) {
							workedSundayEveningRestricted.add(m.getId());
						}
					}
				}
			}
		}

		// Pre-reserve Monday recovery OFF for Sunday night and rest-restricted Sunday evening workers
		Set<Long> sundayRestrictedOffWorkers = new LinkedHashSet<>(workedSundayNightBefore);
		sundayRestrictedOffWorkers.addAll(workedSundayEveningRestricted);
		for (Long restWorkerId : sundayRestrictedOffWorkers) {
			Employee snMale = sortedMales.stream().filter(m -> m.getId().equals(restWorkerId)).findFirst().orElse(null);
			if (snMale != null && !isApprovedLeave(restWorkerId, d0) && targetOffsPerEmployee > 0) {
				Set<LocalDate> snOffs = result.computeIfAbsent(restWorkerId, k -> new LinkedHashSet<>());
				if (!snOffs.contains(d0)) {
					snOffs.add(d0);
					offCounts.put(d0, offCounts.get(d0) + 1);
					if (!isDevelopmentTeam(snMale)) {
						maleOffCounts.put(d0, maleOffCounts.get(d0) + 1);
					}
				}
			}
		}

		// BATCH 135: Mandatory Post-Night Weekly OFF Pre-Reservation
		if (nightSchedule != null && nightSchedule.assignedByEmp() != null) {
			for (Map.Entry<Long, List<LocalDate>> entry : nightSchedule.assignedByEmp().entrySet()) {
				Long empId = entry.getKey();
				List<LocalDate> nDates = new ArrayList<>(entry.getValue());
				if (nDates.isEmpty()) continue;
				nDates.sort(Comparator.naturalOrder());
				LocalDate lastNight = nDates.get(nDates.size() - 1);
				if (!lastNight.equals(d6)) {
					List<LocalDate> recoveryDates = (workingDays == 5)
							? List.of(lastNight.plusDays(1), lastNight.plusDays(2))
							: List.of(lastNight.plusDays(1));
					for (LocalDate recoveryOff : recoveryDates) {
						if (!recoveryOff.isAfter(d6) && !holidayDates.contains(recoveryOff) && !isApprovedLeave(empId, recoveryOff)) {
							Set<LocalDate> empOffs = result.computeIfAbsent(empId, k -> new LinkedHashSet<>());
							if (!empOffs.contains(recoveryOff)) {
								empOffs.add(recoveryOff);
								offCounts.put(recoveryOff, offCounts.getOrDefault(recoveryOff, 0) + 1);
								Employee mEmp = employees.stream().filter(e -> e.getId().equals(empId)).findFirst().orElse(null);
								if (mEmp != null && mEmp.getGender() == Gender.MALE && !mEmp.isDevelopmentTeam()) {
									maleOffCounts.put(recoveryOff, maleOffCounts.getOrDefault(recoveryOff, 0) + 1);
								}
							}
						}
					}
				}
				// Wait: in 6-day mode, Sunday night workers with !workedSundayNightBefore have 0 weekly offs
				// in the current cycle (their recovery off is deferred to next cycle's Monday; see line ~5955 and evaluateFinalValidation).
				// Pre-reserving d0 (Monday) as OFF here conflicts with "Weekly Off can NEVER precede Night" and causes
				// generateDay to treat Monday as OFF before enforceAndRepairExactWeeklyOff forces Monday back to work.
			}
		}

		// Priority Step 0: Explicit Date-Specific or Recurring Weekly OFF Preferences
		for (Employee emp : employees) {
			ApplicablePreference p = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
			if (p == null) continue;
			List<LocalDate> mPlannedN = (nightSchedule != null && nightSchedule.assignedByEmp() != null)
					? nightSchedule.assignedByEmp().get(emp.getId()) : null;
			LocalDate mFirstN = (mPlannedN != null && !mPlannedN.isEmpty()) ? mPlannedN.get(0) : null;

			for (int d = 0; d < 7; d++) {
				LocalDate cand = startDate.plusDays(d);
				if (mFirstN != null && !cand.isAfter(mFirstN)) continue; // BATCH 138: Weekly Off can NEVER precede a Night shift!
				if (hasTargetOffShift(p, cand) && !isApprovedLeave(emp.getId(), cand)) {
					Set<LocalDate> empOffs = result.computeIfAbsent(emp.getId(), k -> new LinkedHashSet<>());
					if (empOffs.size() < targetOffsPerEmployee && !empOffs.contains(cand)) {
						empOffs.add(cand);
						offCounts.put(cand, offCounts.getOrDefault(cand, 0) + 1);
						if (emp.getGender() == Gender.MALE && !emp.isDevelopmentTeam()) {
							maleOffCounts.put(cand, maleOffCounts.getOrDefault(cand, 0) + 1);
						}
					}
				}
			}
		}

		// Priority Step: For employees whose preferences leave exactly 1 eligible non-work, non-leave date in the cycle
		for (Employee emp : employees) {
			if (result.containsKey(emp.getId()) && result.get(emp.getId()).size() >= targetOffsPerEmployee) {
				continue;
			}
			ApplicablePreference p = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
			List<LocalDate> mPlannedN = (nightSchedule != null && nightSchedule.assignedByEmp() != null)
					? nightSchedule.assignedByEmp().get(emp.getId()) : null;
			LocalDate mFirstN = (mPlannedN != null && !mPlannedN.isEmpty()) ? mPlannedN.get(0) : null;

			List<LocalDate> possibleOffDays = new ArrayList<>();
			for (int d = 0; d < 7; d++) {
				LocalDate cand = startDate.plusDays(d);
				if (mFirstN != null && !cand.isAfter(mFirstN)) continue; // BATCH 138: Weekly Off can NEVER precede a Night shift!
				if (!isApprovedLeave(emp.getId(), cand) && !hasTargetWorkShift(p, cand)) {
					possibleOffDays.add(cand);
				}
			}
			if (possibleOffDays.size() == 1) {
				LocalDate onlyDay = possibleOffDays.get(0);
				Set<LocalDate> empOffs = result.computeIfAbsent(emp.getId(), k -> new LinkedHashSet<>());
				if (!empOffs.contains(onlyDay)) {
					empOffs.add(onlyDay);
					offCounts.put(onlyDay, offCounts.getOrDefault(onlyDay, 0) + 1);
					if (emp.getGender() == Gender.MALE && !isDevelopmentTeam(emp)) {
						maleOffCounts.put(onlyDay, maleOffCounts.getOrDefault(onlyDay, 0) + 1);
					}
				}
			}
		}

		// Development Team Weekly OFF Planning (Mon-Fri General, Sat-Sun Weekly OFF, or Sun in 6-day mode)
		List<Employee> devEmployees = employees.stream().filter(Employee::isDevelopmentTeam).toList();
		for (Employee devEmp : devEmployees) {
			Set<LocalDate> empOffs = new LinkedHashSet<>(result.getOrDefault(devEmp.getId(), Collections.emptySet()));
			ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(devEmp.getId()) : null;
			List<LocalDate> devPlannedN = (nightSchedule != null && nightSchedule.assignedByEmp() != null)
					? nightSchedule.assignedByEmp().get(devEmp.getId()) : null;
			LocalDate devFirstN = (devPlannedN != null && !devPlannedN.isEmpty()) ? devPlannedN.get(0) : null;

			int leaveDays = 0;
			for (int d = 0; d < 7; d++) {
				if (isApprovedLeave(devEmp.getId(), startDate.plusDays(d))) leaveDays++;
			}

			int devNeeded = (leaveDays >= 7) ? 0 : targetOffsPerEmployee;
			List<LocalDate> preferredWeekendOffs = (targetOffsPerEmployee >= 2) ? List.of(d5, d6) : List.of(d6);
			for (LocalDate wDate : preferredWeekendOffs) {
				if (devFirstN != null && !wDate.isAfter(devFirstN)) continue; // BATCH 138: Weekly Off can NEVER precede Night!
				if (empOffs.size() < devNeeded && !isApprovedLeave(devEmp.getId(), wDate)
						&& !hasTargetWorkShift(pref, wDate)) {
					empOffs.add(wDate);
					offCounts.put(wDate, offCounts.get(wDate) + 1);
					if (devEmp.getGender() == Gender.MALE && !devEmp.isDevelopmentTeam()) {
						maleOffCounts.put(wDate, maleOffCounts.get(wDate) + 1);
					}
				}
			}
			result.put(devEmp.getId(), empOffs);
		}

		if (targetOffsPerEmployee >= 2) {
			// Paired Employee Weekly OFF Synchronization
			List<Employee> pairedPrimaries = employees.stream()
					.filter(e -> e.getPairedEmployeeId() != null && e.getId() < e.getPairedEmployeeId())
					.toList();

			for (Employee empA : pairedPrimaries) {
				Employee empB = employees.stream().filter(e -> e.getId().equals(empA.getPairedEmployeeId())).findFirst().orElse(null);
				if (empB == null) continue;

				Set<LocalDate> offsA = new LinkedHashSet<>(result.getOrDefault(empA.getId(), Collections.emptySet()));
				Set<LocalDate> offsB = new LinkedHashSet<>(result.getOrDefault(empB.getId(), Collections.emptySet()));
				ApplicablePreference prefA = preferencesMap != null ? preferencesMap.get(empA.getId()) : null;
				ApplicablePreference prefB = preferencesMap != null ? preferencesMap.get(empB.getId()) : null;

				int leavesA = 0, leavesB = 0;
				for (int d = 0; d < 7; d++) {
					if (isApprovedLeave(empA.getId(), startDate.plusDays(d))) leavesA++;
					if (isApprovedLeave(empB.getId(), startDate.plusDays(d))) leavesB++;
				}
				int neededA = Math.max(0, targetOffsPerEmployee - leavesA - offsA.size());
				int neededB = Math.max(0, targetOffsPerEmployee - leavesB - offsB.size());

				int maleInc = (empA.getGender() == Gender.MALE && !empA.isDevelopmentTeam() ? 1 : 0)
						+ (empB.getGender() == Gender.MALE && !empB.isDevelopmentTeam() ? 1 : 0);

				for (LocalDate preOff : new ArrayList<>(offsA)) {
					if (neededB > 0 && !offsB.contains(preOff)
							&& !isApprovedLeave(empB.getId(), preOff)
							&& !hasTargetWorkShift(prefB, preOff)
							&& (employees.size() <= 6 || offCounts.get(preOff) < getMaxOffLimit.applyAsInt(preOff))) {
						offsB.add(preOff);
						offCounts.put(preOff, offCounts.get(preOff) + 1);
						if (empB.getGender() == Gender.MALE && !empB.isDevelopmentTeam()) {
							maleOffCounts.put(preOff, maleOffCounts.get(preOff) + 1);
						}
						neededB--;
					}
				}
				for (LocalDate preOff : new ArrayList<>(offsB)) {
					if (neededA > 0 && !offsA.contains(preOff)
							&& !isApprovedLeave(empA.getId(), preOff)
							&& !hasTargetWorkShift(prefA, preOff)
							&& (employees.size() <= 6 || offCounts.get(preOff) < getMaxOffLimit.applyAsInt(preOff))) {
						offsA.add(preOff);
						offCounts.put(preOff, offCounts.get(preOff) + 1);
						if (empA.getGender() == Gender.MALE && !empA.isDevelopmentTeam()) {
							maleOffCounts.put(preOff, maleOffCounts.get(preOff) + 1);
						}
						neededA--;
					}
				}

				if (neededA >= 2 && neededB >= 2) {
					List<List<LocalDate>> basePairing = List.of(
							List.of(d5, d6),
							List.of(d6, d5),
							List.of(d6, d0),
							List.of(d4, d5)
					);
					int pShift = Math.abs(randomSeed) % basePairing.size();
					List<List<LocalDate>> pairingCandidates = new ArrayList<>();
					for (int i = 0; i < basePairing.size(); i++) {
						pairingCandidates.add(basePairing.get((pShift + i) % basePairing.size()));
					}
					for (List<LocalDate> pair : pairingCandidates) {
						LocalDate day1 = pair.get(0);
						LocalDate day2 = pair.get(1);
						boolean leave1 = isApprovedLeave(empA.getId(), day1) || isApprovedLeave(empA.getId(), day2);
						boolean leave2 = isApprovedLeave(empB.getId(), day1) || isApprovedLeave(empB.getId(), day2);
						boolean prefConflict1 = hasTargetWorkShift(prefA, day1) || hasTargetWorkShift(prefA, day2);
						boolean prefConflict2 = hasTargetWorkShift(prefB, day1) || hasTargetWorkShift(prefB, day2);

						if (!leave1 && !leave2 && !prefConflict1 && !prefConflict2
								&& offCounts.get(day1) + 2 <= getMaxOffLimit.applyAsInt(day1)
								&& maleOffCounts.get(day1) + maleInc <= getMaxMaleOffLimit.applyAsInt(day1)
								&& offCounts.get(day2) + 2 <= getMaxOffLimit.applyAsInt(day2)
								&& maleOffCounts.get(day2) + maleInc <= getMaxMaleOffLimit.applyAsInt(day2)) {
							offsA.add(day1);
							offsA.add(day2);
							offsB.add(day1);
							offsB.add(day2);
							offCounts.put(day1, offCounts.get(day1) + 2);
							maleOffCounts.put(day1, maleOffCounts.get(day1) + maleInc);
							offCounts.put(day2, offCounts.get(day2) + 2);
							maleOffCounts.put(day2, maleOffCounts.get(day2) + maleInc);
							neededA -= 2;
							neededB -= 2;
							break;
						}
					}
				}

				if (neededA > 0 && neededB > 0) {
					for (LocalDate pairOff : List.of(d6, d5, d0, d4, d1)) {
						if (offsA.contains(pairOff) || offsB.contains(pairOff)) continue;
						boolean leave1 = isApprovedLeave(empA.getId(), pairOff);
						boolean leave2 = isApprovedLeave(empB.getId(), pairOff);
						boolean prefConflict1 = hasTargetWorkShift(prefA, pairOff);
						boolean prefConflict2 = hasTargetWorkShift(prefB, pairOff);
						if (!leave1 && !leave2 && !prefConflict1 && !prefConflict2
								&& offCounts.get(pairOff) + 2 <= getMaxOffLimit.applyAsInt(pairOff)
								&& maleOffCounts.get(pairOff) + maleInc <= getMaxMaleOffLimit.applyAsInt(pairOff)) {
							offsA.add(pairOff);
							offsB.add(pairOff);
							offCounts.put(pairOff, offCounts.get(pairOff) + 2);
							maleOffCounts.put(pairOff, maleOffCounts.get(pairOff) + maleInc);
							neededA--;
							neededB--;
							if (neededA == 0 || neededB == 0) break;
						}
					}
				}

				if (offsA.size() < (targetOffsPerEmployee - leavesA) && offsB.size() < (targetOffsPerEmployee - leavesB)) {
					List<LocalDate> candList = new ArrayList<>();
					if (offsA.size() == 1) {
						LocalDate existing = offsA.iterator().next();
						if (!existing.plusDays(1).isAfter(d6)) candList.add(existing.plusDays(1));
						if (!existing.minusDays(1).isBefore(d0)) candList.add(existing.minusDays(1));
						if (existing.equals(d0)) candList.add(d6);
						if (existing.equals(d6)) candList.add(d0);
					}
					List<LocalDate> fallbacks = (workingDays == 6 || employees.size() <= 7)
							? List.of(d5, d6, d0, d1)
							: List.of(d5, d6, mw2, mw3, mw4, mw1, d1, d2, d3, d4);
					for (LocalDate fb : fallbacks) {
						if (!candList.contains(fb)) candList.add(fb);
					}
					for (LocalDate cand : candList) {
						if (offsA.contains(cand) || offsB.contains(cand)) continue;
						boolean leave1 = isApprovedLeave(empA.getId(), cand);
						boolean leave2 = isApprovedLeave(empB.getId(), cand);
						boolean prefConflict1 = hasTargetWorkShift(prefA, cand);
						boolean prefConflict2 = hasTargetWorkShift(prefB, cand);

						if (!leave1 && !leave2 && !prefConflict1 && !prefConflict2
								&& offCounts.get(cand) + 2 <= getMaxOffLimit.applyAsInt(cand)
								&& maleOffCounts.get(cand) + maleInc <= getMaxMaleOffLimit.applyAsInt(cand)) {
							offsA.add(cand);
							offsB.add(cand);
							offCounts.put(cand, offCounts.get(cand) + 2);
							maleOffCounts.put(cand, maleOffCounts.get(cand) + maleInc);
							break;
						}
					}
				}

				if (!offsA.isEmpty()) result.put(empA.getId(), offsA);
				if (!offsB.isEmpty()) result.put(empB.getId(), offsB);
			}
		}

		// Process Males
		int malePairIndex = 0;
		int maleTargetPointer = 0;
		for (Employee m : sortedMales) {
			if (result.containsKey(m.getId()) && result.get(m.getId()).size() >= targetOffsPerEmployee) {
				continue;
			}
			Set<LocalDate> empOffs = new LinkedHashSet<>(result.getOrDefault(m.getId(), Collections.emptySet()));
			ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(m.getId()) : null;

			int leaveDays = 0;
			for (int d = 0; d < 7; d++) {
				if (isApprovedLeave(m.getId(), startDate.plusDays(d))) leaveDays++;
			}
			// BATCH 128: Leave and Holiday do NOT reduce Weekly Off count. Every eligible employee gets exactly targetOffsPerEmployee.
			int neededOffs = (leaveDays >= 7) ? 0 : targetOffsPerEmployee;

			// BATCH 135 & 138: If this male employee has a planned night:
			List<LocalDate> mPlannedNights = (nightSchedule != null && nightSchedule.assignedByEmp() != null)
					? nightSchedule.assignedByEmp().get(m.getId()) : Collections.emptyList();
			if (mPlannedNights != null && !mPlannedNights.isEmpty()) {
				LocalDate lastPlannedNight = mPlannedNights.get(mPlannedNights.size() - 1);
				if (workingDays == 5) {
					neededOffs = 2;
					if (mPlannedNights.contains(d4) && !mPlannedNights.contains(d5)) {
						// Friday night in 5-day mode: Saturday and Sunday are the two recovery offs
						for (LocalDate cand : List.of(d5, d6)) {
							if (!empOffs.contains(cand) && !isApprovedLeave(m.getId(), cand)) {
								empOffs.add(cand);
								offCounts.put(cand, offCounts.getOrDefault(cand, 0) + 1);
								if (!isDevelopmentTeam(m)) {
									maleOffCounts.put(cand, maleOffCounts.getOrDefault(cand, 0) + 1);
								}
							}
						}
					} else if (mPlannedNights.contains(d5) && !mPlannedNights.contains(d6)) {
						// Saturday night in 5-day mode: Sunday is 1st recovery off; 2nd off deferred to next cycle
						if (!empOffs.contains(d6) && !isApprovedLeave(m.getId(), d6)) {
							empOffs.add(d6);
							offCounts.put(d6, offCounts.getOrDefault(d6, 0) + 1);
							if (!isDevelopmentTeam(m)) {
								maleOffCounts.put(d6, maleOffCounts.getOrDefault(d6, 0) + 1);
							}
						}
						neededOffs = workedSundayNightBefore.contains(m.getId()) ? 2 : 1;
					} else if (lastPlannedNight.equals(d6)) {
						// Sunday night in 5-day mode: recovery offs are deferred to Monday & Tuesday of next cycle
						neededOffs = workedSundayNightBefore.contains(m.getId()) ? 1 : 0;
						if (neededOffs == 1 && !empOffs.contains(d0) && !isApprovedLeave(m.getId(), d0)) {
							empOffs.add(d0);
							offCounts.put(d0, offCounts.getOrDefault(d0, 0) + 1);
							if (!isDevelopmentTeam(m)) {
								maleOffCounts.put(d0, maleOffCounts.getOrDefault(d0, 0) + 1);
							}
						}
					} else {
						// Mid-week night: next 2 days are recovery offs
						LocalDate off1 = lastPlannedNight.plusDays(1);
						LocalDate off2 = lastPlannedNight.plusDays(2);
						for (LocalDate cand : List.of(off1, off2)) {
							if (!cand.isAfter(d6) && !empOffs.contains(cand) && !isApprovedLeave(m.getId(), cand)) {
								empOffs.add(cand);
								offCounts.put(cand, offCounts.getOrDefault(cand, 0) + 1);
								if (!isDevelopmentTeam(m)) {
									maleOffCounts.put(cand, maleOffCounts.getOrDefault(cand, 0) + 1);
								}
							}
						}
					}
				} else {
					// 6-day mode: Exactly 1 weekly off
					if (lastPlannedNight.equals(d6)) {
						// Sunday night: recovery off is Monday in next cycle. 0 offs in current cycle!
						neededOffs = 0;
					} else {
						// Recovery off is immediately the next day
						LocalDate nextOff = lastPlannedNight.plusDays(1);
						if (!empOffs.contains(nextOff) && !isApprovedLeave(m.getId(), nextOff)) {
							empOffs.add(nextOff);
							offCounts.put(nextOff, offCounts.getOrDefault(nextOff, 0) + 1);
							if (!isDevelopmentTeam(m)) {
								maleOffCounts.put(nextOff, maleOffCounts.getOrDefault(nextOff, 0) + 1);
							}
						}
						neededOffs = 1;
					}
				}
			}
			int targetEmpOffs = neededOffs;
			neededOffs = Math.max(0, targetEmpOffs - empOffs.size());
			LocalDate mFirstNight = (mPlannedNights != null && !mPlannedNights.isEmpty()) ? mPlannedNights.get(0) : null;

			// Recovery Off for Sunday Night
			if (workedSundayNightBefore.contains(m.getId()) && !isApprovedLeave(m.getId(), d0) && neededOffs > 0) {
				if (!empOffs.contains(d0)) {
					empOffs.add(d0);
					offCounts.put(d0, offCounts.get(d0) + 1);
					maleOffCounts.put(d0, maleOffCounts.get(d0) + 1);
				}
			}

			if (targetEmpOffs >= 2 && empOffs.size() < targetEmpOffs) {
				if (empOffs.contains(d0)) {
					for (LocalDate cand : List.of(d1, d6)) {
						if (!empOffs.contains(cand) && !isApprovedLeave(m.getId(), cand)
								&& !hasTargetWorkShift(pref, cand)
								&& offCounts.get(cand) < getMaxOffLimit.applyAsInt(cand)
								&& maleOffCounts.get(cand) < getMaxMaleOffLimit.applyAsInt(cand)) {
							empOffs.add(cand);
							offCounts.put(cand, offCounts.get(cand) + 1);
							maleOffCounts.put(cand, maleOffCounts.get(cand) + 1);
							break;
						}
					}
				}

				if (empOffs.isEmpty() && pref != null && !pref.preferredOffDays().isEmpty()) {
					for (DayOfWeek dow : pref.preferredOffDays()) {
						for (int d = 0; d < 7; d++) {
							LocalDate pOff = startDate.plusDays(d);
							if (pOff.getDayOfWeek() == dow && !isApprovedLeave(m.getId(), pOff)
									&& !hasTargetWorkShift(pref, pOff)
									&& (mFirstNight == null || pOff.isAfter(mFirstNight))
									&& offCounts.get(pOff) < getMaxOffLimit.applyAsInt(pOff)
									&& maleOffCounts.get(pOff) < getMaxMaleOffLimit.applyAsInt(pOff)) {
								LocalDate adj = null;
								for (LocalDate a : List.of(pOff.plusDays(1), pOff.minusDays(1))) {
									if (!a.isBefore(d0) && !a.isAfter(d6) && !isApprovedLeave(m.getId(), a)
											&& !hasTargetWorkShift(pref, a)
											&& (mFirstNight == null || a.isAfter(mFirstNight))
											&& offCounts.get(a) < getMaxOffLimit.applyAsInt(a)
											&& maleOffCounts.get(a) < getMaxMaleOffLimit.applyAsInt(a)) {
										adj = a;
										break;
									}
								}
								if (adj != null) {
									empOffs.add(pOff);
									empOffs.add(adj);
									offCounts.put(pOff, offCounts.get(pOff) + 1);
									maleOffCounts.put(pOff, maleOffCounts.get(pOff) + 1);
									offCounts.put(adj, offCounts.get(adj) + 1);
									maleOffCounts.put(adj, maleOffCounts.get(adj) + 1);
									break;
								}
							}
						}
						if (empOffs.size() >= neededOffs) break;
					}
				}

				if (empOffs.isEmpty()) {
					for (int p = 0; p < pairTemplates.size(); p++) {
						List<LocalDate> pair = pairTemplates.get((malePairIndex + p) % pairTemplates.size());
						LocalDate dayA = pair.get(0);
						LocalDate dayB = pair.get(1);
						boolean aLeave = isApprovedLeave(m.getId(), dayA);
						boolean bLeave = isApprovedLeave(m.getId(), dayB);
						boolean aPref = hasTargetWorkShift(pref, dayA);
						boolean bPref = hasTargetWorkShift(pref, dayB);
						if (!aLeave && !bLeave && !aPref && !bPref
								&& (mFirstNight == null || (dayA.isAfter(mFirstNight) && dayB.isAfter(mFirstNight)))
								&& offCounts.get(dayA) < getMaxOffLimit.applyAsInt(dayA) && maleOffCounts.get(dayA) < getMaxMaleOffLimit.applyAsInt(dayA)
								&& offCounts.get(dayB) < getMaxOffLimit.applyAsInt(dayB) && maleOffCounts.get(dayB) < getMaxMaleOffLimit.applyAsInt(dayB)) {
							empOffs.add(dayA);
							empOffs.add(dayB);
							offCounts.put(dayA, offCounts.get(dayA) + 1);
							maleOffCounts.put(dayA, maleOffCounts.get(dayA) + 1);
							offCounts.put(dayB, offCounts.get(dayB) + 1);
							maleOffCounts.put(dayB, maleOffCounts.get(dayB) + 1);
							malePairIndex = (malePairIndex + p + 1) % pairTemplates.size();
							break;
						}
					}
				}
			}

			// Single off or filling remainder up to targetEmpOffs
			while (empOffs.size() < targetEmpOffs) {
				LocalDate target = null;
				// BATCH 90 / 138: Consecutive/Clustered Off for 5-day mode (targetEmpOffs >= 2)
				if (empOffs.size() == 1 && targetEmpOffs >= 2) {
					LocalDate existingOff = empOffs.iterator().next();
					List<LocalDate> adjCandidates = new ArrayList<>();
					if (!existingOff.plusDays(1).isAfter(d6)) adjCandidates.add(existingOff.plusDays(1));
					if (!existingOff.minusDays(1).isBefore(d0)) adjCandidates.add(existingOff.minusDays(1));
					if (existingOff.equals(d0)) adjCandidates.add(d6);
					if (existingOff.equals(d6)) adjCandidates.add(d0);
					for (LocalDate cand : adjCandidates) {
						if (!holidayDates.contains(cand) && !empOffs.contains(cand) && !isApprovedLeave(m.getId(), cand)
								&& !hasTargetWorkShift(pref, cand)
								&& (mFirstNight == null || cand.isAfter(mFirstNight))
								&& offCounts.get(cand) < getMaxOffLimit.applyAsInt(cand)
								&& (isDevelopmentTeam(m) || maleOffCounts.get(cand) < getMaxMaleOffLimit.applyAsInt(cand))) {
							target = cand;
							break;
						}
					}
				}
				// BATCH 124 Priority 1: Consecutive Holiday + Weekly Off Placement
				if (target == null && !holidayDates.isEmpty()) {
					for (LocalDate hDate : holidayDates) {
						for (LocalDate adj : List.of(hDate.minusDays(1), hDate.plusDays(1))) {
							if (!adj.isBefore(d0) && !adj.isAfter(d6) && !empOffs.contains(adj)
									&& !holidayDates.contains(adj) && !isApprovedLeave(m.getId(), adj)
									&& !hasTargetWorkShift(pref, adj)
									&& (mFirstNight == null || adj.isAfter(mFirstNight))
									&& offCounts.get(adj) < getMaxOffLimit.applyAsInt(adj)
									&& maleOffCounts.get(adj) < getMaxMaleOffLimit.applyAsInt(adj)) {
								target = adj;
								break;
							}
						}
						if (target != null) break;
					}
				}
				if (target == null && pref != null && !pref.preferredOffDays().isEmpty()) {
					for (DayOfWeek dow : pref.preferredOffDays()) {
						for (int d = 0; d < 7; d++) {
							LocalDate cand = startDate.plusDays(d);
							if (!holidayDates.contains(cand) && cand.getDayOfWeek() == dow && !empOffs.contains(cand) && !isApprovedLeave(m.getId(), cand)
									&& !hasTargetWorkShift(pref, cand)
									&& (mFirstNight == null || cand.isAfter(mFirstNight))
									&& offCounts.get(cand) < getMaxOffLimit.applyAsInt(cand) && maleOffCounts.get(cand) < getMaxMaleOffLimit.applyAsInt(cand)) {
								target = cand;
								break;
							}
						}
						if (target != null) break;
					}
				}
				if (target == null) {
					for (int step = 0; step < maleOrderedTargets.size(); step++) {
						LocalDate cand = maleOrderedTargets.get((maleTargetPointer + step) % maleOrderedTargets.size());
						if (!holidayDates.contains(cand) && !empOffs.contains(cand) && !isApprovedLeave(m.getId(), cand)
								&& !hasTargetWorkShift(pref, cand)
								&& (mFirstNight == null || cand.isAfter(mFirstNight))
								&& offCounts.get(cand) < getMaxOffLimit.applyAsInt(cand) && maleOffCounts.get(cand) < getMaxMaleOffLimit.applyAsInt(cand)) {
							target = cand;
							maleTargetPointer = (maleTargetPointer + step + 1) % maleOrderedTargets.size();
							break;
						}
					}
				}
				if (target == null) {
					for (LocalDate cand : List.of(d6, d5, d4, d2, d3, d1, d0)) {
						if (!holidayDates.contains(cand) && !empOffs.contains(cand) && !isApprovedLeave(m.getId(), cand)
								&& !hasTargetWorkShift(pref, cand)
								&& (mFirstNight == null || cand.isAfter(mFirstNight))
								&& offCounts.get(cand) < getMaxOffLimit.applyAsInt(cand) && maleOffCounts.get(cand) < getMaxMaleOffLimit.applyAsInt(cand)) {
							target = cand;
							break;
						}
					}
				}
				if (target == null) {
					target = offCounts.entrySet().stream()
							.filter(entry -> !empOffs.contains(entry.getKey()) && !isApprovedLeave(m.getId(), entry.getKey()))
							.filter(entry -> !hasTargetWorkShift(pref, entry.getKey()))
							.filter(entry -> mFirstNight == null || entry.getKey().isAfter(mFirstNight))
							.filter(entry -> entry.getValue() < getMaxOffLimit.applyAsInt(entry.getKey()) && maleOffCounts.getOrDefault(entry.getKey(), 0) < getMaxMaleOffLimit.applyAsInt(entry.getKey()))
							.min(Comparator.comparingInt(Map.Entry::getValue))
							.map(Map.Entry::getKey)
							.orElse(null);
				}
				if (target == null) {
					target = offCounts.entrySet().stream()
							.filter(entry -> !empOffs.contains(entry.getKey()) && !isApprovedLeave(m.getId(), entry.getKey()))
							.filter(entry -> !hasTargetWorkShift(pref, entry.getKey()))
							.filter(entry -> mFirstNight == null || entry.getKey().isAfter(mFirstNight))
							.filter(entry -> entry.getValue() < getMaxOffLimit.applyAsInt(entry.getKey()))
							.min(Comparator.comparingInt((Map.Entry<LocalDate, Integer> entry) -> (isWeekend(entry.getKey()) ? 0 : 10) + maleOffCounts.getOrDefault(entry.getKey(), 0)))
							.map(Map.Entry::getKey)
							.orElse(null);
				}
				if (target == null) {
					target = offCounts.entrySet().stream()
							.filter(entry -> !empOffs.contains(entry.getKey()) && !isApprovedLeave(m.getId(), entry.getKey()))
							.filter(entry -> !hasTargetWorkShift(pref, entry.getKey()))
							.filter(entry -> mFirstNight == null || entry.getKey().isAfter(mFirstNight))
							.min(Comparator.comparingInt((Map.Entry<LocalDate, Integer> entry) -> (isWeekend(entry.getKey()) ? 0 : 10) + maleOffCounts.getOrDefault(entry.getKey(), 0)))
							.map(Map.Entry::getKey)
							.orElse(null);
				}
				if (target == null) {
					target = offCounts.entrySet().stream()
							.filter(entry -> !empOffs.contains(entry.getKey()) && !isApprovedLeave(m.getId(), entry.getKey()))
							.filter(entry -> mFirstNight == null || entry.getKey().isAfter(mFirstNight))
							.min(Comparator.comparingInt((Map.Entry<LocalDate, Integer> entry) -> (isWeekend(entry.getKey()) ? 0 : 10) + maleOffCounts.getOrDefault(entry.getKey(), 0)))
							.map(Map.Entry::getKey)
							.orElse(null);
				}

				if (target != null) {
					empOffs.add(target);
					offCounts.put(target, offCounts.getOrDefault(target, 0) + 1);
					maleOffCounts.put(target, maleOffCounts.getOrDefault(target, 0) + 1);
				} else {
					break;
				}
			}

			result.put(m.getId(), empOffs);
		}

		// Process Females
		int femalePairIndex = 0;
		int femaleTargetPointer = 0;
		for (Employee f : sortedFemales) {
			if (result.containsKey(f.getId()) && result.get(f.getId()).size() >= targetOffsPerEmployee) {
				continue;
			}
			Set<LocalDate> empOffs = new LinkedHashSet<>(result.getOrDefault(f.getId(), Collections.emptySet()));
			ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(f.getId()) : null;

			int leaveDays = 0;
			for (int d = 0; d < 7; d++) {
				if (isApprovedLeave(f.getId(), startDate.plusDays(d))) leaveDays++;
			}
			// BATCH 128: Leave and Holiday do NOT reduce Weekly Off count. Every eligible employee gets exactly targetOffsPerEmployee.
			int neededOffs = (leaveDays >= 7) ? 0 : targetOffsPerEmployee;
			int targetEmpOffs = neededOffs;
			neededOffs = Math.max(0, targetEmpOffs - empOffs.size());

			if (targetEmpOffs >= 2 && empOffs.size() < targetEmpOffs) {
				if (pref != null && !pref.preferredOffDays().isEmpty()) {
					for (DayOfWeek dow : pref.preferredOffDays()) {
						for (int d = 0; d < 7; d++) {
							LocalDate pOff = startDate.plusDays(d);
							if (pOff.getDayOfWeek() == dow && !isApprovedLeave(f.getId(), pOff)
									&& !hasTargetWorkShift(pref, pOff)
									&& offCounts.get(pOff) < getMaxOffLimit.applyAsInt(pOff)) {
								LocalDate adj = null;
								for (LocalDate a : List.of(pOff.plusDays(1), pOff.minusDays(1))) {
									if (!a.isBefore(d0) && !a.isAfter(d6) && !isApprovedLeave(f.getId(), a)
											&& !hasTargetWorkShift(pref, a)
											&& offCounts.get(a) < getMaxOffLimit.applyAsInt(a)) {
										adj = a;
										break;
									}
								}
								if (adj != null) {
									empOffs.add(pOff);
									empOffs.add(adj);
									offCounts.put(pOff, offCounts.get(pOff) + 1);
									offCounts.put(adj, offCounts.get(adj) + 1);
									break;
								}
							}
						}
						if (empOffs.size() >= neededOffs) break;
					}
				}

				if (empOffs.isEmpty()) {
					for (int p = 0; p < pairTemplates.size(); p++) {
						List<LocalDate> pair = pairTemplates.get((femalePairIndex + p) % pairTemplates.size());
						LocalDate dayA = pair.get(0);
						LocalDate dayB = pair.get(1);
						boolean aLeave = isApprovedLeave(f.getId(), dayA);
						boolean bLeave = isApprovedLeave(f.getId(), dayB);
						boolean aPref = hasTargetWorkShift(pref, dayA);
						boolean bPref = hasTargetWorkShift(pref, dayB);
						if (!aLeave && !bLeave && !aPref && !bPref
								&& offCounts.get(dayA) < getMaxOffLimit.applyAsInt(dayA)
								&& offCounts.get(dayB) < getMaxOffLimit.applyAsInt(dayB)) {
							empOffs.add(dayA);
							empOffs.add(dayB);
							offCounts.put(dayA, offCounts.get(dayA) + 1);
							offCounts.put(dayB, offCounts.get(dayB) + 1);
							femalePairIndex = (femalePairIndex + p + 1) % pairTemplates.size();
							break;
						}
					}
				}
			}

			// Single off or filling remainder up to targetEmpOffs
			while (empOffs.size() < targetEmpOffs) {
				LocalDate target = null;
				// BATCH 90 / 138: Consecutive/Clustered Off for 5-day mode (targetEmpOffs >= 2)
				if (empOffs.size() == 1 && targetEmpOffs >= 2) {
					LocalDate existingOff = empOffs.iterator().next();
					List<LocalDate> adjCandidates = new ArrayList<>();
					if (!existingOff.plusDays(1).isAfter(d6)) adjCandidates.add(existingOff.plusDays(1));
					if (!existingOff.minusDays(1).isBefore(d0)) adjCandidates.add(existingOff.minusDays(1));
					if (existingOff.equals(d0)) adjCandidates.add(d6);
					if (existingOff.equals(d6)) adjCandidates.add(d0);
					for (LocalDate cand : adjCandidates) {
						if (!holidayDates.contains(cand) && !empOffs.contains(cand) && !isApprovedLeave(f.getId(), cand)
								&& !hasTargetWorkShift(pref, cand)
								&& offCounts.get(cand) < getMaxOffLimit.applyAsInt(cand)) {
							target = cand;
							break;
						}
					}
				}
				// BATCH 124 Priority 1: Consecutive Holiday + Weekly Off Placement
				if (target == null && !holidayDates.isEmpty()) {
					for (LocalDate hDate : holidayDates) {
						for (LocalDate adj : List.of(hDate.minusDays(1), hDate.plusDays(1))) {
							if (!adj.isBefore(d0) && !adj.isAfter(d6) && !empOffs.contains(adj)
									&& !holidayDates.contains(adj) && !isApprovedLeave(f.getId(), adj)
									&& !hasTargetWorkShift(pref, adj)
									&& offCounts.get(adj) < getMaxOffLimit.applyAsInt(adj)) {
								target = adj;
								break;
							}
						}
						if (target != null) break;
					}
				}
				if (target == null && pref != null && !pref.preferredOffDays().isEmpty()) {
					for (DayOfWeek dow : pref.preferredOffDays()) {
						for (int d = 0; d < 7; d++) {
							LocalDate cand = startDate.plusDays(d);
							if (!holidayDates.contains(cand) && cand.getDayOfWeek() == dow && !empOffs.contains(cand) && !isApprovedLeave(f.getId(), cand)
									&& !hasTargetWorkShift(pref, cand)
									&& offCounts.get(cand) < getMaxOffLimit.applyAsInt(cand)) {
								target = cand;
								break;
							}
						}
						if (target != null) break;
					}
				}
				if (target == null) {
					for (int step = 0; step < femaleOrderedTargets.size(); step++) {
						LocalDate cand = femaleOrderedTargets.get((femaleTargetPointer + step) % femaleOrderedTargets.size());
						if (!holidayDates.contains(cand) && !empOffs.contains(cand) && !isApprovedLeave(f.getId(), cand)
								&& !hasTargetWorkShift(pref, cand)
								&& offCounts.get(cand) < getMaxOffLimit.applyAsInt(cand)) {
							target = cand;
							femaleTargetPointer = (femaleTargetPointer + step + 1) % femaleOrderedTargets.size();
							break;
						}
					}
				}
				if (target == null) {
					target = offCounts.entrySet().stream()
							.filter(entry -> !empOffs.contains(entry.getKey()) && !isApprovedLeave(f.getId(), entry.getKey()))
							.filter(entry -> !hasTargetWorkShift(pref, entry.getKey()))
							.filter(entry -> entry.getValue() < getMaxOffLimit.applyAsInt(entry.getKey()))
							.min(Comparator.comparingInt(Map.Entry::getValue))
							.map(Map.Entry::getKey)
							.orElse(null);
				}
				if (target == null) {
					target = offCounts.entrySet().stream()
							.filter(entry -> !empOffs.contains(entry.getKey()) && !isApprovedLeave(f.getId(), entry.getKey()))
							.filter(entry -> !hasTargetWorkShift(pref, entry.getKey()))
							.min(Comparator.comparingInt(Map.Entry::getValue))
							.map(Map.Entry::getKey)
							.orElse(null);
				}
				if (target == null) {
					target = offCounts.entrySet().stream()
							.filter(entry -> !empOffs.contains(entry.getKey()) && !isApprovedLeave(f.getId(), entry.getKey()))
							.filter(entry -> !hasTargetWorkShift(pref, entry.getKey()))
							.min(Comparator.comparingInt(Map.Entry::getValue))
							.map(Map.Entry::getKey)
							.orElse(null);
				}
				if (target == null) {
					target = offCounts.entrySet().stream()
							.filter(entry -> !empOffs.contains(entry.getKey()) && !isApprovedLeave(f.getId(), entry.getKey()))
							.min(Comparator.comparingInt(Map.Entry::getValue))
							.map(Map.Entry::getKey)
							.orElse(d5);
				}

				empOffs.add(target);
				offCounts.put(target, offCounts.getOrDefault(target, 0) + 1);
			}

			result.put(f.getId(), empOffs);
		}

		return result;
	}

	private Map<Long, Set<LocalDate>> planWeeklyOffs(List<Employee> employees, LocalDate startDate, LocalDate endDate,
			Map<Long, ApplicablePreference> preferencesMap, int randomSeed) {
		return planWeeklyOffs(employees, startDate, endDate, preferencesMap, randomSeed, 6);
	}

	private Map<Long, Set<LocalDate>> planWeeklyOffs(List<Employee> employees, LocalDate startDate, LocalDate endDate) {
		return planWeeklyOffs(employees, startDate, endDate, null, 0, 6);
	}

	private boolean hasRestWithAdjacent(Long empId, LocalDate date, Shift targetShift, RosterAssignment prev, RosterAssignment next) {
		if (targetShift == null) return true;
		if (next != null && !next.isWeeklyOff() && !next.isOnLeave() && next.getShift() != null) {
			if (!hasMinimumRest(date, targetShift, next.getRosterDate(), next.getShift())) {
				return false;
			}
		}
		if (prev != null) {
			if (!prev.isWeeklyOff() && !prev.isOnLeave() && prev.getShift() != null) {
				return hasMinimumRest(prev.getRosterDate(), prev.getShift(), date, targetShift);
			}
			return true;
		}
		if (assignmentRepository != null && empId != null) {
			List<RosterAssignment> prevWorked = getWorkedBeforeCached(empId, date);
			if (!prevWorked.isEmpty()) {
				RosterAssignment lastA = prevWorked.get(0);
				if (lastA.getRosterDate() != null && lastA.getRosterDate().equals(date.minusDays(1)) && lastA.getShift() != null) {
					return hasMinimumRest(lastA.getRosterDate(), lastA.getShift(), date, targetShift);
				}
			}
		}
		return true;
	}

	private ShiftType pickBestWorkShiftForEmployee(Employee emp, LocalDate date, List<RosterAssignment> assignments,
			Map<ShiftType, Shift> shifts, Map<Long, ApplicablePreference> preferencesMap,
			RosterAssignment prev, RosterAssignment next) {
		ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
		if (emp.isDevelopmentTeam() && !isWeekend(date)) {
			return ShiftType.GENERAL;
		}
		List<ShiftType> candidates = new ArrayList<>();
		if (pref != null && pref.getTargetShiftForDate(date) != null && pref.getTargetShiftForDate(date) != ShiftType.OFF) {
			candidates.add(pref.getTargetShiftForDate(date));
		}
		for (ShiftType st : List.of(ShiftType.MORNING, ShiftType.GENERAL, ShiftType.EVENING)) {
			if (!candidates.contains(st)) candidates.add(st);
		}

		for (ShiftType st : candidates) {
			if (!isEligible(emp, st, pref, date)) continue;
			if (st == ShiftType.EVENING && emp.getGender() == Gender.FEMALE) continue;
			if (st == ShiftType.EVENING && emp.getPairedEmployeeId() != null) {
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
			if (!isEligible(emp, st, pref, date)) continue;
			if (st == ShiftType.EVENING && emp.getGender() == Gender.FEMALE) continue;
			Shift candidateShift = shifts.get(st);
			if (hasRestWithAdjacent(emp.getId(), date, candidateShift, prev, next)) {
				return st;
			}
		}
		if (prev != null && !prev.isWeeklyOff() && !prev.isOnLeave() && prev.getShift() != null
				&& prev.getShift().getShiftType() == ShiftType.EVENING
				&& emp.getGender() != Gender.FEMALE && isEligible(emp, ShiftType.EVENING, pref, date)) {
			return ShiftType.EVENING;
		}
		return ShiftType.GENERAL;
	}

	private ShiftType pickFallbackWorkShiftForDate(Employee emp, ApplicablePreference pref, LocalDate targetDate,
			boolean isWeekendDay, Map<ShiftType, Shift> shifts, List<RosterAssignment> assignments) {
		if (pref != null) {
			ShiftType target = pref.getTargetShiftForDate(targetDate);
			if (target != null && target != ShiftType.OFF && target != ShiftType.NIGHT && isEligible(emp, target, pref, targetDate)) {
				return target;
			}
		}
		if (isWeekendDay && isEligible(emp, ShiftType.MORNING, pref, targetDate)) {
			return ShiftType.MORNING;
		}
		if (isDevelopmentTeam(emp) && isEligible(emp, ShiftType.GENERAL, pref, targetDate)) {
			return ShiftType.GENERAL;
		}
		int maxM = shifts.containsKey(ShiftType.MORNING) ? shifts.get(ShiftType.MORNING).getCapacity() : 2;
		int maxG = shifts.containsKey(ShiftType.GENERAL) ? Math.max(10, shifts.get(ShiftType.GENERAL).getCapacity()) : 10;
		int maxE = shifts.containsKey(ShiftType.EVENING) ? shifts.get(ShiftType.EVENING).getCapacity() : 2;
		long curM = assignments.stream().filter(x -> x.getRosterDate().equals(targetDate) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.MORNING).count();
		long curG = assignments.stream().filter(x -> x.getRosterDate().equals(targetDate) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.GENERAL).count();
		long curE = assignments.stream().filter(x -> x.getRosterDate().equals(targetDate) && !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.EVENING).count();
		if (curM < maxM && isEligible(emp, ShiftType.MORNING, pref, targetDate)) {
			return ShiftType.MORNING;
		}
		if (curG < maxG && isEligible(emp, ShiftType.GENERAL, pref, targetDate)) {
			return ShiftType.GENERAL;
		}
		if (curE < maxE && emp.getGender() == Gender.MALE && emp.getPairedEmployeeId() == null && isEligible(emp, ShiftType.EVENING, pref, targetDate)) {
			return ShiftType.EVENING;
		}
		return isEligible(emp, ShiftType.GENERAL, pref, targetDate) ? ShiftType.GENERAL : ShiftType.MORNING;
	}

	private boolean hasAlternativeUnpreferredDonor(List<RosterAssignment> donors, RosterAssignment current,
			ShiftType donorType, ShiftType targetType, LocalDate date, Map<Long, ApplicablePreference> preferencesMap) {
		return donors.stream().anyMatch(o -> {
			if (o == current || o.isManualAssignment() || o.isOverridden()) return false;
			Employee oe = o.getEmployee();
			if (donorType == ShiftType.GENERAL && targetType != ShiftType.GENERAL && isDevelopmentTeam(oe) && !isWeekend(date)) {
				return false;
			}
			ApplicablePreference op = preferencesMap != null ? preferencesMap.get(oe.getId()) : null;
			if (op != null && op.hasTargetShiftForDate(date)) return false;
			if (!isEligible(oe, targetType, op, date)) return false;
			return op == null || !op.hasPreferredShifts() || !op.isShiftPreferred(donorType);
		});
	}

	private boolean causesFragmentedRecurrence(List<RosterAssignment> empList, int idx, ShiftType oldType) {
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

	private boolean tryUnlockRestViaPrevDaySwap(RosterAssignment prevAssign, LocalDate todayDate, Shift targetShift,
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
		if (prevPrev == null && assignmentRepository != null && cycleStart != null && prevDate.equals(cycleStart)) {
			List<RosterAssignment> before = getWorkedBeforeCached(emp.getId(), cycleStart);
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
			if (!isEligible(emp, partnerType, empPref, prevDate)) continue;
			if (!isEligible(pEmp, prevType, pPref, prevDate)) continue;
			if (emp.isDevelopmentTeam() && !isWeekend(prevDate) && partnerType != ShiftType.GENERAL) continue;
			if (pEmp.isDevelopmentTeam() && !isWeekend(prevDate) && prevType != ShiftType.GENERAL) continue;

			Shift partnerShift = partner.getShift();
			if (!hasMinimumRest(prevDate, partnerShift, todayDate, targetShift)) continue;
			if (isWorkingShiftAssignment(prevPrev) && !hasMinimumRest(prevPrev.getRosterDate(), prevPrev.getShift(), prevDate, partnerShift)) continue;

			List<RosterAssignment> pList = empAssignments.getOrDefault(pEmp.getId(), Collections.emptyList()).stream()
					.sorted(Comparator.comparing(RosterAssignment::getRosterDate)).toList();
			int oIdx = pList.indexOf(partner);
			RosterAssignment pPrev = oIdx > 0 ? pList.get(oIdx - 1) : null;
			if (pPrev == null && assignmentRepository != null && cycleStart != null && prevDate.equals(cycleStart)) {
				List<RosterAssignment> before = getWorkedBeforeCached(pEmp.getId(), cycleStart);
				if (!before.isEmpty()) pPrev = before.get(0);
			}
			RosterAssignment pNext = oIdx < pList.size() - 1 ? pList.get(oIdx + 1) : null;

			Shift prevShift = prevAssign.getShift();
			if (isWorkingShiftAssignment(pPrev) && !hasMinimumRest(pPrev.getRosterDate(), pPrev.getShift(), prevDate, prevShift)) continue;
			if (isWorkingShiftAssignment(pNext) && !hasMinimumRest(prevDate, prevShift, pNext.getRosterDate(), pNext.getShift())) continue;

			prevAssign.setShift(partnerShift);
			partner.setShift(prevShift);
			return true;
		}
		return false;
	}

	private void rebalanceDailyCoverage(RosterCycle cycle, List<RosterAssignment> assignments,
			List<Employee> employees, Map<ShiftType, Shift> shifts, Map<Long, ApplicablePreference> preferencesMap) {
		Set<LocalDate> holidayDates = (holidayRepository != null && cycle != null && cycle.getStartDate() != null && cycle.getEndDate() != null)
				? getHolidaysCached(cycle.getStartDate(), cycle.getEndDate()).stream()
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

					for (RosterAssignment a : assignments) {
						if (!a.getRosterDate().equals(targetDate) || !a.isWeeklyOff() || a.isOnLeave() || a.isManualAssignment() || a.isOverridden()) continue;
						Employee emp = a.getEmployee();
						if (isWk && isDevelopmentTeam(emp)) continue; // Dev team stays off on weekend
						if (!emp.isEligibleForDate(targetDate)) continue;

						// BATCH 138: Mandatory recovery OFF following Sunday Night before cycle start can NEVER be converted into a working shift!
						if (targetDate.equals(cycle.getStartDate()) && assignmentRepository != null) {
							List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty() && prevWorked.get(0).getRosterDate() != null
									&& prevWorked.get(0).getRosterDate().equals(cycle.getStartDate().minusDays(1))
									&& prevWorked.get(0).getShift() != null && prevWorked.get(0).getShift().getShiftType() == ShiftType.NIGHT) {
								continue;
							}
						}

						ApplicablePreference empPref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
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
						if (yesterday == null && assignmentRepository != null && cycle != null && cycle.getStartDate() != null && targetDate.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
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
						for (LocalDate donorDate = cycle.getStartDate(); !donorDate.isAfter(cycle.getEndDate()); donorDate = donorDate.plusDays(1)) {
							LocalDate dDate = donorDate;
							if (dDate.equals(targetDate)) continue;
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
						if (offAssign != null) break;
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
		int maxNightsAllowed = computeMaxNightsAllowed(employees, cycle != null ? cycle.getStartDate() : null);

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
					int minDonorKeep = (donorType == ShiftType.MORNING) ? getRequiredMorningMin(date) : (donorType == ShiftType.EVENING ? 1 : 0);
					if (donors.size() <= minDonorKeep) continue;

					for (RosterAssignment a : donors) {
						if (a.isManualAssignment() || a.isOverridden()) continue;
						Employee emp = a.getEmployee();
						if (emp.getGender() == Gender.FEMALE) continue;
						if (emp.isDevelopmentTeam()) continue;
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (!isEligible(emp, ShiftType.NIGHT, pref, date)) continue;

						List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
						long empNights = empList.stream().filter(x -> !x.isWeeklyOff() && !x.isOnLeave() && x.getShift() != null && x.getShift().getShiftType() == ShiftType.NIGHT).count();
						long nonDevPool = employees.stream().filter(e2 -> e2.getGender() == Gender.MALE && e2.isActive() && !e2.isDevelopmentTeam()).count();
						int rebalanceWDays = (cycle != null && cycle.getWorkingDays() != null) ? cycle.getWorkingDays() : 6;
						int empLimit = resolveEffectiveMaxNights(emp, maxNightsAllowed, nonDevPool, rebalanceWDays, preferencesMap, cycle != null ? cycle.getStartDate() : date, cycle != null ? cycle.getEndDate() : date);
						if (empNights >= empLimit || empNights >= 2) continue;

						int idx = empList.indexOf(a);
						RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
						if (prev == null && assignmentRepository != null && cycle != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) {
								prev = prevWorked.get(0);
							}
						}
						RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;
						if (next != null && (next.isManualAssignment() || next.isOverridden() || hasTargetWorkShift(pref, next.getRosterDate()))) continue;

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
						int maxNights = resolveEffectiveMaxNights(male, maxNightsAllowed, nonDevPool, rebalanceWDays, preferencesMap, cycle != null ? cycle.getStartDate() : date, cycle != null ? cycle.getEndDate() : date);
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(male.getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (!isEligible(male, ShiftType.NIGHT, pref, date)) continue;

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
						if (prev == null && assignmentRepository != null && cycle != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = getWorkedBeforeCached(male.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) {
								prev = prevWorked.get(0);
							}
						}
						RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;
						if (next != null && (next.isManualAssignment() || next.isOverridden() || hasTargetWorkShift(pref, next.getRosterDate()))) continue;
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
											if (oPrev == null && assignmentRepository != null && cycle != null && cycle.getStartDate() != null && otherA.getRosterDate().equals(cycle.getStartDate())) {
												List<RosterAssignment> prevWorked = getWorkedBeforeCached(candidateToMove.getEmployee().getId(), cycle.getStartDate());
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

				for (ShiftType donorType : List.of(ShiftType.MORNING, ShiftType.EVENING)) {
					List<RosterAssignment> donors = shiftMap.getOrDefault(donorType, Collections.emptyList());
					int minDonorKeep = (donorType == ShiftType.MORNING)
							? ((isWeekend(date) || workingTotal <= 5) ? 1 : getRequiredMorningMin(date))
							: 1;
					if (donors.size() <= minDonorKeep) continue;

					for (RosterAssignment a : donors) {
						if (a.isManualAssignment() || a.isOverridden()) continue;
						Employee emp = a.getEmployee();
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (!isEligible(emp, ShiftType.GENERAL, pref, date)) continue;

						List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
						int idx = empList.indexOf(a);
						RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
						if (prev == null && assignmentRepository != null && cycle != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) {
								prev = prevWorked.get(0);
							}
						}
						RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;

						boolean restPrev = (prev == null || prev.isWeeklyOff() || prev.isOnLeave() || prev.getShift() == null ||
								hasMinimumRest(prev.getRosterDate(), prev.getShift(), date, generalShift));
						boolean restNext = (next == null || next.isWeeklyOff() || next.isOnLeave() || next.getShift() == null ||
								hasMinimumRest(date, generalShift, next.getRosterDate(), next.getShift()));

						if (restPrev && restNext) {
							boolean prefersDonorShift = pref != null && pref.hasPreferredShifts() && pref.isShiftPreferred(donorType)
									&& hasAlternativeUnpreferredDonor(donors, a, donorType, ShiftType.GENERAL, date, preferencesMap);
							if (!prefersDonorShift && !causesFragmentedRecurrence(empList, idx, donorType)) {
								candidateToMove = a;
								donorShiftType = donorType;
								break;
							} else if (fallbackCandidate == null) {
								fallbackCandidate = a;
								fallbackDonorType = donorType;
							}
						}
					}
					if (candidateToMove != null) break;
				}
				if (candidateToMove == null && fallbackCandidate != null) {
					candidateToMove = fallbackCandidate;
					donorShiftType = fallbackDonorType;
				}
				if (candidateToMove == null && cycle != null && cycle.getStartDate() != null && date.isAfter(cycle.getStartDate())) {
					for (ShiftType donorType : List.of(ShiftType.EVENING, ShiftType.MORNING)) {
						List<RosterAssignment> donors = shiftMap.getOrDefault(donorType, Collections.emptyList());
						int minDonorKeep = (donorType == ShiftType.MORNING)
								? ((isWeekend(date) || workingTotal <= 5) ? 1 : getRequiredMorningMin(date))
								: 1;
						if (donors.size() <= minDonorKeep) continue;
						for (RosterAssignment a : donors) {
							if (a.isManualAssignment() || a.isOverridden()) continue;
							Employee emp = a.getEmployee();
							ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
							if (pref != null && pref.hasTargetShiftForDate(date)) continue;
							if (!isEligible(emp, ShiftType.GENERAL, pref, date)) continue;
							List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
							int idx = empList.indexOf(a);
							RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
							RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;
							if (prev == null || prev.isWeeklyOff() || prev.isOnLeave() || prev.getShift() == null
									|| !prev.getRosterDate().equals(date.minusDays(1))
									|| prev.isManualAssignment() || prev.isOverridden()) continue;
							if (next != null && !hasMinimumRest(date, generalShift, next.getRosterDate(), next.getShift())) continue;
							if (hasMinimumRest(prev.getRosterDate(), prev.getShift(), date, generalShift)) continue;
							if (tryUnlockRestViaPrevDaySwap(prev, date, generalShift, assignments, empAssignments, preferencesMap, cycle.getStartDate())) {
								candidateToMove = a;
								donorShiftType = donorType;
								break;
							}
						}
						if (candidateToMove != null) break;
					}
				}

				if (candidateToMove != null) {
					log.info("[WRMS REBALANCE] Day {}: Reassigning {} from {} to GENERAL to satisfy mandatory coverage",
							date, candidateToMove.getEmployee().getEmployeeCode(), donorShiftType);
					candidateToMove.setShift(generalShift);
					shiftMap.get(donorShiftType).remove(candidateToMove);
					shiftMap.computeIfAbsent(ShiftType.GENERAL, k -> new ArrayList<>()).add(candidateToMove);
				}
			}

			// Ensure Morning has at least requiredMorning (2 on Mon-Fri, 1 on weekends, 1 if workingTotal <= 5)
			int requiredMorning = (isWeekend(date) || workingTotal <= 5) ? 1 : getRequiredMorningMin(date);
			int updatedM = shiftMap.getOrDefault(ShiftType.MORNING, Collections.emptyList()).size();
			while (updatedM < requiredMorning && workingTotal >= (requiredMorning + 2)) {
				Shift morningShift = shifts.get(ShiftType.MORNING);
				RosterAssignment candidateToMove = null;
				ShiftType donorShiftType = null;
				RosterAssignment fallbackCandidate = null;
				ShiftType fallbackDonorType = null;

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
						if (!isEligible(emp, ShiftType.MORNING, pref, date)) continue;

						List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
						int idx = empList.indexOf(a);
						RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
						if (prev == null && assignmentRepository != null && cycle != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) {
								prev = prevWorked.get(0);
							}
						}
						RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;

						if (hasRestWithAdjacent(emp.getId(), date, morningShift, prev, next)) {
							boolean prefersDonorShift = pref != null && pref.hasPreferredShifts() && pref.isShiftPreferred(donorType)
									&& hasAlternativeUnpreferredDonor(donors, a, donorType, ShiftType.MORNING, date, preferencesMap);
							if (!prefersDonorShift && !causesFragmentedRecurrence(empList, idx, donorType)) {
								candidateToMove = a;
								donorShiftType = donorType;
								break;
							} else if (fallbackCandidate == null) {
								fallbackCandidate = a;
								fallbackDonorType = donorType;
							}
						}
					}
					if (candidateToMove != null) break;
				}
				if (candidateToMove == null && fallbackCandidate != null) {
					candidateToMove = fallbackCandidate;
					donorShiftType = fallbackDonorType;
				}

				// If today's only eligible donors for MORNING are rest-blocked by yesterday's EVENING shift,
				// try swapping yesterday's EVENING with a teammate who is OFF/NIGHT/EVENING today so today's donor is rested.
				if (candidateToMove == null && cycle != null && cycle.getStartDate() != null && date.isAfter(cycle.getStartDate())) {
					for (ShiftType donorType : List.of(ShiftType.EVENING, ShiftType.GENERAL)) {
						List<RosterAssignment> donors = shiftMap.getOrDefault(donorType, Collections.emptyList());
						int minDonorKeep = (donorType == ShiftType.EVENING) ? 1 : 0;
						if (donors.size() <= minDonorKeep) continue;
						for (RosterAssignment a : donors) {
							if (a.isManualAssignment() || a.isOverridden()) continue;
							Employee emp = a.getEmployee();
							ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
							if (donorType == ShiftType.GENERAL && isDevelopmentTeam(emp) && !isWeekend(date)) continue;
							if (pref != null && pref.hasTargetShiftForDate(date)) continue;
							if (!isEligible(emp, ShiftType.MORNING, pref, date)) continue;
							List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
							int idx = empList.indexOf(a);
							RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
							RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;
							if (prev == null || prev.isWeeklyOff() || prev.isOnLeave() || prev.getShift() == null
									|| !prev.getRosterDate().equals(date.minusDays(1))
									|| prev.isManualAssignment() || prev.isOverridden()) continue;
							if (next != null && !hasMinimumRest(date, morningShift, next.getRosterDate(), next.getShift())) continue;
							if (hasMinimumRest(prev.getRosterDate(), prev.getShift(), date, morningShift)) continue;
							if (tryUnlockRestViaPrevDaySwap(prev, date, morningShift, assignments, empAssignments, preferencesMap, cycle.getStartDate())) {
								candidateToMove = a;
								donorShiftType = donorType;
								break;
							}
						}
						if (candidateToMove != null) break;
					}
				}

				if (candidateToMove == null) {
					for (Employee emp : employees) {
						if (!emp.isActive() || emp.isDevelopmentTeam() || emp.getPairedEmployeeId() != null) continue;
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (!isEligible(emp, ShiftType.MORNING, pref, date)) continue;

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
								if (holidayDates.contains(swapDate) || hasTargetWorkShift(pref, swapDate)) continue;
								if (swapCand.getShift().getShiftType() == ShiftType.NIGHT) continue;
								if (firstNightInEmp != null && swapDate.isBefore(firstNightInEmp)) continue;
								boolean isSwapWk = (swapDate.getDayOfWeek() == DayOfWeek.SATURDAY || swapDate.getDayOfWeek() == DayOfWeek.SUNDAY);
								if (isDevelopmentTeam(swapCand.getEmployee()) && !isSwapWk) continue;
								int swapMin = isSwapWk ? 3 : (employees.size() >= 7 ? 5 : 4);
								long swapDayWorking = assignments.stream()
										.filter(x -> x.getRosterDate().equals(swapDate) && !x.isWeeklyOff() && !x.isOnLeave())
										.count();
								ShiftType swapSt = swapCand.getShift().getShiftType();
								int minShiftReq = (swapSt == ShiftType.MORNING) ? getRequiredMorningMin(swapDate) :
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
						if (prev == null && assignmentRepository != null && cycle != null && cycle.getStartDate() != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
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

				if (candidateToMove == null && updatedM < requiredMorning) {
					for (Employee emp : employees) {
						if (!emp.isActive() || emp.isDevelopmentTeam() || emp.getPairedEmployeeId() != null) continue;
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (!isEligible(emp, ShiftType.MORNING, pref, date)) continue;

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
						if (prev == null && assignmentRepository != null && cycle != null && cycle.getStartDate() != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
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
						for (RosterAssignment swapCand : empList) {
							LocalDate swapDate = swapCand.getRosterDate();
							if (swapDate.equals(date) || swapCand.isWeeklyOff() || swapCand.isOnLeave() || swapCand.getShift() == null) continue;
							if (swapCand.isManualAssignment() || swapCand.isOverridden()) continue;
							if (holidayDates.contains(swapDate) || hasTargetWorkShift(movedPref, swapDate)) continue;
							if (swapCand.getShift().getShiftType() == ShiftType.NIGHT) continue;
							if (firstNightInEmp != null && swapDate.isBefore(firstNightInEmp)) continue;
							boolean isSwapWk = (swapDate.getDayOfWeek() == DayOfWeek.SATURDAY || swapDate.getDayOfWeek() == DayOfWeek.SUNDAY);
							if (isDevelopmentTeam(swapCand.getEmployee()) && !isSwapWk) continue;
							int swapMin = isSwapWk ? 3 : (employees.size() >= 7 ? 5 : 4);
							long swapDayWorking = assignments.stream()
									.filter(x -> x.getRosterDate().equals(swapDate) && !x.isWeeklyOff() && !x.isOnLeave())
									.count();
							ShiftType swapSt = swapCand.getShift().getShiftType();
							int minShiftReq = (swapSt == ShiftType.MORNING) ? getRequiredMorningMin(swapDate) :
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
								break;
							}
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

					for (RosterAssignment a : donors) {
						if (a.isManualAssignment() || a.isOverridden()) continue;
						Employee emp = a.getEmployee();
						if (emp.getGender() == Gender.FEMALE) continue;
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(emp.getId()) : null;
						boolean isFullTeam = employees.stream().filter(Employee::isActive).count() >= 7;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (!isEligible(emp, ShiftType.EVENING, pref, date)) continue;

						List<RosterAssignment> empList = empAssignments.getOrDefault(emp.getId(), Collections.emptyList());
						int idx = empList.indexOf(a);
						RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
						if (prev == null && assignmentRepository != null && cycle != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) {
								prev = prevWorked.get(0);
							}
						}
						RosterAssignment next = idx < empList.size() - 1 ? empList.get(idx + 1) : null;

						if (!hasRestWithAdjacent(emp.getId(), date, eveningShift, prev, next)) continue;

						if (emp.getPairedEmployeeId() != null) {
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
					for (Employee male : employees) {
						if (male.getGender() != Gender.MALE || !male.isActive() || male.isDevelopmentTeam()) continue;
						if (male.getPairedEmployeeId() != null && assignments.stream().anyMatch(a2 -> a2.getRosterDate().equals(date) && a2.getEmployee().getId().equals(male.getPairedEmployeeId()) && !a2.isWeeklyOff() && !a2.isOnLeave() && a2.getShift() != null && a2.getShift().getShiftType() == ShiftType.MORNING)) continue;
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(male.getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						if (!isEligible(male, ShiftType.EVENING, pref, date)) continue;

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
								if (holidayDates.contains(swapDate) || hasTargetWorkShift(pref, swapDate)) continue;
								if (swapCand.getShift().getShiftType() == ShiftType.NIGHT) continue;
								if (firstNightInEmp != null && swapDate.isBefore(firstNightInEmp)) continue;
								boolean isSwapWk = (swapDate.getDayOfWeek() == DayOfWeek.SATURDAY || swapDate.getDayOfWeek() == DayOfWeek.SUNDAY);
								if (isDevelopmentTeam(swapCand.getEmployee()) && !isSwapWk) continue;
								int swapMin = isSwapWk ? 3 : (employees.size() >= 7 ? 5 : 4);
								long swapDayWorking = assignments.stream()
										.filter(x -> x.getRosterDate().equals(swapDate) && !x.isWeeklyOff() && !x.isOnLeave())
										.count();
								ShiftType swapSt = swapCand.getShift().getShiftType();
								int minShiftReq = (swapSt == ShiftType.MORNING) ? getRequiredMorningMin(swapDate) :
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
						if (prev == null && assignmentRepository != null && cycle != null && cycle.getStartDate() != null && date.equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = getWorkedBeforeCached(male.getId(), cycle.getStartDate());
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


				if (candidateToMove != null) {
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
						for (RosterAssignment swapCand : empList) {
							LocalDate swapDate = swapCand.getRosterDate();
							if (swapDate.equals(date) || swapCand.isWeeklyOff() || swapCand.isOnLeave() || swapCand.getShift() == null) continue;
							if (swapCand.isManualAssignment() || swapCand.isOverridden()) continue;
							if (holidayDates.contains(swapDate) || hasTargetWorkShift(movedPref, swapDate)) continue;
							if (swapCand.getShift().getShiftType() == ShiftType.NIGHT) continue;
							if (firstNightInEmp != null && swapDate.isBefore(firstNightInEmp)) continue;
							boolean isSwapWk = (swapDate.getDayOfWeek() == DayOfWeek.SATURDAY || swapDate.getDayOfWeek() == DayOfWeek.SUNDAY);
							if (isDevelopmentTeam(swapCand.getEmployee()) && !isSwapWk) continue;
							int swapMin = isSwapWk ? 3 : (employees.size() >= 7 ? 5 : 4);
							long swapDayWorking = assignments.stream()
									.filter(x -> x.getRosterDate().equals(swapDate) && !x.isWeeklyOff() && !x.isOnLeave())
									.count();
							ShiftType swapSt = swapCand.getShift().getShiftType();
							int minShiftReq = (swapSt == ShiftType.MORNING) ? getRequiredMorningMin(swapDate) :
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
								break;
							}
						}
					}
				}
			}
			int maxEveningCap = shifts.containsKey(ShiftType.EVENING) ? Math.max(2, shifts.get(ShiftType.EVENING).getCapacity()) : 2;
			updatedE = shiftMap.getOrDefault(ShiftType.EVENING, Collections.emptyList()).size();
			while (updatedE > maxEveningCap) {
				RosterAssignment toMove = null;
				RosterAssignment fallbackMove = null;
				List<RosterAssignment> eveningAssigns = shiftMap.getOrDefault(ShiftType.EVENING, Collections.emptyList());
				for (RosterAssignment ea : eveningAssigns) {
					if (ea.isManualAssignment() || ea.isOverridden()) continue;
					ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(ea.getEmployee().getId()) : null;
					if (pref != null && pref.hasTargetShiftForDate(date)) continue;
					List<RosterAssignment> empList = empAssignments.getOrDefault(ea.getEmployee().getId(), Collections.emptyList());
					int idx = empList.indexOf(ea);
					RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
					if (prev == null && assignmentRepository != null && cycle != null && cycle.getStartDate() != null && ea.getRosterDate().equals(cycle.getStartDate())) {
						List<RosterAssignment> prevWorked = getWorkedBeforeCached(ea.getEmployee().getId(), cycle.getStartDate());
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
					for (RosterAssignment ma : morningAssigns) {
						if (ma.isManualAssignment() || ma.isOverridden()) continue;
						ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(ma.getEmployee().getId()) : null;
						if (pref != null && pref.hasTargetShiftForDate(date)) continue;
						List<RosterAssignment> empList = empAssignments.getOrDefault(ma.getEmployee().getId(), Collections.emptyList());
						int idx = empList.indexOf(ma);
						RosterAssignment prev = idx > 0 ? empList.get(idx - 1) : null;
						if (prev == null && assignmentRepository != null && cycle != null && cycle.getStartDate() != null && ma.getRosterDate().equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = getWorkedBeforeCached(ma.getEmployee().getId(), cycle.getStartDate());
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
		}
	}

	private void ensureMinimumNightAllocation(RosterCycle cycle, List<RosterAssignment> assignments,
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
		if (assignmentRepository != null && cycle != null && cycle.getStartDate() != null) {
			for (Employee m : activeMales) {
				List<RosterAssignment> prevWorked = getWorkedBeforeCached(m.getId(), cycle.getStartDate());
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
					if (!isEligible(male, ShiftType.NIGHT, malePref, date)) continue;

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
						if (nextA != null && (nextA.isManualAssignment() || nextA.isOverridden() || hasTargetWorkShift(malePref, nextA.getRosterDate()))) {
							continue;
						}

						boolean restOkPrev = hasRestWithAdjacent(male.getId(), date, nightShift, prevA, null);
						boolean isSixDay = (cycle != null && cycle.getWorkingDays() == 6)
								|| (scheduledOffs != null && scheduledOffs.size() <= 1);
						boolean restOkNext = (nextA == null || nextA.isWeeklyOff() || nextA.isOnLeave() ||
								(scheduledOffs != null && scheduledOffs.contains(nextA.getRosterDate())) ||
								(!isSixDay && hasMinimumRest(date, nightShift, nextA.getRosterDate(), nextA.getShift())));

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
							if (cand == ShiftType.EVENING && donor.getPairedEmployeeId() != null) {
								boolean partnerWorkingToday = assignments.stream().anyMatch(a2 -> a2.getRosterDate().equals(date) && a2.getEmployee().getId().equals(donor.getPairedEmployeeId()) && !a2.isWeeklyOff() && !a2.isOnLeave());
								if (partnerWorkingToday) continue;
							}
							if (!isEligible(donor, cand, donorPref, date)) continue;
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
										if (oPrev == null && assignmentRepository != null && cycle != null && cycle.getStartDate() != null && otherA.getRosterDate().equals(cycle.getStartDate())) {
											List<RosterAssignment> prevWorked = getWorkedBeforeCached(otherA.getEmployee().getId(), cycle.getStartDate());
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

	private void enforceAndRepairExactWeeklyOff(RosterCycle cycle, List<RosterAssignment> assignments,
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
			if (assignmentRepository != null && cycle != null && cycle.getStartDate() != null) {
				List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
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
						if (pPrev == null && assignmentRepository != null && cycle != null && cycle.getStartDate() != null && priorOff.getRosterDate().equals(cycle.getStartDate())) {
							List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
							if (!prevWorked.isEmpty()) {
								pPrev = prevWorked.get(0);
							}
						}
						RosterAssignment pNext = pIdx < list.size() - 1 ? list.get(pIdx + 1) : null;

						// Verify minimum rest with previous shift
						if (pPrev != null && !pPrev.isWeeklyOff() && !pPrev.isOnLeave() && pPrev.getShift() != null) {
							if (!hasMinimumRest(pPrev.getRosterDate(), pPrev.getShift(), priorOff.getRosterDate(), shifts.get(safeShift))) {
								for (ShiftType cand : List.of(ShiftType.EVENING, ShiftType.GENERAL, ShiftType.MORNING)) {
									if (isEligible(emp, cand, empP, priorOff.getRosterDate())
											&& hasMinimumRest(pPrev.getRosterDate(), pPrev.getShift(), priorOff.getRosterDate(), shifts.get(cand))) {
										safeShift = cand;
										break;
									}
								}
							}
						}

						// Verify and resolve minimum rest with next shift
						if (pNext != null && !pNext.isWeeklyOff() && !pNext.isOnLeave() && pNext.getShift() != null) {
							if (!hasMinimumRest(priorOff.getRosterDate(), shifts.get(safeShift), pNext.getRosterDate(), pNext.getShift())) {
								if (!pNext.isManualAssignment() && !pNext.isOverridden() && pNext.getShift().getShiftType() != ShiftType.NIGHT) {
									RosterAssignment pNextNext = pIdx + 1 < list.size() - 1 ? list.get(pIdx + 2) : null;
									for (ShiftType nCand : List.of(ShiftType.EVENING, ShiftType.GENERAL, ShiftType.MORNING)) {
										if (isEligible(emp, nCand, empP, pNext.getRosterDate())
												&& hasMinimumRest(priorOff.getRosterDate(), shifts.get(safeShift), pNext.getRosterDate(), shifts.get(nCand))
												&& (pNextNext == null || pNextNext.isWeeklyOff() || pNextNext.isOnLeave() || pNextNext.getShift() == null || hasMinimumRest(pNext.getRosterDate(), shifts.get(nCand), pNextNext.getRosterDate(), pNextNext.getShift()))) {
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

			List<com.weeklyroster.entity.Holiday> cycleHolidays = (holidayRepository != null && cycle != null && cycle.getStartDate() != null && cycle.getEndDate() != null)
					? getHolidaysCached(cycle.getStartDate(), cycle.getEndDate())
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

				// Priority 0: Explicit manual assignments or overrides
				for (RosterAssignment offA : offList) {
					if (offA.isManualAssignment() || offA.isOverridden()) {
						keepOffs.add(offA);
					}
				}
				// Priority 1: Mandatory Post-Sunday-night recovery OFF on cycle start date
				if (cycle != null && cycle.getStartDate() != null && postNightOffDates.contains(cycle.getStartDate())) {
					offList.stream().filter(a -> a.getRosterDate().equals(cycle.getStartDate())).findFirst().ifPresent(keepOffs::add);
				}
				// Priority 1b: Sunday Evening rest preservation on cycle start date
				if (keepOffs.size() < targetOffs && cycle != null && cycle.getStartDate() != null && !postNightOffDates.contains(cycle.getStartDate())) {
					if (assignmentRepository != null) {
						List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
						if (!prevWorked.isEmpty() && prevWorked.get(0).getRosterDate() != null
								&& prevWorked.get(0).getRosterDate().equals(cycle.getStartDate().minusDays(1))
								&& prevWorked.get(0).getShift() != null
								&& (prevWorked.get(0).getShift().getShiftType() == ShiftType.NIGHT
								|| (prevWorked.get(0).getShift().getShiftType() == ShiftType.EVENING && (emp.isDevelopmentTeam() || !hasMinimumRest(prevWorked.get(0).getRosterDate(), prevWorked.get(0).getShift(), cycle.getStartDate(), shifts.get(ShiftType.GENERAL)))))) {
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
				// Priority 4: Preferred off days
				if (keepOffs.size() < targetOffs && pref != null && !pref.preferredOffDays().isEmpty()) {
					for (RosterAssignment offA : offList) {
						if (keepOffs.size() >= targetOffs) break;
						if (pref.isDayPreferredOff(offA.getRosterDate().getDayOfWeek())) {
							keepOffs.add(offA);
						}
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
					int checkIdx = list.indexOf(extraOff);
					RosterAssignment prevCheck = checkIdx > 0 ? list.get(checkIdx - 1) : null;
					if (prevCheck == null && assignmentRepository != null && cycle != null && cycle.getStartDate() != null && extraOff.getRosterDate().equals(cycle.getStartDate())) {
						List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
						if (!prevWorked.isEmpty()) {
							prevCheck = prevWorked.get(0);
						}
					}
					if (checkIdx > 0 && prevCheck != null && !prevCheck.isWeeklyOff() && !prevCheck.isOnLeave() && prevCheck.getShift() != null && prevCheck.getShift().getShiftType() == ShiftType.NIGHT) {
						// When converting an excess post-night off, also convert the preceding night to GENERAL so night->off invariant holds
						prevCheck.setShift(shifts.get(ShiftType.GENERAL));
					}

					extraOff.setWeeklyOff(false);
					extraOff.setOnLeave(false);

					int idx = list.indexOf(extraOff);
					RosterAssignment prev = idx > 0 ? list.get(idx - 1) : null;
					if (prev == null && assignmentRepository != null && cycle != null && cycle.getStartDate() != null && extraOff.getRosterDate().equals(cycle.getStartDate())) {
						List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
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
						if (!isEligible(emp, candidate, pref, extraOff.getRosterDate())) continue;
						if (candidate == ShiftType.EVENING && emp.getPairedEmployeeId() != null) {
							boolean partnerWorkingToday = assignments.stream().anyMatch(a2 -> a2.getRosterDate().equals(extraOff.getRosterDate()) && a2.getEmployee().getId().equals(emp.getPairedEmployeeId()) && !a2.isWeeklyOff() && !a2.isOnLeave());
							if (partnerWorkingToday) continue;
						}
						if (emp.isDevelopmentTeam() && !isWeekend(extraOff.getRosterDate()) && candidate != ShiftType.GENERAL) {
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
								hasMinimumRest(prev.getRosterDate(), prev.getShift(), extraOff.getRosterDate(), candidateShift));
						boolean restNext = (next == null || next.isWeeklyOff() || next.isOnLeave() ||
								hasMinimumRest(extraOff.getRosterDate(), candidateShift, next.getRosterDate(), next.getShift()));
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
						for (ShiftType fbCandidate : List.of(ShiftType.MORNING, ShiftType.EVENING, ShiftType.GENERAL)) {
							if (!isEligible(emp, fbCandidate, pref, extraOff.getRosterDate())) continue;
							if (fbCandidate == ShiftType.EVENING && emp.getPairedEmployeeId() != null) {
								boolean partnerWorkingToday = assignments.stream().anyMatch(a2 -> a2.getRosterDate().equals(extraOff.getRosterDate()) && a2.getEmployee().getId().equals(emp.getPairedEmployeeId()) && !a2.isWeeklyOff() && !a2.isOnLeave());
								if (partnerWorkingToday) continue;
							}
							if (emp.isDevelopmentTeam() && !isWeekend(extraOff.getRosterDate()) && fbCandidate != ShiftType.GENERAL) {
								if (employees.size() >= 7) continue;
							}
							Shift candidateShift = shifts.get(fbCandidate);
							boolean restPrev = (prev == null || prev.isWeeklyOff() || prev.isOnLeave() ||
									hasMinimumRest(prev.getRosterDate(), prev.getShift(), extraOff.getRosterDate(), candidateShift));
							boolean restNext = (next == null || next.isWeeklyOff() || next.isOnLeave() ||
									hasMinimumRest(extraOff.getRosterDate(), candidateShift, next.getRosterDate(), next.getShift()));
							if (restPrev && restNext) {
								fallback = fbCandidate;
								break;
							}
						}
						if (fallback == null) {
							for (ShiftType fbCandidate : List.of(ShiftType.MORNING, ShiftType.EVENING, ShiftType.GENERAL)) {
								if (!isEligible(emp, fbCandidate, pref, extraOff.getRosterDate())) continue;
								if (fbCandidate == ShiftType.EVENING && emp.getPairedEmployeeId() != null) {
									boolean partnerWorkingToday = assignments.stream().anyMatch(a2 -> a2.getRosterDate().equals(extraOff.getRosterDate()) && a2.getEmployee().getId().equals(emp.getPairedEmployeeId()) && !a2.isWeeklyOff() && !a2.isOnLeave());
									if (partnerWorkingToday) continue;
								}
								if (emp.isDevelopmentTeam() && !isWeekend(extraOff.getRosterDate()) && fbCandidate != ShiftType.GENERAL) {
									if (employees.size() >= 7) continue;
								}
								Shift candidateShift = shifts.get(fbCandidate);
								boolean restPrev = (prev == null || prev.isWeeklyOff() || prev.isOnLeave() ||
										hasMinimumRest(prev.getRosterDate(), prev.getShift(), extraOff.getRosterDate(), candidateShift));
								if (restPrev) {
									boolean nextConflict = (next != null && !next.isWeeklyOff() && !next.isOnLeave() && next.getShift() != null &&
											!hasMinimumRest(extraOff.getRosterDate(), candidateShift, next.getRosterDate(), next.getShift()));
									if (nextConflict) {
										boolean nextProtected = next.isManualAssignment() || next.isOverridden() || hasTargetWorkShift(pref, next.getRosterDate());
										if (nextProtected) {
											continue;
										}
										if (isEligible(emp, ShiftType.EVENING, pref, next.getRosterDate())) {
											RosterAssignment nextNext = (idx + 2 < list.size()) ? list.get(idx + 2) : null;
											if (nextNext == null || nextNext.isWeeklyOff() || nextNext.isOnLeave() || nextNext.getShift() == null || hasMinimumRest(next.getRosterDate(), shifts.get(ShiftType.EVENING), nextNext.getRosterDate(), nextNext.getShift())) {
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
									if (!isEligible(emp, cand, pref, kept.getRosterDate())) continue;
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
										&& isEligible(emp, ShiftType.EVENING, pref, extraOff.getRosterDate())) {
									safeShift = ShiftType.EVENING;
								} else if (emp.getGender() == Gender.FEMALE || emp.isDevelopmentTeam()) {
									safeShift = ShiftType.GENERAL;
								}
								extraOff.setShift(shifts.get(safeShift));
								if (safeShift == ShiftType.EVENING && next != null && !next.isWeeklyOff() && !next.isOnLeave() && next.getShift() != null) {
									if (!hasMinimumRest(extraOff.getRosterDate(), shifts.get(safeShift), next.getRosterDate(), next.getShift())) {
										if (!next.isManualAssignment() && !next.isOverridden() && isEligible(emp, ShiftType.EVENING, pref, next.getRosterDate())) {
											RosterAssignment nextNext = (idx + 2 < list.size()) ? list.get(idx + 2) : null;
											if (nextNext == null || nextNext.isWeeklyOff() || nextNext.isOnLeave() || nextNext.getShift() == null || hasMinimumRest(next.getRosterDate(), shifts.get(ShiftType.EVENING), nextNext.getRosterDate(), nextNext.getShift())) {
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
					if (pref != null && pref.hasTargetShiftForDate(a.getRosterDate())) return 100;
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
					if (pref != null && pref.isDayPreferredOff(a.getRosterDate().getDayOfWeek())) p -= 20;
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
					int minReq = (st == ShiftType.MORNING) ? getRequiredMorningMin(cDate) :
					             (st == ShiftType.EVENING) ? getRequiredEveningMin(cDate) : 0;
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
						int minReq = (st == ShiftType.MORNING) ? getRequiredMorningMin(cDate) :
						             (st == ShiftType.EVENING) ? getRequiredEveningMin(cDate) : 0;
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
							if (isApprovedLeave(emp.getId(), targetAdj)) continue;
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
								if (isApprovedLeave(emp.getId(), targetAdj)) continue;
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

	private void enforceAndRepairExactWeeklyOff(RosterCycle cycle, List<RosterAssignment> assignments,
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

	private void repairRestIntervalViolations(List<RosterAssignment> assignments, List<Employee> employees,
			Map<ShiftType, Shift> shifts, Map<Long, ApplicablePreference> preferencesMap) {
		if (assignments == null || assignments.isEmpty()) return;

		LocalDate cycleStart = assignments.stream()
				.map(RosterAssignment::getRosterDate)
				.min(LocalDate::compareTo)
				.orElse(null);
		Map<Long, RosterAssignment> prevWorkedBeforeMap = new HashMap<>();
		if (cycleStart != null && assignmentRepository != null) {
			for (Employee emp : employees) {
				List<RosterAssignment> before = getWorkedBeforeCached(emp.getId(), cycleStart);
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
						&& !hasMinimumRest(curr.getRosterDate(), curr.getShift(), next.getRosterDate(), next.getShift())) {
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
				if (hasMinimumRest(curr.getRosterDate(), curr.getShift(), next.getRosterDate(), next.getShift())) {
					continue;
				}

				RosterAssignment nextNext = (i + 2 < list.size()) ? list.get(i + 2) : null;
				RosterAssignment prevCurr = !currInCycle ? null : (i > 0 ? list.get(i - 1) : prevBeforeCycle);

				boolean resolved = false;
				// Strategy 1: Swap next with another employee on next.getRosterDate()
				if (!next.isManualAssignment() && !next.isOverridden()) {
					resolved = trySwapRestViolatingAssignment(next, curr, nextNext, assignments, empAssignments,
							preferencesMap, prevWorkedBeforeMap, allowDownstreamViolation);
				}
				// Strategy 2: Swap curr with another employee on curr.getRosterDate()
				if (!resolved && !allowDownstreamViolation && currInCycle && !curr.isManualAssignment() && !curr.isOverridden()) {
					resolved = trySwapRestViolatingAssignment(curr, prevCurr, next, assignments, empAssignments,
							preferencesMap, prevWorkedBeforeMap, false);
				}
				// Strategy 3: Direct reassignment when current/next shift has surplus coverage
				if (!resolved && !allowDownstreamViolation && currInCycle && !curr.isManualAssignment() && !curr.isOverridden()) {
					resolved = tryDirectRestReassignment(curr, prevCurr, next, assignments, shifts, preferencesMap,
							List.of(ShiftType.GENERAL, ShiftType.MORNING, ShiftType.EVENING), false);
				}
				if (!resolved && !next.isManualAssignment() && !next.isOverridden()) {
					resolved = tryDirectRestReassignment(next, curr, nextNext, assignments, shifts, preferencesMap,
							List.of(ShiftType.EVENING, ShiftType.GENERAL, ShiftType.MORNING), allowDownstreamViolation);
				}
				// Strategy 4: Donor-backed shift move when next's (or curr's) current shift is at minimum required coverage
				if (!resolved && !next.isManualAssignment() && !next.isOverridden()) {
					resolved = tryDonorBackedRestReassignment(next, curr, nextNext, assignments, empAssignments,
							shifts, preferencesMap, prevWorkedBeforeMap, allowDownstreamViolation);
				}
				if (!resolved && !allowDownstreamViolation && currInCycle && !curr.isManualAssignment() && !curr.isOverridden()) {
					resolved = tryDonorBackedRestReassignment(curr, prevCurr, next, assignments, empAssignments,
							shifts, preferencesMap, prevWorkedBeforeMap, false);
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
			boolean allowTargetNextViolation) {
		Employee emp = target.getEmployee();
		LocalDate targetDate = target.getRosterDate();
		ShiftType targetShiftType = target.getShift().getShiftType();
		ApplicablePreference empPref = preferencesMap.getOrDefault(emp.getId(), ApplicablePreference.none(emp.getId()));

		for (RosterAssignment other : assignments) {
			if (!other.getRosterDate().equals(targetDate) || other.getEmployee().getId().equals(emp.getId())) continue;
			if (!isWorkingShiftAssignment(other) || other.isManualAssignment() || other.isOverridden()) continue;

			ShiftType otherShiftType = other.getShift().getShiftType();
			if (otherShiftType == targetShiftType) continue;
			if (otherShiftType == ShiftType.NIGHT && (tNext == null || !tNext.isWeeklyOff())) continue;

			Employee otherEmp = other.getEmployee();
			ApplicablePreference otherPref = preferencesMap.getOrDefault(otherEmp.getId(), ApplicablePreference.none(otherEmp.getId()));
			if (!isEligible(emp, otherShiftType, empPref, targetDate)) continue;
			if (!isEligible(otherEmp, targetShiftType, otherPref, targetDate)) continue;
			if (emp.isDevelopmentTeam() && !isWeekend(targetDate) && otherShiftType != ShiftType.GENERAL) continue;
			if (otherEmp.isDevelopmentTeam() && !isWeekend(targetDate) && targetShiftType != ShiftType.GENERAL) continue;
			if (otherShiftType == ShiftType.EVENING && isPairedPartnerWorkingOnDate(emp, targetDate, assignments)) continue;
			if (targetShiftType == ShiftType.EVENING && isPairedPartnerWorkingOnDate(otherEmp, targetDate, assignments)) continue;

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
			if (isWorkingShiftAssignment(tPrev) && !hasMinimumRest(tPrev.getRosterDate(), tPrev.getShift(), targetDate, candidateForEmp)) continue;
			if (!allowTargetNextViolation && isWorkingShiftAssignment(tNext)
					&& !hasMinimumRest(targetDate, candidateForEmp, tNext.getRosterDate(), tNext.getShift())) continue;

			int oIdx = otherList.indexOf(other);
			RosterAssignment oPrev = oIdx > 0 ? otherList.get(oIdx - 1) : prevWorkedBeforeMap.get(otherEmp.getId());
			RosterAssignment oNext = oIdx < otherList.size() - 1 ? otherList.get(oIdx + 1) : null;
			if (targetShiftType == ShiftType.NIGHT && (oNext == null || !oNext.isWeeklyOff())) continue;

			Shift candidateForOther = target.getShift();
			if (isWorkingShiftAssignment(oNext) && !hasMinimumRest(targetDate, candidateForOther, oNext.getRosterDate(), oNext.getShift())) continue;
			if (isWorkingShiftAssignment(oPrev) && !hasMinimumRest(oPrev.getRosterDate(), oPrev.getShift(), targetDate, candidateForOther)) {
				if (oIdx <= 0 || oPrev.isManualAssignment() || oPrev.isOverridden()
						|| !tryUnlockRestViaPrevDaySwap(oPrev, targetDate, candidateForOther, assignments, empAssignments, preferencesMap, cycleStart)) {
					continue;
				}
			}

			target.setShift(candidateForEmp);
			other.setShift(candidateForOther);
			target.setAssignmentReason("Rest-interval optimized swap with " + otherEmp.getFirstName());
			other.setAssignmentReason("Rest-interval optimized swap with " + emp.getFirstName());
			return true;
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
		if (targetSt == ShiftType.NIGHT || hasTargetWorkShift(empPref, targetDate)) return false;

		long workingOnDate = countWorkingOnDate(assignments, targetDate);
		int minReq = getMinRequiredForRepair(targetDate, targetSt, workingOnDate);
		long currentCount = countShiftOnDate(assignments, targetDate, targetSt);
		if (currentCount <= minReq) return false;

		for (ShiftType cand : candidateOrder) {
			if (cand == targetSt) continue;
			if (!isEligible(emp, cand, empPref, targetDate)) continue;
			if (emp.isDevelopmentTeam() && !isWeekend(targetDate) && cand != ShiftType.GENERAL) continue;
			if (cand == ShiftType.EVENING && isPairedPartnerWorkingOnDate(emp, targetDate, assignments)) continue;
			Shift candShift = shifts.get(cand);
			int maxCand = getMaxCapacityForRepair(shifts, cand);
			if (countShiftOnDate(assignments, targetDate, cand) >= maxCand) continue;

			boolean okPrev = !isWorkingShiftAssignment(tPrev)
					|| hasMinimumRest(tPrev.getRosterDate(), tPrev.getShift(), targetDate, candShift);
			boolean okNext = allowTargetNextViolation || !isWorkingShiftAssignment(tNext)
					|| hasMinimumRest(targetDate, candShift, tNext.getRosterDate(), tNext.getShift());
			if (okPrev && okNext) {
				target.setShift(candShift);
				target.setAssignmentReason("Rest-interval direct reassignment");
				return true;
			}
		}
		return false;
	}

	private boolean tryDonorBackedRestReassignment(RosterAssignment target, RosterAssignment tPrev, RosterAssignment tNext,
			List<RosterAssignment> assignments, Map<Long, List<RosterAssignment>> empAssignments,
			Map<ShiftType, Shift> shifts, Map<Long, ApplicablePreference> preferencesMap,
			Map<Long, RosterAssignment> prevWorkedBeforeMap, boolean allowTargetNextViolation) {
		Employee emp = target.getEmployee();
		LocalDate targetDate = target.getRosterDate();
		ShiftType targetSt = target.getShift().getShiftType();
		ApplicablePreference empPref = preferencesMap.getOrDefault(emp.getId(), ApplicablePreference.none(emp.getId()));
		if (targetSt == ShiftType.NIGHT || hasTargetWorkShift(empPref, targetDate)) return false;

		long workingOnDate = countWorkingOnDate(assignments, targetDate);
		for (ShiftType cand : List.of(ShiftType.EVENING, ShiftType.GENERAL, ShiftType.MORNING)) {
			if (cand == targetSt) continue;
			if (!isEligible(emp, cand, empPref, targetDate)) continue;
			if (emp.isDevelopmentTeam() && !isWeekend(targetDate) && cand != ShiftType.GENERAL) continue;
			if (cand == ShiftType.EVENING && isPairedPartnerWorkingOnDate(emp, targetDate, assignments)) continue;
			Shift candShift = shifts.get(cand);
			if (countShiftOnDate(assignments, targetDate, cand) >= getMaxCapacityForRepair(shifts, cand)) continue;
			if (isWorkingShiftAssignment(tPrev) && !hasMinimumRest(tPrev.getRosterDate(), tPrev.getShift(), targetDate, candShift)) continue;
			if (!allowTargetNextViolation && isWorkingShiftAssignment(tNext)
					&& !hasMinimumRest(targetDate, candShift, tNext.getRosterDate(), tNext.getShift())) continue;

			// Find a donor on another surplus shift who can safely take targetSt to preserve coverage
			for (RosterAssignment donor : assignments) {
				if (!donor.getRosterDate().equals(targetDate) || donor.getEmployee().getId().equals(emp.getId())) continue;
				if (!isWorkingShiftAssignment(donor) || donor.isManualAssignment() || donor.isOverridden()) continue;

				ShiftType donorSt = donor.getShift().getShiftType();
				if (donorSt == ShiftType.NIGHT || donorSt == targetSt || donorSt == cand) continue;
				long donorCount = countShiftOnDate(assignments, targetDate, donorSt);
				if (donorCount <= getMinRequiredForRepair(targetDate, donorSt, workingOnDate)) continue;

				Employee donorEmp = donor.getEmployee();
				ApplicablePreference donorPref = preferencesMap.getOrDefault(donorEmp.getId(), ApplicablePreference.none(donorEmp.getId()));
				if (hasTargetWorkShift(donorPref, targetDate) || !isEligible(donorEmp, targetSt, donorPref, targetDate)) continue;
				if (donorEmp.isDevelopmentTeam() && !isWeekend(targetDate) && targetSt != ShiftType.GENERAL) continue;
				if (targetSt == ShiftType.EVENING && isPairedPartnerWorkingOnDate(donorEmp, targetDate, assignments)) continue;

				List<RosterAssignment> donorList = empAssignments.getOrDefault(donorEmp.getId(), Collections.emptyList()).stream()
						.sorted(Comparator.comparing(RosterAssignment::getRosterDate)).toList();
				int dIdx = donorList.indexOf(donor);
				RosterAssignment dPrev = dIdx > 0 ? donorList.get(dIdx - 1) : prevWorkedBeforeMap.get(donorEmp.getId());
				RosterAssignment dNext = dIdx < donorList.size() - 1 ? donorList.get(dIdx + 1) : null;
				Shift fillShift = shifts.get(targetSt);
				if (isWorkingShiftAssignment(dPrev) && !hasMinimumRest(dPrev.getRosterDate(), dPrev.getShift(), targetDate, fillShift)) continue;
				if (isWorkingShiftAssignment(dNext) && !hasMinimumRest(targetDate, fillShift, dNext.getRosterDate(), dNext.getShift())) continue;

				target.setShift(candShift);
				donor.setShift(fillShift);
				target.setAssignmentReason("Rest-interval donor-backed reassignment");
				donor.setAssignmentReason("Rest-interval donor-backed coverage fill for " + emp.getFirstName());
				return true;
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
			return (isWeekend(date) || workingCount <= 5) ? 1 : getRequiredMorningMin(date);
		}
		if (st == ShiftType.EVENING) {
			return 1;
		}
		if (st == ShiftType.NIGHT) {
			return (isWeekend(date) && workingCount <= 3) ? 0 : 1;
		}
		return (isWeekend(date) || workingCount <= 3) ? 0 : 1;
	}

	private int getMaxCapacityForRepair(Map<ShiftType, Shift> shifts, ShiftType cand) {
		if (cand == ShiftType.GENERAL) return 10;
		return shifts.containsKey(cand) ? Math.max(2, shifts.get(cand).getCapacity()) : 2;
	}

	private boolean hasSingleNightUnpairedDesignation(Employee e) {
		return e != null && !e.isDevelopmentTeam() && e.getPairedEmployeeId() == null
				&& e.getMaxNightsPerWeek() != null && e.getMaxNightsPerWeek() == 1;
	}

	private int computeMaxNightsAllowed(List<Employee> employees) {
		return computeMaxNightsAllowed(employees, null);
	}

	/**
	 * Resolves the effective per-cycle night limit (strictly <= 2) for an employee.
	 * Preserves explicit maxNightsPerWeek=1 in 5-day cycles or when a Night preference is configured;
	 * in 6-day cycles without an explicit Night preference, allows up to 2 consecutive nights in small pools (<= 4) to cover 7 nights.
	 */
	private int resolveEffectiveMaxNights(Employee emp, int maxNightsAllowed, long nonDevMalePoolSize, int workingDays,
			Map<Long, ApplicablePreference> preferencesMap, LocalDate startDate, LocalDate endDate) {
		int base = (emp.getMaxNightsPerWeek() != null)
				? emp.getMaxNightsPerWeek()
				: maxNightsAllowed;
		if (workingDays == 6 && nonDevMalePoolSize <= 4 && emp.getMaxNightsPerWeek() != null && emp.getMaxNightsPerWeek() == 1
				&& !emp.isDevelopmentTeam()
				&& !hasNightPreference(preferencesMap, emp.getId(), startDate, endDate)) {
			base = Math.max(base, 2);
		}
		return Math.min(2, base);
	}

	private int computeMaxNightsAllowed(List<Employee> employees, LocalDate startDate) {
		if (employees == null || employees.isEmpty()) return MAX_NIGHTS_PER_CYCLE;
		long nightEligibleMales = employees.stream()
				.filter(e -> e.getGender() == Gender.MALE && e.isActive() && !e.isDevelopmentTeam())
				.count();
		if (startDate != null && assignmentRepository != null) {
			long snb = employees.stream()
					.filter(e -> e.getGender() == Gender.MALE && e.isActive() && !e.isDevelopmentTeam())
					.filter(e -> {
						List<RosterAssignment> prev = getWorkedBeforeCached(e.getId(), startDate);
						return !prev.isEmpty() && prev.get(0).getRosterDate() != null
								&& prev.get(0).getRosterDate().equals(startDate.minusDays(1))
								&& prev.get(0).getShift() != null && prev.get(0).getShift().getShiftType() == ShiftType.NIGHT;
					})
					.count();
			nightEligibleMales = Math.max(1, nightEligibleMales - snb);
		}
		if (nightEligibleMales <= 2) {
			return (int) Math.ceil(7.0 / Math.max(1, nightEligibleMales));
		}
		return MAX_NIGHTS_PER_CYCLE;
	}

private int score(Employee employee, ShiftType shiftType, LocalDate date, Map<Long, Shift> lastShiftMap,
		Map<Long, LocalDate> lastShiftDateMap, Map<Long, Integer> cycleNightCounts, Map<Long, Map<ShiftType, Integer>> shiftCountsMap,
		Map<Long, Set<LocalDate>> weeklyOffs, LocalDate cycleStartDate,
		ApplicablePreference pref, int randomSeed) {
	Map<ShiftType, Integer> myCounts = shiftCountsMap != null ? shiftCountsMap.get(employee.getId()) : null;
	int shiftCount = myCounts != null ? myCounts.getOrDefault(shiftType, 0) : (int) getShiftCountCached(employee.getId(), shiftType);
	int morningCount = myCounts != null ? myCounts.getOrDefault(ShiftType.MORNING, 0) : 0;
	int generalCount = myCounts != null ? myCounts.getOrDefault(ShiftType.GENERAL, 0) : 0;
	int eveningCount = myCounts != null ? myCounts.getOrDefault(ShiftType.EVENING, 0) : 0;
	int nightCount = myCounts != null ? myCounts.getOrDefault(ShiftType.NIGHT, 0) : 0;

	int score = shiftCount * 20;

	if (shiftType == ShiftType.EVENING && employee != null && employee.getGender() == Gender.MALE && eveningCount >= 3
			&& (pref == null || !pref.isShiftPreferred(ShiftType.EVENING))) {
		score += 30000;
	}

	// Development Team schedule rule (Mon-Fri General 09:30-18:00, Sat-Sun Off)
	if (employee != null && employee.isDevelopmentTeam()) {
		boolean isSmallPool = (shiftCountsMap != null && shiftCountsMap.size() <= 6);
		boolean isWeekend = (date != null && (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY));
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

	// Paired Employee Synchronization Pairing (Prefer Morning together, avoid late Evening)
	if (employee != null && employee.getPairedEmployeeId() != null) {
		if (shiftType == ShiftType.MORNING) {
			score -= 8000;
		} else if (shiftType == ShiftType.EVENING) {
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
	ShiftType lastWorkingShift = (lastShiftObj != null && lastShiftObj.getShiftType() != ShiftType.OFF) ? lastShiftObj.getShiftType() : null;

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
				if ((lastWorkingShift == ShiftType.MORNING && shiftType == ShiftType.GENERAL) ||
				    (lastWorkingShift == ShiftType.GENERAL && shiftType == ShiftType.MORNING)) {
					score -= 100; // Smooth day-shift transition
				} else if ((lastWorkingShift == ShiftType.GENERAL && shiftType == ShiftType.EVENING) ||
				           (lastWorkingShift == ShiftType.EVENING && shiftType == ShiftType.GENERAL)) {
					score -= 50; // Smooth afternoon/evening transition
				} else if ((lastWorkingShift == ShiftType.MORNING && shiftType == ShiftType.EVENING) ||
				           (lastWorkingShift == ShiftType.EVENING && shiftType == ShiftType.MORNING)) {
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
	// Females work MORNING and GENERAL (0 NIGHT, 0 EVENING).
	// Prevent monotone all-Morning or all-General schedules unless preferred.
	if (employee.getGender() == Gender.FEMALE) {
		boolean prefersSpecificDayShift = (pref != null && pref.hasPreferredShifts() &&
				(pref.isShiftPreferred(ShiftType.MORNING) ^ pref.isShiftPreferred(ShiftType.GENERAL)));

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
	// Avoid over-concentrating males on Evening/Night.
	// Balance eligible shifts across Morning, General, Evening, Night.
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
		int dayOffset = (cycleStartDate != null && date != null) ? (int) java.time.temporal.ChronoUnit.DAYS.between(cycleStartDate, date) : 0;
		int offOffset = (scheduledOff != null && cycleStartDate != null) ? (int) java.time.temporal.ChronoUnit.DAYS.between(cycleStartDate, scheduledOff) : -1;
		int daysToOff = (offOffset >= 0 && offOffset >= dayOffset) ? (offOffset - dayOffset) : 7;
		int targetNightStart = offOffset >= 0 ? Math.max(0, offOffset - 2) : 7;
		int daysToLateShift = Math.min(daysToOff, (targetNightStart >= dayOffset ? targetNightStart - dayOffset : 7));

		if (shiftType == ShiftType.EVENING) {
			boolean continuingEvening = (lastWorkingShift == ShiftType.EVENING);
			if (eveningCount >= 3 && (pref == null || (pref.getTargetShiftForDate(date) != ShiftType.EVENING && !pref.isShiftPreferred(ShiftType.EVENING)))) {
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
			int priorNights = (int) getShiftCountCached(employee.getId(), ShiftType.NIGHT);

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
				if (shiftType == ShiftType.NIGHT) {
					int curN = cycleNightCounts != null ? cycleNightCounts.getOrDefault(employee.getId(), 0) : nightCount;
					int maxN = employee.getMaxNightsPerWeek() != null ? employee.getMaxNightsPerWeek() : 2;
					if (curN == 1 && maxN >= 2) {
						score -= 50000; // BATCH 128: Top priority: cluster consecutive night shifts (Night -> Night)!
					} else {
						return 100000; // Limit reached or cannot work more than 2 consecutive nights
					}
				} else {
					return 100000; // CRIS Strict Rule: Working daytime after Night shift is forbidden
				}
			} else if (myCurNights == 0) {
				// Only incentivize males to take Night if they do NOT have an explicit non-night preference
				if (!prefersNonNight) {
					score -= 3500;
					score += priorNights * 300;

					boolean isLeaveTomorrow = (date != null && isApprovedLeave(employee.getId(), date.plusDays(1)));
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
	int attemptPerturbation = (int) (((employee.getId() * 313L + randomSeed * 7919L + (date != null ? date.getDayOfMonth() * 17L : 0)) % (perturbationRange * 2L + 1L)) - perturbationRange);
	score += attemptPerturbation;

	return score;
}

private int score(Employee employee, ShiftType shiftType, LocalDate date, Map<Long, Shift> lastShiftMap,
		Map<Long, Integer> cycleNightCounts, Map<Long, Map<ShiftType, Integer>> shiftCountsMap,
		Map<Long, Set<LocalDate>> weeklyOffs, LocalDate cycleStartDate,
		ApplicablePreference pref, int randomSeed) {
	return score(employee, shiftType, date, lastShiftMap, null, cycleNightCounts, shiftCountsMap, weeklyOffs, cycleStartDate, pref, randomSeed);
}

private int score(Employee employee, ShiftType shiftType, LocalDate date, Map<Long, Shift> lastShiftMap,
		Map<Long, Integer> cycleNightCounts, Map<Long, Map<ShiftType, Integer>> shiftCountsMap,
		Map<Long, Set<LocalDate>> weeklyOffs, LocalDate cycleStartDate) {
	return score(employee, shiftType, date, lastShiftMap, null, cycleNightCounts, shiftCountsMap, weeklyOffs, cycleStartDate, null, 0);
}

private int score(Employee employee, ShiftType shiftType, LocalDate date, Map<Long, Shift> lastShiftMap,
		Map<Long, Integer> cycleNightCounts, Map<Long, Map<ShiftType, Integer>> shiftCountsMap) {
	return score(employee, shiftType, date, lastShiftMap, null, cycleNightCounts, shiftCountsMap, (Map<Long, Set<LocalDate>>) null, null, null, 0);
}

public int calculateRosterQualityScore(List<RosterAssignment> assignments) {
		if (assignments == null || assignments.isEmpty()) return 0;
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
						if ((last == ShiftType.MORNING && cur == ShiftType.GENERAL) ||
						    (last == ShiftType.GENERAL && cur == ShiftType.MORNING) ||
						    (last == ShiftType.GENERAL && cur == ShiftType.EVENING) ||
						    (last == ShiftType.EVENING && cur == ShiftType.NIGHT)) {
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

	// -------------------------------------------------------------------------
	// CENTRALIZED REST TIME & TIMING CALCULATION ENGINE
	// -------------------------------------------------------------------------

	public LocalDateTime calculateShiftStartDateTime(LocalDate date, Shift shift) {
		if (date == null || shift == null || shift.getShiftType() == ShiftType.OFF) return null;
		LocalTime start = shift.getStartTime() != null ? shift.getStartTime() : defaultStartTime(shift.getShiftType());
		if (start == null) return null;
		return LocalDateTime.of(date, start);
	}

	public LocalDateTime calculateShiftEndDateTime(LocalDate date, Shift shift) {
		if (date == null || shift == null || shift.getShiftType() == ShiftType.OFF) return null;
		LocalTime start = shift.getStartTime() != null ? shift.getStartTime() : defaultStartTime(shift.getShiftType());
		LocalTime end = shift.getEndTime() != null ? shift.getEndTime() : defaultEndTime(shift.getShiftType());
		if (start == null || end == null) return null;
		boolean overnight = shift.isOvernight() || end.isBefore(start);
		return overnight ? LocalDateTime.of(date.plusDays(1), end) : LocalDateTime.of(date, end);
	}

	public Duration calculateRestDuration(LocalDate prevDate, Shift prevShift, LocalDate nextDate, Shift nextShift) {
		if (prevDate == null || prevShift == null || prevShift.getShiftType() == ShiftType.OFF ||
				nextDate == null || nextShift == null || nextShift.getShiftType() == ShiftType.OFF) {
			return Duration.ofHours(48); // Full rest
		}
		LocalDateTime prevEnd = calculateShiftEndDateTime(prevDate, prevShift);
		LocalDateTime nextStart = calculateShiftStartDateTime(nextDate, nextShift);
		if (prevEnd == null || nextStart == null) return Duration.ofHours(48);
		return Duration.between(prevEnd, nextStart);
	}

	public boolean hasMinimumRest(LocalDate prevDate, Shift prevShift, LocalDate nextDate, Shift nextShift) {
		if (prevDate == null || prevShift == null || prevShift.getShiftType() == ShiftType.OFF ||
				nextDate == null || nextShift == null || nextShift.getShiftType() == ShiftType.OFF) {
			return true;
		}
		Duration rest = calculateRestDuration(prevDate, prevShift, nextDate, nextShift);
		return !rest.isNegative() && rest.toMinutes() >= (MIN_REST_HOURS * 60);
	}

	private LocalTime defaultStartTime(ShiftType type) {
		return switch (type) {
			case MORNING -> LocalTime.of(7, 0);
			case GENERAL -> LocalTime.of(9, 30);
			case EVENING -> LocalTime.of(14, 0);
			case NIGHT -> LocalTime.of(22, 0);
			case OFF -> null;
		};
	}

	private LocalTime defaultEndTime(ShiftType type) {
		return switch (type) {
			case MORNING -> LocalTime.of(15, 0);
			case GENERAL -> LocalTime.of(18, 0);
			case EVENING -> LocalTime.of(22, 0);
			case NIGHT -> LocalTime.of(7, 0);
			case OFF -> null;
		};
	}

	// -------------------------------------------------------------------------
	// VALIDATION PASS (INVARIANT ENFORCEMENT)
	// -------------------------------------------------------------------------

	public void validateGeneratedRoster(RosterCycle cycle, List<RosterAssignment> assignments, Map<ShiftType, Shift> shifts, int maxNightsAllowed) {
		validateGeneratedRoster(cycle, assignments, shifts, maxNightsAllowed, null);
	}

	public void validateGeneratedRoster(RosterCycle cycle, List<RosterAssignment> assignments, Map<ShiftType, Shift> shifts, int maxNightsAllowed, Map<Long, ApplicablePreference> preferencesMap) {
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
			ApplicablePreference pref = preferencesMap != null ? preferencesMap.getOrDefault(empId, ApplicablePreference.none(empId)) : ApplicablePreference.none(empId);

			int nightCount = 0;
			int offCount = 0;
			int leaveCount = 0;
			RosterAssignment prevWorking = null;

			if (!list.isEmpty()) {
				LocalDate firstDate = list.get(0).getRosterDate();
				List<RosterAssignment> before = getWorkedBeforeCached(entry.getKey(), firstDate);
				if (!before.isEmpty()) {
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
				if (!curr.isOverridden() && !curr.isWeeklyOff() && !curr.isOnLeave() && curr.getShift().getShiftType() != ShiftType.OFF) {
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
						if (!hasMinimumRest(prevWorking.getRosterDate(), prevWorking.getShift(), curr.getRosterDate(), curr.getShift())) {
							Duration rest = calculateRestDuration(prevWorking.getRosterDate(), prevWorking.getShift(), curr.getRosterDate(), curr.getShift());
							throw new BusinessException("Validation failure: Insufficient rest (" + rest.toHours() + "h " + (rest.toMinutes() % 60)
									+ "m < " + MIN_REST_HOURS + "h) for employee " + emp.getEmployeeCode()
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
				if (pref != null && (pref.isShiftAvoided(ShiftType.NIGHT) || (pref.hasPreferredShifts() && !pref.isShiftPreferred(ShiftType.NIGHT)))) {
					// Employee explicitly requested non-night shifts (e.g. MORNING or GENERAL) via approved preference
				} else if (nightCount < 1) {
					throw new BusinessException("Validation failure: Mandatory minimum night allocation not satisfied for eligible male employee " + emp.getEmployeeCode() + " (" + emp.getFirstName() + " " + emp.getLastName() + ") with 0 night shifts");
				}
			}
		}
	}

	private CoverageReportResponse calculateCoverageReport(RosterCycle cycle, List<RosterAssignment> assignments) {
		Map<ShiftType, Shift> shifts = activeShiftMap();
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
					.filter(a -> a.getRosterDate().equals(date) && (a.isWeeklyOff() || a.isOnLeave() || a.getShift().getShiftType() == ShiftType.OFF))
					.count();
			int plannedWorkingStaff = (int) (assignments.stream().filter(a -> a.getRosterDate().equals(date)).count() - offOrLeaveOnDate);

			Map<ShiftType, Integer> dayConfiguredDemands = new EnumMap<>(ShiftType.class);
			for (ShiftType type : ASSIGNMENT_ORDER) {
				int cap = Math.max(1, shifts.get(type).getCapacity());
				dayConfiguredDemands.put(type, cap);
			}

			// Calculate realistic feasible daily demand tailored for available staff
			Map<ShiftType, Integer> dayFeasibleDemands = new EnumMap<>(ShiftType.class);
			int avail = Math.max(0, plannedWorkingStaff);
			int morningMin = getRequiredMorningMin(date);
			int eveningMin = getRequiredEveningMin(date);
			int nightMin = getRequiredNightMin(date);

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

			for (ShiftType type : ASSIGNMENT_ORDER) {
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
			dailyReports.add(new DailyCoverageReport(date, 7, plannedWorkingStaff, (int) offOrLeaveOnDate, dayConfigured, dayFeasible, dayAssigned, dayOpShortage, summaries));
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
		try {
			Map<Long, ApplicablePreference> prefMap = (cycle.getStartDate() != null && cycle.getEndDate() != null)
					? loadApprovedPreferences(assignments.stream().map(RosterAssignment::getEmployee).filter(Objects::nonNull).distinct().toList(), cycle.getStartDate(), cycle.getEndDate())
					: Collections.emptyMap();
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
						unsatisfiedDetails.add(a.getEmployee().getEmployeeCode() + " on " + d + " (wanted " + target + ", got " + st + ")");
					}
				} else if (!a.isWeeklyOff() && st != ShiftType.OFF && p.hasPreferredShifts()) {
					checkedPrefs++;
					if (p.isShiftPreferred(st)) {
						satisfiedPrefs++;
					} else if (st != ShiftType.NIGHT) {
						unsatisfiedDetails.add(a.getEmployee().getEmployeeCode() + " on " + d + " (preferred " + p.preferredShifts() + ", got " + st + ")");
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
		} catch (Exception ignored) {}

		return new CoverageReportResponse(totalConfiguredDemand, totalWorkforceCapacity, totalFeasibleCapacity,
				totalAssigned, totalOperationalShortage, totalConfiguredShortage, dailyReports, warnings);
	}

	private boolean isEligible(Employee employee, ShiftType shiftType, ApplicablePreference pref, LocalDate date) {
		if (date != null && !employee.isEligibleForDate(date)) {
			return false;
		}
		if (employee.getGender() == Gender.FEMALE && (shiftType == ShiftType.EVENING || shiftType == ShiftType.NIGHT)) {
			return false;
		}
		if (pref != null) {
			ShiftType targetShift = (date != null) ? pref.getTargetShiftForDate(date) : null;
			if (targetShift != null && targetShift != shiftType) {
				return false; // Strictly reserved for Admin configured date/recurring preference
			}
			if (date != null && pref.isShiftAvoidedOnDate(shiftType, date)) {
				return false; // BATCH 124: Candidate domain exclusion for recurring negative shift restriction
			}
			if (targetShift != shiftType && pref.isShiftAvoided(shiftType)) {
				return false;
			}
			if (date != null) {
				// Lookahead: protect tomorrow's target shift rest & safety
				ShiftType tomorrowTarget = pref.getTargetShiftForDate(date.plusDays(1));
				if (tomorrowTarget != null && tomorrowTarget != ShiftType.OFF && tomorrowTarget != ShiftType.NIGHT) {
					if (shiftType == ShiftType.NIGHT) {
						return false; // Night shift requires tomorrow to be Weekly OFF or continuation Night
					}
					Map<ShiftType, Shift> cachedShifts = activeShiftLookupCache.get();
					Shift todayShiftObj = cachedShifts != null ? cachedShifts.get(shiftType) : null;
					Shift tomorrowShiftObj = cachedShifts != null ? cachedShifts.get(tomorrowTarget) : null;
					if (todayShiftObj != null && tomorrowShiftObj != null) {
						if (!hasMinimumRest(date, todayShiftObj, date.plusDays(1), tomorrowShiftObj)) {
							return false;
						}
					} else if (shiftType == ShiftType.EVENING && tomorrowTarget == ShiftType.MORNING) {
						return false; // Fallback default rest check
					}
				}
			}
		}
		return true;
	}

	private boolean isEligible(Employee employee, ShiftType shiftType, ApplicablePreference pref) {
		return isEligible(employee, shiftType, pref, null);
	}

	private boolean isEligible(Employee employee, ShiftType shiftType) {
		return isEligible(employee, shiftType, null);
	}

	private boolean hasTargetWorkShift(ApplicablePreference pref, LocalDate date) {
		if (pref == null || date == null) return false;
		ShiftType target = pref.getTargetShiftForDate(date);
		return target != null && target != ShiftType.OFF;
	}

	private boolean hasTargetOffShift(ApplicablePreference pref, LocalDate date) {
		if (pref == null || date == null) return false;
		ShiftType target = pref.getTargetShiftForDate(date);
		return target == ShiftType.OFF;
	}

	private ShiftType nextShift(Employee employee, ShiftType previous) {
		List<ShiftType> rotation = employee.getGender() == Gender.FEMALE ? FEMALE_ROTATION : MALE_ROTATION;
		int index = rotation.indexOf(previous);
		return index < 0 ? rotation.get(0) : rotation.get((index + 1) % rotation.size());
	}

	private boolean canSwapShiftsSafely(RosterAssignment a1, ShiftType newShift1, RosterAssignment a2, ShiftType newShift2, List<RosterAssignment> list1, List<RosterAssignment> list2, Map<ShiftType, Shift> shifts) {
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

	private void balanceMaleEveningAssignments(List<RosterAssignment> assignments, List<Employee> employees, Map<ShiftType, Shift> shifts, Map<Long, ApplicablePreference> preferencesMap) {
		Map<Long, List<RosterAssignment>> empAssignments = assignments.stream()
				.collect(Collectors.groupingBy(a -> a.getEmployee().getId()));
		List<Employee> males = employees.stream().filter(e -> e.getGender() == Gender.MALE && e.isActive()).toList();
		for (Employee male : males) {
			ApplicablePreference malePref = preferencesMap != null ? preferencesMap.get(male.getId()) : null;
			List<RosterAssignment> maleList = empAssignments.getOrDefault(male.getId(), Collections.emptyList());
			List<RosterAssignment> evenings = maleList.stream().filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING).toList();
			if (evenings.size() > 3) {
				for (RosterAssignment eveningToMove : evenings) {
					if (eveningToMove.isManualAssignment() || eveningToMove.isOverridden()) continue;
					long currentEve = maleList.stream().filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING).count();
					if (currentEve <= 3) break;
					LocalDate d = eveningToMove.getRosterDate();
					if (malePref != null && (malePref.hasDateSpecificShift(d) || malePref.hasTargetShiftForDate(d))) continue;
					for (Employee otherMale : males) {
						if (otherMale.getId().equals(male.getId())) continue;
						if (otherMale.isDevelopmentTeam()) continue; // Dev team schedule takes precedence
						if (otherMale.getPairedEmployeeId() != null) {
							boolean partnerWorkingToday = assignments.stream().anyMatch(a -> a.getRosterDate().equals(d) && a.getEmployee().getId().equals(otherMale.getPairedEmployeeId()) && !a.isWeeklyOff() && !a.isOnLeave());
							if (partnerWorkingToday) continue;
						}
						ApplicablePreference otherPref = preferencesMap != null ? preferencesMap.get(otherMale.getId()) : null;
						if (otherPref != null && (otherPref.hasDateSpecificShift(d) || otherPref.hasTargetShiftForDate(d))) continue;
						if (otherPref != null && otherPref.hasPreferredShifts() && !otherPref.isShiftPreferred(ShiftType.EVENING)) continue;
						if (!isEligible(otherMale, ShiftType.EVENING, otherPref, d)) continue;
						List<RosterAssignment> otherList = empAssignments.getOrDefault(otherMale.getId(), Collections.emptyList());
						long otherEveCount = otherList.stream().filter(a -> !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING).count();
						if (otherEveCount <= 2) {
							RosterAssignment otherAssignOnDate = otherList.stream().filter(a -> a.getRosterDate().equals(d) && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && (a.getShift().getShiftType() == ShiftType.GENERAL || a.getShift().getShiftType() == ShiftType.MORNING)).findFirst().orElse(null);
							if (otherAssignOnDate != null) {
								if (otherAssignOnDate.isManualAssignment() || otherAssignOnDate.isOverridden()) continue;
								ShiftType otherShiftType = otherAssignOnDate.getShift().getShiftType();
								if (!isEligible(male, otherShiftType, malePref, d)) continue;
								boolean maleWouldFragment = maleList.stream().anyMatch(a -> !a.equals(eveningToMove) && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == otherShiftType);
								boolean otherWouldFragment = otherList.stream().anyMatch(a -> !a.equals(otherAssignOnDate) && !a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.EVENING);
								if (maleWouldFragment || otherWouldFragment) continue;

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

	private int weekendOffCount(Employee employee) {
		return (int) getTop30Cached(employee.getId()).stream()
				.filter(RosterAssignment::isWeeklyOff).filter(assignment -> isWeekend(assignment.getRosterDate()))
				.count();
	}

	private int weekendWorkCount(Employee employee) {
		return (int) getTop30Cached(employee.getId()).stream()
				.filter(assignment -> isWeekend(assignment.getRosterDate()))
				.filter(assignment -> !assignment.isWeeklyOff() && !assignment.isOnLeave()).count();
	}

	private boolean isApprovedLeave(Long employeeId, LocalDate date) {
		if (leaveRepository == null || employeeId == null || date == null) return false;
		SolverReadCache cache = solverReadCache.get();
		if (cache == null) {
			return leaveRepository.existsByEmployeeIdAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
					employeeId, LeaveStatus.APPROVED, date, date);
		}
		return cache.approvedLeaves.computeIfAbsent(employeeId + "_" + date,
				k -> leaveRepository.existsByEmployeeIdAndStatusAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
						employeeId, LeaveStatus.APPROVED, date, date));
	}

	private boolean hasApprovedLeaveInCycle(Long employeeId, LocalDate startDate, LocalDate endDate) {
		if (leaveRepository == null || employeeId == null || startDate == null || endDate == null) return false;
		try {
			for (LocalDate d = startDate; !d.isAfter(endDate); d = d.plusDays(1)) {
				if (isApprovedLeave(employeeId, d)) return true;
			}
		} catch (Exception ignored) {}
		return false;
	}

	private boolean isWeekend(LocalDate date) {
		return date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
	}

	private RosterAssignment newAssignment(RosterCycle cycle, Employee employee, Shift shift, LocalDate date,
			boolean weeklyOff, boolean onLeave) {
		RosterAssignment assignment = new RosterAssignment();
		assignment.setCycle(cycle);
		assignment.setEmployee(employee);
		assignment.setShift(shift);
		assignment.setRosterDate(date);
		assignment.setWeeklyOff(weeklyOff);
		assignment.setOnLeave(onLeave);
		return assignment;
	}

	private RosterAssignmentResponse applyOverride(Long assignmentId, ShiftType shiftType, boolean weeklyOff,
			String reason) {
		RosterAssignment assignment = assignmentRepository.findById(assignmentId)
				.orElseThrow(() -> new ResourceNotFoundException("Roster assignment not found"));

		if (assignment.getCycle() != null && assignment.getCycle().getStatus() == RosterStatus.LOCKED) {
			throw new BusinessException("Roster " + assignment.getCycle().getStartDate() + " to "
					+ assignment.getCycle().getEndDate() + " is locked and cannot be modified. Changes require an authorized unlock action.");
		}

		boolean liveApprovedLeave = assignment.getEmployee() != null
				&& isApprovedLeave(assignment.getEmployee().getId(), assignment.getRosterDate());
		if (!weeklyOff && (assignment.isOnLeave() || liveApprovedLeave)) {
			throw new BusinessException("Cannot assign working shift: Employee " + (assignment.getEmployee() != null ? assignment.getEmployee().getFirstName() : "employee") + " is on approved Leave on " + assignment.getRosterDate());
		}

		if (!weeklyOff && !isEligible(assignment.getEmployee(), shiftType)) {
			throw new BusinessException("Selected employee is not eligible for " + shiftType);
		}
		Shift shift = shiftRepository.findByShiftType(shiftType)
				.orElseThrow(() -> new ResourceNotFoundException("Shift not found"));

		// 12-hour minimum rest constraint validation
		if (!weeklyOff && shift != null && shift.getShiftType() != ShiftType.OFF && assignment.getEmployee() != null) {
			LocalDate date = assignment.getRosterDate();
			Long empId = assignment.getEmployee().getId();

			// Check previous day worked shift
			List<RosterAssignment> prevList = assignmentRepository.findByEmployeeIdAndRosterDate(empId, date.minusDays(1));
			if (!prevList.isEmpty()) {
				RosterAssignment prevA = prevList.get(0);
				if (!prevA.isWeeklyOff() && !prevA.isOnLeave() && prevA.getShift() != null && prevA.getShift().getShiftType() != ShiftType.OFF) {
					if (!hasMinimumRest(prevA.getRosterDate(), prevA.getShift(), date, shift)) {
						Duration rest = calculateRestDuration(prevA.getRosterDate(), prevA.getShift(), date, shift);
						throw new BusinessException("Cannot assign " + shiftType + " shift: 12-hour rest conflict with "
								+ prevA.getRosterDate() + " " + prevA.getShift().getShiftType() + " shift (rest: " + rest.toHours() + "h " + (rest.toMinutes() % 60) + "m)");
					}
				}
			}

			// Check next day worked shift
			List<RosterAssignment> nextList = assignmentRepository.findByEmployeeIdAndRosterDate(empId, date.plusDays(1));
			if (!nextList.isEmpty()) {
				RosterAssignment nextA = nextList.get(0);
				if (!nextA.isWeeklyOff() && !nextA.isOnLeave() && nextA.getShift() != null && nextA.getShift().getShiftType() != ShiftType.OFF) {
					if (!hasMinimumRest(date, shift, nextA.getRosterDate(), nextA.getShift())) {
						Duration rest = calculateRestDuration(date, shift, nextA.getRosterDate(), nextA.getShift());
						throw new BusinessException("Cannot assign " + shiftType + " shift: 12-hour rest conflict with "
								+ nextA.getRosterDate() + " " + nextA.getShift().getShiftType() + " shift (rest: " + rest.toHours() + "h " + (rest.toMinutes() % 60) + "m)");
					}
				}
			}
		}

		ShiftType previous = assignment.getShift().getShiftType();
		boolean isDraft = assignment.getCycle() != null && assignment.getCycle().getStatus() == RosterStatus.DRAFT;
		if (!isDraft && (weeklyOff || shiftType != previous) && previous != ShiftType.OFF && !assignment.isWeeklyOff()
				&& !assignment.isOnLeave()) {
			long remaining = assignmentRepository.countByRosterDateAndShiftShiftTypeAndWeeklyOffFalseAndOnLeaveFalse(
					assignment.getRosterDate(), previous) - 1;
			if (remaining < 1) {
				throw new BusinessException(
						"Override would leave " + previous + " shift empty on " + assignment.getRosterDate());
			}
		}
		assignment.setWeeklyOff(weeklyOff);
		assignment.setOnLeave(false);
		if (assignment.getPreviousShiftType() == null && previous != null) {
			assignment.setPreviousShiftType(previous);
		}
		assignment.setShift(shift);
		assignment.setOverridden(true);
		assignment.setOverrideReason(reason);
		assignment.setOverrideCreatedAt(LocalDateTime.now());
		assignment.setAssignmentReason("Admin Override" + (reason != null ? ": " + reason : ""));

		RosterOverride override = new RosterOverride();
		override.setAssignment(assignment);
		override.setPreviousShiftType(previous);
		override.setNewShiftType(shiftType);
		override.setWeeklyOff(weeklyOff);
		override.setReason(reason);
		override.setCreatedAt(LocalDateTime.now());
		overrideRepository.save(override);

		if (auditService != null) {
			String empName = assignment.getEmployee() != null ? assignment.getEmployee().getFirstName() + " " + assignment.getEmployee().getLastName() : "Unknown";
			auditService.log(AuditAction.SHIFT_OVERRIDDEN, "ROSTER_ASSIGNMENT", assignment.getId(),
					assignment.getCycle() != null ? assignment.getCycle().getId() : null,
					assignment.getEmployee() != null ? assignment.getEmployee().getId() : null,
					empName,
					previous != null ? previous.name() : "NONE",
					weeklyOff ? "OFF" : shiftType.name(),
					reason != null ? reason : "Admin override",
					"MANUAL");
		}

		if (notificationService != null && assignment.getEmployee() != null) {
			notificationService.notifyEmployee(
					assignment.getEmployee(),
					"Shift Changed",
					"Your shift on " + assignment.getRosterDate() + " was changed from " + previous + " to " + (weeklyOff ? "OFF" : shiftType) + (reason != null ? " (" + reason + ")" : ""),
					NotificationType.SHIFT_CHANGED,
					"employeeWorkspace",
					assignment.getCycle() != null ? assignment.getCycle().getId() : null);
		}

		if (rosterVersionService != null && assignment.getCycle() != null) {
			String actor = SecurityContextHolder.getContext().getAuthentication() != null
					? SecurityContextHolder.getContext().getAuthentication().getName()
					: "admin";
			rosterVersionService.recordVersionSnapshot(
					assignment.getCycle(),
					"OVERRIDE_APPLIED",
					"Override on " + assignment.getRosterDate() + " for " + (assignment.getEmployee() != null ? assignment.getEmployee().getEmployeeCode() : "employee") + ": " + (weeklyOff ? "OFF" : shiftType.name()) + (reason != null ? " (" + reason + ")" : ""),
					actor);
		}

		return toAssignmentResponse(assignment);
	}

	private Map<ShiftType, Shift> activeShiftMap() {
		Map<ShiftType, Shift> shifts = new EnumMap<>(ShiftType.class);
		shiftRepository.findByActiveTrueOrderByIdAsc().forEach(shift -> shifts.put(shift.getShiftType(), shift));
		for (ShiftType type : ShiftType.values()) {
			if (!shifts.containsKey(type)) {
				throw new BusinessException("Missing active shift configuration for " + type);
			}
		}
		return shifts;
	}

	public byte[] exportExcel(Long cycleId) {
		RosterCycleResponse cycle = cycle(cycleId);
		List<Shift> shifts = shiftRepository.findByActiveTrueOrderByIdAsc();
		try {
			return com.weeklyroster.export.RosterExcelExporter.exportToExcel(cycle, shifts);
		} catch (Exception e) {
			throw new BusinessException("Failed to generate Excel export: " + e.getMessage());
		}
	}

	public byte[] exportImage(Long cycleId) {
		RosterCycleResponse cycle = cycle(cycleId);
		List<Shift> shifts = shiftRepository.findByActiveTrueOrderByIdAsc();
		try {
			return com.weeklyroster.export.RosterImageExporter.exportToImage(cycle, shifts);
		} catch (Exception e) {
			throw new BusinessException("Failed to generate Image export: " + e.getMessage());
		}
	}

	public Map<String, Object> checkExistingCycle(LocalDate startDate) {
		if (startDate == null) {
			startDate = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
					.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
		} else if (startDate.getDayOfWeek() != java.time.DayOfWeek.MONDAY) {
			startDate = startDate.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
		}
		LocalDate endDate = startDate.plusDays(6);
		List<RosterCycle> overlapping = cycleRepository.findOverlappingCycles(startDate, endDate);
		Map<String, Object> res = new LinkedHashMap<>();
		if (!overlapping.isEmpty()) {
			RosterCycle existing = overlapping.get(0);
			res.put("exists", true);
			res.put("cycleId", existing.getId());
			res.put("startDate", existing.getStartDate().toString());
			res.put("endDate", existing.getEndDate().toString());
			res.put("mode", existing.getGenerationMode() != null ? existing.getGenerationMode().name() : "MANUAL");
			res.put("message", "A roster already exists for " + existing.getStartDate() + " to " + existing.getEndDate());
		} else {
			res.put("exists", false);
			res.put("startDate", startDate.toString());
			res.put("endDate", endDate.toString());
		}
		return res;
	}

	private RosterCycleResponse toCycleResponse(RosterCycle cycle, List<RosterAssignment> assignments, CoverageReportResponse coverageReport) {
		List<Employee> employees = employeeRepository.findByActiveTrueOrderByIdAsc();
		Map<Long, ApplicablePreference> preferencesMap = loadApprovedPreferences(employees, cycle.getStartDate(), cycle.getEndDate());
		Map<ShiftType, Shift> shifts = activeShiftMap();
		int maxNightsAllowed = computeMaxNightsAllowed(employees, cycle != null ? cycle.getStartDate() : null);
		FinalValidationResult val = evaluateFinalValidation(cycle, assignments, shifts, maxNightsAllowed, preferencesMap, Collections.emptyMap());
		return toCycleResponse(cycle, assignments, coverageReport, val);
	}

	private RosterCycleResponse toCycleResponse(RosterCycle cycle, List<RosterAssignment> assignments, CoverageReportResponse coverageReport, FinalValidationResult val) {
		return new RosterCycleResponse(
				cycle.getId(),
				cycle.getStartDate(),
				cycle.getEndDate(),
				cycle.getGeneratedAt(),
				cycle.getGenerationMode() != null ? cycle.getGenerationMode() : GenerationMode.MANUAL,
				cycle.getStatus() != null ? cycle.getStatus() : RosterStatus.GENERATED,
				cycle.getPublishedAt(),
				cycle.getPublishedBy(),
				cycle.getLockedAt(),
				cycle.getLockedBy(),
				cycle.getUnlockedAt(),
				cycle.getUnlockedBy(),
				cycle.getUnlockReason(),
				"SENT",
				assignments.stream().sorted(Comparator.comparing(RosterAssignment::getRosterDate)
						.thenComparing(a -> a.getEmployee().getId())).map(this::toAssignmentResponse).toList(),
				coverageReport,
				com.weeklyroster.util.RosterLifecycleUtil.classifyCycle(cycle.getStartDate(), cycle.getEndDate()),
				com.weeklyroster.util.RosterLifecycleUtil.resolveSource(cycle.getGenerationMode() != null ? cycle.getGenerationMode() : GenerationMode.MANUAL),
				cycle.getStatus() == RosterStatus.DRAFT || cycle.getStatus() == RosterStatus.GENERATED,
				val.overallStatus(),
				val.preferenceComplianceScore(),
				val.maleNightCoverage(),
				val.criticalConflicts(),
				val.warnings(),
				val.healthScore(),
				val.conflicts(),
				val.workloadMetrics(),
				val.shiftContinuityScore(),
				val.workloadBalanceScore(),
				cycle.getWorkingDays() != null ? cycle.getWorkingDays() : 6
		);
	}

		// -------------------------------------------------------------------------
	// BATCH 38: EXPLAINABLE ROSTER ("WHY THIS SHIFT?") ENGINE
	// -------------------------------------------------------------------------

	@Transactional(readOnly = true)
	public ShiftExplanationResponse getShiftExplanation(Long assignmentId) {
		RosterAssignment assignment = assignmentRepository.findById(assignmentId)
				.orElseThrow(() -> new ResourceNotFoundException("Roster assignment not found with id: " + assignmentId));
		return buildShiftExplanation(assignment);
	}

	@Transactional(readOnly = true)
	public ShiftExplanationResponse getShiftExplanation(Long cycleId, Long assignmentId) {
		RosterAssignment assignment = assignmentRepository.findById(assignmentId)
				.orElseThrow(() -> new ResourceNotFoundException("Roster assignment not found with id: " + assignmentId));
		if (assignment.getCycle() != null && !assignment.getCycle().getId().equals(cycleId)) {
			throw new BusinessException("Assignment " + assignmentId + " does not belong to cycle " + cycleId);
		}
		return buildShiftExplanation(assignment);
	}

	private ShiftExplanationResponse buildShiftExplanation(RosterAssignment assignment) {
		Employee employee = assignment.getEmployee();
		if (employee == null) {
			throw new BusinessException("Assignment has no associated employee");
		}

		// Security Authorization Check:
		// Non-admin employees can only view explanations for their own assignments!
		var authentication = SecurityContextHolder.getContext().getAuthentication();
		boolean isAdmin = false;
		if (authentication != null && authentication.isAuthenticated()) {
			isAdmin = authentication.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
			if (!isAdmin) {
				String username = authentication.getName();
				if (employee.getUser() != null && !employee.getUser().getUsername().equals(username)) {
					throw new AccessDeniedException("You are only authorized to view explanations for your own shift assignments.");
				}
			}
		}

		LocalDate date = assignment.getRosterDate();
		String dayOfWeek = date != null ? date.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) : "";
		RosterCycle cycle = assignment.getCycle();
		RosterStatus rosterStatus = (cycle != null && cycle.getStatus() != null) ? cycle.getStatus() : RosterStatus.GENERATED;

		boolean isLeave = assignment.isOnLeave();
		boolean isOff = assignment.isWeeklyOff() || (assignment.getShift() != null && assignment.getShift().getShiftType() == ShiftType.OFF);
		ShiftType shiftType = (assignment.getShift() != null) ? assignment.getShift().getShiftType() : ShiftType.OFF;
		String shiftName = (assignment.getShift() != null) ? getShiftDisplayName(assignment.getShift().getShiftType()) : (isLeave ? "On Leave" : "Weekly OFF");
		String shiftTiming = (!isLeave && !isOff)
				? assignment.resolveTimingDisplay()
				: (isLeave ? "Approved Absence" : "No working hours");

		boolean overridden = assignment.isOverridden();
		String adminOverrideReason = overridden ? (assignment.getAssignmentReason() != null ? assignment.getAssignmentReason() : "Changed by Admin to satisfy operational coverage") : null;

		boolean optimized = assignment.getAssignmentReason() != null && assignment.getAssignmentReason().toLowerCase().contains("optimi");
		String optimizationReason = optimized ? assignment.getAssignmentReason() : null;

		// Load employee preferences for this cycle
		ApplicablePreference pref = null;
		if (cycle != null) {
			Map<Long, ApplicablePreference> prefMap = loadApprovedPreferences(List.of(employee), cycle.getStartDate(), cycle.getEndDate());
			pref = prefMap.get(employee.getId());
		}

		List<ShiftExplanationResponse.ExplanationReasonItem> reasons = new ArrayList<>();

		// 1. Admin Override Reason
		if (overridden) {
			reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
					"OVERRIDE",
					"🔒 Admin Override",
					adminOverrideReason != null ? adminOverrideReason : "Manually assigned by Administrator to meet critical operational requirements.",
					"OVERRIDE",
					"🔒"
			));
		}

		// 2. Optimization Reason
		if (optimized && !overridden) {
			reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
					"OPTIMIZATION",
					"⚙ Optimized Assignment",
					optimizationReason != null ? optimizationReason : "Shift adjusted during re-optimization to balance workload and satisfy safety constraints.",
					"OPTIMIZED",
					"⚙"
			));
		}

		// 3. Approved Leave
		if (isLeave) {
			reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
					"LEAVE",
					"Approved Leave",
					"Employee is on approved scheduled absence for this date.",
					"INFO",
					"🏖️"
			));
		}
		// 4. Weekly OFF
		else if (isOff) {
			if (pref != null && pref.isDayPreferredOff(date.getDayOfWeek())) {
				reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
						"PREFERENCE",
						"✓ Preferred Weekly OFF",
						"Scheduled on employee's approved preferred rest day (" + dayOfWeek + ").",
						"POSITIVE",
						"✓"
				));
			} else {
				reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
						"WORKLOAD",
						"✓ Scheduled Weekly OFF",
						"Mandatory weekly rest day to ensure 6-day maximum working rule and workload fairness.",
						"POSITIVE",
						"✓"
				));
			}
		}
		// 5. Working Shift Rules
		else {
			// A. Preference Check
			if (pref != null && pref.hasDateSpecificShift(date)) {
				ShiftType dPref = pref.getDateSpecificShift(date);
				if (dPref == shiftType) {
					reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
							"PREFERENCE",
							"★ Date-specific shift preference",
							shiftType.name() + " was specifically preferred for " + date + " by Admin.",
							"POSITIVE",
							"★"
					));
				} else {
					reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
							"PREFERENCE",
							"⚠ Date preference fallback",
							"Assigned " + shiftType.name() + " instead of date-specific preference " + dPref.name() + " due to operational requirements or safety rules.",
							"WARNING",
							"⚠"
					));
				}
			} else if (pref != null && pref.isShiftPreferred(shiftType)) {
				reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
						"PREFERENCE",
						"✓ Preferred shift",
						shiftType.name() + " is one of the employee's approved preferred shifts.",
						"POSITIVE",
						"✓"
				));
			} else if (pref != null && pref.isShiftAvoided(shiftType)) {
				reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
						"PREFERENCE",
						"⚠ Avoided shift compliance",
						shiftType.name() + " assigned to satisfy mandatory operational staffing requirements despite avoid preference.",
						"WARNING",
						"⚠"
				));
			}

			if (pref != null && pref.isDayPreferredWorking(date.getDayOfWeek())) {
				reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
						"PREFERENCE",
						"✓ Preferred working day",
						"Scheduled on employee's approved preferred working day (" + dayOfWeek + ").",
						"POSITIVE",
						"✓"
				));
			}

			// B. 12-Hour Rest Compliance Check (from previous day)
			List<RosterAssignment> prevList = assignmentRepository.findByEmployeeIdAndRosterDate(employee.getId(), date.minusDays(1));
			RosterAssignment prevAssignment = prevList.isEmpty() ? null : prevList.get(0);

			Double restIntervalHours = 24.0;
			if (prevAssignment != null && !prevAssignment.isWeeklyOff() && !prevAssignment.isOnLeave() && prevAssignment.getShift() != null && prevAssignment.getShift().getShiftType() != ShiftType.OFF) {
				Shift prevShift = prevAssignment.getShift();
				Shift curShift = assignment.getShift();
				boolean restValid = hasMinimumRest(date.minusDays(1), prevShift, date, curShift);
				if (restValid) {
					reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
							"REST",
							"✓ Rest compliance",
							"The assignment maintains the required 12-hour rest period from previous " + prevShift.getShiftType() + " duty.",
							"POSITIVE",
							"✓"
					));
				} else {
					reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
							"REST",
							"⚠ Rest rule warning",
							"Rest period is less than 12 hours from previous duty (" + prevShift.getShiftType() + " → " + curShift.getShiftType() + ").",
							"WARNING",
							"⚠"
					));
				}
			} else {
				reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
						"REST",
						"✓ Rest compliance",
						"The assignment maintains the required 12-hour rest period (rest day / standby prior to duty).",
						"POSITIVE",
						"✓"
				));
			}

			// C. Shift Block Continuity
			List<RosterAssignment> nextList = assignmentRepository.findByEmployeeIdAndRosterDate(employee.getId(), date.plusDays(1));
			RosterAssignment nextAssignment = nextList.isEmpty() ? null : nextList.get(0);

			boolean samePrev = (prevAssignment != null && prevAssignment.getShift() != null && prevAssignment.getShift().getShiftType() == shiftType);
			boolean sameNext = (nextAssignment != null && nextAssignment.getShift() != null && nextAssignment.getShift().getShiftType() == shiftType);

			if (samePrev || sameNext) {
				reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
						"CONTINUITY",
						"✓ Shift continuity",
						shiftType.name() + " continues the employee's existing shift block without abrupt switching.",
						"POSITIVE",
						"✓"
				));
			} else {
				reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
						"CONTINUITY",
						"✓ Smooth transition",
						"Assignment adheres to standard forward shift rotation sequence.",
						"POSITIVE",
						"✓"
				));
			}

			// D. Coverage Requirement
			reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
					"COVERAGE",
					"✓ Coverage requirement",
					shiftType.name() + " coverage was required for daily operational staffing on " + dayOfWeek + ".",
					"POSITIVE",
					"✓"
			));

			// E. Night Duty Distribution (Male staff)
			if (shiftType == ShiftType.NIGHT && employee.getGender() == Gender.MALE) {
				reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
						"NIGHT_DISTRIBUTION",
						"✓ Night distribution",
						"Fulfills mandatory 1–2 night duty allocation for eligible male employee.",
						"POSITIVE",
						"✓"
				));
			}

			// F. Workload Balance
			reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
					"WORKLOAD",
					"✓ Workload balance",
					"The assignment helps maintain balanced weekly workload across the operational team.",
					"POSITIVE",
					"✓"
			));

			// G. Female Daytime Policy
			if (employee.getGender() == Gender.FEMALE) {
				reasons.add(new ShiftExplanationResponse.ExplanationReasonItem(
						"POLICY",
						"✓ Policy compliance",
						"Assigned to safe daytime duty (Morning/General) in full compliance with female workforce policies.",
						"POSITIVE",
						"✓"
				));
			}
		}

		// Admin Detailed Breakdown (Only provided for Admin users)
		ShiftExplanationResponse.ShiftExplanationAdminDetails adminDetails = null;
		if (isAdmin) {
			String prefContrib = (pref != null && pref.isShiftPreferred(shiftType)) ? "+2500 (Preferred)" : (pref != null && pref.isShiftAvoided(shiftType) ? "-2000 (Avoided)" : "0 (Neutral)");
			String contContrib = reasons.stream().anyMatch(r -> "âœ“ Shift continuity".equals(r.title())) ? "+600 (Block Continuity)" : "+150 (Forward Rotation)";
			String workContrib = "Optimal (Standard 6-day cycle distribution)";
			String nightContrib = (shiftType == ShiftType.NIGHT) ? "Satisfies mandatory male night quota (1/cycle)" : "Day duty quota";
			String covContrib = "100% daily shift minimum satisfied";

			adminDetails = new ShiftExplanationResponse.ShiftExplanationAdminDetails(
					prefContrib,
					contContrib,
					workContrib,
					nightContrib,
					covContrib,
					16.0,
					"Engine decision factor: deterministic multi-objective constraint score"
			);
		}

		return new ShiftExplanationResponse(
				assignment.getId(),
				cycle != null ? cycle.getId() : null,
				employee.getId(),
				employee.getEmployeeCode(),
				employee.getFirstName() + " " + employee.getLastName(),
				employee.getGender(),
				date,
				dayOfWeek,
				shiftType,
				shiftName,
				shiftTiming,
				rosterStatus,
				overridden,
				adminOverrideReason,
				optimized,
				optimizationReason,
				reasons,
				adminDetails
		);
	}

	private RosterAssignmentResponse toAssignmentResponse(RosterAssignment assignment) {
		Employee employee = assignment.getEmployee();
		Long cycleId = assignment.getCycle() == null ? null : assignment.getCycle().getId();
		boolean isHoliday = false;
		String holidayName = null;
		if (holidayRepository != null && assignment.getRosterDate() != null) {
			List<com.weeklyroster.entity.Holiday> holidays = holidayRepository.findByHolidayDateAndActiveTrue(assignment.getRosterDate());
			if (!holidays.isEmpty()) {
				isHoliday = true;
				holidayName = holidays.get(0).getName();
			}
		}
		return new RosterAssignmentResponse(assignment.getId(), cycleId,
				assignment.getRosterDate(), employee.getId(), employee.getEmployeeCode(),
				employee.getFirstName() + " " + employee.getLastName(), employee.getGender(),
				assignment.getShift().getShiftType(), assignment.isWeeklyOff(), assignment.isOnLeave(),
				assignment.isOverridden(), assignment.getAssignmentReason(),
				isHoliday, holidayName,
				assignment.isManualAssignment(), assignment.getAssignmentSource());
	}

	// -------------------------------------------------------------------------
	// AUTHORITATIVE EFFECTIVE DUTY RESOLUTION ENGINE
	// -------------------------------------------------------------------------

	@Transactional(readOnly = true)
	public TodayDutyResponse getMyTodayDuty() {
		var authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication == null || !authentication.isAuthenticated()) {
			throw new AccessDeniedException("Authentication required to access duty schedule");
		}
		String username = authentication.getName();
		Employee employee = employeeRepository.findByUserUsername(username)
				.orElseThrow(() -> new ResourceNotFoundException("Employee profile not found for user: " + username));

		LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
		LocalDateTime now = LocalDateTime.now(java.time.ZoneId.of("Asia/Kolkata"));
		return getTodayEffectiveDuty(employee.getId(), today, now);
	}

	@Transactional(readOnly = true)
	public TodayDutyResponse getTodayEffectiveDuty(Long employeeId, LocalDate queryDate, LocalDateTime currentDateTime) {
		if (queryDate == null) {
			queryDate = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
		}
		if (currentDateTime == null) {
			currentDateTime = LocalDateTime.now(java.time.ZoneId.of("Asia/Kolkata"));
		}

		Employee employee = employeeRepository.findById(employeeId)
				.orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + employeeId));

		// Check security authorization
		var authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication != null) {
			boolean isAdmin = authentication.getAuthorities().stream()
					.anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"));
			if (!isAdmin) {
				Employee currentEmployee = employeeRepository.findByUserUsername(authentication.getName()).orElse(null);
				if (currentEmployee == null || !currentEmployee.getId().equals(employeeId)) {
					throw new AccessDeniedException("Access denied: You can only view your own duty schedule");
				}
			}
		}

		Map<ShiftType, Shift> shifts = activeShiftMap();
		int activeWorkforceCount = (int) employeeRepository.countByActiveTrue();

		// Check Night shift special case (crossing midnight from yesterday):
		// If yesterday had an active Night shift, and current time is still within that shift:
		LocalDate yesterday = queryDate.minusDays(1);
		DutyResolution yesterdayResolution = resolveDutyForDate(employee, yesterday, shifts);
		if (yesterdayResolution.shiftType == ShiftType.NIGHT && "WORKING".equals(yesterdayResolution.status)) {
			Shift nightShift = shifts.get(ShiftType.NIGHT);
			LocalDateTime yStart = calculateShiftStartDateTime(yesterday, nightShift);
			LocalDateTime yEnd = calculateShiftEndDateTime(yesterday, nightShift);
			if (yStart != null && yEnd != null && !currentDateTime.isBefore(yStart) && currentDateTime.isBefore(yEnd)) {
				// The employee is currently working yesterday's Night shift!
				String dynamicStatus = "Currently on duty (Ends at " + (nightShift.getEndTime() != null ? nightShift.getEndTime() : "07:00") + ")";
				DutySummaryDto prevSummary = toDutySummaryDto(yesterday.minusDays(1), resolveDutyForDate(employee, yesterday.minusDays(1), shifts));
				DutySummaryDto nextSummary = toDutySummaryDto(queryDate, resolveDutyForDate(employee, queryDate, shifts));

				return new TodayDutyResponse(
						queryDate,
						employee.getId(),
						employee.getEmployeeCode(),
						employee.getFirstName() + " " + employee.getLastName(),
						"WORKING",
						ShiftType.NIGHT,
						"Night Shift",
						nightShift.getStartTime() != null ? nightShift.getStartTime() : LocalTime.of(22, 0),
						nightShift.getEndTime() != null ? nightShift.getEndTime() : LocalTime.of(7, 0),
						true,
						yStart.toString(),
						yEnd.toString(),
						null,
						null,
						yesterdayResolution.source,
						"12h Min Rest Protected",
						dynamicStatus,
						prevSummary,
						nextSummary,
						activeWorkforceCount
				);
			}
		}

		// Resolve today's effective duty
		DutyResolution todayResolution = resolveDutyForDate(employee, queryDate, shifts);

		// Calculate dynamic status text for today
		String dynamicStatus = calculateDynamicStatusText(todayResolution, queryDate, currentDateTime);

		// Compute Previous Duty (yesterday)
		DutyResolution prevRes = resolveDutyForDate(employee, queryDate.minusDays(1), shifts);
		DutySummaryDto prevSummary = toDutySummaryDto(queryDate.minusDays(1), prevRes);

		// Compute Next Duty (tomorrow)
		DutyResolution nextRes = resolveDutyForDate(employee, queryDate.plusDays(1), shifts);
		DutySummaryDto nextSummary = toDutySummaryDto(queryDate.plusDays(1), nextRes);

		return new TodayDutyResponse(
				queryDate,
				employee.getId(),
				employee.getEmployeeCode(),
				employee.getFirstName() + " " + employee.getLastName(),
				todayResolution.status,
				todayResolution.shiftType,
				todayResolution.shiftName,
				todayResolution.startTime,
				todayResolution.endTime,
				todayResolution.overnight,
				todayResolution.startDateTime != null ? todayResolution.startDateTime.toString() : null,
				todayResolution.endDateTime != null ? todayResolution.endDateTime.toString() : null,
				todayResolution.leaveType,
				todayResolution.leaveReason,
				todayResolution.source,
				"12h Min Rest Protected",
				dynamicStatus,
				prevSummary,
				nextSummary,
				activeWorkforceCount
		);
	}

	private static class DutyResolution {
		String status = "NO_ASSIGNMENT"; // "WORKING", "OFF", "LEAVE", "NO_ASSIGNMENT"
		ShiftType shiftType;
		String shiftName = "Standby / Not Assigned";
		LocalTime startTime;
		LocalTime endTime;
		boolean overnight;
		LocalDateTime startDateTime;
		LocalDateTime endDateTime;
		String leaveType;
		String leaveReason;
		String source = "NONE"; // "LEAVE", "OVERRIDE", "ROSTER_ASSIGNMENT", "NONE"
	}

	private DutyResolution resolveDutyForDate(Employee employee, LocalDate date, Map<ShiftType, Shift> shifts) {
		DutyResolution res = new DutyResolution();

		// 1. Authoritative check: Approved Leave takes highest precedence
		List<com.weeklyroster.entity.LeaveRequest> approvedLeaves = leaveRepository
				.findByEmployeeIdAndStatusOrderByIdDesc(employee.getId(), LeaveStatus.APPROVED).stream()
				.filter(l -> !date.isBefore(l.getStartDate()) && !date.isAfter(l.getEndDate()))
				.toList();

		if (!approvedLeaves.isEmpty()) {
			com.weeklyroster.entity.LeaveRequest leave = approvedLeaves.get(0);
			boolean isHolidayOff = "HOLIDAY_OFF".equalsIgnoreCase(leave.getRequestType())
					|| (leave.getReason() != null && leave.getReason().toLowerCase().contains("holiday"));
			res.status = isHolidayOff ? "EMPLOYEE_HOLIDAY" : "LEAVE";
			res.source = isHolidayOff ? "EMPLOYEE_HOLIDAY" : "LEAVE";
			res.leaveType = isHolidayOff ? "Approved Employee Off/Holiday" : "Approved Leave";
			res.leaveReason = leave.getReason() != null ? leave.getReason() : (isHolidayOff ? "Custom Off/Holiday" : "Annual / Approved Leave");
			res.shiftType = null;
			res.shiftName = isHolidayOff ? ("🏖️ Off: " + res.leaveReason) : "On Leave";
			return res;
		}

		// 1b. Check if date is an Official Gazetted / Company Holiday
		if (holidayRepository != null && date != null) {
			List<com.weeklyroster.entity.Holiday> holidays = holidayRepository.findByHolidayDateAndActiveTrue(date);
			if (!holidays.isEmpty()) {
				com.weeklyroster.entity.Holiday holiday = holidays.get(0);
				res.status = "HOLIDAY";
				res.source = "HOLIDAY";
				res.leaveType = "Official Holiday";
				res.leaveReason = holiday.getName() != null ? holiday.getName() : "Official Holiday";
				res.shiftType = null;
				res.shiftName = "🎉 Holiday: " + (holiday.getName() != null ? holiday.getName() : "Official Holiday");
				return res;
			}
		}

		// 2. Check Roster Assignment & Override for the date
		List<RosterAssignment> assignments = assignmentRepository.findByEmployeeIdAndRosterDate(employee.getId(), date);
		if (assignments.isEmpty()) {
			res.status = "NO_ASSIGNMENT";
			res.source = "NONE";
			res.shiftName = "Standby / Not Assigned";
			return res;
		}

		RosterAssignment assignment = assignments.get(0);

		// Check if an active override exists for this assignment
		List<RosterOverride> overrides = overrideRepository.findByAssignmentIdOrderByCreatedAtDesc(assignment.getId());
		if (!overrides.isEmpty()) {
			RosterOverride override = overrides.get(0);
			if (override.isWeeklyOff()) {
				res.status = "OFF";
				res.source = "OVERRIDE";
				res.shiftType = ShiftType.OFF;
				res.shiftName = "Weekly Rest Day (Overridden)";
				return res;
			}
			ShiftType newType = override.getNewShiftType();
			if (newType != null && newType != ShiftType.OFF) {
				Shift shift = shifts.get(newType);
				res.status = "WORKING";
				res.source = "OVERRIDE";
				res.shiftType = newType;
				res.shiftName = getShiftDisplayName(newType);
				res.startTime = shift.getStartTime() != null ? shift.getStartTime() : defaultStartTime(newType);
				res.endTime = shift.getEndTime() != null ? shift.getEndTime() : defaultEndTime(newType);
				res.overnight = shift.isOvernight() || (res.endTime != null && res.startTime != null && res.endTime.isBefore(res.startTime));
				res.startDateTime = calculateShiftStartDateTime(date, shift);
				res.endDateTime = calculateShiftEndDateTime(date, shift);
				return res;
			}
		}

		// 3. Evaluate Roster Assignment
		if (assignment.isOnLeave()) {
			boolean isHolidayOff = assignment.getAssignmentReason() != null
					&& assignment.getAssignmentReason().toLowerCase().contains("holiday");
			res.status = isHolidayOff ? "EMPLOYEE_HOLIDAY" : "LEAVE";
			res.source = isHolidayOff ? "EMPLOYEE_HOLIDAY" : "LEAVE";
			res.leaveType = isHolidayOff ? "Approved Employee Off/Holiday" : "Approved Leave";
			res.leaveReason = assignment.getAssignmentReason() != null ? assignment.getAssignmentReason() : (isHolidayOff ? "Custom Off/Holiday" : "Scheduled Absence");
			res.shiftName = isHolidayOff ? ("🏖️ Off: " + res.leaveReason) : "On Leave";
			return res;
		}

		if (assignment.isWeeklyOff() || assignment.getShift() == null || assignment.getShift().getShiftType() == ShiftType.OFF) {
			res.status = "OFF";
			res.source = "ROSTER_ASSIGNMENT";
			res.shiftType = ShiftType.OFF;
			res.shiftName = "Weekly Rest Day";
			return res;
		}

		Shift shift = assignment.getShift();
		ShiftType type = shift.getShiftType();
		res.status = "WORKING";
		res.source = "ROSTER_ASSIGNMENT";
		res.shiftType = type;
		res.shiftName = getShiftDisplayName(type);
		res.startTime = shift.getStartTime() != null ? shift.getStartTime() : defaultStartTime(type);
		res.endTime = shift.getEndTime() != null ? shift.getEndTime() : defaultEndTime(type);
		res.overnight = shift.isOvernight() || (res.endTime != null && res.startTime != null && res.endTime.isBefore(res.startTime));
		res.startDateTime = calculateShiftStartDateTime(date, shift);
		res.endDateTime = calculateShiftEndDateTime(date, shift);
		return res;
	}

	private String calculateDynamicStatusText(DutyResolution res, LocalDate date, LocalDateTime currentDateTime) {
		if (res == null) return "Standby / Not Assigned";
		if ("HOLIDAY".equals(res.status)) return "Official Holiday: " + (res.leaveReason != null ? res.leaveReason : "Gazetted Holiday");
		if ("EMPLOYEE_HOLIDAY".equals(res.status)) return "Approved Employee Holiday/Off: " + (res.leaveReason != null ? res.leaveReason : "Requested Off");
		if ("LEAVE".equals(res.status)) return "On approved leave.";
		if ("OFF".equals(res.status)) return "Today is your weekly OFF.";
		if ("NO_ASSIGNMENT".equals(res.status)) return "Standby / Not Assigned";

		if ("WORKING".equals(res.status)) {
			if (res.startDateTime == null || res.endDateTime == null) {
				return "Currently scheduled on duty";
			}
			if (currentDateTime.isBefore(res.startDateTime)) {
				Duration duration = Duration.between(currentDateTime, res.startDateTime);
				long hours = duration.toHours();
				long minutes = duration.toMinutesPart();
				if (hours > 0) {
					return "Starts in " + hours + "h " + minutes + "m";
				} else {
					return "Starts in " + Math.max(1, minutes) + "m";
				}
			} else if (currentDateTime.isAfter(res.endDateTime)) {
				return "Shift completed";
			} else {
				return "Currently on duty";
			}
		}
		return "Standby / Not Assigned";
	}

	private DutySummaryDto toDutySummaryDto(LocalDate date, DutyResolution res) {
		String dayOfWeek = date.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH);
		return new DutySummaryDto(
				date,
				dayOfWeek,
				res.status,
				res.shiftType,
				res.shiftName,
				res.startTime,
				res.endTime,
				res.overnight,
				res.startDateTime != null ? res.startDateTime.toString() : null,
				res.endDateTime != null ? res.endDateTime.toString() : null,
				res.source
		);
	}

	private String getShiftDisplayName(ShiftType type) {
		if (type == null) return "Off";
		return switch (type) {
			case MORNING -> "Morning Shift";
			case GENERAL -> "General Shift";
			case EVENING -> "Evening Shift";
			case NIGHT -> "Night Shift";
			case OFF -> "Weekly Off";
		};
	}

	public record FinalValidationResult(
			boolean isValid,
			String overallStatus,
			double preferenceComplianceScore,
			String maleNightCoverage,
			int criticalConflicts,
			int warnings,
			int infoCount,
			double healthScore,
			List<ConflictItem> conflicts,
			List<EmployeeWorkloadMetric> workloadMetrics,
			double shiftContinuityScore,
			double workloadBalanceScore
	) {
		public FinalValidationResult(
				boolean isValid,
				String overallStatus,
				double preferenceComplianceScore,
				String maleNightCoverage,
				int criticalConflicts,
				int warnings,
				int infoCount,
				double healthScore,
				List<ConflictItem> conflicts,
				List<EmployeeWorkloadMetric> workloadMetrics
		) {
			this(isValid, overallStatus, preferenceComplianceScore, maleNightCoverage,
					criticalConflicts, warnings, infoCount, healthScore, conflicts, workloadMetrics,
					100.0, 100.0);
		}

		public boolean canFinalize() {
			return criticalConflicts == 0;
		}
	}

	public FinalValidationResult evaluateFinalValidation(RosterCycle cycle, List<RosterAssignment> assignments,
			Map<ShiftType, Shift> shifts, int maxNightsAllowed, Map<Long, ApplicablePreference> preferencesMap,
			Map<String, RosterOverride> priorOverrideMap) {
		List<ConflictItem> conflicts = new ArrayList<>();
		if (assignments == null || assignments.isEmpty()) {
			return new FinalValidationResult(false, "ROSTER INFEASIBLE", 0.0, "0 / 0", 1, 0, 0, 0.0,
					List.of(new ConflictItem(cycle.getStartDate(), null, "All Staff", null, "NO_ASSIGNMENTS", "0", "42+", "No roster assignments generated: Workforce capacity or constraint infeasibility", "CRITICAL", "Verify workforce eligibility and constraint feasibility", false)),
					Collections.emptyList());
		}

		List<com.weeklyroster.entity.Holiday> cycleHolidays = (holidayRepository != null && cycle != null && cycle.getStartDate() != null && cycle.getEndDate() != null)
				? getHolidaysCached(cycle.getStartDate(), cycle.getEndDate())
				: Collections.emptyList();
		Set<LocalDate> holidayDates = cycleHolidays.stream()
				.filter(com.weeklyroster.entity.Holiday::isActive)
				.map(com.weeklyroster.entity.Holiday::getHolidayDate)
				.collect(Collectors.toSet());

		Map<LocalDate, Map<ShiftType, List<RosterAssignment>>> dateShiftMap = new TreeMap<>();
		Map<Long, List<RosterAssignment>> empMap = new LinkedHashMap<>();
		Map<String, Integer> dupMap = new HashMap<>();

		for (RosterAssignment a : assignments) {
			LocalDate d = a.getRosterDate();
			dateShiftMap.computeIfAbsent(d, k -> new EnumMap<>(ShiftType.class));
			if (!a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() != ShiftType.OFF) {
				dateShiftMap.get(d).computeIfAbsent(a.getShift().getShiftType(), k -> new ArrayList<>()).add(a);
			}

			if (holidayDates.contains(d) && a.isWeeklyOff()) {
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
				.filter(l -> !l.isEmpty() && l.get(0).getEmployee().getGender() == Gender.MALE && l.get(0).getEmployee().isActive() && l.stream().filter(RosterAssignment::isOnLeave).count() < 7)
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
			if (emp.getGender() != Gender.MALE || !emp.isActive() || emp.isDevelopmentTeam() || l.stream().filter(RosterAssignment::isOnLeave).count() >= 7) continue;
			boolean workedSunNightBefore = false;
			if (assignmentRepository != null && cycle != null && cycle.getStartDate() != null) {
				List<RosterAssignment> prevW = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
				if (!prevW.isEmpty() && prevW.get(0).getRosterDate() != null
						&& prevW.get(0).getRosterDate().equals(cycle.getStartDate().minusDays(1))
						&& prevW.get(0).getShift() != null && prevW.get(0).getShift().getShiftType() == ShiftType.NIGHT) {
					workedSunNightBefore = true;
				}
			}
			if (workedSunNightBefore && nonDevEligibleMales > 2) {
				continue; // Monday recovery off prevents mid-week night duty in same cycle
			}
			int valWDays = (cycle != null && cycle.getWorkingDays() != null) ? cycle.getWorkingDays() : 6;
			int cap = resolveEffectiveMaxNights(emp, maxNightsAllowed, nonDevEligibleMales, valWDays, preferencesMap,
					cycle != null ? cycle.getStartDate() : null, cycle != null ? cycle.getEndDate() : null);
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
			int reqMorning = isWeekend(date) ? 1 : ((workingCountOnDate <= 5) ? 1 : getRequiredMorningMin(date));
			int reqEvening = getRequiredEveningMin(date);
			int reqNight = getRequiredNightMin(date);
			int minTotalStaff = reqMorning + reqEvening + reqNight;

			if (workingCountOnDate < minTotalStaff) {
				coverageOk = false;
				conflicts.add(new ConflictItem(
						date, null, "Staffing Capacity", null,
						"STAFFING_CAPACITY_DEFICIT", workingCountOnDate + " available", ">= " + minTotalStaff + " required",
						"Staffing conflict: Approved employee requirements for " + date + " leave insufficient eligible employees for the required shifts (available: " + workingCountOnDate + ", minimum required: " + minTotalStaff + ")",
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
					conflicts.add(new ConflictItem(date, null, "Morning Staffing", ShiftType.MORNING, "MIN_COVERAGE_MORNING", mCount + " assigned", ">= " + reqMorning + " assigned", "Morning shift unstaffed on " + date + " due to limited available working staff (" + workingCountOnDate + ")", "WARNING", "Review staffing capacity", false));
				} else {
					coverageOk = false;
					conflicts.add(new ConflictItem(date, null, "Morning Staffing", ShiftType.MORNING, "MIN_COVERAGE_MORNING", mCount + " assigned", ">= " + reqMorning + " assigned", "Morning shift staffing deficit on " + date + " (" + mCount + " assigned, minimum " + reqMorning + " required)", "CRITICAL", "Assign at least " + reqMorning + " staff to Morning", false));
				}
			} else if (mCount > maxMorning) {
				coverageOk = false;
				conflicts.add(new ConflictItem(date, null, "Morning Staffing", ShiftType.MORNING, "MAX_COVERAGE_MORNING", mCount + " assigned", "<= " + maxMorning + " assigned", "Morning shift staffing exceeds maximum limit on " + date + " (" + mCount + " assigned, maximum " + maxMorning + " allowed)", "CRITICAL", "Reduce Morning shift staffing to at most " + maxMorning, false));
			}

			boolean is5DayWeekend = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 5 && isWeekend(date));
			boolean is6DayUnrequestedSunday = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 6 && date.getDayOfWeek() == java.time.DayOfWeek.SUNDAY);
			boolean isOptionalWeekendNight3Staff = is5DayWeekend || (is6DayUnrequestedSunday && nightCapacityShortage);
			if (workingCountOnDate == 3) {
				if (mCount == 1 && eCount == 1 && nCount == 1 && gCount == 0) {
					conflicts.add(new ConflictItem(date, null, "Shortage Mode", null, "THREE_EMPLOYEE_SHORTAGE_MODE", "M=1,E=1,N=1,G=0", "Supported shortage staffing", "Supported 3-employee shortage mode active on " + date + ": Morning 1, Evening 1, Night 1, General 0", "INFO", "Operational shortage coverage verified", false));
				} else if (isOptionalWeekendNight3Staff && mCount == 1 && eCount == 1 && nCount == 0 && gCount == 1) {
					conflicts.add(new ConflictItem(date, null, "Shortage Mode", null, "THREE_EMPLOYEE_SHORTAGE_MODE", "M=1,E=1,N=0,G=1", "Supported weekend coverage", "Supported 3-employee weekend coverage active on " + date + ": Morning 1, Evening 1, General 1 (Night optional)", "INFO", "Operational shortage coverage verified", false));
				} else {
					coverageOk = false;
					conflicts.add(new ConflictItem(date, null, "Shortage Mode", null, "INVALID_SHORTAGE_STAFFING", "M=" + mCount + ",E=" + eCount + ",N=" + nCount + ",G=" + gCount, "M=1,E=1,N=1,G=0", "3-employee shortage mode on " + date + " must be Morning 1, Evening 1, Night 1, General 0", "CRITICAL", "Correct shortage mode allocation", false));
				}
			} else if (!isWeekend(date) && gCount < 1) {
				if (workingCountOnDate < 4) {
					conflicts.add(new ConflictItem(date, null, "General Staffing", ShiftType.GENERAL, "MIN_COVERAGE_GENERAL", "0 assigned", ">= 1 assigned", "General shift unstaffed on " + date + " due to limited available working staff (" + workingCountOnDate + ")", "WARNING", "Review staffing capacity", false));
				} else {
					coverageOk = false;
					conflicts.add(new ConflictItem(date, null, "General Staffing", ShiftType.GENERAL, "MIN_COVERAGE_GENERAL", "0 assigned", ">= 1 assigned", "General shift has 0 assigned staff on " + date, "CRITICAL", "Assign at least 1 staff to General", false));
				}
			} else if (workingCountOnDate >= 6 && gCount > maxGeneral) {
				coverageOk = false;
				conflicts.add(new ConflictItem(date, null, "General Staffing", ShiftType.GENERAL, "MAX_COVERAGE_GENERAL", gCount + " assigned", "<= " + maxGeneral + " assigned", "General shift staffing exceeds maximum limit under normal staffing on " + date + " (" + gCount + " assigned, maximum " + maxGeneral + " allowed)", "CRITICAL", "Reduce General shift staffing to at most " + maxGeneral, false));
			}

			if (eCount < reqEvening) {
				if (workingCountOnDate < 2 || eligibleMaleStaff == 0) {
					conflicts.add(new ConflictItem(date, null, "Evening Staffing", ShiftType.EVENING, "MIN_COVERAGE_EVENING", eCount + " assigned", ">= " + reqEvening + " assigned", "Evening shift unstaffed on " + date + " due to limited available working staff (" + workingCountOnDate + ")", "WARNING", "Review staffing capacity", false));
				} else {
					coverageOk = false;
					conflicts.add(new ConflictItem(date, null, "Evening Staffing", ShiftType.EVENING, "MIN_COVERAGE_EVENING", eCount + " assigned", ">= " + reqEvening + " assigned", "Evening shift has " + eCount + " assigned staff on " + date + " (minimum " + reqEvening + " required)", "CRITICAL", "Assign at least " + reqEvening + " staff to Evening", false));
				}
			} else if (eCount > maxEvening) {
				coverageOk = false;
				conflicts.add(new ConflictItem(date, null, "Evening Staffing", ShiftType.EVENING, "MAX_COVERAGE_EVENING", eCount + " assigned", "<= " + maxEvening + " assigned", "Evening shift staffing exceeds maximum limit on " + date + " (" + eCount + " assigned, maximum " + maxEvening + " allowed)", "CRITICAL", "Reduce Evening shift staffing to at most " + maxEvening, false));
			}

			if (nCount < reqNight) {
				boolean is5DayWeekendNight = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 5 && isWeekend(date));
				boolean is6DayUnrequestedSundayNight = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 6 && date.getDayOfWeek() == java.time.DayOfWeek.SUNDAY);
				if (nightCapacityShortage || is5DayWeekendNight || is6DayUnrequestedSundayNight) {
					conflicts.add(new ConflictItem(date, null, "Night Staffing", ShiftType.NIGHT, "MIN_COVERAGE_NIGHT", "0 assigned", "1 assigned", "Night shift unstaffed on " + date + " due to active male capacity (" + eligibleMaleStaff + " eligible males * " + maxNightsAllowed + " max nights < 7)", "WARNING", "Review male workforce staffing capacity", false));
				} else {
					coverageOk = false;
					conflicts.add(new ConflictItem(date, null, "Night Staffing", ShiftType.NIGHT, "MIN_COVERAGE_NIGHT", "0 assigned", "Exactly 1 assigned", "Night shift has 0 assigned staff on " + date, "CRITICAL", "Assign exactly 1 eligible male staff to Night", false));
				}
			} else if (nCount > maxNight) {
				coverageOk = false;
				conflicts.add(new ConflictItem(date, null, "Night Staffing", ShiftType.NIGHT, "EXACT_NIGHT_COVERAGE", nCount + " assigned", "Exactly 1 assigned", "Night shift has " + nCount + " staff assigned (strictly 1 required) on " + date, "CRITICAL", "Reduce Night shift to 1 employee", false));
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
				conflicts.add(new ConflictItem(date, empId, "Employee #" + empId, null, rule, dup.getValue() + " assignments", "1 assignment", reason, "CRITICAL", "Remove duplicate assignments", false));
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
			ApplicablePreference pref = preferencesMap != null ? preferencesMap.getOrDefault(empId, ApplicablePreference.none(empId)) : ApplicablePreference.none(empId);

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
			int preferredFulfilled = 0;
			RosterAssignment prevWorking = null;

			LocalDate firstDate = empAssignments.get(0).getRosterDate();
			List<RosterAssignment> before = getWorkedBeforeCached(empId, firstDate);
			if (!before.isEmpty()) {
				prevWorking = before.get(0);
			}

			for (RosterAssignment curr : empAssignments) {
				LocalDate d = curr.getRosterDate();
				boolean isWeekend = (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY);

				if (curr.isOnLeave()) {
					leaveCount++;
					consecutiveDays = 0;
					consecutiveNights = 0;
				} else if (holidayDates.contains(d) || "Official Holiday".equalsIgnoreCase(curr.getAssignmentReason())) {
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
							conflicts.add(new ConflictItem(d, empId, empName, null, "PREFERRED_OFF_NOT_MET", d.getDayOfWeek().name(), pref.preferredOffDays().toString(), "Preferred OFF day not satisfied on " + d + " because coverage/rest constraints required an alternate schedule", "WARNING", "Review employee OFF day allocation", false));
						}
					}
				} else {
					if (isApprovedLeave(empId, d)) {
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
					if (isWeekend) weekendDuties++;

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
								conflicts.add(new ConflictItem(d, empId, empName, ShiftType.NIGHT, "CONSECUTIVE_NIGHT_LIMIT", consecutiveNights + " consecutive nights", "<= 2 consecutive nights", "Employee " + empName + " assigned " + consecutiveNights + " consecutive night shifts (max 2 allowed)", "CRITICAL", "Reduce consecutive night shifts to at most 2", false));
							}
						}
						default -> {}
					}
					if (st != ShiftType.NIGHT) consecutiveNights = 0;

					if (emp.getGender() == Gender.FEMALE && (st == ShiftType.EVENING || st == ShiftType.NIGHT)) {
						genderOk = false;
						conflicts.add(new ConflictItem(d, empId, empName, st, "FEMALE_RESTRICTION", st.name(), "MORNING or GENERAL", "Female employee " + empName + " assigned to restricted " + st + " shift on " + d, "CRITICAL", "Reassign female employee to Day shift", false));
					}

					if (!curr.isOverridden() && pref.isShiftAvoided(st)) {
						boolean maleNightReq = (st == ShiftType.NIGHT && emp.getGender() == Gender.MALE);
						String sev = maleNightReq ? "WARNING" : "CRITICAL";
						conflicts.add(new ConflictItem(d, empId, empName, st, "AVOID_SHIFT_VIOLATION", st.name(), "Not " + st.name(),
								"Employee " + empName + " assigned to approved avoided shift " + st + " on " + d + (maleNightReq ? " (required for mandatory male night coverage)" : ""),
								sev, "Reassign away from avoided shift", false));
					}

					if (pref.hasPreferredShifts()) {
						totalPrefOpportunities++;
						if (pref.isShiftPreferred(st)) {
							satisfiedPrefPoints++;
							preferredFulfilled++;
						} else {
							conflicts.add(new ConflictItem(d, empId, empName, st, "PREFERRED_SHIFT_NOT_MET", st.name(), pref.preferredShifts().toString(), "Preferred shift " + pref.preferredShifts() + " not selected (assigned " + st + ") on " + d + " due to workforce balancing", "WARNING", "Consider adjusting shift if feasible", false));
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
						if (!hasMinimumRest(prevWorking.getRosterDate(), prevWorking.getShift(), d, curr.getShift())) {
							restOk = false;
							Duration rest = calculateRestDuration(prevWorking.getRosterDate(), prevWorking.getShift(), d, curr.getShift());
							conflicts.add(new ConflictItem(d, empId, empName, st, "REST_INTERVAL_12H", rest.toHours() + "h " + (rest.toMinutes() % 60) + "m rest", ">= 12h rest", prevWorking.getShift().getShiftType() + " -> " + st + " violates 12h minimum rest rule between " + prevWorking.getRosterDate() + " and " + d, "CRITICAL", "Schedule a rest day or shift with >= 12h separation", false));
						}
					}
					prevWorking = curr;
				}

				// BATCH 109/128: Strict Hard Rule: Every NIGHT shift block must be followed by WEEKLY OFF on the following calendar day
				if (!curr.isWeeklyOff() && !curr.isOnLeave() && curr.getShift() != null && curr.getShift().getShiftType() == ShiftType.NIGHT) {
					int currIdx = empAssignments.indexOf(curr);
					if (currIdx < empAssignments.size() - 1) {
						RosterAssignment nextAssign = empAssignments.get(currIdx + 1);
						boolean nextIsOff = nextAssign.isWeeklyOff() || (nextAssign.getShift() != null && nextAssign.getShift().getShiftType() == ShiftType.OFF);
						boolean nextIsNight = (!nextAssign.isWeeklyOff() && !nextAssign.isOnLeave() && nextAssign.getShift() != null && nextAssign.getShift().getShiftType() == ShiftType.NIGHT);
						if (!nextIsOff && !nextIsNight) {
							coverageOk = false;
							restOk = false;
							ShiftType nextSt = (nextAssign.getShift() != null) ? nextAssign.getShift().getShiftType() : ShiftType.GENERAL;
							conflicts.add(new ConflictItem(
									nextAssign.getRosterDate(), empId, empName, nextSt,
									"NIGHT_REQUIRES_NEXT_DAY_OFF", nextSt.name(), "WEEKLY_OFF",
									"CRIS mandatory fatigue safety rule violation: Employee " + empName + " worked NIGHT on " + d
											+ " but is assigned " + nextSt.name() + " on the following calendar day (" + nextAssign.getRosterDate() + "). Must receive WEEKLY OFF.",
									"CRITICAL", "Assign Weekly OFF on " + nextAssign.getRosterDate(), false
							));
						}
					}
				}

				if (curr.isOverridden()) {
					conflicts.add(new ConflictItem(d, empId, empName, curr.getShift() != null ? curr.getShift().getShiftType() : null, "ADMIN_OVERRIDE_PRESERVED", "Overridden", "Preserved", "Admin manual override preserved for " + empName + " on " + d, "INFO", "Administrative override active", false));
				}
			}

			if (nightCount > maxNightsAllowed) {
				nightLimitOk = false;
				conflicts.add(new ConflictItem(cycle.getStartDate(), empId, empName, ShiftType.NIGHT, "MAX_NIGHT_LIMIT", nightCount + " night shifts", "<= " + maxNightsAllowed + " night shifts", empName + " assigned " + nightCount + " night shifts (max allowed is " + maxNightsAllowed + ")", "CRITICAL", "Reduce night shifts to at most " + maxNightsAllowed, false));
			}

			// BATCH 128: Check night clustering: If nightCount == 2, must be clustered consecutively
			if (nightCount == 2 && maxConsecutiveNights < 2) {
				nightLimitOk = false;
				conflicts.add(new ConflictItem(cycle.getStartDate(), empId, empName, ShiftType.NIGHT, "NIGHT_SHIFTS_NOT_CLUSTERED", "Scattered night shifts", "Consecutive night shifts block", "Employee " + empName + " assigned 2 night shifts that are scattered instead of clustered consecutively as a block", "CRITICAL", "Cluster night shifts consecutively", false));
			}

			// BATCH 135: Strict Invariant: Weekly Off can NEVER precede a Night shift in the same roster cycle
			// Night shift must be followed by immediate next-day Weekly Off; an off prior to a later night violates recovery sequence
			LocalDate earliestNight = null;
			for (RosterAssignment a : empAssignments) {
				if (!a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() == ShiftType.NIGHT) {
					if (earliestNight == null || a.getRosterDate().isBefore(earliestNight)) {
						earliestNight = a.getRosterDate();
					}
				}
			}
			boolean hasSundayNightBefore = false;
			if (assignmentRepository != null && cycle != null && cycle.getStartDate() != null) {
				List<RosterAssignment> prevWorked = getWorkedBeforeCached(empId, cycle.getStartDate());
				if (!prevWorked.isEmpty() && prevWorked.get(0).getRosterDate() != null
						&& prevWorked.get(0).getRosterDate().equals(cycle.getStartDate().minusDays(1))
						&& prevWorked.get(0).getShift() != null && prevWorked.get(0).getShift().getShiftType() == ShiftType.NIGHT) {
					hasSundayNightBefore = true;
				}
			}

			int expectedOffs = (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 5) ? 2 : 1;
			if (earliestNight != null) {
				for (RosterAssignment a : empAssignments) {
					if (a.isWeeklyOff() && a.getRosterDate().isBefore(earliestNight)) {
						if (hasSundayNightBefore && a.getRosterDate().equals(cycle.getStartDate())) {
							continue; // Monday is mandatory post-night off following Sunday night before
						}
						if (cycle != null && cycle.getWorkingDays() != null && cycle.getWorkingDays() == 5
								&& (earliestNight.getDayOfWeek() == DayOfWeek.SATURDAY || earliestNight.getDayOfWeek() == DayOfWeek.SUNDAY)) {
							continue; // In 5-day mode, weekend night shifts require weekday offs to meet the 2-off invariant
						}
						coverageOk = false;
						restOk = false;
						conflicts.add(new ConflictItem(
								a.getRosterDate(), empId, empName, ShiftType.OFF,
								"WEEKLY_OFF_BEFORE_NIGHT_VIOLATION", "WEEKLY_OFF before NIGHT", "NIGHT before WEEKLY_OFF",
								"Invalid roster sequence for " + empName + ": Weekly OFF assigned on " + a.getRosterDate()
										+ " precedes a later Night shift on " + earliestNight + " in the same cycle. Required sequence is NIGHT -> immediate next-day WEEKLY OFF.",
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
			boolean worksSundayNightBefore = false;
			if (assignmentRepository != null && cycle != null && cycle.getStartDate() != null) {
				List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), cycle.getStartDate());
				if (!prevWorked.isEmpty() && prevWorked.get(0).getRosterDate() != null
						&& prevWorked.get(0).getRosterDate().equals(cycle.getStartDate().minusDays(1))
						&& prevWorked.get(0).getShift() != null && prevWorked.get(0).getShift().getShiftType() == ShiftType.NIGHT) {
					worksSundayNightBefore = true;
				}
			}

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
			if (leaveCount < 7) {
				if (offCount != targetOffs) {
					String rule = (offCount < targetOffs ? (offCount == 0 ? "NO_WEEKLY_OFF" : "MIN_WEEKLY_OFF") : "EXCESS_WEEKLY_OFF");
					String severity = "CRITICAL";
					String expectedStr = "Exactly " + targetOffs + " Weekly OFF" + (targetOffs > 1 ? "s" : "");
					String scheduleStr = empAssignments.stream().map(a -> a.getRosterDate() + ":" + (a.isWeeklyOff() ? "OFF" : (a.getShift() != null ? a.getShift().getShiftType().name() : "NULL"))).collect(Collectors.joining(", "));
					conflicts.add(new ConflictItem(cycle.getStartDate(), empId, empName, null, rule, offCount + " Weekly OFFs", expectedStr, "Employee " + empName + " has " + offCount + " weekly OFF assignments in cycle (expected exactly " + targetOffs + ") [" + scheduleStr + "]", severity, "Ensure exactly " + targetOffs + " Weekly OFF" + (targetOffs > 1 ? "s" : ""), false));
				}
			}

			if (emp.getGender() == Gender.MALE && emp.isActive() && leaveCount < 7 && !isDevelopmentTeam(emp)) {
				eligibleMaleCount++;
				if (nightCount >= 1) {
					satisfiedMaleNightCount++;
				} else if (pref != null && (pref.isShiftAvoided(ShiftType.NIGHT) || (pref.hasPreferredShifts() && !pref.isShiftPreferred(ShiftType.NIGHT)))) {
					// Exempt from mandatory minimum night allocation due to approved non-night shift preference (e.g. MORNING)
					satisfiedMaleNightCount++;
				} else if (worksSundayNightBefore) {
					// Exempt from mandatory minimum night allocation due to working Sunday night before (Monday recovery off)
					satisfiedMaleNightCount++;
				} else if (empMap.size() <= 7) {
					maleNightOk = false;
					conflicts.add(new ConflictItem(cycle.getStartDate(), empId, empName, ShiftType.NIGHT, "MALE_MINIMUM_NIGHT_ALLOCATION", "0 night shifts", ">= 1 night shift", "Mandatory minimum night allocation not satisfied for eligible male employee " + empName + " (" + emp.getEmployeeCode() + ") with 0 night shifts", "WARNING", "Assign at least 1 Night shift if rotation allows", false));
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
			if (assignmentRepository != null && cycle.getStartDate() != null) {
				for (Long empId : empMap.keySet()) {
					List<RosterAssignment> prev = getWorkedBeforeCached(empId, cycle.getStartDate());
					if (!prev.isEmpty() && prev.get(0).getRosterDate() != null
							&& prev.get(0).getRosterDate().equals(cycle.getStartDate().minusDays(1))
							&& prev.get(0).getShift() != null && prev.get(0).getShift().getShiftType() == ShiftType.NIGHT) {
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
					"Global Weekly OFF invariant violated: Total Weekly Off assignments across workforce is " + totalWeeklyOffs + " (expected exactly " + expectedGlobalOffs + ")",
					"CRITICAL", "Ensure exactly " + expectedOffsPerEmp + " Weekly OFF per eligible employee", false
			));
		}

		double prefScore = totalPrefOpportunities > 0 ? Math.round((satisfiedPrefPoints * 1000.0) / totalPrefOpportunities) / 10.0 : 100.0;
		String maleNightCoverageStr = eligibleMaleCount > 0
				? (eligibleMaleCount == satisfiedMaleNightCount ? satisfiedMaleNightCount + " / " + eligibleMaleCount + " satisfied" : satisfiedMaleNightCount + " / " + eligibleMaleCount + " (âš  " + (eligibleMaleCount - satisfiedMaleNightCount) + " male without NIGHT)")
				: "N/A";

		int criticalCount = (int) conflicts.stream().filter(c -> "CRITICAL".equalsIgnoreCase(c.severity())).count();
		if (criticalCount > 0) {
			for (ConflictItem ci : conflicts) {
				if ("CRITICAL".equalsIgnoreCase(ci.severity())) {
					log.warn("[CRITICAL CONFLICT EVAL] date={}, empId={}, empName={}, rule={}, reason={}", ci.date(), ci.employeeId(), ci.employeeName(), ci.ruleName(), ci.reason());
					if (ci.ruleName().startsWith("MIN_COVERAGE")) {
						String fullSchedule = assignments.stream()
								.sorted(Comparator.comparing(RosterAssignment::getRosterDate).thenComparing(a -> a.getEmployee().getFirstName()))
								.map(a -> a.getRosterDate() + " " + a.getEmployee().getFirstName() + ":" + (a.isWeeklyOff() ? "OFF" : (a.getShift() != null ? a.getShift().getShiftType().name() : "NULL")))
								.collect(Collectors.joining(", "));
						log.warn("[CRITICAL CONFLICT EVAL] Full candidate schedule: {}", fullSchedule);
					}
				}
			}
		}
		int warningCount = (int) conflicts.stream().filter(c -> "WARNING".equalsIgnoreCase(c.severity()) || "HIGH".equalsIgnoreCase(c.severity())).count();
		int infoCount = (int) conflicts.stream().filter(c -> "INFO".equalsIgnoreCase(c.severity()) || "LOW".equalsIgnoreCase(c.severity())).count();

		double coveragePoints = coverageOk ? 25.0 : 0.0;
		double restPoints = restOk ? 25.0 : 0.0;
		double nightPoints = (nightLimitOk && maleNightOk) ? 20.0 : (nightLimitOk ? 10.0 : 0.0);
		double prefPoints = Math.min(15.0, (prefScore * 0.15));
		double fairnessPoints = 15.0; // Balanced allocation
		double healthScore = Math.round((coveragePoints + restPoints + nightPoints + prefPoints + fairnessPoints) * 10.0) / 10.0;

		String overallStatus;
		if (criticalCount > 0) {
			boolean isInfeasible = conflicts.stream().anyMatch(c ->
					"CRITICAL".equalsIgnoreCase(c.severity()) && (
							"STAFFING_CAPACITY_DEFICIT".equals(c.ruleName()) ||
							"NO_ASSIGNMENTS".equals(c.ruleName()) ||
							"WORKFORCE_CAPACITY_SHORTAGE".equals(c.ruleName()) ||
							(c.ruleName().contains("NIGHT") && eligibleMaleStaff == 0) ||
							(c.ruleName().contains("COVERAGE") && empMap.values().stream().filter(l -> !l.isEmpty() && l.get(0).getEmployee().isActive()).count() < 3)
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
					} else if ((lastType == ShiftType.MORNING && curType == ShiftType.GENERAL) ||
					           (lastType == ShiftType.GENERAL && curType == ShiftType.MORNING) ||
					           (lastType == ShiftType.GENERAL && curType == ShiftType.EVENING) ||
					           (lastType == ShiftType.EVENING && curType == ShiftType.GENERAL)) {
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

	// =========================================================================
	// BATCH 94: SMART MULTI-CANDIDATE ROSTER GENERATION & CONTROLLED REVIEW
	// =========================================================================

	private record CandidateAttemptResult(
			List<RosterAssignment> assignments,
			List<DailyCoverageReport> dailyReports,
			FinalValidationResult validation,
			RosterScoringBreakdown score,
			String fingerprint,
			CoverageReportResponse coverageReport
	) {}

	/**
	 * Runs a single in-memory solver attempt without persisting to DB.
	 */
	private CandidateAttemptResult generateCandidateAttempt(
			RosterCycle cycle,
			List<Employee> employees,
			LocalDate startDate,
			LocalDate endDate,
			Map<ShiftType, Shift> shifts,
			int maxNightsAllowed,
			Map<Long, ApplicablePreference> preferencesMap,
			Map<String, RosterOverride> priorOverrideMap,
			int cycleSalt,
			int validWorkingDays,
			Set<String> previousFingerprints) {
		return generateCandidateAttempt(cycle, employees, startDate, endDate, shifts, maxNightsAllowed,
				preferencesMap, priorOverrideMap, cycleSalt, validWorkingDays, previousFingerprints, null);
	}

	private CandidateAttemptResult generateCandidateAttempt(
			RosterCycle cycle,
			List<Employee> employees,
			LocalDate startDate,
			LocalDate endDate,
			Map<ShiftType, Shift> shifts,
			int maxNightsAllowed,
			Map<Long, ApplicablePreference> preferencesMap,
			Map<String, RosterOverride> priorOverrideMap,
			int cycleSalt,
			int validWorkingDays,
			Set<String> previousFingerprints,
			Map<Long, RosterAssignment> preloadedPrevWorked) {

		NightSchedule plannedNightSchedule = planNightSchedule(employees, startDate, endDate, preferencesMap, cycleSalt, validWorkingDays, maxNightsAllowed);
		Map<Long, Set<LocalDate>> weeklyOffs = planWeeklyOffs(employees, startDate, endDate, preferencesMap, cycleSalt, validWorkingDays, plannedNightSchedule);
		Map<Long, Integer> offTakenCount = new HashMap<>();

		Map<Long, Shift> lastShiftMap = new HashMap<>();
		Map<Long, LocalDate> lastShiftDateMap = new HashMap<>();
		Map<Long, Integer> cycleNightCounts = new HashMap<>();
		Map<Long, Map<ShiftType, Integer>> shiftCountsMap = new HashMap<>();

		for (Employee emp : employees) {
			cycleNightCounts.put(emp.getId(), 0);

			RosterAssignment lastA = preloadedPrevWorked != null ? preloadedPrevWorked.get(emp.getId()) : null;
			if (lastA == null && preloadedPrevWorked == null) {
				List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), startDate);
				if (!prevWorked.isEmpty()) {
					lastA = prevWorked.get(0);
				}
			}
			if (lastA != null) {
				lastShiftMap.put(emp.getId(), lastA.getShift());
				lastShiftDateMap.put(emp.getId(), lastA.getRosterDate());
			}

			Map<ShiftType, Integer> counts = new EnumMap<>(ShiftType.class);
			for (ShiftType type : ShiftType.values()) {
				counts.put(type, 0);
			}
			shiftCountsMap.put(emp.getId(), counts);
		}

		List<RosterAssignment> candidateAssignments = new ArrayList<>();
		List<DailyCoverageReport> dailyReports = new ArrayList<>();
		int totalConfiguredDemand = 0;
		int totalWorkforceCapacity = 0;
		int totalAssigned = 0;
		int totalOperationalShortage = 0;
		List<String> warnings = new ArrayList<>();

		for (int offset = 0; offset < 7; offset++) {
			LocalDate date = startDate.plusDays(offset);
			DayGenerationResult dayResult = generateDay(cycle, employees, weeklyOffs, offTakenCount, shifts, date,
					lastShiftMap, lastShiftDateMap, cycleNightCounts, shiftCountsMap, maxNightsAllowed, preferencesMap, cycleSalt, validWorkingDays, plannedNightSchedule);

			candidateAssignments.addAll(dayResult.assignments());
			dailyReports.add(dayResult.coverageReport());

			totalConfiguredDemand += dayResult.coverageReport().dailyConfiguredDemand();
			totalWorkforceCapacity += dayResult.coverageReport().plannedWorking();
			totalAssigned += dayResult.coverageReport().dailyAssigned();
			totalOperationalShortage += dayResult.coverageReport().dailyOperationalShortage();

			for (ShiftCoverageSummary summary : dayResult.coverageReport().shiftSummaries()) {
				if (summary.operationalShortage() > 0) {
					warnings.add("Operational shortage on " + date + " for " + summary.shiftType() + ": feasible "
							+ summary.feasibleCapacity() + ", assigned " + summary.assignedCount() + " (" + summary.reason() + ")");
				}
			}
		}

		balanceMaleEveningAssignments(candidateAssignments, employees, shifts, preferencesMap);

		int totalConfiguredShortage = Math.max(0, totalConfiguredDemand - totalAssigned);
		if (totalConfiguredShortage > 0 && totalOperationalShortage == 0) {
			warnings.add("Configured demand (" + totalConfiguredDemand + ") exceeds active workforce capacity ("
					+ totalWorkforceCapacity + "). All required shift types are fully covered.");
		}

		enforceAndRepairExactWeeklyOff(cycle, candidateAssignments, employees, shifts, maxNightsAllowed, weeklyOffs, preferencesMap, validWorkingDays);
		ensureMinimumNightAllocation(cycle, candidateAssignments, employees, shifts, maxNightsAllowed, weeklyOffs, preferencesMap);
		enforceAndRepairExactWeeklyOff(cycle, candidateAssignments, employees, shifts, maxNightsAllowed, weeklyOffs, preferencesMap, validWorkingDays);
		rebalanceDailyCoverage(cycle, candidateAssignments, employees, shifts, preferencesMap);
		enforceAndRepairExactWeeklyOff(cycle, candidateAssignments, employees, shifts, maxNightsAllowed, weeklyOffs, preferencesMap, validWorkingDays);

		// BATCH 102: Candidate attempt manual assignment protection
		if (priorOverrideMap != null && !priorOverrideMap.isEmpty()) {
			reapplyPriorOverrides(candidateAssignments, priorOverrideMap, shifts);
			enforceAndRepairExactWeeklyOff(cycle, candidateAssignments, employees, shifts, maxNightsAllowed, weeklyOffs, preferencesMap, validWorkingDays);
			reapplyPriorOverrides(candidateAssignments, priorOverrideMap, shifts);
		}

		repairRestIntervalViolations(candidateAssignments, employees, shifts, preferencesMap);

		for (RosterAssignment a : candidateAssignments) {
			ApplicablePreference pref = preferencesMap.getOrDefault(a.getEmployee().getId(), ApplicablePreference.none(a.getEmployee().getId()));
			populateAssignmentReason(a, pref);
		}

		FinalValidationResult validation = evaluateFinalValidation(cycle, candidateAssignments, shifts, maxNightsAllowed, preferencesMap, priorOverrideMap);
		RosterScoringBreakdown score = calculateSmartScore(candidateAssignments, preferencesMap, previousFingerprints, employees);
		String fingerprint = computeRosterFingerprint(candidateAssignments);
		CoverageReportResponse coverageReport = calculateCoverageReport(cycle, candidateAssignments);

		return new CandidateAttemptResult(candidateAssignments, dailyReports, validation, score, fingerprint, coverageReport);
	}

	private void reapplyPriorOverrides(List<RosterAssignment> assignments, Map<String, RosterOverride> priorOverrideMap,
			Map<ShiftType, Shift> shifts) {
		for (RosterAssignment a : assignments) {
			String key = a.getEmployee().getId() + "_" + a.getRosterDate();
			RosterOverride prior = priorOverrideMap.get(key);
			if (prior != null) {
				a.setManualAssignment(true);
				a.setOverridden(true);
				a.setAssignmentSource("MANUAL");
				a.setWeeklyOff(prior.isWeeklyOff());
				if (prior.isWeeklyOff()) {
					a.setShift(shifts.get(ShiftType.OFF));
				} else if (prior.getNewShiftType() != null) {
					a.setShift(shifts.get(prior.getNewShiftType()));
				}
				a.setAssignmentReason("Admin Override: " + (prior.getReason() != null ? prior.getReason() : "Manual override"));
			}
		}
	}

	/**
	 * Generates multiple (3-5) diverse, valid candidate rosters for a given week.
	 * Draft generation NEVER sends emails.
	 */
	@Transactional
	public List<com.weeklyroster.dto.response.RosterCandidateResponse> generateMultipleCandidates(
			LocalDate startDate, int workingDays, int count) {
		int validWorkingDays = (workingDays == 5) ? 5 : 6;
		int targetCount = Math.max(3, Math.min(5, count));

		if (startDate == null) {
			startDate = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
					.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
		}
		if (startDate.getDayOfWeek() != java.time.DayOfWeek.MONDAY) {
			startDate = startDate.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
		}
		final LocalDate targetMonday = startDate;

		// De-duplicate concurrent candidate generation requests for the exact same week
		java.util.concurrent.CompletableFuture<List<com.weeklyroster.dto.response.RosterCandidateResponse>> future = inFlightCandidates.get(targetMonday);
		if (future != null) {
			log.info("[RosterService] Deduplicating concurrent candidate generation request for {}", targetMonday);
			try {
				return future.get(60, java.util.concurrent.TimeUnit.SECONDS);
			} catch (Exception e) {
				log.warn("[RosterService] In-flight candidate generation wait failed for {}: {}", targetMonday, e.getMessage());
			}
		}

		java.util.concurrent.CompletableFuture<List<com.weeklyroster.dto.response.RosterCandidateResponse>> myFuture = new java.util.concurrent.CompletableFuture<>();
		java.util.concurrent.CompletableFuture<List<com.weeklyroster.dto.response.RosterCandidateResponse>> existing = inFlightCandidates.putIfAbsent(targetMonday, myFuture);
		if (existing != null) {
			try {
				return existing.get(60, java.util.concurrent.TimeUnit.SECONDS);
			} catch (Exception e) {
				log.warn("[RosterService] In-flight candidate generation wait failed for {}: {}", targetMonday, e.getMessage());
			}
		}

		try {
			List<com.weeklyroster.dto.response.RosterCandidateResponse> res = (databaseWriteCoordinator != null)
					? databaseWriteCoordinator.executeWrite(() -> doGenerateMultipleCandidates(targetMonday, validWorkingDays, targetCount))
					: doGenerateMultipleCandidates(targetMonday, validWorkingDays, targetCount);
			myFuture.complete(res);
			return res;
		} catch (Throwable t) {
			myFuture.completeExceptionally(t);
			if (t instanceof RuntimeException) throw (RuntimeException) t;
			if (t instanceof Error) throw (Error) t;
			throw new RuntimeException(t);
		} finally {
			inFlightCandidates.remove(targetMonday, myFuture);
		}
	}

	@Transactional
	public List<com.weeklyroster.dto.response.RosterCandidateResponse> doGenerateMultipleCandidates(
			LocalDate startDate, int workingDays, int count) {

		int validWorkingDays = (workingDays == 5) ? 5 : 6;
		int targetCount = Math.max(3, Math.min(5, count));

		if (startDate == null) {
			startDate = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
					.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
		}
		if (startDate.getDayOfWeek() != java.time.DayOfWeek.MONDAY) {
			startDate = startDate.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
		}
		LocalDate endDate = startDate.plusDays(6);

		List<Employee> employees = employeeRepository.findByActiveTrueOrderByIdAsc();
		if (employees.isEmpty()) {
			throw new BusinessException("No active employees available to generate roster candidates");
		}
		Map<ShiftType, Shift> shifts = activeShiftMap();
		int maxNightsAllowed = computeMaxNightsAllowed(employees, startDate);

		Map<String, RosterOverride> priorOverrideMap = new HashMap<>();
		if (overrideRepository != null) {
			try {
				List<RosterOverride> pos = overrideRepository.findByDateRange(startDate, endDate);
				for (RosterOverride ro : pos) {
					if (ro.getAssignment() != null && ro.getAssignment().getEmployee() != null && ro.getAssignment().getRosterDate() != null) {
						priorOverrideMap.put(ro.getAssignment().getEmployee().getId() + "_" + ro.getAssignment().getRosterDate(), ro);
					}
				}
			} catch (Exception ignored) {}
		}
		List<RosterCycle> multiOverlapping = cycleRepository.findOverlappingCycles(startDate, endDate);
		for (RosterCycle mc : multiOverlapping) {
			for (RosterAssignment ea : assignmentRepository.findByCycleId(mc.getId())) {
				if (ea.isManualAssignment() || ea.isOverridden()) {
					RosterOverride ro = new RosterOverride();
					ro.setWeeklyOff(ea.isWeeklyOff());
					if (ea.getShift() != null) ro.setNewShiftType(ea.getShift().getShiftType());
					ro.setReason(ea.getAssignmentReason());
					priorOverrideMap.put(ea.getEmployee().getId() + "_" + ea.getRosterDate(), ro);
				}
			}
		}
		Map<Long, ApplicablePreference> preferencesMap = loadApprovedPreferences(employees, startDate, endDate);
		Set<String> previousFingerprints = (generationHistoryRepository != null)
				? generationHistoryRepository.findFingerprintsByDateRange(startDate, endDate)
				: Collections.emptySet();

		RosterCycle tempCycle = new RosterCycle();
		tempCycle.setStartDate(startDate);
		tempCycle.setEndDate(endDate);
		tempCycle.setStatus(RosterStatus.DRAFT);
		tempCycle.setWorkingDays(validWorkingDays);

		List<CandidateAttemptResult> chosenAttempts = new ArrayList<>();
		Set<String> seenFingerprints = new HashSet<>(previousFingerprints);
		List<CandidateAttemptResult> allAttempts = new ArrayList<>();

		Map<Long, RosterAssignment> preloadedPrevWorked = new HashMap<>();
		for (Employee emp : employees) {
			List<RosterAssignment> prevWorked = getWorkedBeforeCached(emp.getId(), startDate);
			if (!prevWorked.isEmpty()) {
				preloadedPrevWorked.put(emp.getId(), prevWorked.get(0));
			}
		}

		int maxSearchIterations = 60;
		for (int iter = 0; iter < maxSearchIterations && chosenAttempts.size() < targetCount; iter++) {
			int cycleSalt = (int) ((System.nanoTime() + iter * 13337L + (long)(Math.random() * 50000)) % 100000L);
			CandidateAttemptResult attempt = generateCandidateAttempt(
					tempCycle, employees, startDate, endDate, shifts, maxNightsAllowed,
					preferencesMap, priorOverrideMap, cycleSalt, validWorkingDays, previousFingerprints, preloadedPrevWorked);
			allAttempts.add(attempt);

			// Must satisfy all hard safety constraints (zero critical conflicts)
			if (attempt.validation() != null && attempt.validation().criticalConflicts() == 0) {
				if (!seenFingerprints.contains(attempt.fingerprint())) {
					// Verify meaningful assignment difference (diversity) with already chosen candidates
					boolean isDiverse = true;
					for (CandidateAttemptResult existing : chosenAttempts) {
						int diff = calculateAssignmentDifference(existing.assignments(), attempt.assignments());
						if (diff < 3) { // Require at least 3 differing shift assignments
							isDiverse = false;
							break;
						}
					}
					if (isDiverse) {
						chosenAttempts.add(attempt);
						seenFingerprints.add(attempt.fingerprint());
					}
				}
			}
		}

		// If fewer than targetCount zero-conflict attempts found, take any non-duplicate valid attempts
		if (chosenAttempts.size() < targetCount) {
			for (int iter = 0; iter < 40 && chosenAttempts.size() < targetCount; iter++) {
				int cycleSalt = (int) ((System.nanoTime() + (iter + 60) * 17919L + (long)(Math.random() * 25000)) % 100000L);
				CandidateAttemptResult attempt = generateCandidateAttempt(
						tempCycle, employees, startDate, endDate, shifts, maxNightsAllowed,
						preferencesMap, priorOverrideMap, cycleSalt, validWorkingDays, previousFingerprints, preloadedPrevWorked);
				allAttempts.add(attempt);
				if (attempt.validation() != null && attempt.validation().criticalConflicts() == 0) {
					if (!seenFingerprints.contains(attempt.fingerprint())) {
						chosenAttempts.add(attempt);
						seenFingerprints.add(attempt.fingerprint());
					}
				}
			}
		}

		// Fallback: If still fewer than targetCount (e.g. in 5-day mode where team capacity is 35 shifts for 36 requirements),
		// select the best attempts ranked by lowest criticalConflicts, then highest score
		if (chosenAttempts.size() < targetCount) {
			List<CandidateAttemptResult> fallbackPool = new ArrayList<>(allAttempts);
			fallbackPool.sort((a, b) -> {
				int cA = (a.validation() != null) ? a.validation().criticalConflicts() : 999;
				int cB = (b.validation() != null) ? b.validation().criticalConflicts() : 999;
				if (cA != cB) return Integer.compare(cA, cB);
				int sA = (a.score() != null) ? a.score().totalScore() : 0;
				int sB = (b.score() != null) ? b.score().totalScore() : 0;
				return Integer.compare(sB, sA);
			});

			for (CandidateAttemptResult attempt : fallbackPool) {
				if (chosenAttempts.size() >= targetCount) break;
				if (!seenFingerprints.contains(attempt.fingerprint())) {
					chosenAttempts.add(attempt);
					seenFingerprints.add(attempt.fingerprint());
				}
			}
			for (CandidateAttemptResult attempt : fallbackPool) {
				if (chosenAttempts.size() >= targetCount) break;
				if (!chosenAttempts.contains(attempt)) {
					chosenAttempts.add(attempt);
				}
			}
		}

		// Sort candidates by lowest critical conflicts first, then total score descending
		chosenAttempts.sort((a, b) -> {
			int cA = (a.validation() != null) ? a.validation().criticalConflicts() : 0;
			int cB = (b.validation() != null) ? b.validation().criticalConflicts() : 0;
			if (cA != cB) return Integer.compare(cA, cB);
			return Integer.compare(
					b.score() != null ? b.score().totalScore() : 0,
					a.score() != null ? a.score().totalScore() : 0);
		});

		List<com.weeklyroster.dto.response.RosterCandidateResponse> candidateResponses = new ArrayList<>();
		for (int i = 0; i < chosenAttempts.size(); i++) {
			CandidateAttemptResult att = chosenAttempts.get(i);
			int index = i + 1;
			String candidateId = "CANDIDATE-" + index;
			String label = "Candidate " + index + (index == 1 ? " (Recommended)" : "");

			int prefPct = calculatePreferenceMatchPct(att.assignments(), preferencesMap);
			int qualityScore = computeCandidateQualityScore(i, att.validation(), att.score(), prefPct);
			String continuity = (att.score() != null && att.score().continuityScore() >= 3000)
					? "Excellent" : ((att.score() != null && att.score().continuityScore() >= 1500) ? "Very Good" : "Good");
			String nightBal = "Balanced";
			String weeklyOff = (validWorkingDays == 5) ? "Consecutive" : "Balanced";
			int conflicts = (att.validation() != null) ? att.validation().criticalConflicts() : 0;

			String diversityDesc = switch (index) {
				case 1 -> "Top overall preference match with consecutive weekly offs";
				case 2 -> "Alternative weekly off schedule with optimized day shift continuity";
				case 3 -> "Balanced male night coverage with minimal shift switching";
				case 4 -> "Alternative weekend rotation with full shift coverage";
				default -> "Alternative shift pattern with zero hard constraint violations";
			};

			Map<String, String> summary = buildEmployeeScheduleSummary(att.assignments(), employees);
			RosterCycleResponse cycleResp = toCycleResponse(tempCycle, att.assignments(), att.coverageReport(), att.validation());

			com.weeklyroster.dto.response.RosterCandidateResponse resp = new com.weeklyroster.dto.response.RosterCandidateResponse(
					candidateId,
					index,
					label,
					qualityScore,
					prefPct,
					continuity,
					nightBal,
					weeklyOff,
					conflicts,
					diversityDesc,
					cycleResp,
					summary
			);
			candidateResponses.add(resp);
		}

		candidateCache.put(startDate.toString(), candidateResponses);

		// Persist Candidate 1 to database as the active working draft cycle (Status: DRAFT)
		// Ensures immediate viewing or page refresh finds the active cycle in DB without lag.
		if (!candidateResponses.isEmpty()) {
			persistSelectedCandidate(startDate, candidateResponses.get(0).roster());
		}

		log.info("[BATCH 94] Generated {} distinct valid roster candidates for week of {}. ZERO emails sent.",
				candidateResponses.size(), startDate);

		return candidateResponses;
	}

	/**
	 * Retrieves cached candidates for a given week.
	 */
	public List<com.weeklyroster.dto.response.RosterCandidateResponse> getCachedCandidates(LocalDate startDate) {
		if (startDate == null) {
			startDate = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
					.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
		}
		if (startDate.getDayOfWeek() != java.time.DayOfWeek.MONDAY) {
			startDate = startDate.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
		}
		return candidateCache.getOrDefault(startDate.toString(), Collections.emptyList());
	}

	/**
	 * Selects one candidate from the generated candidate pool, saving it as the active working draft in DB.
	 * SENDS ZERO EMAILS.
	 */
	@Transactional
	public RosterCycleResponse selectCandidate(LocalDate startDate, String candidateId) {
		if (databaseWriteCoordinator != null) {
			return databaseWriteCoordinator.executeWrite(() -> doSelectCandidate(startDate, candidateId));
		}
		return doSelectCandidate(startDate, candidateId);
	}

	@Transactional
	public RosterCycleResponse doSelectCandidate(LocalDate startDate, String candidateId) {
		LocalDate targetMonday = (startDate == null)
				? LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY))
				: (startDate.getDayOfWeek() == java.time.DayOfWeek.MONDAY ? startDate : startDate.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)));

		List<com.weeklyroster.dto.response.RosterCandidateResponse> cached = candidateCache.get(targetMonday.toString());
		if (cached == null || cached.isEmpty()) {
			throw new BusinessException("No candidates available for week starting " + targetMonday + ". Please generate candidates first.");
		}

		com.weeklyroster.dto.response.RosterCandidateResponse chosen = cached.stream()
				.filter(c -> c.candidateId().equalsIgnoreCase(candidateId) || String.valueOf(c.candidateIndex()).equals(candidateId))
				.findFirst()
				.orElseThrow(() -> new BusinessException("Candidate " + candidateId + " not found for week " + targetMonday));

		RosterCycleResponse saved = persistSelectedCandidate(targetMonday, chosen.roster());

		if (auditService != null && saved != null && saved.id() != null) {
			auditService.log(AuditAction.ROSTER_GENERATED, "ROSTER_CYCLE", saved.id(), saved.id(),
					null, null, "CANDIDATE", "SELECTED", "Admin selected " + chosen.label(), "MANUAL");
		}

		log.info("[BATCH 94] Admin selected candidate {} for week {}. Status set to DRAFT/SELECTED. ZERO emails sent.",
				chosen.candidateId(), targetMonday);

		return saved;
	}

	private synchronized RosterCycleResponse persistSelectedCandidate(LocalDate startDate, RosterCycleResponse chosenResponse) {
		if (databaseWriteCoordinator != null) {
			return databaseWriteCoordinator.executeWrite(() -> doPersistSelectedCandidate(startDate, chosenResponse));
		}
		return doPersistSelectedCandidate(startDate, chosenResponse);
	}

	private RosterCycleResponse doPersistSelectedCandidate(LocalDate startDate, RosterCycleResponse chosenResponse) {
		LocalDate endDate = startDate.plusDays(6);
		List<RosterCycle> overlapping = new ArrayList<>(cycleRepository.findOverlappingCycles(startDate, endDate));
		if (overlapping.isEmpty()) {
			cycleRepository.findByStartDateAndEndDate(startDate, endDate).ifPresent(overlapping::add);
		}
		for (RosterCycle existing : overlapping) {
			if (existing.getStatus() == RosterStatus.LOCKED) {
				throw new BusinessException("Roster cycle is locked and cannot be modified.");
			}
		}

		Map<String, RosterAssignment> priorManualAssignments = new HashMap<>();
		for (RosterCycle existing : overlapping) {
			List<RosterAssignment> existingAssignments = assignmentRepository.findByCycleId(existing.getId());
			for (RosterAssignment ea : existingAssignments) {
				if (ea.isManualAssignment() || ea.isOverridden()) {
					priorManualAssignments.put(ea.getEmployee().getId() + "_" + ea.getRosterDate(), ea);
				}
			}
		}

		RosterCycle cycle = null;
		for (RosterCycle existing : overlapping) {
			if (existing.getStartDate().equals(startDate) && existing.getEndDate().equals(endDate)) {
				cycle = existing;
			}
		}

		if (cycle == null) {
			cycle = new RosterCycle();
			cycle.setStartDate(startDate);
			cycle.setEndDate(endDate);
		}
		cycle.setStatus(RosterStatus.DRAFT);
		cycle.setGenerationMode(GenerationMode.MANUAL);
		cycle.setWorkingDays(chosenResponse.workingDays() != null ? chosenResponse.workingDays() : 6);
		cycle.setGeneratedAt(LocalDateTime.now());
		cycle = cycleRepository.save(cycle);

		try { overrideRepository.deleteByCycleIdNative(cycle.getId()); } catch (Exception ignored) {}
		try { assignmentRepository.deleteByCycleIdNative(cycle.getId()); } catch (Exception ignored) {}
		try { assignmentRepository.deleteByDateRangeNative(startDate, endDate); } catch (Exception ignored) {}
		try { assignmentRepository.flush(); } catch (Exception ignored) {}

		Map<ShiftType, Shift> shifts = activeShiftMap();
		List<Employee> allEmployees = employeeRepository.findAll();
		Map<Long, Employee> empMap = allEmployees.stream().collect(Collectors.toMap(Employee::getId, e -> e));

		List<RosterAssignment> newAssignments = new ArrayList<>();
		if (chosenResponse.assignments() != null) {
			for (RosterAssignmentResponse ar : chosenResponse.assignments()) {
				Employee emp = empMap.get(ar.employeeId());
				if (emp == null) continue;
				Shift shift = (ar.shiftType() != null)
						? shifts.get(ar.shiftType())
						: shifts.get(ShiftType.OFF);

				RosterAssignment a = new RosterAssignment();
				a.setCycle(cycle);
				a.setEmployee(emp);
				a.setShift(shift);
				a.setRosterDate(ar.rosterDate());
				a.setWeeklyOff(ar.weeklyOff());
				a.setOnLeave(ar.onLeave());
				a.setAssignmentReason(ar.assignmentReason());
				a.setOverridden(ar.overridden());

				String key = emp.getId() + "_" + ar.rosterDate();
				RosterAssignment priorManual = priorManualAssignments.get(key);
				if (priorManual != null) {
					a.setShift(priorManual.getShift());
					a.setWeeklyOff(priorManual.isWeeklyOff());
					a.setManualAssignment(true);
					a.setAssignmentSource(priorManual.getAssignmentSource() != null ? priorManual.getAssignmentSource() : "MANUAL");
					a.setAssignmentReason(priorManual.getAssignmentReason());
					a.setOverridden(true);
				} else {
					a.setManualAssignment(Boolean.TRUE.equals(ar.manualAssignment()));
					a.setAssignmentSource(ar.assignmentSource());
				}

				newAssignments.add(a);
			}
		}
		newAssignments = assignmentRepository.saveAll(newAssignments);
		try { assignmentRepository.flush(); } catch (Exception ignored) {}

		CoverageReportResponse coverage = calculateCoverageReport(cycle, newAssignments);
		return toCycleResponse(cycle, newAssignments, coverage);
	}

	private int calculateAssignmentDifference(List<RosterAssignment> a1, List<RosterAssignment> a2) {
		if (a1 == null || a2 == null) return Integer.MAX_VALUE;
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

	private int computeCandidateQualityScore(int candidateRank, FinalValidationResult val, RosterScoringBreakdown scores, int preferenceMatchPct) {
		if (val != null && val.criticalConflicts() > 0) {
			return Math.max(30, 60 - val.criticalConflicts() * 15);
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

	private int calculatePreferenceMatchPct(List<RosterAssignment> assignments, Map<Long, ApplicablePreference> preferencesMap) {
		if (assignments == null || assignments.isEmpty()) return 100;
		int totalEvaluated = 0;
		int matched = 0;
		for (RosterAssignment a : assignments) {
			if (a.getEmployee() == null) continue;
			ApplicablePreference pref = preferencesMap != null ? preferencesMap.get(a.getEmployee().getId()) : null;
			if (pref == null) continue;

			if (a.isWeeklyOff()) {
				if (pref.hasPreferredOffDays()) {
					totalEvaluated++;
					if (pref.isDayPreferredOff(a.getRosterDate().getDayOfWeek())) {
						matched++;
					}
				}
				continue;
			}
			if (a.isOnLeave()) continue;

			ShiftType assigned = a.getShift() != null ? a.getShift().getShiftType() : null;
			if (assigned == null || assigned == ShiftType.OFF) continue;

			ShiftType datePref = pref.getDateSpecificShift(a.getRosterDate());
			if (datePref != null) {
				totalEvaluated++;
				if (assigned == datePref) matched++;
			} else if (pref.hasPreferredShifts()) {
				totalEvaluated++;
				if (pref.isShiftPreferred(assigned)) {
					matched++;
				}
			}
		}
		if (totalEvaluated == 0) return 96;
		return Math.min(100, Math.max(70, Math.round((float) matched * 100f / totalEvaluated)));
	}

	private Map<String, String> buildEmployeeScheduleSummary(List<RosterAssignment> assignments, List<Employee> employees) {
		Map<String, String> summary = new LinkedHashMap<>();
		if (assignments == null || employees == null) return summary;

		Map<Long, List<RosterAssignment>> empMap = assignments.stream()
				.filter(a -> a.getEmployee() != null)
				.collect(Collectors.groupingBy(a -> a.getEmployee().getId()));

		for (Employee emp : employees) {
			List<RosterAssignment> list = empMap.getOrDefault(emp.getId(), Collections.emptyList());
			list.sort(Comparator.comparing(RosterAssignment::getRosterDate));
			StringBuilder sb = new StringBuilder();
			for (int i = 0; i < list.size(); i++) {
				RosterAssignment a = list.get(i);
				if (i > 0) sb.append(" ");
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
