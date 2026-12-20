package com.weeklyroster.rosterimport;

import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.rosterimport.dto.ExtractedRawSheet;
import com.weeklyroster.rosterimport.dto.ValidatedRosterFile;
import com.weeklyroster.rosterimport.extractor.CsvRosterExtractor;
import com.weeklyroster.rosterimport.service.RosterFileValidationService;
import com.weeklyroster.rosterimport.validation.ImportIssueCode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CsvRosterExtractorTest {

    private final RosterFileValidationService validationService = new RosterFileValidationService();
    private final CsvRosterExtractor csvExtractor = new CsvRosterExtractor();

    @Test
    @DisplayName("Parses RFC-4180 CSV with UTF-8 BOM, Unicode names, quoted commas, escaped quotes, empty rows, and missing cells")
    void extractsComplexRfc4180CsvCleanly() {
        String csv = "\uFEFF"
                + "\"Employee Name\",\"Emp Code\",2026-01-05,2026-01-06,2026-01-07\r\n"
                + "\"Maurya, Rajat\",EMP001,M,\"GENERAL\",O\r\n"
                + "\r\n"
                + "\"José \"\"Pep\"\" García\",EMP002,\"EVENING, NIGHT\",,WO\r\n"
                + "राजेश शर्मा,EMP003,N\r\n";

        ValidatedRosterFile validated = validationService.validateBytes(
                csv.getBytes(StandardCharsets.UTF_8), "historical_roster.csv", "text/csv");
        List<ExtractedRawSheet> sheets = csvExtractor.extract(validated);

        assertEquals(1, sheets.size());
        ExtractedRawSheet sheet = sheets.get(0);
        assertEquals(4, sheet.rows().size(), "Blank row must be skipped while header + 3 employee rows remain");

        assertEquals("Employee Name", sheet.rows().get(0).cells().get(0));
        assertEquals("Maurya, Rajat", sheet.rows().get(1).cells().get(0));
        assertEquals("José \"Pep\" García", sheet.rows().get(2).cells().get(0));
        assertEquals("EVENING, NIGHT", sheet.rows().get(2).cells().get(2));
        assertEquals("", sheet.rows().get(2).cells().get(3));
        assertEquals("राजेश शर्मा", sheet.rows().get(3).cells().get(0));
        assertTrue(sheet.warnings().stream().anyMatch(w -> w.code() == ImportIssueCode.INCONSISTENT_TABLE),
                "Short row without trailing commas must emit INCONSISTENT_TABLE warning");
    }

    @Test
    @DisplayName("Rejects malformed CSV with unclosed quote or stray character after quote")
    void rejectsMalformedCsv() {
        String unclosedQuote = "Employee Code,2026-01-05\nEMP001,\"MORNING\n";
        ValidatedRosterFile v1 = validationService.validateBytes(
                unclosedQuote.getBytes(StandardCharsets.UTF_8), "bad1.csv", "text/csv");
        assertThrows(BusinessException.class, () -> csvExtractor.extract(v1));

        String brokenQuote = "Employee Code,2026-01-05\nEMP001,\"M\"X\n";
        ValidatedRosterFile v2 = validationService.validateBytes(
                brokenQuote.getBytes(StandardCharsets.UTF_8), "bad2.csv", "text/csv");
        assertThrows(BusinessException.class, () -> csvExtractor.extract(v2));
    }

    @Test
    @DisplayName("Rejects CSV containing only blank rows")
    void rejectsBlankOnlyCsv() {
        ValidatedRosterFile blank = validationService.validateBytes(
                "\n\r\n  ,  \n".getBytes(StandardCharsets.UTF_8), "blank.csv", "text/csv");
        assertThrows(BusinessException.class, () -> csvExtractor.extract(blank));
    }
}
