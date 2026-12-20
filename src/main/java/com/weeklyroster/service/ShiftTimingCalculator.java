package com.weeklyroster.service;

import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/**
 * Pure stateless shift timing and rest-duration calculator extracted from {@link RosterService}.
 * Holds no Spring state and no repository dependencies.
 */
public final class ShiftTimingCalculator {

    public static final int MIN_REST_HOURS = 12;

    private ShiftTimingCalculator() {
    }

    public static LocalDateTime calculateShiftStartDateTime(LocalDate date, Shift shift) {
        if (date == null || shift == null || shift.getShiftType() == ShiftType.OFF) {
            return null;
        }
        LocalTime start = shift.getStartTime() != null ? shift.getStartTime() : defaultStartTime(shift.getShiftType());
        if (start == null) {
            return null;
        }
        return LocalDateTime.of(date, start);
    }

    public static LocalDateTime calculateShiftEndDateTime(LocalDate date, Shift shift) {
        if (date == null || shift == null || shift.getShiftType() == ShiftType.OFF) {
            return null;
        }
        LocalTime start = shift.getStartTime() != null ? shift.getStartTime() : defaultStartTime(shift.getShiftType());
        LocalTime end = shift.getEndTime() != null ? shift.getEndTime() : defaultEndTime(shift.getShiftType());
        if (start == null || end == null) {
            return null;
        }
        boolean overnight = shift.isOvernight() || end.isBefore(start);
        return overnight ? LocalDateTime.of(date.plusDays(1), end) : LocalDateTime.of(date, end);
    }

    public static Duration calculateRestDuration(LocalDate prevDate, Shift prevShift, LocalDate nextDate, Shift nextShift) {
        if (prevDate == null || prevShift == null || prevShift.getShiftType() == ShiftType.OFF
                || nextDate == null || nextShift == null || nextShift.getShiftType() == ShiftType.OFF) {
            return Duration.ofHours(48); // Full rest
        }
        LocalDateTime prevEnd = calculateShiftEndDateTime(prevDate, prevShift);
        LocalDateTime nextStart = calculateShiftStartDateTime(nextDate, nextShift);
        if (prevEnd == null || nextStart == null) {
            return Duration.ofHours(48);
        }
        return Duration.between(prevEnd, nextStart);
    }

    public static boolean hasMinimumRest(LocalDate prevDate, Shift prevShift, LocalDate nextDate, Shift nextShift) {
        if (prevDate == null || prevShift == null || prevShift.getShiftType() == ShiftType.OFF
                || nextDate == null || nextShift == null || nextShift.getShiftType() == ShiftType.OFF) {
            return true;
        }
        Duration rest = calculateRestDuration(prevDate, prevShift, nextDate, nextShift);
        return !rest.isNegative() && rest.toMinutes() >= (MIN_REST_HOURS * 60);
    }

    public static LocalTime defaultStartTime(ShiftType type) {
        return switch (type) {
            case MORNING -> LocalTime.of(7, 0);
            case GENERAL -> LocalTime.of(9, 30);
            case EVENING -> LocalTime.of(14, 0);
            case NIGHT -> LocalTime.of(22, 0);
            case OFF -> null;
        };
    }

    public static LocalTime defaultEndTime(ShiftType type) {
        return switch (type) {
            case MORNING -> LocalTime.of(15, 0);
            case GENERAL -> LocalTime.of(18, 0);
            case EVENING -> LocalTime.of(22, 0);
            case NIGHT -> LocalTime.of(7, 0);
            case OFF -> null;
        };
    }
}
