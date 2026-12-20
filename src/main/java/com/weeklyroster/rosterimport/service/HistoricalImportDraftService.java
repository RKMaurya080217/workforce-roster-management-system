package com.weeklyroster.rosterimport.service;

import com.weeklyroster.config.DatabaseWriteCoordinator;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.exception.ResourceNotFoundException;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.rosterimport.dto.*;
import com.weeklyroster.rosterimport.dto.HistoricalImportDraftUpdateRequest.DraftCellCorrection;
import com.weeklyroster.rosterimport.dto.HistoricalImportDraftUpdateRequest.DraftRowCorrection;
import com.weeklyroster.rosterimport.entity.HistoricalImportBatch;
import com.weeklyroster.rosterimport.entity.ImportBatchStatus;
import com.weeklyroster.rosterimport.repository.HistoricalImportRepository;
import com.weeklyroster.rosterimport.validation.EmployeeMatchStatus;
import com.weeklyroster.rosterimport.validation.ImportIssueCode;
import com.weeklyroster.rosterimport.validation.ImportIssueSeverity;
import com.weeklyroster.rosterimport.validation.ImportValidationIssue;
import com.weeklyroster.rosterimport.validation.RosterExtractionValidationResult;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Allows an authorized Admin to review and correct staged draft cells and employee mappings
 * on PENDING_REVIEW batches while preserving original extracted provenance and optimistic locking.
 */
@Service
public class HistoricalImportDraftService {

    private static final Set<ImportIssueCode> DOCUMENT_LEVEL_ISSUE_CODES = EnumSet.of(
            ImportIssueCode.UNSUPPORTED_LAYOUT,
            ImportIssueCode.INCONSISTENT_TABLE,
            ImportIssueCode.OCR_UNAVAILABLE,
            ImportIssueCode.SCANNED_PAGE_REQUIRES_OCR,
            ImportIssueCode.UNREADABLE_CONTENT,
            ImportIssueCode.LOW_CONFIDENCE_EXTRACTION,
            ImportIssueCode.MISSING_DATE,
            ImportIssueCode.POTENTIAL_DUPLICATE_UPLOAD,
            ImportIssueCode.OVERLAPPING_STAGED_BATCH
    );

    private final HistoricalImportRepository historicalImportRepository;
    private final HistoricalImportStagingService stagingService;
    private final RosterNormalizationService normalizationService;
    private final EmployeeRepository employeeRepository;
    private final DatabaseWriteCoordinator databaseWriteCoordinator;

    @Autowired
    public HistoricalImportDraftService(
            HistoricalImportRepository historicalImportRepository,
            HistoricalImportStagingService stagingService,
            RosterNormalizationService normalizationService,
            EmployeeRepository employeeRepository,
            @Autowired(required = false) DatabaseWriteCoordinator databaseWriteCoordinator) {
        this.historicalImportRepository = historicalImportRepository;
        this.stagingService = stagingService;
        this.normalizationService = normalizationService;
        this.employeeRepository = employeeRepository;
        this.databaseWriteCoordinator = databaseWriteCoordinator;
    }

    public HistoricalImportBatchDTO updateDraft(Long batchId,
                                                HistoricalImportDraftUpdateRequest request,
                                                String adminUsername) {
        if (databaseWriteCoordinator != null) {
            return databaseWriteCoordinator.executeTransactionalWrite(
                    () -> doUpdateDraft(batchId, request, adminUsername));
        }
        return doUpdateDraft(batchId, request, adminUsername);
    }

