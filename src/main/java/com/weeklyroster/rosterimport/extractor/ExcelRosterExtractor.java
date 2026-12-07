package com.weeklyroster.rosterimport.extractor;

import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.rosterimport.dto.ExtractedRawRow;
import com.weeklyroster.rosterimport.dto.ExtractedRawSheet;
import com.weeklyroster.rosterimport.dto.ValidatedRosterFile;
import com.weeklyroster.rosterimport.entity.ImportSourceFormat;
import com.weeklyroster.rosterimport.service.RosterFileValidationService;
import com.weeklyroster.rosterimport.validation.ImportIssueCode;
import com.weeklyroster.rosterimport.validation.ImportIssueSeverity;
import com.weeklyroster.rosterimport.validation.ImportValidationIssue;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

/**
 * Deterministic Apache POI extractor for .xls and .xlsx workbooks.
 * Disables macro/external-link execution, reads cached formula values safely,
 * resolves merged regions and Excel date cells, and cleans temporary files.
 */
@Component
public class ExcelRosterExtractor implements RosterFileExtractor {

    private static final int MAX_SHEETS = 20;
    private static final int MAX_ROWS_PER_SHEET = 5000;
    private static final int MAX_COLUMNS = 100;
    private static final double MIN_INFLATE_RATIO = 0.01d;
    private static final long MAX_ENTRY_SIZE_BYTES = 25L * 1024L * 1024L;
    private static final long MAX_TEXT_SIZE_BYTES = 10L * 1024L * 1024L;
    private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE;

    private final RosterFileValidationService fileValidationService;

    public ExcelRosterExtractor(RosterFileValidationService fileValidationService) {
        this.fileValidationService = fileValidationService;
    }

    @Override
    public boolean supports(ImportSourceFormat format) {
        return format == ImportSourceFormat.XLS || format == ImportSourceFormat.XLSX;
    }

    @Override
    public List<ExtractedRawSheet> extract(ValidatedRosterFile validatedFile) {
        if (validatedFile == null || validatedFile.content() == null) {
            throw new BusinessException("Workbook content is missing");
        }
        configureZipBombProtections();

        String suffix = validatedFile.sourceFormat() == ImportSourceFormat.XLS ? ".xls" : ".xlsx";
        Path tempFile = null;
        try {
            tempFile = fileValidationService.createScopedTempFile("wrms-import-", suffix, validatedFile.content());
            try (InputStream is = Files.newInputStream(tempFile);
                 Workbook workbook = openWorkbook(is, validatedFile.sourceFormat())) {
                workbook.setForceFormulaRecalculation(false);
                return extractAllSheets(workbook, validatedFile.sanitizedFilename());
            }
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            throw new BusinessException("Failed to read Excel workbook '"
                    + validatedFile.sanitizedFilename() + "': " + e.getMessage());
        } finally {
            fileValidationService.deleteQuietly(tempFile);
        }
    }

    private void configureZipBombProtections() {
        ZipSecureFile.setMinInflateRatio(MIN_INFLATE_RATIO);
        ZipSecureFile.setMaxEntrySize(MAX_ENTRY_SIZE_BYTES);
        ZipSecureFile.setMaxTextSize(MAX_TEXT_SIZE_BYTES);
    }

    private Workbook openWorkbook(InputStream is, ImportSourceFormat format) throws IOException {
        return format == ImportSourceFormat.XLS ? new HSSFWorkbook(is) : new XSSFWorkbook(is);
    }

