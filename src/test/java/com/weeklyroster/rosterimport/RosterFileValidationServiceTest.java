package com.weeklyroster.rosterimport;

import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.rosterimport.dto.ValidatedRosterFile;
import com.weeklyroster.rosterimport.entity.ImportExtractionMethod;
import com.weeklyroster.rosterimport.entity.ImportSourceFormat;
import com.weeklyroster.rosterimport.service.RosterFileValidationService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RosterFileValidationServiceTest {

    private final RosterFileValidationService validationService = new RosterFileValidationService();

    @Test
    @DisplayName("Validates legitimate CSV, XLS, and XLSX signatures and computes deterministic SHA-256")
    void validatesSupportedFormatsAndChecksum() throws Exception {
        byte[] csvBytes = "Employee Code,2026-01-05\nEMP001,M\n".getBytes(StandardCharsets.UTF_8);
        ValidatedRosterFile csvValidated = validationService.validateBytes(csvBytes, "roster_jan.csv", "text/csv");
        assertEquals(ImportSourceFormat.CSV, csvValidated.sourceFormat());
        assertEquals(ImportExtractionMethod.CSV_PARSER, csvValidated.extractionMethod());
        assertEquals(64, csvValidated.sha256Hex().length());
        assertEquals(csvValidated.sha256Hex(), validationService.computeSha256Hex(csvBytes));

        byte[] xlsBytes = createMinimalXls();
        ValidatedRosterFile xlsValidated = validationService.validateBytes(xlsBytes, "roster.xls", "application/vnd.ms-excel");
        assertEquals(ImportSourceFormat.XLS, xlsValidated.sourceFormat());
        assertEquals(ImportExtractionMethod.APACHE_POI, xlsValidated.extractionMethod());

        byte[] xlsxBytes = createMinimalXlsx();
        ValidatedRosterFile xlsxValidated = validationService.validateBytes(
                xlsxBytes, "roster.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        assertEquals(ImportSourceFormat.XLSX, xlsxValidated.sourceFormat());
        assertEquals(ImportExtractionMethod.APACHE_POI, xlsxValidated.extractionMethod());
    }

    @Test
    @DisplayName("Rejects empty files, path traversal, executables, HTML, SVG, macro workbooks, and spoofed extensions")
    void rejectsUnsafeAndSpoofedFiles() throws Exception {
        assertThrows(BusinessException.class, () -> validationService.validateBytes(new byte[0], "empty.csv", "text/csv"));
        assertThrows(BusinessException.class, () -> validationService.validateBytes("a,b".getBytes(StandardCharsets.UTF_8), "../../etc/passwd.csv", "text/csv"));
        assertThrows(BusinessException.class, () -> validationService.validateBytes(new byte[]{'M', 'Z', 0, 1}, "payload.exe", "application/octet-stream"));
        assertThrows(BusinessException.class, () -> validationService.validateBytes(new byte[]{'M', 'Z', 0, 1}, "spoofed.csv", "text/csv"));
        assertThrows(BusinessException.class, () -> validationService.validateBytes("<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8), "roster.html", "text/html"));
        assertThrows(BusinessException.class, () -> validationService.validateBytes("<html><body>x</body></html>".getBytes(StandardCharsets.UTF_8), "spoofed_html.csv", "text/csv"));
        assertThrows(BusinessException.class, () -> validationService.validateBytes("<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".getBytes(StandardCharsets.UTF_8), "image.svg", "image/svg+xml"));
        assertThrows(BusinessException.class, () -> validationService.validateBytes(createMinimalXlsx(), "macro.xlsm", "application/vnd.ms-excel.sheet.macroEnabled.12"));

        // Plain ZIP without OOXML structure spoofed as .xlsx
        byte[] fakeZip = createZipWithEntry("random.txt", "hello".getBytes(StandardCharsets.UTF_8));
        assertThrows(BusinessException.class, () -> validationService.validateBytes(fakeZip, "fake.xlsx", null));

        // Macro VBA entry hidden inside a .xlsx archive
        byte[] macroDisguisedXlsx = createZipWithMultipleEntries(new String[][]{
                {"[Content_Types].xml", "<Types><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.ms-excel.sheet.macroEnabled.12\"/></Types>"},
                {"xl/workbook.xml", "<workbook/>"},
                {"xl/vbaProject.bin", "VBA_BINARY"}
        });
        assertThrows(BusinessException.class, () -> validationService.validateBytes(macroDisguisedXlsx, "disguised.xlsx", null));

        // XXE <!DOCTYPE inside .xlsx XML
        byte[] xxeXlsx = createZipWithMultipleEntries(new String[][]{
                {"[Content_Types].xml", "<!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]><Types/>"},
                {"xl/workbook.xml", "<workbook/>"}
        });
        assertThrows(BusinessException.class, () -> validationService.validateBytes(xxeXlsx, "xxe.xlsx", null));
    }

    @Test
    @DisplayName("Enforces configured bounded file size limits without OOM")
    void enforcesFileSizeLimits() {
        RosterFileValidationService strictService = new RosterFileValidationService(64L);
        byte[] oversized = "Employee Code,2026-01-05\nEMP001,MORNING\nEMP002,GENERAL\nEMP003,EVENING\nEMP004,NIGHT\n"
                .getBytes(StandardCharsets.UTF_8);

        assertThrows(BusinessException.class, () ->
                strictService.validate(new ByteArrayInputStream(oversized), "oversized.csv", "text/csv"));
    }

    @Test
    @DisplayName("Creates and cleans up scoped temporary files reliably")
    void cleansTemporaryFiles() throws Exception {
        Path tmp = validationService.createScopedTempFile("wrms-test-", ".tmp", "abc".getBytes(StandardCharsets.UTF_8));
        assertTrue(Files.exists(tmp));
        validationService.deleteQuietly(tmp);
        assertFalse(Files.exists(tmp));
    }

    private byte[] createMinimalXls() throws Exception {
        try (HSSFWorkbook wb = new HSSFWorkbook(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            wb.createSheet("Roster").createRow(0).createCell(0).setCellValue("Employee Code");
            wb.write(baos);
            return baos.toByteArray();
        }
    }

    private byte[] createMinimalXlsx() throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            wb.createSheet("Roster").createRow(0).createCell(0).setCellValue("Employee Code");
            wb.write(baos);
            return baos.toByteArray();
        }
    }

    private byte[] createZipWithEntry(String name, byte[] data) throws Exception {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); ZipOutputStream zos = new ZipOutputStream(baos)) {
            zos.putNextEntry(new ZipEntry(name));
            zos.write(data);
            zos.closeEntry();
            zos.finish();
            return baos.toByteArray();
        }
    }

    private byte[] createZipWithMultipleEntries(String[][] entries) throws Exception {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (String[] e : entries) {
                zos.putNextEntry(new ZipEntry(e[0]));
                zos.write(e[1].getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
            zos.finish();
            return baos.toByteArray();
        }
    }
}
