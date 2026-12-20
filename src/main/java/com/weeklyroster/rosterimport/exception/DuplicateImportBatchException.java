package com.weeklyroster.rosterimport.exception;

import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.rosterimport.entity.ImportBatchStatus;

/**
 * Thrown when a historical roster file with the exact same SHA-256 checksum
 * already exists in an active or completed import batch.
 */
public class DuplicateImportBatchException extends BusinessException {

    private final String existingBatchCode;
    private final ImportBatchStatus existingStatus;
    private final String sha256;

    public DuplicateImportBatchException(String existingBatchCode, ImportBatchStatus existingStatus, String sha256) {
        super("Duplicate upload detected: file checksum matches existing batch "
                + existingBatchCode + " (status: " + existingStatus + ")");
        this.existingBatchCode = existingBatchCode;
        this.existingStatus = existingStatus;
        this.sha256 = sha256;
    }

    public String getExistingBatchCode() {
        return existingBatchCode;
    }

    public ImportBatchStatus getExistingStatus() {
        return existingStatus;
    }

    public String getSha256() {
        return sha256;
    }
}
