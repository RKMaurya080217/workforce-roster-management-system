package com.weeklyroster.rosterimport.service;

import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.rosterimport.dto.*;
import com.weeklyroster.rosterimport.entity.ImportExtractionMethod;
import com.weeklyroster.rosterimport.entity.ImportSourceFormat;
import com.weeklyroster.rosterimport.extractor.RosterExtractionOutcome;
import com.weeklyroster.rosterimport.extractor.RosterExtractionOutcome.SheetConfidenceMeta;
import com.weeklyroster.rosterimport.validation.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.DateUtil;
import org.springframework.stereotype.Service;

/**
 * Normalizes raw CSV/Excel roster grids into structured employee/date/shift records,
 * performs safe read-only employee matching, and records review warnings without mutating
 * any existing employees, shifts, leaves, or roster tables.
 */
@Service
public class RosterNormalizationService {

    private static final double FUZZY_SUGGESTION_THRESHOLD = 0.72d;
    private static final int MAX_FUZZY_CANDIDATES = 3;
    private static final int HEADER_SCAN_LIMIT = 10;

    private static final Set<String> EMP_CODE_HEADERS = Set.of(
            "emp code", "emp_code", "empcode", "emp id", "emp_id", "empid",
            "employee code", "employee_code", "employeecode", "employee id", "employee_id",
            "staff id", "staff code", "code", "id"
    );
    private static final Set<String> EMP_EMAIL_HEADERS = Set.of(
            "email", "e-mail", "email id", "email_id", "email address", "emailaddress",
            "mail", "work email", "official email", "employee email", "staff email"
    );
    private static final Set<String> EMP_NAME_HEADERS = Set.of(
            "employee name", "employee_name", "employeename", "emp name", "emp_name",
            "full name", "fullname", "full_name", "staff name", "name", "employee", "resource"
    );
    private static final Set<String> DEPARTMENT_HEADERS = Set.of(
            "department", "dept", "team", "unit"
    );
    private static final Set<String> TALL_DATE_HEADERS = Set.of(
            "date", "roster date", "roster_date", "shift date", "shift_date", "work date", "duty date"
    );
    private static final Set<String> TALL_SHIFT_HEADERS = Set.of(
            "shift", "shift type", "shift_type", "assigned shift", "duty", "roster shift"
    );

    private static final List<DateTimeFormatter> DATE_FORMATTERS = List.of(
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("dd-MM-yyyy"),
            DateTimeFormatter.ofPattern("d-M-yyyy"),
            DateTimeFormatter.ofPattern("dd/MM/yyyy"),
            DateTimeFormatter.ofPattern("d/M/yyyy"),
            DateTimeFormatter.ofPattern("dd.MM.yyyy"),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("d-MMM-yyyy").toFormatter(Locale.ENGLISH),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd-MMM-yyyy").toFormatter(Locale.ENGLISH),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("d MMM yyyy").toFormatter(Locale.ENGLISH),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("d-MMM-yy").toFormatter(Locale.ENGLISH),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("MMM d, yyyy").toFormatter(Locale.ENGLISH)
    );

