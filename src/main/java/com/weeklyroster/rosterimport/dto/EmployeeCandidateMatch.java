package com.weeklyroster.rosterimport.dto;

/**
 * Candidate employee suggestion returned when exact code/email matching does not resolve uniquely.
 */
public record EmployeeCandidateMatch(
        Long employeeId,
        String employeeCode,
        String fullName,
        String email,
        double similarityScore
) {
}
