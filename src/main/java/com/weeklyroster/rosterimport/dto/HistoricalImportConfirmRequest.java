package com.weeklyroster.rosterimport.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Confirmation request DTO for explicitly committing a verified PENDING_REVIEW batch.
 */
public record HistoricalImportConfirmRequest(
        Long expectedVersion,
        @Size(max = 500, message = "Confirmation notes cannot exceed 500 characters")
        String confirmationNotes,
        Boolean acknowledgeWarnings
) {
}
