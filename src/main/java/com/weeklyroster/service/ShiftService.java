package com.weeklyroster.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weeklyroster.dto.request.UpdateShiftRequest;
import com.weeklyroster.dto.response.ShiftResponse;
import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.exception.ResourceNotFoundException;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.entity.AuditAction;
import com.weeklyroster.repository.ShiftRepository;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.Map;

@Service
public class ShiftService {
    private final ShiftRepository shiftRepository;
    private final EmployeeRepository employeeRepository;
    private final AuditService auditService;

    @Autowired
    public ShiftService(ShiftRepository shiftRepository,
                        EmployeeRepository employeeRepository,
                        @Autowired(required = false) AuditService auditService) {
        this.shiftRepository = shiftRepository;
        this.employeeRepository = employeeRepository;
        this.auditService = auditService;
    }

    public ShiftService(ShiftRepository shiftRepository, EmployeeRepository employeeRepository) {
        this(shiftRepository, employeeRepository, null);
    }

    @Transactional(readOnly = true)
    public List<ShiftResponse> allActive() {
        long activeEmployees = employeeRepository != null ? employeeRepository.countByActiveTrue() : 7;
        return shiftRepository.findByActiveTrueOrderByIdAsc().stream()
                .map(s -> toResponse(s, (int) activeEmployees))
                .toList();
    }

    @Transactional
    public ShiftResponse updateCapacity(Long id, int capacity) {
        return update(id, new UpdateShiftRequest(capacity, null, null, null));
    }

    @Transactional
    public List<ShiftResponse> updateBulkCapacities(Map<String, Integer> capacities) {
        if (capacities == null || capacities.isEmpty()) {
            return allActive();
        }
        for (Map.Entry<String, Integer> entry : capacities.entrySet()) {
            String key = entry.getKey();
            Integer cap = entry.getValue();
            if (cap == null) continue;
            try {
                ShiftType type = ShiftType.valueOf(key.trim().toUpperCase());
                shiftRepository.findByShiftType(type).ifPresent(shift -> {
                    update(shift.getId(), new UpdateShiftRequest(cap, null, null, null));
                });
            } catch (IllegalArgumentException ignored) {
                // Ignore unknown shift type keys gracefully
            }
        }
        return allActive();
    }

    @Transactional
    public ShiftResponse update(Long id, UpdateShiftRequest request) {
        if (request.capacity() != null) {
            if (request.capacity() < 0) {
                throw new BusinessException("Shift capacity cannot be negative");
            }
            if (request.capacity() > 50) {
                throw new BusinessException("Shift capacity cannot exceed 50 employees per shift");
            }
        }

        Shift shift = shiftRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Shift not found with id: " + id));

        boolean hasStart = request.startTime() != null;
        boolean hasEnd = request.endTime() != null;
        if (hasStart != hasEnd) {
            throw new BusinessException("Both start time and end time must be provided when updating shift timings");
        }

        if (hasStart && hasEnd) {
            if (shift.getShiftType() == ShiftType.OFF) {
                throw new BusinessException("Weekly OFF does not have configurable working hours");
            }
            if (request.startTime().equals(request.endTime())) {
                throw new BusinessException("Shift start time and end time cannot be identical");
            }
            boolean crossesMidnight = request.endTime().isBefore(request.startTime());
            boolean resolvedOvernight = crossesMidnight;
            if (request.overnight() != null && request.overnight() != crossesMidnight) {
                if (crossesMidnight) {
                    throw new BusinessException("Shifts ending earlier than start time cross midnight and must be marked overnight");
                }
                throw new BusinessException("Overnight flag cannot be enabled unless end time is earlier than start time");
            }
            long durationMins = Shift.computeDurationMinutes(shift.getShiftType(), request.startTime(), request.endTime(), resolvedOvernight);
            if (durationMins < 60 || durationMins > 16L * 60L) {
                throw new BusinessException("Shift duration must be between 1 hour and 16 hours");
            }
            for (Shift other : shiftRepository.findByActiveTrueOrderByIdAsc()) {
                if (!other.getId().equals(shift.getId())
                        && other.getShiftType() != ShiftType.OFF
                        && request.startTime().equals(other.getStartTime())
                        && request.endTime().equals(other.getEndTime())) {
                    throw new BusinessException("Shift timing conflicts directly with " + other.getShiftType().name() + " shift");
                }
            }

            String oldTiming = shift.getTimingDisplay();
            shift.setStartTime(request.startTime());
            shift.setEndTime(request.endTime());
            shift.setOvernight(resolvedOvernight);

            if (auditService != null && !oldTiming.equals(shift.getTimingDisplay())) {
                try {
                    auditService.log(
                            AuditAction.SHIFT_CAPACITY_UPDATED,
                            "SHIFT",
                            shift.getId(),
                            null,
                            null,
                            null,
                            "timing=" + oldTiming,
                            "timing=" + shift.getTimingDisplay(),
                            "Shift " + shift.getShiftType() + " timings updated to " + shift.getTimingDisplay(),
                            "MANUAL"
                    );
                } catch (Exception ignored) {
                    // Non-fatal audit log protection
                }
            }
        } else if (request.overnight() != null && shift.getShiftType() != ShiftType.OFF) {
            if (shift.getStartTime() != null && shift.getEndTime() != null) {
                boolean crossesMidnight = shift.getEndTime().isBefore(shift.getStartTime());
                if (request.overnight() != crossesMidnight) {
                    throw new BusinessException("Overnight setting must match start/end time crossing midnight");
                }
            }
            shift.setOvernight(request.overnight());
        }

        if (request.capacity() != null) {
            int oldCap = shift.getCapacity();
            shift.setCapacity(request.capacity());
            if (auditService != null && oldCap != request.capacity()) {
                try {
                    auditService.log(
                            AuditAction.SHIFT_CAPACITY_UPDATED,
                            "SHIFT",
                            shift.getId(),
                            null,
                            null,
                            null,
                            "capacity=" + oldCap,
                            "capacity=" + request.capacity(),
                            "Shift " + shift.getShiftType() + " capacity updated to " + request.capacity(),
                            "MANUAL"
                    );
                } catch (Exception ignored) {
                    // Non-fatal audit log protection
                }
            }
        }

        Shift persisted = shiftRepository.save(shift);
        if (persisted != null) {
            shift = persisted;
        }
        long activeEmployees = employeeRepository != null ? employeeRepository.countByActiveTrue() : 7;
        return toResponse(shift, (int) activeEmployees);
    }

