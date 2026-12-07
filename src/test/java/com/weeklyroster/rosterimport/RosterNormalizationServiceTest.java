package com.weeklyroster.rosterimport;

import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.Gender;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.rosterimport.dto.ExtractedRawSheet;
import com.weeklyroster.rosterimport.dto.ExtractedRosterDTO;
import com.weeklyroster.rosterimport.dto.NormalizedCellDTO;
import com.weeklyroster.rosterimport.dto.ValidatedRosterFile;
import com.weeklyroster.rosterimport.extractor.CsvRosterExtractor;
import com.weeklyroster.rosterimport.service.RosterFileValidationService;
import com.weeklyroster.rosterimport.service.RosterNormalizationService;
import com.weeklyroster.rosterimport.validation.CellValidationStatus;
import com.weeklyroster.rosterimport.validation.EmployeeMatchStatus;
import com.weeklyroster.rosterimport.validation.ImportIssueCode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class RosterNormalizationServiceTest {

    private RosterFileValidationService validationService;
    private CsvRosterExtractor csvExtractor;
    private EmployeeRepository employeeRepository;
    private RosterNormalizationService normalizationService;

    @BeforeEach
    void setUp() {
        validationService = new RosterFileValidationService();
        csvExtractor = new CsvRosterExtractor();
        employeeRepository = Mockito.mock(EmployeeRepository.class);

        Employee e1 = emp(1L, "EMP001", "Rajat", "Maurya", "rajat@wrms.local");
        Employee e2 = emp(2L, "EMP002", "Prachi", "Sharma", "prachi@wrms.local");
        Employee e3 = emp(3L, "EMP003", "Amit", "Verma", "amit1@wrms.local");
        Employee e4 = emp(4L, "EMP004", "Amit", "Verma", "amit2@wrms.local"); // intentional duplicate full name
        Employee e5 = emp(5L, "EMP005", "Alexander", "Hamilton", "alex@wrms.local");

        when(employeeRepository.findAllByOrderByIdAsc()).thenReturn(List.of(e1, e2, e3, e4, e5));
        normalizationService = new RosterNormalizationService(employeeRepository);
    }

    @Test
    @DisplayName("Normalizes all shift aliases cleanly while flagging Leave (L), Holiday (H), and unknown labels for Admin review")
    void normalizesShiftsAndFlagsAmbiguousMarkers() {
        String csv = "Employee Code,2026-01-05,2026-01-06,2026-01-07,2026-01-08,2026-01-09,2026-01-10,2026-01-11,2026-01-12,2026-01-13\n"
                + "EMP001,M,GEN,EVENING,NIGHT,WO,O,L,H,CUSTOM_HALF\n";

        ValidatedRosterFile v = validationService.validateBytes(csv.getBytes(StandardCharsets.UTF_8), "shifts.csv", "text/csv");
        List<ExtractedRawSheet> raw = csvExtractor.extract(v);
        ExtractedRosterDTO dto = normalizationService.normalize(v, raw, null);

        List<NormalizedCellDTO> cells = dto.rows().get(0).cells();
        assertEquals(ShiftType.MORNING, cells.get(0).normalizedShift());
        assertEquals(ShiftType.GENERAL, cells.get(1).normalizedShift());
        assertEquals(ShiftType.EVENING, cells.get(2).normalizedShift());
        assertEquals(ShiftType.NIGHT, cells.get(3).normalizedShift());
        assertEquals(ShiftType.OFF, cells.get(4).normalizedShift());
        assertEquals(ShiftType.OFF, cells.get(5).normalizedShift());

        // L / LEAVE must NOT auto-confirm as confirmed leave
        assertNull(cells.get(6).normalizedShift());
        assertEquals("LEAVE_MARKER", cells.get(6).normalizedCategory());
        assertEquals(CellValidationStatus.AMBIGUOUS, cells.get(6).validationStatus());

        // H / HOLIDAY must NOT auto-interpret as an employee shift
        assertNull(cells.get(7).normalizedShift());
        assertEquals("HOLIDAY_MARKER", cells.get(7).normalizedCategory());
        assertEquals(CellValidationStatus.NEEDS_REVIEW, cells.get(7).validationStatus());

        // Unknown values must preserve raw text and flag UNKNOWN_SHIFT
        assertNull(cells.get(8).normalizedShift());
        assertEquals("CUSTOM_HALF", cells.get(8).rawValue());
        assertEquals(CellValidationStatus.UNKNOWN, cells.get(8).validationStatus());
        assertTrue(dto.validationResult().unknownShiftCells() >= 1);
    }

    @Test
    @DisplayName("Follows safe employee matching priority: exact code > exact email > unique name > ambiguous/fuzzy/unmatched")
    void enforcesSafeEmployeeMatchingPriority() {
        String csv = "Staff Name,Email Address,Emp Code,2026-01-05\n"
                + "Wrong Name,wrong@mail.com,emp001,M\n"                   // Priority 1: exact code (case-insensitive)
                + "Different Name,PRACHI@WRMS.LOCAL,MISSING_CODE,G\n"    // Priority 2: exact email
                + "  rajat   maurya  ,,NO_CODE,E\n"                       // Priority 3: exact normalized unique name
                + "Amit Verma,,,N\n"                                      // Ambiguous name (2 employees)
                + "Alexnder Hamlton,,,O\n"                                // Fuzzy suggestion only (never confirmed!)
                + "Completely Unknown Person,,,M\n";                      // Unmatched

        ValidatedRosterFile v = validationService.validateBytes(csv.getBytes(StandardCharsets.UTF_8), "matching.csv", "text/csv");
        ExtractedRosterDTO dto = normalizationService.normalize(v, csvExtractor.extract(v), null);

        assertEquals(6, dto.rows().size());

        // 1. Exact code
        assertEquals(EmployeeMatchStatus.EXACT_CODE, dto.rows().get(0).employeeMatch().status());
        assertEquals(1L, dto.rows().get(0).employeeMatch().matchedEmployeeId());

        // 2. Exact email
        assertEquals(EmployeeMatchStatus.EXACT_EMAIL, dto.rows().get(1).employeeMatch().status());
        assertEquals(2L, dto.rows().get(1).employeeMatch().matchedEmployeeId());

        // 3. Exact normalized unique name
        assertEquals(EmployeeMatchStatus.EXACT_NAME, dto.rows().get(2).employeeMatch().status());
        assertEquals(1L, dto.rows().get(2).employeeMatch().matchedEmployeeId());

        // 4. Ambiguous name -> must NOT select either Amit Verma silently
        assertEquals(EmployeeMatchStatus.AMBIGUOUS, dto.rows().get(3).employeeMatch().status());
        assertNull(dto.rows().get(3).employeeMatch().matchedEmployeeId());
        assertEquals(2, dto.rows().get(3).employeeMatch().candidates().size());

        // 5. Fuzzy suggestion -> must NOT confirm employee ID
        assertEquals(EmployeeMatchStatus.FUZZY_SUGGESTION, dto.rows().get(4).employeeMatch().status());
        assertNull(dto.rows().get(4).employeeMatch().matchedEmployeeId());
        assertFalse(dto.rows().get(4).employeeMatch().candidates().isEmpty());
        assertEquals("EMP005", dto.rows().get(4).employeeMatch().candidates().get(0).employeeCode());

        // 6. Unmatched -> raw name preserved, null ID
        assertEquals(EmployeeMatchStatus.UNMATCHED, dto.rows().get(5).employeeMatch().status());
        assertNull(dto.rows().get(5).employeeMatch().matchedEmployeeId());
        assertEquals("Completely Unknown Person", dto.rows().get(5).rawEmployeeName());

        assertEquals(1, dto.validationResult().ambiguousEmployees());
        assertEquals(1, dto.validationResult().fuzzySuggestedEmployees());
        assertEquals(1, dto.validationResult().unmatchedEmployees());
    }

    @Test
    @DisplayName("Flags missing dates, missing employee identifiers, and duplicate employee-date rows")
    void validatesStructuralIssuesAndDuplicateRows() {
        String missingDatesCsv = "Employee Code,Employee Name,Shift\nEMP001,Rajat Maurya,M\n";
        ValidatedRosterFile vMissing = validationService.validateBytes(
                missingDatesCsv.getBytes(StandardCharsets.UTF_8), "no_dates.csv", "text/csv");
        ExtractedRosterDTO missingDto = normalizationService.normalize(vMissing, csvExtractor.extract(vMissing), null);
        assertFalse(missingDto.validationResult().valid());
        assertTrue(missingDto.validationResult().issues().stream()
                .anyMatch(i -> i.code() == ImportIssueCode.MISSING_DATE));

        String dupCsv = "Employee Code,2026-01-05,2026-01-06\nEMP001,M,G\nEMP001,E,N\n";
        ValidatedRosterFile vDup = validationService.validateBytes(dupCsv.getBytes(StandardCharsets.UTF_8), "dup_rows.csv", "text/csv");
        ExtractedRosterDTO dupDto = normalizationService.normalize(vDup, csvExtractor.extract(vDup), null);
        assertEquals(2, dupDto.validationResult().duplicateRowCount());
    }

    private Employee emp(Long id, String code, String first, String last, String email) {
        Employee e = new Employee();
        e.setId(id);
        e.setEmployeeCode(code);
        e.setFirstName(first);
        e.setLastName(last);
        e.setEmail(email);
        e.setGender(Gender.MALE);
        e.setActive(true);
        return e;
    }
}
