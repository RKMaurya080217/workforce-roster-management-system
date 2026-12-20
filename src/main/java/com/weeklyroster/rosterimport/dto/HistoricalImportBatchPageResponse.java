package com.weeklyroster.rosterimport.dto;

import java.util.List;

/**
 * Paginated response wrapper for historical import batch history listings.
 */
public record HistoricalImportBatchPageResponse(
        List<HistoricalImportBatchDTO> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last
) {
}
