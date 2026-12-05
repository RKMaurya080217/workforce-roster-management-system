package com.weeklyroster.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import java.time.LocalTime;

public record ShiftResponse(
        Long id,
        ShiftType shiftType,
        int capacity,
        int feasibleCapacity,
        boolean active,
        LocalTime startTime,
        LocalTime endTime,
        boolean overnight,
        String timingDisplay
) {
    public ShiftResponse(
            Long id,
            ShiftType shiftType,
            int capacity,
            boolean active,
            LocalTime startTime,
            LocalTime endTime,
            boolean overnight,
            String timingDisplay
    ) {
        this(id, shiftType, capacity, capacity, active, startTime, endTime, overnight, timingDisplay);
    }

    @JsonProperty("durationMinutes")
    public long durationMinutes() {
        return Shift.computeDurationMinutes(shiftType, startTime, endTime, overnight);
    }

    @JsonProperty("durationDisplay")
    public String durationDisplay() {
        long mins = durationMinutes();
        if (mins <= 0) return "0h";
        long h = mins / 60;
        long m = mins % 60;
        return m == 0 ? (h + "h") : (h + "h " + m + "m");
    }
}
