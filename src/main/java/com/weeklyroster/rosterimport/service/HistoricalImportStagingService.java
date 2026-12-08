package com.weeklyroster.rosterimport.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.weeklyroster.config.DatabaseWriteCoordinator;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.exception.ResourceNotFoundException;
import com.weeklyroster.rosterimport.dto.ExtractedRosterDTO;
import com.weeklyroster.rosterimport.dto.HistoricalImportBatchDTO;
import com.weeklyroster.rosterimport.dto.HistoricalImportBatchPageResponse;
import com.weeklyroster.rosterimport.dto.ValidatedRosterFile;
import com.weeklyroster.rosterimport.entity.HistoricalImportBatch;
import com.weeklyroster.rosterimport.entity.ImportBatchStatus;
import com.weeklyroster.rosterimport.exception.DuplicateImportBatchException;
import com.weeklyroster.rosterimport.extractor.RosterExtractionOutcome;
import com.weeklyroster.rosterimport.extractor.RosterFileExtractor;
import com.weeklyroster.rosterimport.repository.HistoricalImportRepository;
import com.weeklyroster.rosterimport.validation.RosterExtractionValidationResult;
import java.io.InputStream;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Coordinates secure file validation, deterministic CSV/Excel extraction, normalization,
 * SHA-256 duplicate protection, and persistence into the historical_import_batches staging table.
 * Phase 2 strictly never writes to roster_cycles or roster_assignments.
 */
@Service
public class HistoricalImportStagingService {

    private static final ZoneId KOLKATA_ZONE = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter BATCH_TS_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final String BATCH_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RosterFileValidationService fileValidationService;
    private final List<RosterFileExtractor> extractors;
    private final RosterNormalizationService normalizationService;
    private final HistoricalImportRepository historicalImportRepository;
    private final ObjectMapper objectMapper;
    private final DatabaseWriteCoordinator databaseWriteCoordinator;

    @Autowired
    public HistoricalImportStagingService(
            RosterFileValidationService fileValidationService,
            List<RosterFileExtractor> extractors,
            RosterNormalizationService normalizationService,
            HistoricalImportRepository historicalImportRepository,
            ObjectMapper objectMapper,
            @Autowired(required = false) DatabaseWriteCoordinator databaseWriteCoordinator) {
        this.fileValidationService = fileValidationService;
        this.extractors = extractors;
        this.normalizationService = normalizationService;
        this.historicalImportRepository = historicalImportRepository;
        this.objectMapper = objectMapper.copy()
                .registerModule(new JavaTimeModule())
                .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        this.databaseWriteCoordinator = databaseWriteCoordinator;
    }

    public HistoricalImportStagingService(
            RosterFileValidationService fileValidationService,
            List<RosterFileExtractor> extractors,
            RosterNormalizationService normalizationService,
            HistoricalImportRepository historicalImportRepository,
            ObjectMapper objectMapper) {
        this(fileValidationService, extractors, normalizationService, historicalImportRepository, objectMapper, null);
    }

    public HistoricalImportBatchDTO stageImportStream(InputStream inputStream,
                                                      String originalFilename,
                                                      String declaredContentType,
                                                      String uploadedBy,
                                                      String notes) {
        ValidatedRosterFile validated = fileValidationService.validate(inputStream, originalFilename, declaredContentType);
        return stageValidatedFile(validated, uploadedBy, notes);
    }

    public HistoricalImportBatchDTO stageImportBytes(byte[] rawBytes,
                                                     String originalFilename,
                                                     String declaredContentType,
                                                     String uploadedBy,
                                                     String notes) {
        ValidatedRosterFile validated = fileValidationService.validateBytes(rawBytes, originalFilename, declaredContentType);
        return stageValidatedFile(validated, uploadedBy, notes);
    }

    private HistoricalImportBatchDTO stageValidatedFile(ValidatedRosterFile validated,
                                                          String uploadedBy,
                                                          String notes) {
        assertNoActiveDuplicate(validated.sha256Hex());

        String priorNonActiveCode = historicalImportRepository
                .findBySourceSha256OrderByUploadedAtDesc(validated.sha256Hex())
                .stream()
                .findFirst()
                .map(HistoricalImportBatch::getBatchCode)
                .orElse(null);

        RosterFileExtractor extractor = extractors.stream()
                .filter(e -> e.supports(validated.sourceFormat()))
                .findFirst()
                .orElseThrow(() -> new BusinessException("No extractor registered for format: " + validated.sourceFormat()));

        RosterExtractionOutcome outcome = extractor.extractDetailed(validated);
        ExtractedRosterDTO extractedRoster = normalizationService.normalize(validated, outcome, priorNonActiveCode);

        if (databaseWriteCoordinator != null) {
            return databaseWriteCoordinator.executeTransactionalWrite(
                    () -> persistStagedBatch(validated, extractedRoster, uploadedBy, notes));
        }
        return persistStagedBatch(validated, extractedRoster, uploadedBy, notes);
    }

