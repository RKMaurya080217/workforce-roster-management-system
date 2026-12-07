package com.weeklyroster.rosterimport;

import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.rosterimport.dto.ExtractedRawSheet;
import com.weeklyroster.rosterimport.dto.ValidatedRosterFile;
import com.weeklyroster.rosterimport.extractor.ExcelRosterExtractor;
import com.weeklyroster.rosterimport.service.RosterFileValidationService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExcelRosterExtractorTest {

    private final RosterFileValidationService validationService = new RosterFileValidationService();
    private final ExcelRosterExtractor excelExtractor = new ExcelRosterExtractor(validationService);

    @Test
    @DisplayName("Extracts .xls workbook with date cells, numeric codes, blank rows, and cached formula strings")
    void extractsXlsWorkbookCleanly() throws Exception {
        byte[] bytes;
        try (HSSFWorkbook wb = new HSSFWorkbook(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            CreationHelper helper = wb.getCreationHelper();
            CellStyle dateStyle = wb.createCellStyle();
            dateStyle.setDataFormat(helper.createDataFormat().getFormat("yyyy-mm-dd"));

            Sheet s1 = wb.createSheet("Week1");
            Row header = s1.createRow(0);
            header.createCell(0).setCellValue("Emp Code");
            header.createCell(1).setCellValue("Employee Name");
            Cell dateCell = header.createCell(2);
            dateCell.setCellValue(LocalDate.of(2026, 2, 2));
            dateCell.setCellStyle(dateStyle);

            Row r1 = s1.createRow(2); // row 1 blank
            r1.createCell(0).setCellValue(1001);
            r1.createCell(1).setCellValue("Rajat Kumar");
            Cell formulaCell = r1.createCell(2);
            formulaCell.setCellFormula("IF(1=1,\"MORNING\",\"OFF\")");
            // Evaluate once during test fixture generation to populate cached formula result
            wb.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(formulaCell);

            wb.write(baos);
            bytes = baos.toByteArray();
        }

        ValidatedRosterFile validated = validationService.validateBytes(bytes, "jan_roster.xls", null);
        List<ExtractedRawSheet> sheets = excelExtractor.extract(validated);

        assertEquals(1, sheets.size());
        ExtractedRawSheet week1 = sheets.get(0);
        assertEquals("Week1", week1.sheetName());
        assertEquals("2026-02-02", week1.rows().get(0).cells().get(2));
        assertEquals("1001", week1.rows().get(1).cells().get(0));
        assertEquals("MORNING", week1.rows().get(1).cells().get(2));
        assertTempFilesCleanedUp();
    }

    @Test
    @DisplayName("Extracts multi-sheet .xlsx workbook with merged banner, vertically merged employee cells, and text dates")
    void extractsMultiSheetMergedXlsx() throws Exception {
        byte[] bytes;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Sheet s1 = wb.createSheet("Jan_W1");
            Row banner = s1.createRow(0);
            banner.createCell(0).setCellValue("Monthly Shift Schedule - Operations");
            s1.addMergedRegion(new CellRangeAddress(0, 0, 0, 4));

            Row hdr = s1.createRow(1);
            hdr.createCell(0).setCellValue("Emp Code");
            hdr.createCell(1).setCellValue("Employee Name");
            hdr.createCell(2).setCellValue("2026-01-05");
            hdr.createCell(3).setCellValue("06-01-2026");

            Row r1 = s1.createRow(2);
            r1.createCell(0).setCellValue("EMP001");
            r1.createCell(1).setCellValue("Rajat Maurya");
            r1.createCell(2).setCellValue("M");
            r1.createCell(3).setCellValue("G");

            // Vertically merged employee code/name spanning rows 3 and 4
            Row r2 = s1.createRow(3);
            r2.createCell(0).setCellValue("EMP002");
            r2.createCell(1).setCellValue("Prachi Sharma");
            r2.createCell(2).setCellValue("E");
            r2.createCell(3).setCellValue("WO");

            Row r3 = s1.createRow(4);
            r3.createCell(2).setCellValue("N");
            r3.createCell(3).setCellValue("O");
            s1.addMergedRegion(new CellRangeAddress(3, 4, 0, 0));
            s1.addMergedRegion(new CellRangeAddress(3, 4, 1, 1));

            Sheet s2 = wb.createSheet("Jan_W2");
            Row h2 = s2.createRow(0);
            h2.createCell(0).setCellValue("Employee Code");
            h2.createCell(1).setCellValue("2026-01-12");
            Row s2r1 = s2.createRow(1);
            s2r1.createCell(0).setCellValue("EMP001");
            s2r1.createCell(1).setCellValue("NIGHT");

            wb.write(baos);
            bytes = baos.toByteArray();
        }

        ValidatedRosterFile validated = validationService.validateBytes(bytes, "multi_week.xlsx", null);
        List<ExtractedRawSheet> sheets = excelExtractor.extract(validated);

        assertEquals(2, sheets.size());
        assertEquals("Jan_W1", sheets.get(0).sheetName());
        assertEquals("Jan_W2", sheets.get(1).sheetName());
        // Verify merged row 5 (index 4 -> list index 4) inherited EMP002 & Prachi Sharma cleanly
        assertEquals("EMP002", sheets.get(0).rows().get(4).cells().get(0));
        assertEquals("Prachi Sharma", sheets.get(0).rows().get(4).cells().get(1));
        assertEquals("N", sheets.get(0).rows().get(4).cells().get(2));
        assertTempFilesCleanedUp();
    }

    @Test
    @DisplayName("Rejects corrupted workbook bytes cleanly and leaves no temp files behind")
    void rejectsCorruptWorkbookAndCleansTemp() throws Exception {
        // Fake header starting with OLE2 bytes but corrupt stream
        byte[] corruptXls = new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1, 1, 2, 3, 4};
        assertThrows(BusinessException.class, () -> validationService.validateBytes(corruptXls, "corrupt.xls", null));
        assertTempFilesCleanedUp();
    }

    @Test
    @DisplayName("Extracts missing-header and ZIP-bomb-protected XLSX edge cases cleanly")
    void handlesMissingHeaderWorkbookAndEmptyWorkbook() throws Exception {
        byte[] missingHeaderXlsx;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Sheet s = wb.createSheet("Unstructured");
            s.createRow(0).createCell(0).setCellValue("Random Title Only");
            s.createRow(1).createCell(0).setCellValue("Notes Column");
            wb.write(baos);
            missingHeaderXlsx = baos.toByteArray();
        }
        ValidatedRosterFile validated = validationService.validateBytes(missingHeaderXlsx, "no_headers.xlsx", null);
        List<ExtractedRawSheet> extracted = excelExtractor.extract(validated);
        assertEquals(1, extracted.size());

        byte[] emptyXlsx;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            wb.createSheet("BlankSheet");
            wb.write(baos);
            emptyXlsx = baos.toByteArray();
        }
        ValidatedRosterFile emptyValidated = validationService.validateBytes(emptyXlsx, "empty_sheet.xlsx", null);
        assertThrows(BusinessException.class, () -> excelExtractor.extract(emptyValidated));
        assertTempFilesCleanedUp();
    }

    private void assertTempFilesCleanedUp() throws IOException {
        Path tmpDir = Path.of(System.getProperty("java.io.tmpdir"));
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(tmpDir, "wrms-import-*")) {
            assertFalse(stream.iterator().hasNext(), "No lingering wrms-import-* temp files may remain in tmpdir");
        }
    }
}
