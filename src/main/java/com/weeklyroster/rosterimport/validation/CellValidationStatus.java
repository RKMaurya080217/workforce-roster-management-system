package com.weeklyroster.rosterimport.validation;

/**
 * Resolution status for an extracted normalized shift cell.
 */
public enum CellValidationStatus {
    VALID,
    NEEDS_REVIEW,
    AMBIGUOUS,
    UNKNOWN,
    BLANK
}