    @Transactional
    public List<ShiftResponse> resetDefaultTimings() {
        for (Shift shift : shiftRepository.findByActiveTrueOrderByIdAsc()) {
            ShiftType type = shift.getShiftType();
            String oldTiming = shift.getTimingDisplay();
            if (type == ShiftType.MORNING) {
                shift.setStartTime(java.time.LocalTime.of(7, 0));
                shift.setEndTime(java.time.LocalTime.of(15, 0));
                shift.setOvernight(false);
            } else if (type == ShiftType.GENERAL) {
                shift.setStartTime(java.time.LocalTime.of(9, 30));
                shift.setEndTime(java.time.LocalTime.of(18, 0));
                shift.setOvernight(false);
            } else if (type == ShiftType.EVENING) {
                shift.setStartTime(java.time.LocalTime.of(14, 0));
                shift.setEndTime(java.time.LocalTime.of(22, 0));
                shift.setOvernight(false);
            } else if (type == ShiftType.NIGHT) {
                shift.setStartTime(java.time.LocalTime.of(22, 0));
                shift.setEndTime(java.time.LocalTime.of(7, 0));
                shift.setOvernight(true);
            } else if (type == ShiftType.OFF) {
                shift.setStartTime(null);
                shift.setEndTime(null);
                shift.setOvernight(false);
            }
            shiftRepository.save(shift);
            if (auditService != null && !oldTiming.equals(shift.getTimingDisplay())) {
                try {
                    auditService.log(
                            AuditAction.SHIFT_CAPACITY_UPDATED,
                            "SHIFT",
                            shift.getId(),
                            null,
                            null,
                            null,
                            "timing=" + oldTiming,
                            "timing=" + shift.getTimingDisplay(),
                            "Shift " + type + " timings restored to default: " + shift.getTimingDisplay(),
                            "MANUAL"
                    );
                } catch (Exception ignored) {}
            }
        }
        return allActive();
    }

    public ShiftResponse toResponse(Shift shift) {
        return toResponse(shift, 7);
    }

    public ShiftResponse toResponse(Shift shift, int activeEmployees) {
        int feasible = calculateFeasibleCapacity(shift.getShiftType(), shift.getCapacity(), activeEmployees);
        return new ShiftResponse(
                shift.getId(),
                shift.getShiftType(),
                shift.getCapacity(),
                feasible,
                shift.isActive(),
                shift.getStartTime(),
                shift.getEndTime(),
                shift.isOvernight(),
                shift.getTimingDisplay()
        );
    }

    private int calculateFeasibleCapacity(ShiftType type, int configuredCapacity, int activeEmployees) {
        if (type == ShiftType.OFF || configuredCapacity <= 0) return 0;
        int dailyWorking = Math.max(1, activeEmployees - 1);
        return Math.min(configuredCapacity, dailyWorking);
    }
}
