package com.weeklyroster.rosterimport.entity;

/**
 * Deterministic extraction engine used to parse the staged historical roster file.
 */
public enum ImportExtractionMethod {
    CSV_PARSER,
    APACHE_POI
}
