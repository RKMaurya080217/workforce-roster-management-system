package com.weeklyroster.rosterimport.dto;

import com.weeklyroster.rosterimport.entity.ImportExtractionMethod;
import com.weeklyroster.rosterimport.entity.ImportSourceFormat;

/**
 * Validated, sanitized file payload ready for deterministic CSV or Excel extraction.
 */
public record ValidatedRosterFile(
        String sanitizedFilename,
        ImportSourceFormat sourceFormat,
        ImportExtractionMethod extractionMethod,
        String sha256Hex,
        long fileSizeBytes,
        String detectedContentType,
        byte[] content
) {
}