    @Transactional
    protected HistoricalImportBatchDTO doUpdateDraft(Long batchId,
                                                     HistoricalImportDraftUpdateRequest request,
                                                     String adminUsername) {
        if (request == null) {
            throw new BusinessException("Draft update payload must not be null");
        }
        HistoricalImportBatch batch = historicalImportRepository.findById(batchId)
                .orElseThrow(() -> new ResourceNotFoundException("Import batch not found: " + batchId));

        if (batch.getStatus() != ImportBatchStatus.PENDING_REVIEW) {
            throw new BusinessException("Only PENDING_REVIEW batches can be edited (current status: "
                    + batch.getStatus() + ")");
        }
        if (request.expectedVersion() != null && !Objects.equals(request.expectedVersion(), batch.getVersion())) {
            throw new BusinessException("Concurrent modification detected on batch " + batch.getBatchCode()
                    + ": expected version " + request.expectedVersion()
                    + " but current version is " + batch.getVersion());
        }

        ExtractedRosterDTO existing = stagingService.readJson(batch.getExtractedPayloadJson(), ExtractedRosterDTO.class);
        if (existing == null) {
            throw new BusinessException("Staged extraction payload is empty for batch " + batch.getBatchCode());
        }

        RosterNormalizationService.EmployeeCatalogIndex catalog = normalizationService.loadEmployeeCatalogIndex();
        List<NormalizedRosterRowDTO> updatedRows = new ArrayList<>(existing.rows());

        if (request.rows() != null) {
            for (DraftRowCorrection correction : request.rows()) {
                int targetIndex = findRowIndex(updatedRows, correction.sheetName(), correction.rowNumber());
                if (targetIndex < 0) {
                    throw new BusinessException("Draft row not found (sheet='" + correction.sheetName()
                            + "', row=" + correction.rowNumber() + ")");
                }
                NormalizedRosterRowDTO currentRow = updatedRows.get(targetIndex);
                NormalizedRosterRowDTO modifiedRow = applyRowCorrection(currentRow, correction, catalog);
                updatedRows.set(targetIndex, modifiedRow);
            }
        }

        ExtractedRosterDTO candidate = new ExtractedRosterDTO(
                existing.sourceFilename(),
                existing.sourceFormat(),
                existing.extractionMethod(),
                existing.sheetNames(),
                existing.detectedDates(),
                List.copyOf(updatedRows),
                existing.validationResult(),
                existing.sourceMetadata(),
                existing.sourcePages()
        );
        ExtractedRosterDTO revalidated = mergePreservedDocumentIssues(
                existing,
                normalizationService.revalidateEditedRoster(candidate)
        );

        batch.setExtractedPayloadJson(stagingService.writeJson(revalidated));
        batch.setValidationSummaryJson(stagingService.writeJson(revalidated.validationResult()));
        if (request.notes() != null) {
            String trimmed = request.notes().trim();
            batch.setNotes(trimmed.length() > 500 ? trimmed.substring(0, 500) : trimmed);
        }

        HistoricalImportBatch saved = historicalImportRepository.saveAndFlush(batch);
        return stagingService.toDto(saved, revalidated, revalidated.validationResult());
    }

    private ExtractedRosterDTO mergePreservedDocumentIssues(ExtractedRosterDTO existing,
                                                            ExtractedRosterDTO revalidated) {
        if (existing.validationResult() == null || existing.validationResult().issues() == null
                || existing.validationResult().issues().isEmpty()) {
            return revalidated;
        }
        List<ImportValidationIssue> preserved = existing.validationResult().issues().stream()
                .filter(i -> i != null && i.code() != null && DOCUMENT_LEVEL_ISSUE_CODES.contains(i.code()))
                .toList();
        if (preserved.isEmpty()) {
            return revalidated;
        }

        RosterExtractionValidationResult currentVal = revalidated.validationResult();
        Set<ImportValidationIssue> mergedIssues = new LinkedHashSet<>(preserved);
        if (currentVal != null && currentVal.issues() != null) {
            mergedIssues.addAll(currentVal.issues());
        }
        List<ImportValidationIssue> mergedList = List.copyOf(mergedIssues);
        int errorCount = (int) mergedList.stream()
                .filter(i -> i.severity() == ImportIssueSeverity.ERROR)
                .count();
        int warningCount = (int) mergedList.stream()
                .filter(i -> i.severity() == ImportIssueSeverity.WARNING)
                .count();
        boolean structuralValid = errorCount == 0
                && !revalidated.rows().isEmpty()
                && !revalidated.detectedDates().isEmpty();

        RosterExtractionValidationResult mergedResult = new RosterExtractionValidationResult(
                structuralValid,
                currentVal != null ? currentVal.totalRows() : revalidated.rows().size(),
                currentVal != null ? currentVal.totalCells() : 0,
                currentVal != null ? currentVal.validCells() : 0,
                currentVal != null ? currentVal.reviewRequiredCells() : 0,
                currentVal != null ? currentVal.unknownShiftCells() : 0,
                currentVal != null ? currentVal.blankShiftCells() : 0,
                currentVal != null ? currentVal.unmatchedEmployees() : 0,
                currentVal != null ? currentVal.ambiguousEmployees() : 0,
                currentVal != null ? currentVal.fuzzySuggestedEmployees() : 0,
                currentVal != null ? currentVal.duplicateRowCount() : 0,
                errorCount,
                warningCount,
                (currentVal != null && currentVal.duplicateUploadDetected()) || existing.validationResult().duplicateUploadDetected(),
                (currentVal != null && currentVal.duplicateOfBatchCode() != null)
                        ? currentVal.duplicateOfBatchCode()
                        : existing.validationResult().duplicateOfBatchCode(),
                mergedList
        );

        return new ExtractedRosterDTO(
                revalidated.sourceFilename(),
                revalidated.sourceFormat(),
                revalidated.extractionMethod(),
                revalidated.sheetNames(),
                revalidated.detectedDates(),
                revalidated.rows(),
                mergedResult,
                revalidated.sourceMetadata(),
                revalidated.sourcePages()
        );
    }

