package com.weeklyroster.rosterimport.validation;

/**
 * Confidence category assigned during extraction (distinct from business validation validity).
 */
public enum ImportConfidenceLevel {
    HIGH,
    MEDIUM,
    LOW,
    UNKNOWN
}