    private HistoricalImportBatchDTO persistStagedBatch(ValidatedRosterFile validated,
                                                        ExtractedRosterDTO extractedRoster,
                                                        String uploadedBy,
                                                        String notes) {
        assertNoActiveDuplicate(validated.sha256Hex());

        LocalDateTime now = LocalDateTime.now(KOLKATA_ZONE);
        HistoricalImportBatch batch = new HistoricalImportBatch();
        batch.setBatchCode(generateUniqueBatchCode(now));
        batch.setSourceFilename(validated.sanitizedFilename());
        batch.setSourceFormat(validated.sourceFormat());
        batch.setSourceSha256(validated.sha256Hex());
        batch.setFileSizeBytes(validated.fileSizeBytes());
        batch.setExtractionMethod(extractedRoster.extractionMethod());
        batch.setStatus(ImportBatchStatus.PENDING_REVIEW);
        batch.setUploadedBy((uploadedBy == null || uploadedBy.isBlank()) ? "admin" : uploadedBy.trim());
        batch.setUploadedAt(now);
        batch.setExtractedPayloadJson(writeJson(extractedRoster));
        batch.setValidationSummaryJson(writeJson(extractedRoster.validationResult()));
        batch.setImportedCyclesCount(0);
        batch.setImportedAssignmentsCount(0);
        batch.setNotes(notes != null && !notes.isBlank() ? truncate(notes.trim(), 500) : null);

        HistoricalImportBatch saved = historicalImportRepository.save(batch);
        return toDto(saved, extractedRoster, extractedRoster.validationResult());
    }

    private void assertNoActiveDuplicate(String sha256Hex) {
        List<HistoricalImportBatch> activeDuplicates = historicalImportRepository
                .findBySourceSha256AndStatusInOrderByUploadedAtDesc(
                        sha256Hex,
                        List.of(ImportBatchStatus.PENDING_REVIEW, ImportBatchStatus.IMPORTED));
        if (!activeDuplicates.isEmpty()) {
            HistoricalImportBatch existing = activeDuplicates.get(0);
            throw new DuplicateImportBatchException(
                    existing.getBatchCode(), existing.getStatus(), sha256Hex);
        }
    }

    @Transactional(readOnly = true)
    public HistoricalImportBatchDTO getBatchByCode(String batchCode) {
        HistoricalImportBatch batch = historicalImportRepository.findByBatchCode(batchCode)
                .orElseThrow(() -> new ResourceNotFoundException("Import batch not found: " + batchCode));
        return toDto(batch);
    }

    @Transactional(readOnly = true)
    public HistoricalImportBatchDTO getBatchById(Long id) {
        HistoricalImportBatch batch = historicalImportRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Import batch not found with id: " + id));
        return toDto(batch);
    }

    @Transactional(readOnly = true)
    public List<HistoricalImportBatchDTO> listAllBatches() {
        return historicalImportRepository.findAllByOrderByUploadedAtDesc()
                .stream()
                .map(this::toDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public HistoricalImportBatchPageResponse listBatchesPage(int page, int size, ImportBatchStatus status) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        PageRequest pageable = PageRequest.of(safePage, safeSize);
        Page<HistoricalImportBatch> result = (status != null)
                ? historicalImportRepository.findByStatusOrderByUploadedAtDesc(status, pageable)
                : historicalImportRepository.findAllByOrderByUploadedAtDesc(pageable);
        return new HistoricalImportBatchPageResponse(
                result.getContent().stream().map(this::toDto).toList(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages(),
                result.isFirst(),
                result.isLast()
        );
    }

    @Transactional(readOnly = true)
    public Optional<HistoricalImportBatchDTO> findLatestByChecksum(String sha256) {
        return historicalImportRepository.findBySourceSha256OrderByUploadedAtDesc(sha256)
                .stream()
                .findFirst()
                .map(this::toDto);
    }

    public HistoricalImportBatchDTO toDto(HistoricalImportBatch batch) {
        ExtractedRosterDTO payload = readJson(batch.getExtractedPayloadJson(), ExtractedRosterDTO.class);
        RosterExtractionValidationResult validation = readJson(
                batch.getValidationSummaryJson(), RosterExtractionValidationResult.class);
        return toDto(batch, payload, validation);
    }

    public HistoricalImportBatchDTO toDto(HistoricalImportBatch batch,
                                          ExtractedRosterDTO payload,
                                          RosterExtractionValidationResult validation) {
        return new HistoricalImportBatchDTO(
                batch.getId(),
                batch.getBatchCode(),
                batch.getSourceFilename(),
                batch.getSourceFormat(),
                batch.getSourceSha256(),
                batch.getFileSizeBytes(),
                batch.getExtractionMethod(),
                batch.getStatus(),
                batch.getUploadedBy(),
                batch.getUploadedAt(),
                batch.getConfirmedBy(),
                batch.getConfirmedAt(),
                batch.getImportedCyclesCount(),
                batch.getImportedAssignmentsCount(),
                batch.getNotes(),
                payload,
                validation,
                batch.getVersion(),
                batch.getRolledBackBy(),
                batch.getRolledBackAt(),
                batch.getRollbackReason()
        );
    }

    private String generateUniqueBatchCode(LocalDateTime now) {
        String ts = now.format(BATCH_TS_FMT);
        for (int attempt = 0; attempt < 10; attempt++) {
            StringBuilder suffix = new StringBuilder(6);
            for (int i = 0; i < 6; i++) {
                suffix.append(BATCH_CHARS.charAt(RANDOM.nextInt(BATCH_CHARS.length())));
            }
            String candidate = "HIB-" + ts + "-" + suffix;
            if (historicalImportRepository.findByBatchCode(candidate).isEmpty()) {
                return candidate;
            }
        }
        return "HIB-" + ts + "-" + System.nanoTime();
    }

    public String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize staging batch JSON: " + e.getMessage(), e);
        }
    }

    public <T> T readJson(String json, Class<T> type) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to deserialize staging batch JSON: " + e.getMessage(), e);
        }
    }

    private String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