    private int findRowIndex(List<NormalizedRosterRowDTO> rows, String sheetName, int rowNumber) {
        for (int i = 0; i < rows.size(); i++) {
            NormalizedRosterRowDTO row = rows.get(i);
            boolean sheetMatches = sheetName == null || sheetName.isBlank()
                    || sheetName.equalsIgnoreCase(row.sheetName());
            if (sheetMatches && row.rowNumber() == rowNumber) {
                return i;
            }
        }
        return -1;
    }

    private NormalizedRosterRowDTO applyRowCorrection(NormalizedRosterRowDTO current,
                                                      DraftRowCorrection correction,
                                                      RosterNormalizationService.EmployeeCatalogIndex catalog) {
        EmployeeMatchResult match = current.employeeMatch();
        boolean manuallyMapped = current.manuallyMapped();
        String originalLabel = current.originalEmployeeLabel() != null
                ? current.originalEmployeeLabel()
                : current.rawEmployeeName();

        if (correction.resolvedEmployeeId() != null) {
            Employee resolved = employeeRepository.findById(correction.resolvedEmployeeId())
                    .orElseThrow(() -> new BusinessException("Employee ID "
                            + correction.resolvedEmployeeId() + " does not exist"));
            String fullName = buildFullName(resolved);
            match = new EmployeeMatchResult(
                    EmployeeMatchStatus.EXACT_CODE,
                    resolved.getId(),
                    resolved.getEmployeeCode(),
                    fullName,
                    1.0,
                    List.of(new EmployeeCandidateMatch(
                            resolved.getId(), resolved.getEmployeeCode(), fullName, resolved.getEmail(), 1.0)),
                    "Admin resolved employee mapping from '" + originalLabel + "'"
            );
            manuallyMapped = true;
        } else if (correction.correctedEmployeeCode() != null || correction.correctedEmployeeName() != null) {
            String nextCode = correction.correctedEmployeeCode() != null
                    ? correction.correctedEmployeeCode()
                    : current.rawEmployeeCode();
            String nextName = correction.correctedEmployeeName() != null
                    ? correction.correctedEmployeeName()
                    : current.rawEmployeeName();
            List<ImportValidationIssue> tempIssues = new ArrayList<>();
            match = normalizationService.matchEmployee(
                    nextCode, current.rawEmployeeEmail(), nextName, catalog,
                    current.sheetName(), current.rowNumber(), tempIssues);
            manuallyMapped = true;
        }

        List<NormalizedCellDTO> updatedCells = new ArrayList<>(current.cells());
        if (correction.cells() != null) {
            for (DraftCellCorrection cellCorr : correction.cells()) {
                int cellIdx = findCellIndex(updatedCells, cellCorr.targetDate(), cellCorr.columnIndex());
                if (cellIdx < 0) {
                    throw new BusinessException("Draft cell not found on row " + current.rowNumber()
                            + " (date=" + cellCorr.targetDate() + ", col=" + cellCorr.columnIndex() + ")");
                }
                NormalizedCellDTO oldCell = updatedCells.get(cellIdx);
                NormalizedCellDTO nextCell = normalizationService.normalizeEditedShiftCell(
                        oldCell, cellCorr.correctedDate(), cellCorr.correctedShiftValue(), cellCorr.weeklyOff());
                updatedCells.set(cellIdx, nextCell);
            }
        }

        return new NormalizedRosterRowDTO(
                current.sheetName(),
                current.rowNumber(),
                current.rawEmployeeCode(),
                current.rawEmployeeEmail(),
                current.rawEmployeeName(),
                current.rawDepartment(),
                match,
                List.copyOf(updatedCells),
                originalLabel,
                manuallyMapped,
                current.sourcePageNumber(),
                current.confidenceLevel(),
                current.confidenceScore()
        );
    }

    private int findCellIndex(List<NormalizedCellDTO> cells, LocalDate targetDate, Integer colIdx) {
        for (int i = 0; i < cells.size(); i++) {
            NormalizedCellDTO c = cells.get(i);
            if (colIdx != null && colIdx > 0 && c.columnIndex() == colIdx) {
                return i;
            }
            if (targetDate != null && targetDate.equals(c.parsedDate())) {
                return i;
            }
        }
        return -1;
    }

    private String buildFullName(Employee e) {
        String f = e.getFirstName() != null ? e.getFirstName().trim() : "";
        String l = e.getLastName() != null ? e.getLastName().trim() : "";
        return l.isEmpty() ? f : (f + " " + l);
    }
}