    private List<ExtractedRawSheet> extractAllSheets(Workbook workbook, String filename) {
        int sheetCount = workbook.getNumberOfSheets();
        if (sheetCount <= 0) {
            throw new BusinessException("Workbook '" + filename + "' contains no worksheets");
        }
        if (sheetCount > MAX_SHEETS) {
            throw new BusinessException("Workbook '" + filename + "' exceeds maximum worksheet limit (" + MAX_SHEETS + ")");
        }

        DataFormatter formatter = new DataFormatter();
        List<ExtractedRawSheet> sheets = new ArrayList<>();

        for (int s = 0; s < sheetCount; s++) {
            Sheet sheet = workbook.getSheetAt(s);
            if (sheet == null || workbook.isSheetVeryHidden(s)) {
                continue;
            }
            ExtractedRawSheet extractedSheet = extractSingleSheet(sheet, formatter);
            if (!extractedSheet.rows().isEmpty()) {
                sheets.add(extractedSheet);
            }
        }

        if (sheets.isEmpty()) {
            throw new BusinessException("Workbook '" + filename + "' contains no non-empty worksheets");
        }
        return sheets;
    }

    private ExtractedRawSheet extractSingleSheet(Sheet sheet, DataFormatter formatter) {
        String sheetName = sheet.getSheetName() != null ? sheet.getSheetName().trim() : "Sheet";
        List<ImportValidationIssue> warnings = new ArrayList<>();
        Map<Long, CellRangeAddress> mergedLookup = buildMergedRegionLookup(sheet);

        int firstRow = Math.max(0, sheet.getFirstRowNum());
        int lastRow = sheet.getLastRowNum();
        if (lastRow - firstRow + 1 > MAX_ROWS_PER_SHEET) {
            throw new BusinessException("Worksheet '" + sheetName + "' exceeds maximum row limit (" + MAX_ROWS_PER_SHEET + ")");
        }

        int maxColWidth = 0;
        for (int r = firstRow; r <= lastRow; r++) {
            Row row = sheet.getRow(r);
            if (row != null && row.getLastCellNum() > 0) {
                int lastCell = row.getLastCellNum();
                if (lastCell > MAX_COLUMNS) {
                    throw new BusinessException("Worksheet '" + sheetName + "' row " + (r + 1)
                            + " exceeds maximum column limit (" + MAX_COLUMNS + ")");
                }
                maxColWidth = Math.max(maxColWidth, lastCell);
            }
        }

        if (maxColWidth == 0) {
            return new ExtractedRawSheet(sheetName, List.of(), warnings);
        }

        List<ExtractedRawRow> rawRows = new ArrayList<>();
        for (int r = firstRow; r <= lastRow; r++) {
            List<String> cellValues = new ArrayList<>(maxColWidth);
            boolean hasMergedFill = false;
            boolean hasDirectValue = false;

            for (int c = 0; c < maxColWidth; c++) {
                String value = resolveCellText(sheet, r, c, formatter, mergedLookup, warnings, sheetName);
                if (!value.isBlank()) {
                    Row row = sheet.getRow(r);
                    Cell directCell = row != null ? row.getCell(c) : null;
                    if (directCell != null && !extractDirectCellText(directCell, formatter).isBlank()) {
                        hasDirectValue = true;
                    } else {
                        hasMergedFill = true;
                    }
                }
                cellValues.add(value);
            }

            if (hasDirectValue || hasMergedFill) {
                rawRows.add(new ExtractedRawRow(r + 1, List.copyOf(cellValues)));
            }
        }

        return new ExtractedRawSheet(sheetName, rawRows, warnings);
    }

    private Map<Long, CellRangeAddress> buildMergedRegionLookup(Sheet sheet) {
        Map<Long, CellRangeAddress> map = new HashMap<>();
        for (CellRangeAddress region : sheet.getMergedRegions()) {
            int maxR = Math.min(region.getLastRow(), MAX_ROWS_PER_SHEET - 1);
            int maxC = Math.min(region.getLastColumn(), MAX_COLUMNS - 1);
            for (int r = region.getFirstRow(); r <= maxR; r++) {
                for (int c = region.getFirstColumn(); c <= maxC; c++) {
                    map.put(cellKey(r, c), region);
                }
            }
        }
        return map;
    }

