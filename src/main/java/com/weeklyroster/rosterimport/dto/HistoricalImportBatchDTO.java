package com.weeklyroster.rosterimport.dto;

import com.weeklyroster.rosterimport.entity.ImportBatchStatus;
import com.weeklyroster.rosterimport.entity.ImportExtractionMethod;
import com.weeklyroster.rosterimport.entity.ImportSourceFormat;
import com.weeklyroster.rosterimport.validation.RosterExtractionValidationResult;
import java.time.LocalDateTime;

/**
 * Externalized view of a persisted historical import staging batch.
 */
public record HistoricalImportBatchDTO(
        Long id,
        String batchCode,
        String sourceFilename,
        ImportSourceFormat sourceFormat,
        String sourceSha256,
        long fileSizeBytes,
        ImportExtractionMethod extractionMethod,
        ImportBatchStatus status,
        String uploadedBy,
        LocalDateTime uploadedAt,
        String confirmedBy,
        LocalDateTime confirmedAt,
        int importedCyclesCount,
        int importedAssignmentsCount,
        String notes,
        ExtractedRosterDTO extractedRoster,
        RosterExtractionValidationResult validationResult
) {
}
