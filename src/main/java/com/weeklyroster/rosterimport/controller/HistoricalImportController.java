package com.weeklyroster.rosterimport.controller;

import com.weeklyroster.dto.response.ApiErrorResponse;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.rosterimport.dto.*;
import com.weeklyroster.rosterimport.entity.ImportBatchStatus;
import com.weeklyroster.rosterimport.ocr.OcrEngine;
import com.weeklyroster.rosterimport.service.*;
import java.util.List;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

/**
 * Admin-only REST controller for staged Historical Roster Import workflows:
 * upload -> draft correction -> conflict validation -> transactional confirmation -> batch rollback.
 */
@RestController
@RequestMapping("/api/admin/roster-imports")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
@Tag(name = "Admin Historical Roster Imports", description = "Admin endpoints for uploading, reviewing, validating, confirming, and rolling back historical CSV/Excel roster imports")
public class HistoricalImportController {

    private final HistoricalImportStagingService stagingService;
    private final HistoricalImportDraftService draftService;
    private final HistoricalImportConflictValidationService conflictValidationService;
    private final HistoricalImportConfirmationService confirmationService;
    private final HistoricalImportRollbackService rollbackService;
    private final RosterFileValidationService fileValidationService;
    private final OcrEngine ocrEngine;
    private final boolean aiVisionEnabled;

    @Autowired
    public HistoricalImportController(
            HistoricalImportStagingService stagingService,
            HistoricalImportDraftService draftService,
            HistoricalImportConflictValidationService conflictValidationService,
            HistoricalImportConfirmationService confirmationService,
            HistoricalImportRollbackService rollbackService,
            RosterFileValidationService fileValidationService,
            @Autowired(required = false) OcrEngine ocrEngine,
            @Value("${wrms.import.ai.enabled:false}") boolean aiVisionEnabled) {
        this.stagingService = stagingService;
        this.draftService = draftService;
        this.conflictValidationService = conflictValidationService;
        this.confirmationService = confirmationService;
        this.rollbackService = rollbackService;
        this.fileValidationService = fileValidationService;
        this.ocrEngine = ocrEngine;
        this.aiVisionEnabled = false; // Explicitly disabled in Phase 5
    }

    public HistoricalImportController(
            HistoricalImportStagingService stagingService,
            HistoricalImportDraftService draftService,
            HistoricalImportConflictValidationService conflictValidationService,
            HistoricalImportConfirmationService confirmationService,
            HistoricalImportRollbackService rollbackService,
            RosterFileValidationService fileValidationService) {
        this(stagingService, draftService, conflictValidationService, confirmationService,
                rollbackService, fileValidationService, null, false);
    }

