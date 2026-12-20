package com.weeklyroster.rosterimport.validation;

/**
 * Standardized validation and review categories for historical roster extraction and staging.
 */
public enum ImportIssueCode {
    UNKNOWN_EMPLOYEE,
    AMBIGUOUS_EMPLOYEE,
    UNKNOWN_SHIFT,
    INVALID_DATE,
    MISSING_DATE,
    MISSING_EMPLOYEE,
    EMPTY_SHIFT_CELL,
    DUPLICATE_ROW,
    INCONSISTENT_TABLE,
    UNSUPPORTED_LAYOUT,
    POTENTIAL_DUPLICATE_UPLOAD,
    OVERLAP_EXISTING_ROSTER,
    INACTIVE_AT_DATE,
    LEAVE_CONFLICT,
    OCR_UNAVAILABLE,
    SCANNED_PAGE_REQUIRES_OCR,
    LOW_CONFIDENCE_EXTRACTION,
    UNREADABLE_CONTENT,
    OVERLAPPING_STAGED_BATCH
}
