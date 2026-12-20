package com.weeklyroster.rosterimport.validation;

/**
 * Outcome of safe employee matching against WRMS employee records.
 */
public enum EmployeeMatchStatus {
    EXACT_CODE,
    EXACT_EMAIL,
    EXACT_NAME,
    FUZZY_SUGGESTION,
    AMBIGUOUS,
    UNMATCHED
}