    @GetMapping(value = "/capabilities", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Inspect supported file formats, upload limits, and local OCR engine readiness")
    public ResponseEntity<HistoricalImportCapabilitiesDTO> getCapabilities() {
        boolean ocrReady = ocrEngine != null && ocrEngine.isAvailable();
        String engineName = ocrEngine != null ? ocrEngine.getEngineName() : "Tesseract OCR";
        String ocrMessage = ocrEngine != null
                ? ocrEngine.getStatusMessage()
                : "Local OCR engine is not configured.";
        List<String> instructions = ocrEngine != null ? ocrEngine.getSetupInstructions() : List.of();
        return ResponseEntity.ok(new HistoricalImportCapabilitiesDTO(
                List.of("csv", "xls", "xlsx", "pdf", "jpg", "jpeg", "png"),
                fileValidationService.getMaxFileSizeBytes(),
                fileValidationService.getMaxPdfPages(),
                fileValidationService.getMaxImageWidth(),
                fileValidationService.getMaxImageHeight(),
                fileValidationService.getMaxImagePixels(),
                ocrReady,
                engineName,
                ocrMessage,
                instructions,
                aiVisionEnabled
        ));
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Upload CSV/XLS/XLSX historical roster file into PENDING_REVIEW staging")
    public ResponseEntity<HistoricalImportBatchDTO> uploadHistoricalRoster(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "notes", required = false) String notes,
            Authentication authentication) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new BusinessException("Uploaded file must not be empty");
        }
        if (file.getSize() > fileValidationService.getMaxFileSizeBytes()) {
            throw new BusinessException("Uploaded file exceeds maximum allowed size of "
                    + fileValidationService.getMaxFileSizeBytes() + " bytes");
        }
        String admin = authentication != null ? authentication.getName() : "admin";
        try (InputStream stream = file.getInputStream()) {
            HistoricalImportBatchDTO staged = stagingService.stageImportStream(
                    stream, file.getOriginalFilename(), file.getContentType(), admin, notes);
            return ResponseEntity.status(HttpStatus.CREATED).body(staged);
        }
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "List historical import batches with pagination and optional status filter")
    public ResponseEntity<HistoricalImportBatchPageResponse> listBatches(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) ImportBatchStatus status) {
        return ResponseEntity.ok(stagingService.listBatchesPage(page, size, status));
    }

    @GetMapping(value = "/{batchId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Retrieve a historical import batch and its extracted review payload")
    public ResponseEntity<HistoricalImportBatchDTO> getBatch(@PathVariable Long batchId) {
        return ResponseEntity.ok(stagingService.getBatchById(batchId));
    }

    @PutMapping(value = "/{batchId}/draft", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Correct staged employee mappings, dates, shifts, or notes on a PENDING_REVIEW batch")
    public ResponseEntity<HistoricalImportBatchDTO> updateDraft(
            @PathVariable Long batchId,
            @Valid @RequestBody HistoricalImportDraftUpdateRequest request,
            Authentication authentication) {
        String admin = authentication != null ? authentication.getName() : "admin";
        return ResponseEntity.ok(draftService.updateDraft(batchId, request, admin));
    }

    @PostMapping(value = "/{batchId}/validate", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Inspect live conflicts against existing roster cycles, assignments, holidays, and leaves")
    public ResponseEntity<HistoricalImportConflictReportDTO> validateConflicts(@PathVariable Long batchId) {
        return ResponseEntity.ok(conflictValidationService.validateBatch(batchId));
    }

    @PostMapping(value = "/{batchId}/confirm", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Transactionally confirm and import verified PENDING_REVIEW batch into locked historical cycles")
    public ResponseEntity<HistoricalImportBatchDTO> confirmImport(
            @PathVariable Long batchId,
            @Valid @RequestBody(required = false) HistoricalImportConfirmRequest request,
            Authentication authentication) {
        String admin = authentication != null ? authentication.getName() : "admin";
        return ResponseEntity.ok(confirmationService.confirmBatch(batchId, request, admin));
    }

    @PostMapping(value = "/{batchId}/rollback", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Safely roll back a previously IMPORTED batch strictly scoped by import_batch_id")
    public ResponseEntity<HistoricalImportBatchDTO> rollbackImport(
            @PathVariable Long batchId,
            @Valid @RequestBody HistoricalImportRollbackRequest request,
            Authentication authentication) {
        String admin = authentication != null ? authentication.getName() : "admin";
        return ResponseEntity.ok(rollbackService.rollbackBatch(batchId, request, admin));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiErrorResponse> handleMaxUploadSizeExceeded(
            MaxUploadSizeExceededException ex, HttpServletRequest request) {
        return ResponseEntity.badRequest().body(new ApiErrorResponse(
                LocalDateTime.now(),
                HttpStatus.BAD_REQUEST.value(),
                HttpStatus.BAD_REQUEST.getReasonPhrase(),
                "Uploaded file exceeds maximum allowed size of "
                        + fileValidationService.getMaxFileSizeBytes() + " bytes",
                request.getRequestURI(),
                null
        ));
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ApiErrorResponse> handleOptimisticLock(
            ObjectOptimisticLockingFailureException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiErrorResponse(
                LocalDateTime.now(),
                HttpStatus.CONFLICT.value(),
                HttpStatus.CONFLICT.getReasonPhrase(),
                "Concurrent modification detected on historical import batch. Please reload and retry.",
                request.getRequestURI(),
                null
        ));
    }
}
