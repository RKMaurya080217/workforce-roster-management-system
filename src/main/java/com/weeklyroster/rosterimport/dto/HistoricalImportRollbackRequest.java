package com.weeklyroster.rosterimport.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Rollback request DTO requiring an explicit Admin reason for batch reversal.
 */
public record HistoricalImportRollbackRequest(
        Long expectedVersion,
        @NotBlank(message = "Rollback reason is mandatory")
        @Size(max = 500, message = "Rollback reason cannot exceed 500 characters")
        String reason
) {
}
