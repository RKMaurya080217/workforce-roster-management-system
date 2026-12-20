package com.weeklyroster.dto.request;

import java.util.Map;

/**
 * Optional request body for pre-generation weekly roster creation.
 * Maps employeeId -> ISO date (YYYY-MM-DD) -> "OFF" or "LEAVE".
 */
public record RosterGenerateRequest(
        Map<Long, Map<String, String>> pinnedSlots
) {
}
