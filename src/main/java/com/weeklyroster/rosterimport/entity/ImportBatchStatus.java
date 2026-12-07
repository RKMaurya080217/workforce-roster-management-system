package com.weeklyroster.rosterimport.entity;

/**
 * Lifecycle statuses for a staged historical roster import batch.
 */
public enum ImportBatchStatus {
    PENDING_REVIEW,
    IMPORTED,
    FAILED,
    ROLLED_BACK
}
