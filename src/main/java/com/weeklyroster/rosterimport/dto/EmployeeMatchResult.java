package com.weeklyroster.rosterimport.dto;

import com.weeklyroster.rosterimport.validation.EmployeeMatchStatus;
import java.util.List;

/**
 * Safe employee resolution outcome; fuzzy and ambiguous matches are never auto-confirmed.
 */
public record EmployeeMatchResult(
        EmployeeMatchStatus status,
        Long matchedEmployeeId,
        String matchedEmployeeCode,
        String matchedEmployeeName,
        double confidenceScore,
        List<EmployeeCandidateMatch> candidates,
        String warningMessage
) {
}