    private String resolveCellText(Sheet sheet,
                                   int rowIdx,
                                   int colIdx,
                                   DataFormatter formatter,
                                   Map<Long, CellRangeAddress> mergedLookup,
                                   List<ImportValidationIssue> warnings,
                                   String sheetName) {
        Row row = sheet.getRow(rowIdx);
        Cell directCell = row != null ? row.getCell(colIdx) : null;
        String directText = extractDirectCellText(directCell, formatter);
        if (!directText.isBlank()) {
            return directText;
        }

        CellRangeAddress merged = mergedLookup.get(cellKey(rowIdx, colIdx));
        if (merged == null) {
            return "";
        }

        // Keep wide banner merges anchored only at column 0 of the title row so header detection skips them cleanly
        boolean horizontalTitleBanner = merged.getFirstColumn() == 0
                && merged.getLastColumn() - merged.getFirstColumn() >= 3
                && isSingleValueMergedBanner(sheet, merged, formatter);
        if (horizontalTitleBanner && colIdx > merged.getFirstColumn()) {
            return "";
        }

        Row topLeftRow = sheet.getRow(merged.getFirstRow());
        Cell topLeftCell = topLeftRow != null ? topLeftRow.getCell(merged.getFirstColumn()) : null;
        String topLeftText = extractDirectCellText(topLeftCell, formatter);
        if (!topLeftText.isBlank() && merged.getLastRow() > merged.getFirstRow() && colIdx > 1) {
            warnings.add(new ImportValidationIssue(
                    ImportIssueCode.UNSUPPORTED_LAYOUT,
                    ImportIssueSeverity.INFO,
                    sheetName,
                    rowIdx + 1,
                    colIdx + 1,
                    null,
                    topLeftText,
                    "Propagated vertically merged cell value '" + topLeftText + "' for review"
            ));
        }
        return topLeftText;
    }

    private boolean isSingleValueMergedBanner(Sheet sheet, CellRangeAddress region, DataFormatter formatter) {
        Row r = sheet.getRow(region.getFirstRow());
        if (r == null) {
            return false;
        }
        short lastCell = r.getLastCellNum();
        for (int c = region.getLastColumn() + 1; c < lastCell; c++) {
            String extra = extractDirectCellText(r.getCell(c), formatter);
            if (!extra.isBlank()) {
                return false;
            }
        }
        return true;
    }

    private String extractDirectCellText(Cell cell, DataFormatter formatter) {
        if (cell == null) {
            return "";
        }
        CellType type = cell.getCellType();
        if (type == CellType.FORMULA) {
            return extractFormulaCachedValue(cell, formatter);
        }
        return extractTypedValue(cell, type, formatter);
    }

    private String extractFormulaCachedValue(Cell cell, DataFormatter formatter) {
        CellType cached = cell.getCachedFormulaResultType();
        return switch (cached) {
            case STRING -> trimSafe(cell.getStringCellValue());
            case NUMERIC -> formatNumericOrDate(cell, formatter);
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            case ERROR -> "[FORMULA_ERROR]";
            case BLANK, _NONE -> "";
            default -> "";
        };
    }

    private String extractTypedValue(Cell cell, CellType type, DataFormatter formatter) {
        return switch (type) {
            case STRING -> trimSafe(cell.getStringCellValue());
            case NUMERIC -> formatNumericOrDate(cell, formatter);
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            case ERROR -> "[CELL_ERROR]";
            case BLANK, _NONE -> "";
            default -> trimSafe(formatter.formatCellValue(cell));
        };
    }

    private String formatNumericOrDate(Cell cell, DataFormatter formatter) {
        if (DateUtil.isCellDateFormatted(cell)) {
            LocalDate date = cell.getLocalDateTimeCellValue().toLocalDate();
            return date.format(ISO_DATE);
        }
        if (cell.getCellType() == CellType.FORMULA) {
            double val = cell.getNumericCellValue();
            if (Math.floor(val) == val && !Double.isInfinite(val)) {
                return String.valueOf((long) val);
            }
            return String.valueOf(val);
        }
        return trimSafe(formatter.formatCellValue(cell));
    }

    private String trimSafe(String s) {
        return s == null ? "" : s.trim();
    }

    private long cellKey(int row, int col) {
        return (((long) row) << 32) | (col & 0xFFFFFFFFL);
    }
}