    private static final Pattern EMBEDDED_DATE_PATTERN = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2}|\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{4}|\\d{1,2}[-\\s][A-Za-z]{3}[-\\s]\\d{2,4})"
    );
    private static final Pattern NUMERIC_SERIAL_PATTERN = Pattern.compile("^\\d{5}(?:\\.0+)?$");

    private final EmployeeRepository employeeRepository;

    public RosterNormalizationService(EmployeeRepository employeeRepository) {
        this.employeeRepository = employeeRepository;
    }

    public ExtractedRosterDTO normalize(ValidatedRosterFile validatedFile,
                                          List<ExtractedRawSheet> rawSheets,
                                          String previouslyRolledBackOrFailedBatchCode) {
        return normalize(validatedFile, RosterExtractionOutcome.simple(rawSheets, validatedFile.extractionMethod()),
                previouslyRolledBackOrFailedBatchCode);
    }

    public ExtractedRosterDTO normalize(ValidatedRosterFile validatedFile,
                                          RosterExtractionOutcome outcome,
                                          String previouslyRolledBackOrFailedBatchCode) {
        List<Employee> catalogEmployees = employeeRepository.findAllByOrderByIdAsc();
        EmployeeCatalogIndex catalog = buildCatalogIndex(catalogEmployees);

        List<ImportValidationIssue> issues = new ArrayList<>();
        if (previouslyRolledBackOrFailedBatchCode != null) {
            issues.add(new ImportValidationIssue(
                    ImportIssueCode.POTENTIAL_DUPLICATE_UPLOAD,
                    ImportIssueSeverity.INFO,
                    null,
                    0,
                    0,
                    null,
                    previouslyRolledBackOrFailedBatchCode,
                    "File matches checksum of prior non-active batch " + previouslyRolledBackOrFailedBatchCode
            ));
        }
        if (outcome.documentIssues() != null) {
            issues.addAll(outcome.documentIssues());
        }

        List<ExtractedRawSheet> rawSheets = outcome.sheets() != null ? outcome.sheets() : List.of();
        Map<String, SheetConfidenceMeta> sheetConfMap = outcome.sheetConfidenceByName() != null
                ? outcome.sheetConfidenceByName()
                : Map.of();

        List<NormalizedRosterRowDTO> allRows = new ArrayList<>();
        Set<LocalDate> detectedDates = new TreeSet<>();
        List<String> sheetNames = new ArrayList<>();
        Set<String> seenEmpDateKeys = new HashSet<>();

        for (ExtractedRawSheet sheet : rawSheets) {
            sheetNames.add(sheet.sheetName());
            if (sheet.warnings() != null) {
                issues.addAll(sheet.warnings());
            }

            SheetConfidenceMeta sheetMeta = sheetConfMap.get(sheet.sheetName());
            Integer pageNumber = sheetMeta != null ? sheetMeta.pageNumber() : null;
            ImportConfidenceLevel sheetConfLevel = sheetMeta != null ? sheetMeta.confidenceLevel() : ImportConfidenceLevel.HIGH;
            double sheetConfScore = sheetMeta != null ? sheetMeta.confidenceScore() : 1.0d;
            Map<Integer, Double> rowConfScores = (sheetMeta != null && sheetMeta.rowConfidenceScores() != null)
                    ? sheetMeta.rowConfidenceScores()
                    : Map.of();

            HeaderDetection detection = detectHeaderRow(sheet);
            if (detection == null) {
                List<NormalizedRosterRowDTO> transposedRows = tryNormalizeTransposedSheet(
                        sheet, catalog, issues, detectedDates, seenEmpDateKeys,
                        pageNumber, sheetConfLevel, sheetConfScore, rowConfScores);
                if (transposedRows != null) {
                    allRows.addAll(transposedRows);
                    continue;
                }
                diagnoseMissingHeader(sheet, issues);
                continue;
            }

            if (detection.tallMode()) {
                List<NormalizedRosterRowDTO> tallRows = normalizeTallSheet(
                        sheet, detection, catalog, issues, detectedDates, seenEmpDateKeys);
                allRows.addAll(attachConfidenceMetadata(tallRows, pageNumber, sheetConfLevel, sheetConfScore, rowConfScores));
            } else {
                List<NormalizedRosterRowDTO> matrixRows = normalizeMatrixSheet(
                        sheet, detection, catalog, issues, detectedDates, seenEmpDateKeys);
                allRows.addAll(attachConfidenceMetadata(matrixRows, pageNumber, sheetConfLevel, sheetConfScore, rowConfScores));
            }
        }

        // For PDF/OCR sources, flag shorthand OFF/WO/Leave tokens if document contains no explicit shift legend
        ImportExtractionMethod effectiveMethod = outcome.extractionMethod() != null
                ? outcome.extractionMethod()
                : validatedFile.extractionMethod();
        if (effectiveMethod == ImportExtractionMethod.OCR
                || effectiveMethod == ImportExtractionMethod.PDF_TEXT
                || effectiveMethod == ImportExtractionMethod.HYBRID_PDF) {
            boolean hasShorthandOff = allRows.stream()
                    .flatMap(r -> r.cells().stream())
                    .anyMatch(c -> c.normalizedShift() == ShiftType.OFF
                            && ("O".equalsIgnoreCase(safeTrim(c.rawValue()))
                            || "WO".equalsIgnoreCase(safeTrim(c.rawValue()))
                            || "W/O".equalsIgnoreCase(safeTrim(c.rawValue()))));
            boolean mentionsLegend = outcome.sourcePages() != null && outcome.sourcePages().stream()
                    .anyMatch(p -> p.rawTextPreview() != null && p.rawTextPreview().toLowerCase(Locale.ROOT).contains("legend"));
            if (hasShorthandOff && !mentionsLegend) {
                issues.add(new ImportValidationIssue(
                        ImportIssueCode.INCONSISTENT_TABLE,
                        ImportIssueSeverity.INFO,
                        null,
                        0,
                        0,
                        null,
                        "WO/O",
                        "Document contains shorthand OFF/WO markers without an explicit shift legend; verify meaning during review"
                ));
            }
        }

        return buildExtractedDto(
                validatedFile.sanitizedFilename(),
                validatedFile.sourceFormat(),
                effectiveMethod,
                sheetNames,
                detectedDates,
                allRows,
                issues,
                outcome.metadata(),
                outcome.sourcePages()
        );
    }

    /**
     * Re-evaluates draft rows after Admin edits, reconstructing duplicate-row checks
     * and validation summary counts without altering original row/cell provenance.
     */
    public ExtractedRosterDTO revalidateEditedRoster(ExtractedRosterDTO edited) {
        List<ImportValidationIssue> issues = new ArrayList<>();
        Set<LocalDate> detectedDates = new TreeSet<>();
        Set<String> seenEmpDateKeys = new HashSet<>();

        for (NormalizedRosterRowDTO row : edited.rows()) {
            if (row.employeeMatch() == null || row.employeeMatch().matchedEmployeeId() == null) {
                if (row.employeeMatch() == null) {
                    issues.add(new ImportValidationIssue(
                            ImportIssueCode.MISSING_EMPLOYEE, ImportIssueSeverity.ERROR,
                            row.sheetName(), row.rowNumber(), 1, null, null,
                            "Employee resolution is missing on row " + row.rowNumber()));
                } else if (row.employeeMatch().status() == EmployeeMatchStatus.AMBIGUOUS) {
                    issues.add(new ImportValidationIssue(
                            ImportIssueCode.AMBIGUOUS_EMPLOYEE, ImportIssueSeverity.WARNING,
                            row.sheetName(), row.rowNumber(), 1, "Employee", row.rawEmployeeName(),
                            row.employeeMatch().warningMessage()));
                } else {
                    issues.add(new ImportValidationIssue(
                            ImportIssueCode.UNKNOWN_EMPLOYEE, ImportIssueSeverity.WARNING,
                            row.sheetName(), row.rowNumber(), 1, "Employee",
                            displayEmp(row.rawEmployeeCode(), row.rawEmployeeName(), row.rawEmployeeEmail()),
                            row.employeeMatch().warningMessage()));
                }
            }

            String empKey = resolveEmployeeDuplicateKey(
                    row.employeeMatch() != null ? row.employeeMatch()
                            : new EmployeeMatchResult(EmployeeMatchStatus.UNMATCHED, null, null, null, 0.0, List.of(), null),
                    row.rawEmployeeCode(), row.rawEmployeeEmail(), row.rawEmployeeName(), row.rowNumber());

            for (NormalizedCellDTO cell : row.cells()) {
                if (cell.parsedDate() != null) {
                    detectedDates.add(cell.parsedDate());
                    if (!seenEmpDateKeys.add(empKey + "::" + cell.parsedDate())) {
                        issues.add(new ImportValidationIssue(
                                ImportIssueCode.DUPLICATE_ROW, ImportIssueSeverity.WARNING,
                                row.sheetName(), cell.rowNumber(), cell.columnIndex(), cell.dateHeaderRaw(), cell.rawValue(),
                                "Duplicate assignment entry for employee '"
                                        + displayEmp(row.rawEmployeeCode(), row.rawEmployeeName(), row.rawEmployeeEmail())
                                        + "' on date " + cell.parsedDate()));
                    }
                } else {
                    issues.add(new ImportValidationIssue(
                            ImportIssueCode.INVALID_DATE, ImportIssueSeverity.ERROR,
                            row.sheetName(), cell.rowNumber(), cell.columnIndex(), cell.dateHeaderRaw(), cell.dateHeaderRaw(),
                            "Invalid or missing date on row " + cell.rowNumber()));
                }

                if (cell.validationStatus() == CellValidationStatus.BLANK) {
                    issues.add(new ImportValidationIssue(
                            ImportIssueCode.EMPTY_SHIFT_CELL, ImportIssueSeverity.INFO,
                            row.sheetName(), cell.rowNumber(), cell.columnIndex(), cell.dateHeaderRaw(), cell.rawValue(),
                            cell.warningMessage() != null ? cell.warningMessage() : "Empty shift cell"));
                } else if (cell.validationStatus() != CellValidationStatus.VALID) {
                    issues.add(new ImportValidationIssue(
                            ImportIssueCode.UNKNOWN_SHIFT, ImportIssueSeverity.WARNING,
                            row.sheetName(), cell.rowNumber(), cell.columnIndex(), cell.dateHeaderRaw(), cell.rawValue(),
                            cell.warningMessage() != null ? cell.warningMessage()
                                    : ("Unresolved shift value '" + cell.rawValue() + "'")));
                }
            }
        }

        return buildExtractedDto(
                edited.sourceFilename(),
                edited.sourceFormat(),
                edited.extractionMethod(),
                edited.sheetNames(),
                detectedDates,
                edited.rows(),
                issues,
                edited.sourceMetadata(),
                edited.sourcePages()
        );
    }

    private ExtractedRosterDTO buildExtractedDto(String sourceFilename,
                                               ImportSourceFormat sourceFormat,
                                               ImportExtractionMethod extractionMethod,
                                               List<String> sheetNames,
                                               Set<LocalDate> detectedDates,
                                               List<NormalizedRosterRowDTO> allRows,
                                               List<ImportValidationIssue> issues,
                                               DocumentExtractionMetadataDTO sourceMetadata,
                                               List<SourcePageSummaryDTO> sourcePages) {
        int totalCells = 0;
        int validCells = 0;
        int reviewRequiredCells = 0;
        int unknownShiftCells = 0;
        int blankShiftCells = 0;
        int unmatchedEmployees = 0;
        int ambiguousEmployees = 0;
        int fuzzySuggestedEmployees = 0;
        int duplicateRowCount = 0;

        for (NormalizedRosterRowDTO row : allRows) {
            if (row.employeeMatch() != null) {
                switch (row.employeeMatch().status()) {
                    case UNMATCHED -> unmatchedEmployees++;
                    case AMBIGUOUS -> ambiguousEmployees++;
                    case FUZZY_SUGGESTION -> fuzzySuggestedEmployees++;
                    default -> {
                    }
                }
            } else {
                unmatchedEmployees++;
            }
            for (NormalizedCellDTO cell : row.cells()) {
                totalCells++;
                switch (cell.validationStatus()) {
                    case VALID -> validCells++;
                    case NEEDS_REVIEW, AMBIGUOUS -> reviewRequiredCells++;
                    case UNKNOWN -> unknownShiftCells++;
                    case BLANK -> blankShiftCells++;
                }
            }
        }

        for (ImportValidationIssue issue : issues) {
            if (issue.code() == ImportIssueCode.DUPLICATE_ROW) {
                duplicateRowCount++;
            }
        }

        int errorCount = (int) issues.stream().filter(i -> i.severity() == ImportIssueSeverity.ERROR).count();
        int warningCount = (int) issues.stream().filter(i -> i.severity() == ImportIssueSeverity.WARNING).count();
        boolean structuralValid = errorCount == 0 && !allRows.isEmpty() && !detectedDates.isEmpty();

        RosterExtractionValidationResult validationResult = new RosterExtractionValidationResult(
                structuralValid,
                allRows.size(),
                totalCells,
                validCells,
                reviewRequiredCells,
                unknownShiftCells,
                blankShiftCells,
                unmatchedEmployees,
                ambiguousEmployees,
                fuzzySuggestedEmployees,
                duplicateRowCount,
                errorCount,
                warningCount,
                false,
                null,
                List.copyOf(issues)
        );

        return new ExtractedRosterDTO(
                sourceFilename,
                sourceFormat,
                extractionMethod,
                List.copyOf(sheetNames),
                List.copyOf(detectedDates),
                List.copyOf(allRows),
                validationResult,
                sourceMetadata,
                sourcePages != null ? List.copyOf(sourcePages) : List.of()
        );
    }

    private List<NormalizedRosterRowDTO> attachConfidenceMetadata(
            List<NormalizedRosterRowDTO> rows,
            Integer pageNumber,
            ImportConfidenceLevel sheetLevel,
            double sheetScore,
            Map<Integer, Double> rowScores) {
        if (pageNumber == null && (rowScores == null || rowScores.isEmpty()) && sheetLevel == ImportConfidenceLevel.HIGH) {
            return rows;
        }
        List<NormalizedRosterRowDTO> enriched = new ArrayList<>(rows.size());
        for (NormalizedRosterRowDTO row : rows) {
            double score = rowScores.getOrDefault(row.rowNumber(), sheetScore);
            ImportConfidenceLevel lvl = score >= 0.85d
                    ? ImportConfidenceLevel.HIGH
                    : (score >= 0.60d ? ImportConfidenceLevel.MEDIUM : ImportConfidenceLevel.LOW);
            List<NormalizedCellDTO> enrichedCells = new ArrayList<>(row.cells().size());
            for (NormalizedCellDTO cell : row.cells()) {
                double cScore = rowScores.getOrDefault(cell.rowNumber(), score);
                ImportConfidenceLevel cLvl = cScore >= 0.85d
                        ? ImportConfidenceLevel.HIGH
                        : (cScore >= 0.60d ? ImportConfidenceLevel.MEDIUM : ImportConfidenceLevel.LOW);
                enrichedCells.add(new NormalizedCellDTO(
                        cell.dateHeaderRaw(), cell.parsedDate(), cell.rowNumber(), cell.columnIndex(),
                        cell.sheetName(), cell.rawValue(), cell.normalizedShift(), cell.normalizedCategory(),
                        cell.validationStatus(), cell.warningMessage(), cell.originalRawValue(),
                        cell.manuallyEdited(), pageNumber, cLvl, cScore
                ));
            }
            enriched.add(new NormalizedRosterRowDTO(
                    row.sheetName(), row.rowNumber(), row.rawEmployeeCode(), row.rawEmployeeEmail(),
                    row.rawEmployeeName(), row.rawDepartment(), row.employeeMatch(), List.copyOf(enrichedCells),
                    row.originalEmployeeLabel(), row.manuallyMapped(), pageNumber, lvl, score
            ));
        }
        return List.copyOf(enriched);
    }

    /**
     * Supports transposed layouts where dates appear down rows (col 0) and employees appear across header columns.
     */
    private List<NormalizedRosterRowDTO> tryNormalizeTransposedSheet(
            ExtractedRawSheet sheet,
            EmployeeCatalogIndex catalog,
            List<ImportValidationIssue> issues,
            Set<LocalDate> detectedDates,
            Set<String> seenEmpDateKeys,
            Integer pageNumber,
            ImportConfidenceLevel sheetLevel,
            double sheetScore,
            Map<Integer, Double> rowScores) {
        List<ExtractedRawRow> rawRows = sheet.rows();
        int limit = Math.min(rawRows.size(), HEADER_SCAN_LIMIT);
        for (int h = 0; h < limit; h++) {
            List<String> hdrCells = rawRows.get(h).cells();
            int dateCol = -1;
            for (int c = 0; c < hdrCells.size(); c++) {
                if (TALL_DATE_HEADERS.contains(normalizeHeaderToken(safeTrim(hdrCells.get(c))))) {
                    dateCol = c;
                    break;
                }
            }
            if (dateCol < 0 || hdrCells.size() < 2) {
                continue;
            }
            // Confirm at least one subsequent row parses as a valid roster date in dateCol
            int validDateRows = 0;
            for (int r = h + 1; r < rawRows.size(); r++) {
                if (tryParseDateToken(cellAt(rawRows.get(r).cells(), dateCol)) != null) {
                    validDateRows++;
                }
            }
            if (validDateRows == 0) {
                continue;
            }

            List<Integer> empCols = new ArrayList<>();
            for (int c = 0; c < hdrCells.size(); c++) {
                if (c == dateCol) {
                    continue;
                }
                String hVal = safeTrim(hdrCells.get(c));
                if (!hVal.isEmpty() && tryParseDateToken(hVal) == null
                        && !DEPARTMENT_HEADERS.contains(normalizeHeaderToken(hVal))) {
                    empCols.add(c);
                }
            }
            if (empCols.isEmpty()) {
                continue;
            }

            List<NormalizedRosterRowDTO> result = new ArrayList<>();
            for (int empColIdx : empCols) {
                String empToken = safeTrim(hdrCells.get(empColIdx));
                int syntheticRowNum = rawRows.get(h).rowNumber() + empColIdx;
                // Interpret header token as employee code if known, otherwise employee name
                String asCode = catalog.byCode().containsKey(empToken.toUpperCase(Locale.ROOT)) ? empToken : "";
                String asName = asCode.isEmpty() ? empToken : "";
                EmployeeMatchResult match = matchEmployee(asCode, "", asName, catalog,
                        sheet.sheetName(), syntheticRowNum, issues);
                String empDupKey = resolveEmployeeDuplicateKey(match, asCode, "", asName, syntheticRowNum);

                List<NormalizedCellDTO> empCells = new ArrayList<>();
                for (int r = h + 1; r < rawRows.size(); r++) {
                    ExtractedRawRow row = rawRows.get(r);
                    String rawDate = cellAt(row.cells(), dateCol);
                    LocalDate parsedDate = tryParseDateToken(rawDate);
                    if (parsedDate == null) {
                        continue;
                    }
                    detectedDates.add(parsedDate);
                    String rawVal = cellAt(row.cells(), empColIdx);
                    if (!seenEmpDateKeys.add(empDupKey + "::" + parsedDate)) {
                        issues.add(new ImportValidationIssue(
                                ImportIssueCode.DUPLICATE_ROW, ImportIssueSeverity.WARNING,
                                sheet.sheetName(), row.rowNumber(), empColIdx + 1, rawDate, rawVal,
                                "Duplicate assignment entry for employee '" + empToken + "' on date " + parsedDate));
                    }
                    NormalizedCellDTO cell = normalizeShiftCell(
                            rawDate, parsedDate, row.rowNumber(), empColIdx + 1, sheet.sheetName(), rawVal, issues);
                    double cScore = rowScores.getOrDefault(row.rowNumber(), sheetScore);
                    ImportConfidenceLevel cLvl = cScore >= 0.85d
                            ? ImportConfidenceLevel.HIGH
                            : (cScore >= 0.60d ? ImportConfidenceLevel.MEDIUM : ImportConfidenceLevel.LOW);
                    empCells.add(new NormalizedCellDTO(
                            cell.dateHeaderRaw(), cell.parsedDate(), cell.rowNumber(), cell.columnIndex(),
                            cell.sheetName(), cell.rawValue(), cell.normalizedShift(), cell.normalizedCategory(),
                            cell.validationStatus(), cell.warningMessage(), cell.originalRawValue(),
                            cell.manuallyEdited(), pageNumber, cLvl, cScore));
                }

                result.add(new NormalizedRosterRowDTO(
                        sheet.sheetName(), syntheticRowNum, asCode, "", asName, "",
                        match, List.copyOf(empCells), empToken, false, pageNumber, sheetLevel, sheetScore));
            }
            return List.copyOf(result);
        }
        return null;
    }

    private HeaderDetection detectHeaderRow(ExtractedRawSheet sheet) {
        List<ExtractedRawRow> rows = sheet.rows();
        int limit = Math.min(rows.size(), HEADER_SCAN_LIMIT);
        int bestIdx = -1;
        int bestScore = 0;
        HeaderDetection bestDetection = null;

        for (int i = 0; i < limit; i++) {
            List<String> cells = rows.get(i).cells();
            int codeCol = -1;
            int emailCol = -1;
            int nameCol = -1;
            int deptCol = -1;
            int tallDateCol = -1;
            int tallShiftCol = -1;
            Map<Integer, LocalDate> matrixDateCols = new LinkedHashMap<>();
            List<Integer> invalidDateCols = new ArrayList<>();

            for (int c = 0; c < cells.size(); c++) {
                String raw = safeTrim(cells.get(c));
                if (raw.isEmpty()) {
                    continue;
                }
                String lower = normalizeHeaderToken(raw);
                if (codeCol < 0 && EMP_CODE_HEADERS.contains(lower)) {
                    codeCol = c;
                } else if (emailCol < 0 && EMP_EMAIL_HEADERS.contains(lower)) {
                    emailCol = c;
                } else if (nameCol < 0 && EMP_NAME_HEADERS.contains(lower)) {
                    nameCol = c;
                } else if (deptCol < 0 && DEPARTMENT_HEADERS.contains(lower)) {
                    deptCol = c;
                } else if (tallDateCol < 0 && TALL_DATE_HEADERS.contains(lower)) {
                    tallDateCol = c;
                } else if (tallShiftCol < 0 && TALL_SHIFT_HEADERS.contains(lower)) {
                    tallShiftCol = c;
                } else {
                    LocalDate parsed = tryParseDateToken(raw);
                    if (parsed != null) {
                        matrixDateCols.put(c, parsed);
                    } else if (looksLikeMalformedDateHeader(raw)) {
                        invalidDateCols.add(c);
                    }
                }
            }

            boolean hasEmpColumn = codeCol >= 0 || emailCol >= 0 || nameCol >= 0;
            boolean isTall = hasEmpColumn && tallDateCol >= 0 && tallShiftCol >= 0 && matrixDateCols.isEmpty();
            boolean isMatrix = hasEmpColumn && !matrixDateCols.isEmpty();

            int score = (codeCol >= 0 ? 3 : 0) + (emailCol >= 0 ? 2 : 0) + (nameCol >= 0 ? 3 : 0)
                    + (isTall ? 5 : 0) + (matrixDateCols.size() * 2) - (invalidDateCols.size());

            if ((isTall || isMatrix) && score > bestScore) {
                bestScore = score;
                bestIdx = i;
                bestDetection = new HeaderDetection(
                        i, codeCol, emailCol, nameCol, deptCol, isTall, tallDateCol, tallShiftCol,
                        matrixDateCols, invalidDateCols, cells);
            }
        }

        if (bestIdx >= 0) {
            return bestDetection;
        }
        return null;
    }

    private void diagnoseMissingHeader(ExtractedRawSheet sheet, List<ImportValidationIssue> issues) {
        int rowNum = sheet.rows().isEmpty() ? 0 : sheet.rows().get(0).rowNumber();
        boolean sawEmpHint = false;
        boolean sawDateHint = false;
        boolean sawInvalidDate = false;
        int limit = Math.min(sheet.rows().size(), HEADER_SCAN_LIMIT);
        for (int i = 0; i < limit; i++) {
            for (String cell : sheet.rows().get(i).cells()) {
                String lower = normalizeHeaderToken(safeTrim(cell));
                if (EMP_CODE_HEADERS.contains(lower) || EMP_EMAIL_HEADERS.contains(lower) || EMP_NAME_HEADERS.contains(lower)) {
                    sawEmpHint = true;
                }
                if (TALL_DATE_HEADERS.contains(lower) || tryParseDateToken(cell) != null) {
                    sawDateHint = true;
                } else if (looksLikeMalformedDateHeader(safeTrim(cell))) {
                    sawInvalidDate = true;
                }
            }
        }
        if (sawInvalidDate) {
            issues.add(new ImportValidationIssue(
                    ImportIssueCode.INVALID_DATE, ImportIssueSeverity.ERROR,
                    sheet.sheetName(), rowNum, 0, null, null,
                    "Worksheet '" + sheet.sheetName() + "' contains unparseable date column header(s)"));
        }
        if (sawEmpHint && !sawDateHint) {
            issues.add(new ImportValidationIssue(
                    ImportIssueCode.MISSING_DATE, ImportIssueSeverity.ERROR,
                    sheet.sheetName(), rowNum, 0, null, null,
                    "Worksheet '" + sheet.sheetName() + "' is missing valid date columns"));
            return;
        }
        if (!sawEmpHint && sawDateHint) {
            issues.add(new ImportValidationIssue(
                    ImportIssueCode.MISSING_EMPLOYEE, ImportIssueSeverity.ERROR,
                    sheet.sheetName(), rowNum, 0, null, null,
                    "Worksheet '" + sheet.sheetName() + "' is missing an employee identifier column (code, name, or email)"));
            return;
        }
        issues.add(new ImportValidationIssue(
                ImportIssueCode.UNSUPPORTED_LAYOUT, ImportIssueSeverity.ERROR,
                sheet.sheetName(), rowNum, 0, null, null,
                "Worksheet '" + sheet.sheetName() + "' is missing recognizable employee or date headers"));
    }

    private List<NormalizedRosterRowDTO> normalizeMatrixSheet(ExtractedRawSheet sheet,
                                                              HeaderDetection header,
                                                              EmployeeCatalogIndex catalog,
                                                              List<ImportValidationIssue> issues,
                                                              Set<LocalDate> detectedDates,
                                                              Set<String> seenEmpDateKeys) {
        for (int badCol : header.invalidDateCols()) {
            String rawHdr = cellAt(header.headerCells(), badCol);
            issues.add(new ImportValidationIssue(
                    ImportIssueCode.INVALID_DATE,
                    ImportIssueSeverity.ERROR,
                    sheet.sheetName(),
                    sheet.rows().get(header.rowListIndex()).rowNumber(),
                    badCol + 1,
                    rawHdr,
                    rawHdr,
                    "Unable to parse date column header '" + rawHdr + "'"
            ));
        }

        if (header.matrixDateCols().isEmpty()) {
            issues.add(new ImportValidationIssue(
                    ImportIssueCode.MISSING_DATE,
                    ImportIssueSeverity.ERROR,
                    sheet.sheetName(),
                    sheet.rows().get(header.rowListIndex()).rowNumber(),
                    0,
                    null,
                    null,
                    "No valid date columns detected in worksheet '" + sheet.sheetName() + "'"
            ));
            return List.of();
        }

        detectedDates.addAll(header.matrixDateCols().values());
        List<NormalizedRosterRowDTO> result = new ArrayList<>();

        for (int r = header.rowListIndex() + 1; r < sheet.rows().size(); r++) {
            ExtractedRawRow rawRow = sheet.rows().get(r);
            List<String> rowCells = rawRow.cells();

            String rawCode = header.codeCol() >= 0 ? cellAt(rowCells, header.codeCol()) : "";
            String rawEmail = header.emailCol() >= 0 ? cellAt(rowCells, header.emailCol()) : "";
            String rawName = header.nameCol() >= 0 ? cellAt(rowCells, header.nameCol()) : "";
            String rawDept = header.deptCol() >= 0 ? cellAt(rowCells, header.deptCol()) : "";

            // Skip repeating header rows if present mid-sheet
            if (isRepeatedHeaderRow(rawCode, rawName, rawEmail)) {
                continue;
            }

            boolean allDateCellsBlank = header.matrixDateCols().keySet().stream()
                    .allMatch(col -> cellAt(rowCells, col).isBlank());
            if (rawCode.isBlank() && rawEmail.isBlank() && rawName.isBlank() && allDateCellsBlank) {
                continue;
            }

            EmployeeMatchResult match = matchEmployee(rawCode, rawEmail, rawName, catalog,
                    sheet.sheetName(), rawRow.rowNumber(), issues);

            String empDuplicateKey = resolveEmployeeDuplicateKey(match, rawCode, rawEmail, rawName, rawRow.rowNumber());
            List<NormalizedCellDTO> normalizedCells = new ArrayList<>();

            for (Map.Entry<Integer, LocalDate> dateEntry : header.matrixDateCols().entrySet()) {
                int colIdx = dateEntry.getKey();
                LocalDate date = dateEntry.getValue();
                String rawHdr = cellAt(header.headerCells(), colIdx);
                String rawVal = cellAt(rowCells, colIdx);

                String cellDupKey = empDuplicateKey + "::" + date;
                if (!seenEmpDateKeys.add(cellDupKey)) {
                    issues.add(new ImportValidationIssue(
                            ImportIssueCode.DUPLICATE_ROW,
                            ImportIssueSeverity.WARNING,
                            sheet.sheetName(),
                            rawRow.rowNumber(),
                            colIdx + 1,
                            rawHdr,
                            rawVal,
                            "Duplicate assignment entry for employee '" + displayEmp(rawCode, rawName, rawEmail)
                                    + "' on date " + date
                    ));
                }

                normalizedCells.add(normalizeShiftCell(
                        rawHdr, date, rawRow.rowNumber(), colIdx + 1, sheet.sheetName(), rawVal, issues));
            }

            result.add(new NormalizedRosterRowDTO(
                    sheet.sheetName(), rawRow.rowNumber(), rawCode, rawEmail, rawName, rawDept, match, normalizedCells));
        }

        return result;
    }

    private List<NormalizedRosterRowDTO> normalizeTallSheet(ExtractedRawSheet sheet,
                                                            HeaderDetection header,
                                                            EmployeeCatalogIndex catalog,
                                                            List<ImportValidationIssue> issues,
                                                            Set<LocalDate> detectedDates,
                                                            Set<String> seenEmpDateKeys) {
        Map<String, List<NormalizedCellDTO>> groupedCells = new LinkedHashMap<>();
        Map<String, TallRowMeta> groupedMeta = new LinkedHashMap<>();

        for (int r = header.rowListIndex() + 1; r < sheet.rows().size(); r++) {
            ExtractedRawRow rawRow = sheet.rows().get(r);
            List<String> rowCells = rawRow.cells();

            String rawCode = header.codeCol() >= 0 ? cellAt(rowCells, header.codeCol()) : "";
            String rawEmail = header.emailCol() >= 0 ? cellAt(rowCells, header.emailCol()) : "";
            String rawName = header.nameCol() >= 0 ? cellAt(rowCells, header.nameCol()) : "";
            String rawDept = header.deptCol() >= 0 ? cellAt(rowCells, header.deptCol()) : "";
            String rawDate = cellAt(rowCells, header.tallDateCol());
            String rawShift = cellAt(rowCells, header.tallShiftCol());

            if (rawCode.isBlank() && rawEmail.isBlank() && rawName.isBlank() && rawDate.isBlank() && rawShift.isBlank()) {
                continue;
            }

            LocalDate parsedDate = tryParseDateToken(rawDate);
            if (parsedDate == null) {
                issues.add(new ImportValidationIssue(
                        rawDate.isBlank() ? ImportIssueCode.MISSING_DATE : ImportIssueCode.INVALID_DATE,
                        ImportIssueSeverity.ERROR,
                        sheet.sheetName(),
                        rawRow.rowNumber(),
                        header.tallDateCol() + 1,
                        cellAt(header.headerCells(), header.tallDateCol()),
                        rawDate,
                        "Invalid or missing roster date '" + rawDate + "' in row " + rawRow.rowNumber()
                ));
                continue;
            }
            detectedDates.add(parsedDate);

            EmployeeMatchResult match = matchEmployee(rawCode, rawEmail, rawName, catalog,
                    sheet.sheetName(), rawRow.rowNumber(), issues);
            String empKey = resolveEmployeeDuplicateKey(match, rawCode, rawEmail, rawName, rawRow.rowNumber());

            if (!seenEmpDateKeys.add(empKey + "::" + parsedDate)) {
                issues.add(new ImportValidationIssue(
                        ImportIssueCode.DUPLICATE_ROW,
                        ImportIssueSeverity.WARNING,
                        sheet.sheetName(),
                        rawRow.rowNumber(),
                        header.tallShiftCol() + 1,
                        cellAt(header.headerCells(), header.tallShiftCol()),
                        rawShift,
                        "Duplicate row for employee '" + displayEmp(rawCode, rawName, rawEmail)
                                + "' on date " + parsedDate
                ));
            }

            NormalizedCellDTO cell = normalizeShiftCell(
                    rawDate, parsedDate, rawRow.rowNumber(), header.tallShiftCol() + 1, sheet.sheetName(), rawShift, issues);
            groupedCells.computeIfAbsent(empKey, k -> new ArrayList<>()).add(cell);
            groupedMeta.putIfAbsent(empKey, new TallRowMeta(rawRow.rowNumber(), rawCode, rawEmail, rawName, rawDept, match));
        }

        List<NormalizedRosterRowDTO> rows = new ArrayList<>();
        for (Map.Entry<String, List<NormalizedCellDTO>> entry : groupedCells.entrySet()) {
            TallRowMeta meta = groupedMeta.get(entry.getKey());
            rows.add(new NormalizedRosterRowDTO(
                    sheet.sheetName(), meta.firstRowNumber(), meta.rawCode(), meta.rawEmail(),
                    meta.rawName(), meta.rawDept(), meta.match(), List.copyOf(entry.getValue())));
        }
        return rows;
    }

    public EmployeeCatalogIndex loadEmployeeCatalogIndex() {
        return buildCatalogIndex(employeeRepository.findAllByOrderByIdAsc());
    }

    public NormalizedCellDTO normalizeEditedShiftCell(NormalizedCellDTO existing,
                                                      LocalDate correctedDate,
                                                      String correctedRawShiftValue,
                                                      Boolean weeklyOff) {
        String effectiveRaw = Boolean.TRUE.equals(weeklyOff)
                ? "OFF"
                : (correctedRawShiftValue != null ? correctedRawShiftValue : existing.rawValue());
        LocalDate effectiveDate = correctedDate != null ? correctedDate : existing.parsedDate();
        List<ImportValidationIssue> dummyIssues = new ArrayList<>();
        NormalizedCellDTO normalized = normalizeShiftCell(
                existing.dateHeaderRaw(), effectiveDate, existing.rowNumber(), existing.columnIndex(),
                existing.sheetName(), effectiveRaw, dummyIssues);
        String original = existing.originalRawValue() != null ? existing.originalRawValue() : existing.rawValue();
        return new NormalizedCellDTO(
                normalized.dateHeaderRaw(),
                normalized.parsedDate(),
                normalized.rowNumber(),
                normalized.columnIndex(),
                normalized.sheetName(),
                normalized.rawValue(),
                normalized.normalizedShift(),
                normalized.normalizedCategory(),
                normalized.validationStatus(),
                normalized.warningMessage(),
                original,
                true,
                existing.sourcePageNumber(),
                existing.confidenceLevel(),
                existing.confidenceScore()
        );
    }

    public NormalizedCellDTO normalizeShiftCell(String dateHeaderRaw,
                                               LocalDate parsedDate,
                                               int rowNumber,
                                               int columnNumber,
                                               String sheetName,
                                               String rawValue,
                                               List<ImportValidationIssue> issues) {
        String trimmed = safeTrim(rawValue);
        if (trimmed.isEmpty()) {
            issues.add(new ImportValidationIssue(
                    ImportIssueCode.EMPTY_SHIFT_CELL,
                    ImportIssueSeverity.INFO,
                    sheetName,
                    rowNumber,
                    columnNumber,
                    dateHeaderRaw,
                    rawValue,
                    "Empty shift value on " + parsedDate + " requires Admin verification"
            ));
            return new NormalizedCellDTO(
                    dateHeaderRaw, parsedDate, rowNumber, columnNumber, sheetName,
                    "", null, "EMPTY", CellValidationStatus.BLANK, "Empty shift cell");
        }

        String token = trimmed.toUpperCase(Locale.ROOT).replaceAll("[_\\s]+", " ").trim();
        return switch (token) {
            case "M", "MORNING", "MORNING SHIFT" -> new NormalizedCellDTO(
                    dateHeaderRaw, parsedDate, rowNumber, columnNumber, sheetName,
                    rawValue, ShiftType.MORNING, "MORNING", CellValidationStatus.VALID, null);
            case "G", "GEN", "GENERAL", "GENERAL SHIFT" -> new NormalizedCellDTO(
                    dateHeaderRaw, parsedDate, rowNumber, columnNumber, sheetName,
                    rawValue, ShiftType.GENERAL, "GENERAL", CellValidationStatus.VALID, null);
            case "E", "EVENING", "EVENING SHIFT" -> new NormalizedCellDTO(
                    dateHeaderRaw, parsedDate, rowNumber, columnNumber, sheetName,
                    rawValue, ShiftType.EVENING, "EVENING", CellValidationStatus.VALID, null);
            case "N", "NIGHT", "NIGHT SHIFT" -> new NormalizedCellDTO(
                    dateHeaderRaw, parsedDate, rowNumber, columnNumber, sheetName,
                    rawValue, ShiftType.NIGHT, "NIGHT", CellValidationStatus.VALID, null);
            case "O", "OFF", "WO", "WEEKLY OFF", "W/O" -> new NormalizedCellDTO(
                    dateHeaderRaw, parsedDate, rowNumber, columnNumber, sheetName,
                    rawValue, ShiftType.OFF, "OFF", CellValidationStatus.VALID, null);
            case "L", "LEAVE", "LV", "ON LEAVE" -> {
                String warn = "Ambiguous leave marker '" + trimmed
                        + "' on " + parsedDate + " requires Admin review (not auto-confirmed as approved leave)";
                issues.add(new ImportValidationIssue(
                        ImportIssueCode.UNKNOWN_SHIFT,
                        ImportIssueSeverity.WARNING,
                        sheetName,
                        rowNumber,
                        columnNumber,
                        dateHeaderRaw,
                        rawValue,
                        warn
                ));
                yield new NormalizedCellDTO(
                        dateHeaderRaw, parsedDate, rowNumber, columnNumber, sheetName,
                        rawValue, null, "LEAVE_MARKER", CellValidationStatus.AMBIGUOUS, warn);
            }
            case "H", "HOLIDAY", "HOL", "PH", "PUBLIC HOLIDAY" -> {
                String warn = "Holiday marker '" + trimmed
                        + "' on " + parsedDate + " is not an employee shift and requires Admin review";
                issues.add(new ImportValidationIssue(
                        ImportIssueCode.UNKNOWN_SHIFT,
                        ImportIssueSeverity.WARNING,
                        sheetName,
                        rowNumber,
                        columnNumber,
                        dateHeaderRaw,
                        rawValue,
                        warn
                ));
                yield new NormalizedCellDTO(
                        dateHeaderRaw, parsedDate, rowNumber, columnNumber, sheetName,
                        rawValue, null, "HOLIDAY_MARKER", CellValidationStatus.NEEDS_REVIEW, warn);
            }
            default -> {
                String warn = "Unknown shift value '" + trimmed + "' on " + parsedDate + " flagged for Admin review";
                issues.add(new ImportValidationIssue(
                        ImportIssueCode.UNKNOWN_SHIFT,
                        ImportIssueSeverity.WARNING,
                        sheetName,
                        rowNumber,
                        columnNumber,
                        dateHeaderRaw,
                        rawValue,
                        warn
                ));
                yield new NormalizedCellDTO(
                        dateHeaderRaw, parsedDate, rowNumber, columnNumber, sheetName,
                        rawValue, null, "UNKNOWN", CellValidationStatus.UNKNOWN, warn);
            }
        };
    }

    public EmployeeMatchResult matchEmployee(String rawCode,
                                             String rawEmail,
                                             String rawName,
                                             EmployeeCatalogIndex catalog,
                                             String sheetName,
                                             int rowNumber,
                                             List<ImportValidationIssue> issues) {
        String codeKey = safeTrim(rawCode).toUpperCase(Locale.ROOT);
        String emailKey = safeTrim(rawEmail).toLowerCase(Locale.ROOT);
        String nameKey = normalizePersonName(rawName);

        if (codeKey.isEmpty() && emailKey.isEmpty() && nameKey.isEmpty()) {
            String msg = "Missing employee identifier (code, email, and name are all blank)";
            issues.add(new ImportValidationIssue(
                    ImportIssueCode.MISSING_EMPLOYEE, ImportIssueSeverity.ERROR,
                    sheetName, rowNumber, 1, null, null, msg));
            return new EmployeeMatchResult(EmployeeMatchStatus.UNMATCHED, null, null, null, 0.0, List.of(), msg);
        }

        // Priority 1: Exact employee code
        if (!codeKey.isEmpty()) {
            Employee byCode = catalog.byCode().get(codeKey);
            if (byCode != null) {
                return new EmployeeMatchResult(
                        EmployeeMatchStatus.EXACT_CODE, byCode.getId(), byCode.getEmployeeCode(),
                        fullName(byCode), 1.0, List.of(toCandidate(byCode, 1.0)), null);
            }
        }

        // Priority 2: Exact normalized email
        if (!emailKey.isEmpty()) {
            Employee byEmail = catalog.byEmail().get(emailKey);
            if (byEmail != null) {
                return new EmployeeMatchResult(
                        EmployeeMatchStatus.EXACT_EMAIL, byEmail.getId(), byEmail.getEmployeeCode(),
                        fullName(byEmail), 1.0, List.of(toCandidate(byEmail, 1.0)), null);
            }
        }

        // Priority 3: Exact normalized employee name (never auto-map if ambiguous)
        if (!nameKey.isEmpty()) {
            List<Employee> exactNamed = catalog.byNormalizedName().get(nameKey);
            if (exactNamed != null && exactNamed.size() == 1) {
                Employee match = exactNamed.get(0);
                return new EmployeeMatchResult(
                        EmployeeMatchStatus.EXACT_NAME, match.getId(), match.getEmployeeCode(),
                        fullName(match), 1.0, List.of(toCandidate(match, 1.0)), null);
            }
            if (exactNamed != null && exactNamed.size() > 1) {
                List<EmployeeCandidateMatch> cands = exactNamed.stream()
                        .map(e -> toCandidate(e, 1.0))
                        .toList();
                String msg = "Ambiguous employee name '" + rawName + "' matches " + exactNamed.size() + " WRMS employees";
                issues.add(new ImportValidationIssue(
                        ImportIssueCode.AMBIGUOUS_EMPLOYEE, ImportIssueSeverity.WARNING,
                        sheetName, rowNumber, 1, "Employee Name", rawName, msg));
                return new EmployeeMatchResult(
                        EmployeeMatchStatus.AMBIGUOUS, null, null, null, 0.9, cands, msg);
            }

            // Priority 4: Fuzzy name suggestion only (NEVER confirmed automatically)
            List<EmployeeCandidateMatch> fuzzyMatches = findFuzzyCandidates(nameKey, catalog.allEmployees());
            if (!fuzzyMatches.isEmpty()) {
                double bestScore = fuzzyMatches.get(0).similarityScore();
                String msg = "No exact match for '" + displayEmp(rawCode, rawName, rawEmail)
                        + "'; fuzzy suggestion(s) require Admin confirmation";
                issues.add(new ImportValidationIssue(
                        ImportIssueCode.UNKNOWN_EMPLOYEE, ImportIssueSeverity.WARNING,
                        sheetName, rowNumber, 1, "Employee", displayEmp(rawCode, rawName, rawEmail), msg));
                return new EmployeeMatchResult(
                        EmployeeMatchStatus.FUZZY_SUGGESTION, null, null, null, bestScore, fuzzyMatches, msg);
            }
        }

        String msg = "Unmatched employee '" + displayEmp(rawCode, rawName, rawEmail) + "'";
        issues.add(new ImportValidationIssue(
                ImportIssueCode.UNKNOWN_EMPLOYEE, ImportIssueSeverity.WARNING,
                sheetName, rowNumber, 1, "Employee", displayEmp(rawCode, rawName, rawEmail), msg));
        return new EmployeeMatchResult(EmployeeMatchStatus.UNMATCHED, null, null, null, 0.0, List.of(), msg);
    }

    private EmployeeCatalogIndex buildCatalogIndex(List<Employee> employees) {
        Map<String, Employee> byCode = new HashMap<>();
        Map<String, Employee> byEmail = new HashMap<>();
        Map<String, List<Employee>> byName = new HashMap<>();

        for (Employee emp : employees) {
            if (emp.getEmployeeCode() != null && !emp.getEmployeeCode().isBlank()) {
                byCode.put(emp.getEmployeeCode().trim().toUpperCase(Locale.ROOT), emp);
            }
            if (emp.getEmail() != null && !emp.getEmail().isBlank()) {
                byEmail.put(emp.getEmail().trim().toLowerCase(Locale.ROOT), emp);
            }
            String normFull = normalizePersonName(fullName(emp));
            if (!normFull.isEmpty()) {
                byName.computeIfAbsent(normFull, k -> new ArrayList<>()).add(emp);
            }
        }
        return new EmployeeCatalogIndex(employees, byCode, byEmail, byName);
    }

    private List<EmployeeCandidateMatch> findFuzzyCandidates(String targetName, List<Employee> allEmployees) {
        List<EmployeeCandidateMatch> scored = new ArrayList<>();
        for (Employee emp : allEmployees) {
            String candidateName = normalizePersonName(fullName(emp));
            if (candidateName.isEmpty()) {
                continue;
            }
            double score = similarityScore(targetName, candidateName);
            if (score >= FUZZY_SUGGESTION_THRESHOLD) {
                scored.add(toCandidate(emp, Math.round(score * 1000.0) / 1000.0));
            }
        }
        scored.sort(Comparator.comparingDouble(EmployeeCandidateMatch::similarityScore).reversed());
        return scored.size() > MAX_FUZZY_CANDIDATES ? scored.subList(0, MAX_FUZZY_CANDIDATES) : scored;
    }

    private double similarityScore(String a, String b) {
        if (a.equals(b)) {
            return 1.0;
        }
        int dist = levenshteinDistance(a, b);
        int maxLen = Math.max(a.length(), b.length());
        double levSim = maxLen == 0 ? 1.0 : 1.0 - ((double) dist / maxLen);
        if (b.contains(a) || a.contains(b)) {
            return Math.max(levSim, 0.80);
        }
        return levSim;
    }

    private int levenshteinDistance(String s1, String s2) {
        int[] prev = new int[s2.length() + 1];
        int[] curr = new int[s2.length() + 1];
        for (int j = 0; j <= s2.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= s1.length(); i++) {
            curr[0] = i;
            for (int j = 1; j <= s2.length(); j++) {
                int cost = s1.charAt(i - 1) == s2.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            System.arraycopy(curr, 0, prev, 0, curr.length);
        }
        return prev[s2.length()];
    }

    private LocalDate tryParseDateToken(String raw) {
        String trimmed = safeTrim(raw);
        if (trimmed.isEmpty()) {
            return null;
        }
        if (NUMERIC_SERIAL_PATTERN.matcher(trimmed).matches()) {
            try {
                double serial = Double.parseDouble(trimmed);
                if (serial >= 36526 && serial <= 73050) {
                    return DateUtil.getLocalDateTime(serial).toLocalDate();
                }
            } catch (Exception ignored) {
            }
        }

        LocalDate direct = parseWithFormatters(trimmed);
        if (direct != null) {
            return direct;
        }
        Matcher m = EMBEDDED_DATE_PATTERN.matcher(trimmed);
        if (m.find()) {
            return parseWithFormatters(m.group(1));
        }
        return null;
    }

    private LocalDate parseWithFormatters(String token) {
        for (DateTimeFormatter fmt : DATE_FORMATTERS) {
            try {
                return LocalDate.parse(token.trim(), fmt);
            } catch (DateTimeParseException ignored) {
            }
        }
        return null;
    }

    private boolean looksLikeMalformedDateHeader(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        return lower.matches(".*\\d{4}[-/]\\d{1,2}.*")
                || lower.matches(".*\\b(mon|tue|wed|thu|fri|sat|sun)\\b.*\\d+.*");
    }

    private boolean isRepeatedHeaderRow(String rawCode, String rawName, String rawEmail) {
        return EMP_CODE_HEADERS.contains(normalizeHeaderToken(rawCode))
                || EMP_NAME_HEADERS.contains(normalizeHeaderToken(rawName))
                || EMP_EMAIL_HEADERS.contains(normalizeHeaderToken(rawEmail));
    }

    private String resolveEmployeeDuplicateKey(EmployeeMatchResult match,
                                               String rawCode,
                                               String rawEmail,
                                               String rawName,
                                               int rowNumber) {
        if (match.matchedEmployeeId() != null) {
            return "EMP_ID:" + match.matchedEmployeeId();
        }
        String code = safeTrim(rawCode).toUpperCase(Locale.ROOT);
        if (!code.isEmpty()) {
            return "RAW_CODE:" + code;
        }
        String email = safeTrim(rawEmail).toLowerCase(Locale.ROOT);
        if (!email.isEmpty()) {
            return "RAW_EMAIL:" + email;
        }
        String name = normalizePersonName(rawName);
        if (!name.isEmpty()) {
            return "RAW_NAME:" + name;
        }
        return "ROW:" + rowNumber;
    }

    private String normalizeHeaderToken(String raw) {
        return raw.toLowerCase(Locale.ROOT).replaceAll("[\\s_\\-]+", " ").trim();
    }

    private String normalizePersonName(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private String fullName(Employee e) {
        String f = safeTrim(e.getFirstName());
        String l = safeTrim(e.getLastName());
        return l.isEmpty() ? f : (f + " " + l);
    }

    private EmployeeCandidateMatch toCandidate(Employee e, double score) {
        return new EmployeeCandidateMatch(e.getId(), e.getEmployeeCode(), fullName(e), e.getEmail(), score);
    }

    private String cellAt(List<String> cells, int idx) {
        if (cells == null || idx < 0 || idx >= cells.size()) {
            return "";
        }
        return safeTrim(cells.get(idx));
    }

    private String displayEmp(String code, String name, String email) {
        if (!safeTrim(code).isEmpty()) return code;
        if (!safeTrim(name).isEmpty()) return name;
        if (!safeTrim(email).isEmpty()) return email;
        return "(blank)";
    }

    private String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    public record EmployeeCatalogIndex(
            List<Employee> allEmployees,
            Map<String, Employee> byCode,
            Map<String, Employee> byEmail,
            Map<String, List<Employee>> byNormalizedName
    ) {
    }

    private record HeaderDetection(
            int rowListIndex,
            int codeCol,
            int emailCol,
            int nameCol,
            int deptCol,
            boolean tallMode,
            int tallDateCol,
            int tallShiftCol,
            Map<Integer, LocalDate> matrixDateCols,
            List<Integer> invalidDateCols,
            List<String> headerCells
    ) {
    }

    private record TallRowMeta(
            int firstRowNumber,
            String rawCode,
            String rawEmail,
            String rawName,
            String rawDept,
            EmployeeMatchResult match
    ) {
    }
}
