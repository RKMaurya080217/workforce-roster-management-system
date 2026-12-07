package com.weeklyroster.rosterimport.entity;

/**
 * Extraction engine used to parse the staged historical roster file.
 */
public enum ImportExtractionMethod {
    CSV_PARSER,
    APACHE_POI,
    PDF_TEXT,
    OCR,
    HYBRID_PDF
}
