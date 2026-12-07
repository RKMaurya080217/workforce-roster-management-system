package com.weeklyroster.rosterimport.dto;

import com.weeklyroster.rosterimport.entity.ImportExtractionMethod;
import com.weeklyroster.rosterimport.entity.ImportSourceFormat;
import com.weeklyroster.rosterimport.validation.RosterExtractionValidationResult;
import java.time.LocalDate;
import java.util.List;

/**
 * Complete normalized extraction payload persisted inside a staging batch for Admin review.
 */
public record ExtractedRosterDTO(
        String sourceFilename,
        ImportSourceFormat sourceFormat,
        ImportExtractionMethod extractionMethod,
        List<String> sheetNames,
        List<LocalDate> detectedDates,
        List<NormalizedRosterRowDTO> rows,
        RosterExtractionValidationResult validationResult,
        DocumentExtractionMetadataDTO sourceMetadata,
        List<SourcePageSummaryDTO> sourcePages
) {
    public ExtractedRosterDTO(
            String sourceFilename,
            ImportSourceFormat sourceFormat,
            ImportExtractionMethod extractionMethod,
            List<String> sheetNames,
            List<LocalDate> detectedDates,
            List<NormalizedRosterRowDTO> rows,
            RosterExtractionValidationResult validationResult
    ) {
        this(sourceFilename, sourceFormat, extractionMethod, sheetNames, detectedDates, rows,
                validationResult, null, List.of());
    }
}
