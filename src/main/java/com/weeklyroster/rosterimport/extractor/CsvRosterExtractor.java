package com.weeklyroster.rosterimport.extractor;

import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.rosterimport.dto.ExtractedRawRow;
import com.weeklyroster.rosterimport.dto.ExtractedRawSheet;
import com.weeklyroster.rosterimport.dto.ValidatedRosterFile;
import com.weeklyroster.rosterimport.entity.ImportSourceFormat;
import com.weeklyroster.rosterimport.validation.ImportIssueCode;
import com.weeklyroster.rosterimport.validation.ImportIssueSeverity;
import com.weeklyroster.rosterimport.validation.ImportValidationIssue;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Dedicated RFC-4180-compatible CSV extractor for historical roster imports.
 */
@Component
public class CsvRosterExtractor implements RosterFileExtractor {

    private static final int MAX_ROWS = 5000;
    private static final int MAX_COLUMNS = 100;
    private static final String DEFAULT_SHEET_NAME = "CSV";

    @Override
    public boolean supports(ImportSourceFormat format) {
        return format == ImportSourceFormat.CSV;
    }

    @Override
    public List<ExtractedRawSheet> extract(ValidatedRosterFile validatedFile) {
        if (validatedFile == null || validatedFile.content() == null) {
            throw new BusinessException("CSV content is missing");
        }
        String text = new String(validatedFile.content(), StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }

        List<ExtractedRawRow> parsedRows = parseRfc4180(text);
        List<ImportValidationIssue> warnings = new ArrayList<>();

        List<ExtractedRawRow> nonEmptyRows = new ArrayList<>();
        int expectedWidth = -1;
        for (ExtractedRawRow row : parsedRows) {
            boolean allBlank = row.cells().stream().allMatch(cell -> cell == null || cell.isBlank());
            if (allBlank) {
                continue;
            }
            if (expectedWidth < 0) {
                expectedWidth = row.cells().size();
            } else if (row.cells().size() != expectedWidth) {
                warnings.add(new ImportValidationIssue(
                        ImportIssueCode.INCONSISTENT_TABLE,
                        ImportIssueSeverity.WARNING,
                        DEFAULT_SHEET_NAME,
                        row.rowNumber(),
                        row.cells().size(),
                        null,
                        null,
                        "Row " + row.rowNumber() + " has " + row.cells().size()
                                + " columns whereas header row has " + expectedWidth
                ));
            }
            nonEmptyRows.add(row);
        }

        if (nonEmptyRows.isEmpty()) {
            throw new BusinessException("CSV file '" + validatedFile.sanitizedFilename() + "' contains no data rows");
        }

        return List.of(new ExtractedRawSheet(DEFAULT_SHEET_NAME, nonEmptyRows, warnings));
    }

    private List<ExtractedRawRow> parseRfc4180(String text) {
        List<ExtractedRawRow> rows = new ArrayList<>();
        List<String> currentRow = new ArrayList<>();
        StringBuilder currentCell = new StringBuilder();

        boolean inQuotes = false;
        boolean cellStarted = false;
        boolean quoteJustClosed = false;
        int currentPhysicalLine = 1;
        int rowStartLine = 1;
        int len = text.length();

        for (int i = 0; i < len; i++) {
            char ch = text.charAt(i);

            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < len && text.charAt(i + 1) == '"') {
                        currentCell.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                        quoteJustClosed = true;
                    }
                } else {
                    if (ch == '\r') {
                        currentPhysicalLine++;
                        if (i + 1 < len && text.charAt(i + 1) == '\n') {
                            i++;
                        }
                        currentCell.append('\n');
                    } else if (ch == '\n') {
                        currentPhysicalLine++;
                        currentCell.append('\n');
                    } else {
                        currentCell.append(ch);
                    }
                }
                continue;
            }

            if (quoteJustClosed) {
                if (ch == ',') {
                    addCell(currentRow, currentCell.toString(), rowStartLine);
                    currentCell.setLength(0);
                    cellStarted = false;
                    quoteJustClosed = false;
                    continue;
                } else if (ch == '\r' || ch == '\n') {
                    addCell(currentRow, currentCell.toString(), rowStartLine);
                    currentCell.setLength(0);
                    addRow(rows, currentRow, rowStartLine);
                    currentRow = new ArrayList<>();
                    cellStarted = false;
                    quoteJustClosed = false;
                    if (ch == '\r' && i + 1 < len && text.charAt(i + 1) == '\n') {
                        i++;
                    }
                    currentPhysicalLine++;
                    rowStartLine = currentPhysicalLine;
                    continue;
                } else if (ch == ' ' || ch == '\t') {
                    continue;
                } else {
                    throw new BusinessException("Malformed CSV near line " + currentPhysicalLine
                            + ": unexpected character '" + ch + "' after closing quote");
                }
            }

            if (!cellStarted && currentCell.length() == 0 && ch == '"') {
                inQuotes = true;
                cellStarted = true;
                continue;
            }

            if (ch == ',') {
                addCell(currentRow, currentCell.toString(), rowStartLine);
                currentCell.setLength(0);
                cellStarted = false;
            } else if (ch == '\r' || ch == '\n') {
                addCell(currentRow, currentCell.toString(), rowStartLine);
                currentCell.setLength(0);
                addRow(rows, currentRow, rowStartLine);
                currentRow = new ArrayList<>();
                cellStarted = false;
                if (ch == '\r' && i + 1 < len && text.charAt(i + 1) == '\n') {
                    i++;
                }
                currentPhysicalLine++;
                rowStartLine = currentPhysicalLine;
            } else {
                if (!cellStarted && (ch == ' ' || ch == '\t')) {
                    currentCell.append(ch);
                } else {
                    if (ch == '"') {
                        throw new BusinessException("Malformed CSV near line " + currentPhysicalLine
                                + ": unescaped quote inside unquoted field");
                    }
                    cellStarted = true;
                    currentCell.append(ch);
                }
            }
        }

        if (inQuotes) {
            throw new BusinessException("Malformed CSV: unclosed quoted field starting at line " + rowStartLine);
        }

        if (cellStarted || currentCell.length() > 0 || !currentRow.isEmpty()) {
            addCell(currentRow, currentCell.toString(), rowStartLine);
            addRow(rows, currentRow, rowStartLine);
        }

        return rows;
    }

    private void addCell(List<String> row, String rawCell, int rowNumber) {
        if (row.size() >= MAX_COLUMNS) {
            throw new BusinessException("CSV row " + rowNumber + " exceeds maximum allowed column limit (" + MAX_COLUMNS + ")");
        }
        row.add(rawCell != null ? rawCell.trim() : "");
    }

    private void addRow(List<ExtractedRawRow> rows, List<String> row, int rowNumber) {
        if (rows.size() >= MAX_ROWS) {
            throw new BusinessException("CSV file exceeds maximum allowed row limit (" + MAX_ROWS + ")");
        }
        rows.add(new ExtractedRawRow(rowNumber, List.copyOf(row)));
    }
}
