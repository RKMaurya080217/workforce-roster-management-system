package com.weeklyroster.rosterimport.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * Staging and provenance entity storing extracted historical roster payloads
 * before explicit Admin verification and confirmation.
 */
@Entity
@Table(
        name = "historical_import_batches",
        indexes = {
                @Index(name = "idx_hib_sha256", columnList = "source_sha256"),
                @Index(name = "idx_hib_status", columnList = "status"),
                @Index(name = "idx_hib_uploaded_at", columnList = "uploaded_at")
        }
)
public class HistoricalImportBatch {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "batch_code", nullable = false, unique = true, length = 64)
    private String batchCode;

    @Column(name = "source_filename", nullable = false, length = 255)
    private String sourceFilename;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_format", nullable = false, length = 20)
    private ImportSourceFormat sourceFormat;

    @Column(name = "source_sha256", nullable = false, length = 64)
    private String sourceSha256;

    @Column(name = "file_size_bytes", nullable = false)
    private long fileSizeBytes;

    @Enumerated(EnumType.STRING)
    @Column(name = "extraction_method", nullable = false, length = 40)
    private ImportExtractionMethod extractionMethod;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private ImportBatchStatus status = ImportBatchStatus.PENDING_REVIEW;

    @Column(name = "uploaded_by", nullable = false, length = 100)
    private String uploadedBy;

    @Column(name = "uploaded_at", nullable = false)
    private LocalDateTime uploadedAt;

    @Column(name = "confirmed_by", length = 100)
    private String confirmedBy;

    @Column(name = "confirmed_at")
    private LocalDateTime confirmedAt;

    @Lob
    @Column(name = "extracted_payload_json", columnDefinition = "LONGTEXT")
    private String extractedPayloadJson;

    @Lob
    @Column(name = "validation_summary_json", columnDefinition = "LONGTEXT")
    private String validationSummaryJson;

    @Column(name = "imported_cycles_count", nullable = false)
    private int importedCyclesCount = 0;

    @Column(name = "imported_assignments_count", nullable = false)
    private int importedAssignmentsCount = 0;

    @Column(name = "notes", length = 500)
    private String notes;

    @Column(name = "rolled_back_by", length = 100)
    private String rolledBackBy;

    @Column(name = "rolled_back_at")
    private LocalDateTime rolledBackAt;

    @Column(name = "rollback_reason", length = 500)
    private String rollbackReason;

    @Lob
    @Column(name = "imported_records_snapshot_json", columnDefinition = "LONGTEXT")
    private String importedRecordsSnapshotJson;

    @Version
    @Column(name = "version")
    private Long version = 0L;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getBatchCode() {
        return batchCode;
    }

    public void setBatchCode(String batchCode) {
        this.batchCode = batchCode;
    }

    public String getSourceFilename() {
        return sourceFilename;
    }

    public void setSourceFilename(String sourceFilename) {
        this.sourceFilename = sourceFilename;
    }

    public ImportSourceFormat getSourceFormat() {
        return sourceFormat;
    }

    public void setSourceFormat(ImportSourceFormat sourceFormat) {
        this.sourceFormat = sourceFormat;
    }

    public String getSourceSha256() {
        return sourceSha256;
    }

    public void setSourceSha256(String sourceSha256) {
        this.sourceSha256 = sourceSha256;
    }

    public long getFileSizeBytes() {
        return fileSizeBytes;
    }

    public void setFileSizeBytes(long fileSizeBytes) {
        this.fileSizeBytes = fileSizeBytes;
    }

    public ImportExtractionMethod getExtractionMethod() {
        return extractionMethod;
    }

    public void setExtractionMethod(ImportExtractionMethod extractionMethod) {
        this.extractionMethod = extractionMethod;
    }

    public ImportBatchStatus getStatus() {
        return status;
    }

    public void setStatus(ImportBatchStatus status) {
        this.status = status;
    }

    public String getUploadedBy() {
        return uploadedBy;
    }

    public void setUploadedBy(String uploadedBy) {
        this.uploadedBy = uploadedBy;
    }

    public LocalDateTime getUploadedAt() {
        return uploadedAt;
    }

    public void setUploadedAt(LocalDateTime uploadedAt) {
        this.uploadedAt = uploadedAt;
    }

    public String getConfirmedBy() {
        return confirmedBy;
    }

    public void setConfirmedBy(String confirmedBy) {
        this.confirmedBy = confirmedBy;
    }

    public LocalDateTime getConfirmedAt() {
        return confirmedAt;
    }

    public void setConfirmedAt(LocalDateTime confirmedAt) {
        this.confirmedAt = confirmedAt;
    }

    public String getExtractedPayloadJson() {
        return extractedPayloadJson;
    }

    public void setExtractedPayloadJson(String extractedPayloadJson) {
        this.extractedPayloadJson = extractedPayloadJson;
    }

    public String getValidationSummaryJson() {
        return validationSummaryJson;
    }

    public void setValidationSummaryJson(String validationSummaryJson) {
        this.validationSummaryJson = validationSummaryJson;
    }

    public int getImportedCyclesCount() {
        return importedCyclesCount;
    }

    public void setImportedCyclesCount(int importedCyclesCount) {
        this.importedCyclesCount = importedCyclesCount;
    }

    public int getImportedAssignmentsCount() {
        return importedAssignmentsCount;
    }

    public void setImportedAssignmentsCount(int importedAssignmentsCount) {
        this.importedAssignmentsCount = importedAssignmentsCount;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public String getRolledBackBy() {
        return rolledBackBy;
    }

    public void setRolledBackBy(String rolledBackBy) {
        this.rolledBackBy = rolledBackBy;
    }

    public LocalDateTime getRolledBackAt() {
        return rolledBackAt;
    }

    public void setRolledBackAt(LocalDateTime rolledBackAt) {
        this.rolledBackAt = rolledBackAt;
    }

    public String getRollbackReason() {
        return rollbackReason;
    }

    public void setRollbackReason(String rollbackReason) {
        this.rollbackReason = rollbackReason;
    }

    public String getImportedRecordsSnapshotJson() {
        return importedRecordsSnapshotJson;
    }

    public void setImportedRecordsSnapshotJson(String importedRecordsSnapshotJson) {
        this.importedRecordsSnapshotJson = importedRecordsSnapshotJson;
    }

    public Long getVersion() {
        return version;
    }

    public void setVersion(Long version) {
        this.version = version;
    }
}
