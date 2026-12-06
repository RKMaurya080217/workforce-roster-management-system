package com.weeklyroster.service;

import com.weeklyroster.dto.request.ApplyLeaveRequest;
import com.weeklyroster.dto.request.CancelLeaveRequest;
import com.weeklyroster.dto.request.LeaveDecisionRequest;
import com.weeklyroster.dto.request.ModifyLeaveRequest;
import com.weeklyroster.dto.response.LeaveResponse;
import com.weeklyroster.entity.ActivityCategory;
import com.weeklyroster.entity.ActivityStatus;
import com.weeklyroster.entity.AuditAction;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.LeaveRequest;
import com.weeklyroster.entity.LeaveStatus;
import com.weeklyroster.entity.NotificationType;
import com.weeklyroster.entity.RosterAssignment;
import com.weeklyroster.entity.RosterCycle;
import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.exception.ResourceNotFoundException;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.repository.LeaveRequestRepository;
import com.weeklyroster.repository.RosterAssignmentRepository;
import com.weeklyroster.repository.ShiftRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LeaveService {
    private final LeaveRequestRepository leaveRepository;
    private final EmployeeRepository employeeRepository;
    private final RosterAssignmentRepository assignmentRepository;
    private final ShiftRepository shiftRepository;
    private final AuditService auditService;
    private final NotificationService notificationService;
    private final EmployeeActivityLogService activityLogService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RosterHealthService rosterHealthService;

    @org.springframework.beans.factory.annotation.Autowired
    public LeaveService(LeaveRequestRepository leaveRepository, EmployeeRepository employeeRepository,
                        RosterAssignmentRepository assignmentRepository, ShiftRepository shiftRepository,
                        AuditService auditService, NotificationService notificationService,
                        EmployeeActivityLogService activityLogService) {
        this.leaveRepository = leaveRepository;
        this.employeeRepository = employeeRepository;
        this.assignmentRepository = assignmentRepository;
        this.shiftRepository = shiftRepository;
        this.auditService = auditService;
        this.notificationService = notificationService;
        this.activityLogService = activityLogService;
    }

    public LeaveService(LeaveRequestRepository leaveRepository, EmployeeRepository employeeRepository,
                        RosterAssignmentRepository assignmentRepository, ShiftRepository shiftRepository) {
        this(leaveRepository, employeeRepository, assignmentRepository, shiftRepository, null, null, null);
    }

    @Transactional
    public LeaveResponse apply(ApplyLeaveRequest request) {
        if (request.endDate().isBefore(request.startDate())) {
            throw new BusinessException("Leave end date cannot be before start date");
        }
        Employee employee = employeeRepository.findById(request.employeeId())
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found"));
        if (!employee.isActive()) {
            throw new BusinessException("Inactive employee cannot apply leave");
        }

        verifyEmployeeAccess(employee.getId());

        boolean hasOverlap = leaveRepository.existsOverlappingLeave(
                employee.getId(),
                List.of(LeaveStatus.PENDING, LeaveStatus.APPROVED, LeaveStatus.PENDING_MODIFICATION, LeaveStatus.PENDING_CANCELLATION),
                request.startDate(),
                request.endDate()
        );
        if (hasOverlap) {
            throw new BusinessException("A pending or approved leave request already exists for the requested dates");
        }

        LeaveRequest leave = new LeaveRequest();
        leave.setEmployee(employee);
        leave.setStartDate(request.startDate());
        leave.setEndDate(request.endDate());
        leave.setReason(request.reason());
        String reqType = (request.requestType() != null && !request.requestType().isBlank())
                ? request.requestType().trim().toUpperCase()
                : (request.reason() != null && request.reason().toLowerCase().contains("holiday") ? "HOLIDAY_OFF" : "LEAVE");
        leave.setRequestType(reqType);
        leave.setStatus(LeaveStatus.PENDING);
        leave.setRequestedAt(LocalDateTime.now());
        LeaveRequest saved = leaveRepository.save(leave);
        if (saved != null) leave = saved;

        if (auditService != null) {
            auditService.log(AuditAction.LEAVE_APPLIED, "LEAVE_REQUEST", leave.getId(), null,
                    employee.getId(), employee.getFirstName() + " " + employee.getLastName(),
                    null, "PENDING", "Leave application: " + request.reason(), "MANUAL");
        }

        if (activityLogService != null) {
            activityLogService.logEmployeeActivity(
                    employee,
                    ActivityCategory.LEAVE,
                    "LEAVE_APPLIED",
                    ActivityStatus.PENDING,
                    "Leave application submitted for " + request.startDate() + " to " + request.endDate() + " (Reason: " + (request.reason() != null ? request.reason() : "N/A") + ")"
            );
        }

        if (notificationService != null) {
            notificationService.notifyAdmins("New Leave Request",
                    employee.getFirstName() + " " + employee.getLastName() + " applied for leave from " + request.startDate() + " to " + request.endDate(),
                    NotificationType.LEAVE_DECISION, "leaves", leave.getId());
        }

        return toResponse(leave);
    }

    @Transactional
    public LeaveResponse requestModification(Long id, ModifyLeaveRequest request) {
        if (request.newEndDate().isBefore(request.newStartDate())) {
            throw new BusinessException("Leave end date cannot be before start date");
        }

        LeaveRequest leave = leaveRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request not found"));

        verifyEmployeeAccess(leave.getEmployee().getId());

        if (leave.getStatus() != LeaveStatus.APPROVED) {
            throw new BusinessException("Only approved leave requests can be modified. Current status: " + leave.getStatus());
        }

        boolean hasOverlap = leaveRepository.existsOverlappingLeaveExcludingId(
                leave.getEmployee().getId(),
                List.of(LeaveStatus.PENDING, LeaveStatus.APPROVED, LeaveStatus.PENDING_MODIFICATION, LeaveStatus.PENDING_CANCELLATION),
                request.newStartDate(),
                request.newEndDate(),
                leave.getId()
        );
        if (hasOverlap) {
            throw new BusinessException("Another active leave request already exists overlapping the requested new dates");
        }

        leave.setPendingStartDate(request.newStartDate());
        leave.setPendingEndDate(request.newEndDate());
        leave.setModificationReason(request.reason());
        leave.setModifiedAt(LocalDateTime.now());
        leave.setStatus(LeaveStatus.PENDING_MODIFICATION);
        LeaveRequest savedMod = leaveRepository.save(leave);
        if (savedMod != null) leave = savedMod;

        if (auditService != null) {
            auditService.log(AuditAction.LEAVE_MODIFIED, "LEAVE_REQUEST", leave.getId(), null,
                    leave.getEmployee().getId(), leave.getEmployee().getFirstName() + " " + leave.getEmployee().getLastName(),
                    leave.getStartDate() + " to " + leave.getEndDate(),
                    request.newStartDate() + " to " + request.newEndDate(),
                    "Modification request: " + request.reason(), "MANUAL");
        }

        if (activityLogService != null) {
            activityLogService.logEmployeeActivity(
                    leave.getEmployee(),
                    ActivityCategory.LEAVE,
                    "LEAVE_MODIFICATION_REQUESTED",
                    ActivityStatus.PENDING,
                    "Leave modification request submitted for " + request.newStartDate() + " to " + request.newEndDate() + " (Reason: " + (request.reason() != null ? request.reason() : "N/A") + ")"
            );
        }

        if (notificationService != null) {
            notificationService.notifyAdmins("Leave Modification Requested",
                    leave.getEmployee().getFirstName() + " " + leave.getEmployee().getLastName() + " requested to modify leave to " + request.newStartDate() + " to " + request.newEndDate(),
                    NotificationType.LEAVE_DECISION, "leaves", leave.getId());
        }

        return toResponse(leave);
    }

    @Transactional
    public LeaveResponse requestCancellation(Long id, CancelLeaveRequest request) {
        LeaveRequest leave = leaveRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request not found"));

        verifyEmployeeAccess(leave.getEmployee().getId());

        if (leave.getStatus() != LeaveStatus.APPROVED && leave.getStatus() != LeaveStatus.PENDING_MODIFICATION) {
            throw new BusinessException("Only approved leave requests can be cancelled. Current status: " + leave.getStatus());
        }

        leave.setCancellationReason(request.reason());
        leave.setModifiedAt(LocalDateTime.now());
        leave.setStatus(LeaveStatus.PENDING_CANCELLATION);
        LeaveRequest savedCanc = leaveRepository.save(leave);
        if (savedCanc != null) leave = savedCanc;

        if (auditService != null) {
            auditService.log(AuditAction.LEAVE_CANCELLED, "LEAVE_REQUEST", leave.getId(), null,
                    leave.getEmployee().getId(), leave.getEmployee().getFirstName() + " " + leave.getEmployee().getLastName(),
                    "APPROVED", "PENDING_CANCELLATION",
                    "Cancellation request: " + request.reason(), "MANUAL");
        }

        if (activityLogService != null) {
            activityLogService.logEmployeeActivity(
                    leave.getEmployee(),
                    ActivityCategory.LEAVE,
                    "LEAVE_CANCELLATION_REQUESTED",
                    ActivityStatus.PENDING,
                    "Leave cancellation request submitted for " + leave.getStartDate() + " to " + leave.getEndDate() + " (Reason: " + (request.reason() != null ? request.reason() : "N/A") + ")"
            );
        }

        if (notificationService != null) {
            notificationService.notifyAdmins("Leave Cancellation Requested",
                    leave.getEmployee().getFirstName() + " " + leave.getEmployee().getLastName() + " requested to cancel approved leave.",
                    NotificationType.LEAVE_DECISION, "leaves", leave.getId());
        }

        return toResponse(leave);
    }

    @Transactional(readOnly = true)
    public List<LeaveResponse> myLeaves(Long employeeId) {
        verifyEmployeeAccess(employeeId);
        return leaveRepository.findByEmployeeIdOrderByRequestedAtDesc(employeeId).stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public List<LeaveResponse> calendarLeaves(LocalDate startDate, LocalDate endDate) {
        LocalDate effectiveStart = startDate != null ? startDate : LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).minusDays(7);
        LocalDate effectiveEnd = endDate != null ? endDate : effectiveStart.plusMonths(6);
        return leaveRepository.findByStartDateLessThanEqualAndEndDateGreaterThanEqual(effectiveEnd, effectiveStart).stream()
                .filter(l -> l.getStatus() != LeaveStatus.CANCELLED)
                .sorted(java.util.Comparator.comparing(LeaveRequest::getStartDate)
                        .thenComparing(l -> l.getEmployee() != null && l.getEmployee().getId() != null ? l.getEmployee().getId() : 0L))
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<LeaveResponse> pending() {
        return leaveRepository.findByStatusInOrderByRequestedAtAsc(
                List.of(LeaveStatus.PENDING, LeaveStatus.PENDING_MODIFICATION, LeaveStatus.PENDING_CANCELLATION)
        ).stream().map(this::toResponse).toList();
    }

    @Transactional
    public LeaveResponse approve(Long id, LeaveDecisionRequest request) {
        var authentication = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getAuthorities().stream()
                .noneMatch(authority -> authority.getAuthority().equals("ROLE_ADMIN"))) {
            throw new org.springframework.security.access.AccessDeniedException("Only administrators can approve leave requests");
        }

        LeaveRequest leave = leaveRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request not found"));

        if (leave.getStatus() == LeaveStatus.PENDING_MODIFICATION) {
            return approveModification(id, request);
        } else if (leave.getStatus() == LeaveStatus.PENDING_CANCELLATION) {
            return approveCancellation(id, request);
        }

        if (leave.getStatus() == LeaveStatus.APPROVED) {
            throw new BusinessException("Leave request is already approved");
        }
        if (leave.getStatus() == LeaveStatus.REJECTED) {
            throw new BusinessException("Cannot approve a rejected leave request");
        }
        if (leave.getStatus() == LeaveStatus.CANCELLED) {
            throw new BusinessException("Cannot approve a cancelled leave request");
        }

        leave.setStatus(LeaveStatus.APPROVED);
        leave.setAdminRemarks(request != null ? request.remarks() : null);
        leave.setReviewedAt(LocalDateTime.now());

        Shift offShift = shiftRepository.findByShiftType(ShiftType.OFF).orElse(null);
        List<RosterAssignment> affectedAssignments = enforceApprovedLeaveOnAssignments(leave, leave.getStartDate(), leave.getEndDate(), offShift);

        if (auditService != null) {
            auditService.log(AuditAction.LEAVE_APPROVED, "LEAVE_REQUEST", leave.getId(), null,
                    leave.getEmployee().getId(), leave.getEmployee().getFirstName() + " " + leave.getEmployee().getLastName(),
                    "PENDING", "APPROVED", "Admin approved leave request: " + (request != null ? request.remarks() : ""), "MANUAL");
        }

        if (activityLogService != null) {
            activityLogService.logEmployeeActivity(
                    leave.getEmployee(),
                    ActivityCategory.LEAVE,
                    "LEAVE_APPROVED",
                    ActivityStatus.SUCCESS,
                    "Leave request for " + leave.getStartDate() + " to " + leave.getEndDate() + " was approved by administrator."
            );
        }

        if (notificationService != null) {
            notificationService.notifyEmployee(leave.getEmployee(), "Leave Request Approved",
                    "Your leave request for " + leave.getStartDate() + " to " + leave.getEndDate() + " has been approved.",
                    NotificationType.LEAVE_DECISION, "leaves", leave.getId());
        }

        return toResponse(leave);
    }

    @Transactional
    public LeaveResponse reject(Long id, LeaveDecisionRequest request) {
        var authentication = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getAuthorities().stream()
                .noneMatch(authority -> authority.getAuthority().equals("ROLE_ADMIN"))) {
            throw new org.springframework.security.access.AccessDeniedException("Only administrators can reject leave requests");
        }

        LeaveRequest leave = leaveRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request not found"));

        if (leave.getStatus() == LeaveStatus.PENDING_MODIFICATION) {
            return rejectModification(id, request);
        } else if (leave.getStatus() == LeaveStatus.PENDING_CANCELLATION) {
            return rejectCancellation(id, request);
        }

        if (leave.getStatus() == LeaveStatus.APPROVED) {
            throw new BusinessException("Cannot reject an already approved leave request");
        }
        if (leave.getStatus() == LeaveStatus.REJECTED) {
            throw new BusinessException("Leave request is already rejected");
        }
        if (leave.getStatus() == LeaveStatus.CANCELLED) {
            throw new BusinessException("Cannot reject a cancelled leave request");
        }

        leave.setStatus(LeaveStatus.REJECTED);
        leave.setAdminRemarks(request != null ? request.remarks() : null);
        leave.setReviewedAt(LocalDateTime.now());

        if (auditService != null) {
            auditService.log(AuditAction.LEAVE_REJECTED, "LEAVE_REQUEST", leave.getId(), null,
                    leave.getEmployee().getId(), leave.getEmployee().getFirstName() + " " + leave.getEmployee().getLastName(),
                    "PENDING", "REJECTED", "Admin rejected leave request: " + (request != null ? request.remarks() : ""), "MANUAL");
        }

        if (activityLogService != null) {
            activityLogService.logEmployeeActivity(
                    leave.getEmployee(),
                    ActivityCategory.LEAVE,
                    "LEAVE_REJECTED",
                    ActivityStatus.FAILED,
                    "Leave request for " + leave.getStartDate() + " to " + leave.getEndDate() + " was rejected by administrator." + (request != null && request.remarks() != null ? " Remarks: " + request.remarks() : "")
            );
        }

        if (notificationService != null) {
            notificationService.notifyEmployee(leave.getEmployee(), "Leave Request Rejected",
                    "Your leave request for " + leave.getStartDate() + " to " + leave.getEndDate() + " was rejected." + (request != null && request.remarks() != null ? " Remarks: " + request.remarks() : ""),
                    NotificationType.LEAVE_DECISION, "leaves", leave.getId());
        }

        return toResponse(leave);
    }

    @Transactional
    public LeaveResponse approveModification(Long id, LeaveDecisionRequest request) {
        LeaveRequest leave = leaveRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request not found"));

        if (leave.getStatus() != LeaveStatus.PENDING_MODIFICATION) {
            throw new BusinessException("Leave request is not in pending modification state");
        }

        if (leave.getOriginalStartDate() == null) {
            leave.setOriginalStartDate(leave.getStartDate());
        }
        if (leave.getOriginalEndDate() == null) {
            leave.setOriginalEndDate(leave.getEndDate());
        }

        LocalDate oldStart = leave.getStartDate();
        LocalDate oldEnd = leave.getEndDate();
        LocalDate newStart = leave.getPendingStartDate();
        LocalDate newEnd = leave.getPendingEndDate();

        leave.setStartDate(newStart);
        leave.setEndDate(newEnd);
        leave.setPendingStartDate(null);
        leave.setPendingEndDate(null);
        leave.setStatus(LeaveStatus.APPROVED);
        leave.setAdminRemarks(request != null ? request.remarks() : "Modification approved");
        leave.setReviewedAt(LocalDateTime.now());

        Shift offShift = shiftRepository.findByShiftType(ShiftType.OFF).orElse(null);

        // Synchronize Roster Assignments
        // 1. Check assignments in old date range
        List<RosterAssignment> oldAssignments = assignmentRepository
                .findByEmployeeIdAndRosterDateBetween(leave.getEmployee().getId(), oldStart, oldEnd);
        for (RosterAssignment assignment : oldAssignments) {
            LocalDate d = assignment.getRosterDate();
            boolean stillInLeave = !d.isBefore(newStart) && !d.isAfter(newEnd);
            if (!stillInLeave) {
                restoreAssignmentAfterLeaveRemoval(assignment, offShift);
            } else {
                if (!assignment.isOnLeave() && assignment.getShift() != null
                        && assignment.getShift().getShiftType() != ShiftType.OFF
                        && assignment.getPreviousShiftType() == null) {
                    assignment.setPreviousShiftType(assignment.getShift().getShiftType());
                }
                assignment.setOnLeave(true);
                assignment.setWeeklyOff(false);
                if (offShift != null) {
                    assignment.setShift(offShift);
                }
            }
        }
        if (!oldAssignments.isEmpty()) {
            assignmentRepository.saveAll(oldAssignments);
        }

        // 2. Check assignments in new date range and revalidate any impacted roster cycles
        enforceApprovedLeaveOnAssignments(leave, newStart, newEnd, offShift);

        if (auditService != null) {
            auditService.log(AuditAction.LEAVE_APPROVED, "LEAVE_REQUEST", leave.getId(), null,
                    leave.getEmployee().getId(), leave.getEmployee().getFirstName() + " " + leave.getEmployee().getLastName(),
                    oldStart + " to " + oldEnd, newStart + " to " + newEnd, "Admin approved leave modification", "MANUAL");
        }

        if (activityLogService != null) {
            activityLogService.logEmployeeActivity(
                    leave.getEmployee(),
                    ActivityCategory.LEAVE,
                    "LEAVE_MODIFIED",
                    ActivityStatus.SUCCESS,
                    "Leave modification approved. New dates: " + newStart + " to " + newEnd + "."
            );
        }

        if (notificationService != null) {
            notificationService.notifyEmployee(leave.getEmployee(), "Leave Modification Approved",
                    "Your leave dates have been updated to " + newStart + " to " + newEnd + ".",
                    NotificationType.LEAVE_DECISION, "leaves", leave.getId());
        }

        return toResponse(leave);
    }

    @Transactional
    public LeaveResponse rejectModification(Long id, LeaveDecisionRequest request) {
        LeaveRequest leave = leaveRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request not found"));

        if (leave.getStatus() != LeaveStatus.PENDING_MODIFICATION) {
            throw new BusinessException("Leave request is not in pending modification state");
        }

        leave.setPendingStartDate(null);
        leave.setPendingEndDate(null);
        leave.setStatus(LeaveStatus.APPROVED);
        leave.setAdminRemarks(request != null ? request.remarks() : "Modification rejected");
        leave.setReviewedAt(LocalDateTime.now());

        if (auditService != null) {
            auditService.log(AuditAction.LEAVE_REJECTED, "LEAVE_REQUEST", leave.getId(), null,
                    leave.getEmployee().getId(), leave.getEmployee().getFirstName() + " " + leave.getEmployee().getLastName(),
                    "PENDING_MODIFICATION", "APPROVED", "Admin rejected leave modification", "MANUAL");
        }

        if (activityLogService != null) {
            activityLogService.logEmployeeActivity(
                    leave.getEmployee(),
                    ActivityCategory.LEAVE,
                    "LEAVE_MODIFICATION_REJECTED",
                    ActivityStatus.FAILED,
                    "Leave modification request was rejected by administrator. Original dates remain active."
            );
        }

        if (notificationService != null) {
            notificationService.notifyEmployee(leave.getEmployee(), "Leave Modification Rejected",
                    "Your request to modify leave dates was rejected. Original dates remain intact.",
                    NotificationType.LEAVE_DECISION, "leaves", leave.getId());
        }

        return toResponse(leave);
    }

    @Transactional
    public LeaveResponse approveCancellation(Long id, LeaveDecisionRequest request) {
        LeaveRequest leave = leaveRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request not found"));

        if (leave.getStatus() != LeaveStatus.PENDING_CANCELLATION && leave.getStatus() != LeaveStatus.APPROVED) {
            throw new BusinessException("Leave request is not in pending cancellation state");
        }

        leave.setStatus(LeaveStatus.CANCELLED);
        leave.setAdminRemarks(request != null ? request.remarks() : "Cancellation approved");
        leave.setReviewedAt(LocalDateTime.now());

        Shift offShift = shiftRepository.findByShiftType(ShiftType.OFF).orElse(null);
        List<RosterAssignment> affectedAssignments = assignmentRepository
                .findByEmployeeIdAndRosterDateBetween(leave.getEmployee().getId(), leave.getStartDate(), leave.getEndDate());
        for (RosterAssignment assignment : affectedAssignments) {
            restoreAssignmentAfterLeaveRemoval(assignment, offShift);
        }
        if (!affectedAssignments.isEmpty()) {
            assignmentRepository.saveAll(affectedAssignments);
        }

        if (auditService != null) {
            auditService.log(AuditAction.LEAVE_CANCELLED, "LEAVE_REQUEST", leave.getId(), null,
                    leave.getEmployee().getId(), leave.getEmployee().getFirstName() + " " + leave.getEmployee().getLastName(),
                    "APPROVED", "CANCELLED", "Admin approved leave cancellation", "MANUAL");
        }

        if (activityLogService != null) {
            activityLogService.logEmployeeActivity(
                    leave.getEmployee(),
                    ActivityCategory.LEAVE,
                    "LEAVE_CANCELLED",
                    ActivityStatus.SUCCESS,
                    "Leave cancellation approved. Leave from " + leave.getStartDate() + " to " + leave.getEndDate() + " has been cancelled."
            );
        }

        if (notificationService != null) {
            notificationService.notifyEmployee(leave.getEmployee(), "Leave Cancellation Approved",
                    "Your leave request has been cancelled.",
                    NotificationType.LEAVE_DECISION, "leaves", leave.getId());
        }

        return toResponse(leave);
    }

    private void restoreAssignmentAfterLeaveRemoval(RosterAssignment assignment, Shift offShift) {
        assignment.setOnLeave(false);
        ShiftType prev = assignment.getPreviousShiftType();
        if (prev != null && prev != ShiftType.OFF) {
            Shift restored = shiftRepository.findByShiftType(prev).orElse(null);
            if (restored != null) {
                assignment.setShift(restored);
                assignment.setWeeklyOff(false);
                assignment.setAssignmentReason("Restored (" + prev.name() + ") after leave removal");
                return;
            }
        }
        // Fallback safely to GENERAL (weekday/working shift) or Weekly Off cleanly — never leave OFF with weeklyOff=false
        Shift general = shiftRepository.findByShiftType(ShiftType.GENERAL).orElse(null);
        if (general != null && (prev == null || prev != ShiftType.OFF)) {
            assignment.setShift(general);
            assignment.setWeeklyOff(false);
            assignment.setAssignmentReason("Assigned GENERAL after leave cancellation");
        } else {
            if (offShift != null) {
                assignment.setShift(offShift);
            }
            assignment.setWeeklyOff(true);
            assignment.setAssignmentReason("Weekly Off (Leave Cancelled)");
        }
    }

    @Transactional
    public LeaveResponse rejectCancellation(Long id, LeaveDecisionRequest request) {
        LeaveRequest leave = leaveRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request not found"));

        if (leave.getStatus() != LeaveStatus.PENDING_CANCELLATION) {
            throw new BusinessException("Leave request is not in pending cancellation state");
        }

        leave.setStatus(LeaveStatus.APPROVED);
        leave.setAdminRemarks(request != null ? request.remarks() : "Cancellation rejected");
        leave.setReviewedAt(LocalDateTime.now());

        if (auditService != null) {
            auditService.log(AuditAction.LEAVE_REJECTED, "LEAVE_REQUEST", leave.getId(), null,
                    leave.getEmployee().getId(), leave.getEmployee().getFirstName() + " " + leave.getEmployee().getLastName(),
                    "PENDING_CANCELLATION", "APPROVED", "Admin rejected leave cancellation", "MANUAL");
        }

        if (activityLogService != null) {
            activityLogService.logEmployeeActivity(
                    leave.getEmployee(),
                    ActivityCategory.LEAVE,
                    "LEAVE_CANCELLATION_REJECTED",
                    ActivityStatus.FAILED,
                    "Leave cancellation was rejected by administrator. Leave remains active."
            );
        }

        if (notificationService != null) {
            notificationService.notifyEmployee(leave.getEmployee(), "Leave Cancellation Rejected",
                    "Your request to cancel leave was rejected. Leave remains active.",
                    NotificationType.LEAVE_DECISION, "leaves", leave.getId());
        }

        return toResponse(leave);
    }

    /**
     * Converts any existing shift or weekly-off assignments overlapping an approved leave
     * into LEAVE entries, clears manual locks on those dates, audits removals, and
     * revalidates impacted roster cycles so admins are alerted to coverage deficits.
     */
    private List<RosterAssignment> enforceApprovedLeaveOnAssignments(LeaveRequest leave, LocalDate startDate, LocalDate endDate, Shift offShift) {
        if (leave == null || leave.getEmployee() == null || startDate == null || endDate == null) {
            return List.of();
        }
        List<RosterAssignment> affectedAssignments = assignmentRepository
                .findByEmployeeIdAndRosterDateBetween(leave.getEmployee().getId(), startDate, endDate);
        if (affectedAssignments == null || affectedAssignments.isEmpty()) {
            return List.of();
        }

        java.util.Map<Long, RosterCycle> impactedCycles = new java.util.LinkedHashMap<>();
        int removedShiftCount = 0;

        for (RosterAssignment assignment : affectedAssignments) {
            boolean hadWorkingShift = !assignment.isOnLeave() && !assignment.isWeeklyOff()
                    && assignment.getShift() != null && assignment.getShift().getShiftType() != ShiftType.OFF;
            ShiftType prevShiftType = (assignment.getShift() != null) ? assignment.getShift().getShiftType() : null;

            if (hadWorkingShift && assignment.getPreviousShiftType() == null) {
                assignment.setPreviousShiftType(prevShiftType);
            }
            if (!assignment.isOnLeave() || assignment.isWeeklyOff() || hadWorkingShift) {
                assignment.setOnLeave(true);
                assignment.setWeeklyOff(false);
                if (offShift != null) {
                    assignment.setShift(offShift);
                }
                assignment.setManualAssignment(false);
                assignment.setOverridden(false);
                assignment.setAssignmentSource("LEAVE");
                assignment.setAssignmentReason("Approved Leave #" + leave.getId());
                if (assignment.getCycle() != null && assignment.getCycle().getId() != null) {
                    impactedCycles.put(assignment.getCycle().getId(), assignment.getCycle());
                }
            }
            if (hadWorkingShift) {
                removedShiftCount++;
                if (auditService != null) {
                    auditService.log(AuditAction.SHIFT_OVERRIDDEN, "ROSTER_ASSIGNMENT", assignment.getId(),
                            assignment.getCycle() != null ? assignment.getCycle().getId() : null,
                            leave.getEmployee().getId(),
                            leave.getEmployee().getFirstName() + " " + leave.getEmployee().getLastName(),
                            prevShiftType != null ? prevShiftType.name() : "SHIFT",
                            "LEAVE",
                            "Removed conflicting shift on " + assignment.getRosterDate() + " due to approved leave #" + leave.getId(),
                            "SYSTEM");
                }
            }
        }

        assignmentRepository.saveAll(affectedAssignments);

        if (rosterHealthService != null && !impactedCycles.isEmpty()) {
            for (RosterCycle cycle : impactedCycles.values()) {
                try {
                    List<RosterAssignment> cycleAssignments = assignmentRepository.findByCycleIdOrderByRosterDateAsc(cycle.getId());
                    var healthReport = rosterHealthService.evaluateHealth(cycle, cycleAssignments);
                    if (healthReport != null && notificationService != null) {
                        List<String> deficitDetails = new java.util.ArrayList<>();
                        if (healthReport.conflicts() != null) {
                            healthReport.conflicts().stream()
                                    .filter(c -> c != null && ("CRITICAL".equalsIgnoreCase(c.severity())
                                            || (c.ruleName() != null && c.ruleName().contains("Deficit"))))
                                    .filter(c -> c.date() == null || (!c.date().isBefore(startDate) && !c.date().isAfter(endDate)))
                                    .limit(5)
                                    .forEach(c -> deficitDetails.add(c.date() + ": " + c.reason()));
                        }
                        if (!deficitDetails.isEmpty() || removedShiftCount > 0 && healthReport.criticalConflictsCount() > 0) {
                            String empName = leave.getEmployee().getFirstName() + " " + leave.getEmployee().getLastName();
                            String summary = deficitDetails.isEmpty()
                                    ? ("Critical roster conflicts detected (" + healthReport.criticalConflictsCount() + ") in cycle #" + cycle.getId())
                                    : String.join("; ", deficitDetails);
                            notificationService.notifyAdmins(
                                    "Leave Impact: Roster Coverage Alert",
                                    "Approved leave for " + empName + " (" + startDate + " to " + endDate
                                            + ") removed " + removedShiftCount + " assigned shift(s) from Roster Cycle #"
                                            + cycle.getId() + ". Revalidation alert: " + summary,
                                    NotificationType.ADMIN_ALERT,
                                    "roster",
                                    cycle.getId()
                            );
                        }
                    }
                } catch (Exception ignored) {
                    // Best-effort revalidation alert during leave approval
                }
            }
        }

        return affectedAssignments;
    }

    public record LeaveAffectedDayImpact(
            LocalDate date,
            String dayOfWeek,
            Long cycleId,
            String cycleStatus,
            String currentAssignment,
            String affectedShift,
            int configuredShiftCapacity,
            int currentShiftAssignedCount,
            int remainingAvailableStaff,
            int minimumRequiredStaff,
            boolean replacementRequired,
            boolean causesShortage,
            String detail
    ) {}

    public record LeaveImpactPreviewResponse(
            Long leaveId,
            Long employeeId,
            String employeeCode,
            String employeeName,
            LocalDate startDate,
            LocalDate endDate,
            String status,
            String requestType,
            boolean hasExistingAssignments,
            boolean replacementRequired,
            int shortageDaysCount,
            String summaryMessage,
            List<LeaveAffectedDayImpact> affectedDays
    ) {}

    /**
     * Read-only staffing impact preview evaluated BEFORE Admin decides to approve or reject
     * a leave request. Does NOT modify leave status or roster assignments.
     */
    @Transactional(readOnly = true)
    public LeaveImpactPreviewResponse previewImpact(Long leaveId) {
        LeaveRequest leave = leaveRepository.findById(leaveId)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request not found"));
        Employee emp = leave.getEmployee();
        LocalDate effectiveStart = (leave.getStatus() == LeaveStatus.PENDING_MODIFICATION && leave.getPendingStartDate() != null)
                ? leave.getPendingStartDate() : leave.getStartDate();
        LocalDate effectiveEnd = (leave.getStatus() == LeaveStatus.PENDING_MODIFICATION && leave.getPendingEndDate() != null)
                ? leave.getPendingEndDate() : leave.getEndDate();

        List<RosterAssignment> empAssignments = assignmentRepository
                .findByEmployeeIdAndRosterDateBetween(emp.getId(), effectiveStart, effectiveEnd);
        java.util.Map<LocalDate, RosterAssignment> empByDate = new java.util.HashMap<>();
        if (empAssignments != null) {
            for (RosterAssignment a : empAssignments) {
                if (a.getRosterDate() != null) empByDate.put(a.getRosterDate(), a);
            }
        }

        List<RosterAssignment> dateWindowAll = assignmentRepository.findByRosterDateBetweenOrderByRosterDateAsc(effectiveStart, effectiveEnd);
        java.util.Map<LocalDate, java.util.Map<ShiftType, Integer>> shiftCountsByDate = new java.util.HashMap<>();
        for (RosterAssignment a : dateWindowAll) {
            if (a.getCycle() != null && a.getCycle().getStatus() == com.weeklyroster.entity.RosterStatus.CANDIDATE) {
                continue;
            }
            if (!a.isWeeklyOff() && !a.isOnLeave() && a.getShift() != null && a.getShift().getShiftType() != ShiftType.OFF) {
                shiftCountsByDate
                        .computeIfAbsent(a.getRosterDate(), k -> new java.util.EnumMap<>(ShiftType.class))
                        .merge(a.getShift().getShiftType(), 1, Integer::sum);
            }
        }

        java.util.Map<ShiftType, Shift> shiftDefs = new java.util.EnumMap<>(ShiftType.class);
        for (Shift s : shiftRepository.findByActiveTrueOrderByIdAsc()) {
            if (s.getShiftType() != null) shiftDefs.put(s.getShiftType(), s);
        }

        List<LeaveAffectedDayImpact> affectedDays = new java.util.ArrayList<>();
        boolean hasExistingAssignments = false;
        boolean anyReplacementRequired = false;
        int shortageDaysCount = 0;

        for (LocalDate d = effectiveStart; !d.isAfter(effectiveEnd); d = d.plusDays(1)) {
            RosterAssignment a = empByDate.get(d);
            String dow = d.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH);
            if (a == null) {
                affectedDays.add(new LeaveAffectedDayImpact(
                        d, dow, null, "NO_ROSTER", "NOT_GENERATED", "NONE",
                        0, 0, 0, 0, false, false,
                        "No roster generated yet for " + d + "; future generation will exclude employee."
                ));
                continue;
            }
            hasExistingAssignments = true;
            Long cid = a.getCycle() != null ? a.getCycle().getId() : null;
            String cStatus = (a.getCycle() != null && a.getCycle().getStatus() != null) ? a.getCycle().getStatus().name() : "UNKNOWN";

            if (a.isOnLeave()) {
                affectedDays.add(new LeaveAffectedDayImpact(
                        d, dow, cid, cStatus, "ON_LEAVE", "NONE",
                        0, 0, 0, 0, false, false, "Already marked On Leave."
                ));
                continue;
            }
            if (a.isWeeklyOff() || a.getShift() == null || a.getShift().getShiftType() == ShiftType.OFF) {
                affectedDays.add(new LeaveAffectedDayImpact(
                        d, dow, cid, cStatus, "WEEKLY_OFF", "OFF",
                        0, 0, 0, 0, false, false, "Scheduled as Weekly OFF; no shift replacement needed."
                ));
                continue;
            }

            ShiftType st = a.getShift().getShiftType();
            Shift def = shiftDefs.getOrDefault(st, a.getShift());
            int cap = def != null ? def.getCapacity() : 0;
            int assigned = shiftCountsByDate.getOrDefault(d, java.util.Collections.emptyMap()).getOrDefault(st, 1);
            int remaining = Math.max(0, assigned - 1);
            int minReq = switch (st) {
                case MORNING, EVENING -> 2;
                case NIGHT -> 1;
                default -> 1;
            };
            boolean causesShortage = remaining < minReq;
            boolean replReq = causesShortage || (st == ShiftType.NIGHT && remaining == 0);
            if (replReq) anyReplacementRequired = true;
            if (causesShortage) shortageDaysCount++;

            String msg = causesShortage
                    ? ("Removing " + emp.getFirstName() + " from " + st + " drops available staff from " + assigned + " to " + remaining + " (minimum required: " + minReq + "). Replacement required.")
                    : ("Removing " + emp.getFirstName() + " from " + st + " leaves " + remaining + " staff available.");

            affectedDays.add(new LeaveAffectedDayImpact(
                    d, dow, cid, cStatus, st.name(), st.name(),
                    cap, assigned, remaining, minReq, replReq, causesShortage, msg
            ));
        }

        String summary = !hasExistingAssignments
                ? "No existing roster generated for these dates. Approving will block future shift assignments."
                : (anyReplacementRequired
                        ? ("Replacement required: " + shortageDaysCount + " day(s) will fall below minimum shift coverage if approved.")
                        : "Conflict detected on existing roster (working/off assignment(s)), remaining shift coverage stays within minimum threshold.");

        return new LeaveImpactPreviewResponse(
                leave.getId(),
                emp.getId(),
                emp.getEmployeeCode(),
                emp.getFirstName() + " " + (emp.getLastName() != null ? emp.getLastName() : ""),
                effectiveStart,
                effectiveEnd,
                leave.getStatus() != null ? leave.getStatus().name() : "UNKNOWN",
                leave.getRequestType() != null ? leave.getRequestType() : "LEAVE",
                hasExistingAssignments,
                anyReplacementRequired,
                shortageDaysCount,
                summary,
                affectedDays
        );
    }

    private void verifyEmployeeAccess(Long targetEmployeeId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            throw new org.springframework.security.access.AccessDeniedException("Authentication required");
        }
        boolean isAdmin = authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"));
        if (!isAdmin) {
            Employee employee = employeeRepository.findByUserUsername(authentication.getName())
                    .orElseThrow(() -> new ResourceNotFoundException("Employee profile not found"));
            if (!employee.getId().equals(targetEmployeeId)) {
                throw new org.springframework.security.access.AccessDeniedException("Access denied: You can only access your own leave requests");
            }
        }
    }

    public LeaveResponse toResponse(LeaveRequest leave) {
        Employee employee = leave.getEmployee();
        return new LeaveResponse(
                leave.getId(),
                employee.getId(),
                employee.getEmployeeCode(),
                employee.getFirstName() + " " + employee.getLastName(),
                leave.getStartDate(),
                leave.getEndDate(),
                leave.getReason(),
                leave.getStatus(),
                leave.getAdminRemarks(),
                leave.getRequestedAt(),
                leave.getReviewedAt(),
                leave.getOriginalStartDate(),
                leave.getOriginalEndDate(),
                leave.getPendingStartDate(),
                leave.getPendingEndDate(),
                leave.getModificationReason(),
                leave.getCancellationReason(),
                leave.getModifiedAt(),
                leave.getRequestType()
        );
    }
}

