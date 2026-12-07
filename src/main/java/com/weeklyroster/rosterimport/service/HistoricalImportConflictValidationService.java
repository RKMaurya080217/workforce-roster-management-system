package com.weeklyroster.rosterimport.service;

import com.weeklyroster.entity.*;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.exception.ResourceNotFoundException;
import com.weeklyroster.repository.*;
import com.weeklyroster.rosterimport.dto.ExtractedRosterDTO;
import com.weeklyroster.rosterimport.dto.EmployeeMatchResult;
import com.weeklyroster.rosterimport.dto.HistoricalImportConflictReportDTO;
import com.weeklyroster.rosterimport.dto.HistoricalImportConflictReportDTO.*;
import com.weeklyroster.rosterimport.dto.NormalizedCellDTO;
import com.weeklyroster.rosterimport.dto.NormalizedRosterRowDTO;
import com.weeklyroster.rosterimport.dto.SourcePageSummaryDTO;
import com.weeklyroster.rosterimport.entity.HistoricalImportBatch;
import com.weeklyroster.rosterimport.entity.ImportBatchStatus;
import com.weeklyroster.rosterimport.repository.HistoricalImportRepository;
import com.weeklyroster.rosterimport.validation.*;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only conflict and readiness validator checking staged draft rosters against
 * live roster_cycles, roster_assignments, holidays, approved leave_requests, and employees.
 */
@Service
public class HistoricalImportConflictValidationService {

    private final HistoricalImportRepository historicalImportRepository;
    private final HistoricalImportStagingService stagingService;
    private final EmployeeRepository employeeRepository;
    private final RosterCycleRepository cycleRepository;
    private final RosterAssignmentRepository assignmentRepository;
    private final HolidayRepository holidayRepository;
    private final LeaveRequestRepository leaveRepository;

    @Autowired
    public HistoricalImportConflictValidationService(
            HistoricalImportRepository historicalImportRepository,
            HistoricalImportStagingService stagingService,
            EmployeeRepository employeeRepository,
            RosterCycleRepository cycleRepository,
            RosterAssignmentRepository assignmentRepository,
            @Autowired(required = false) HolidayRepository holidayRepository,
            LeaveRequestRepository leaveRepository) {
        this.historicalImportRepository = historicalImportRepository;
        this.stagingService = stagingService;
        this.employeeRepository = employeeRepository;
        this.cycleRepository = cycleRepository;
        this.assignmentRepository = assignmentRepository;
        this.holidayRepository = holidayRepository;
        this.leaveRepository = leaveRepository;
    }

    @Transactional(readOnly = true)
    public HistoricalImportConflictReportDTO validateBatch(Long batchId) {
        HistoricalImportBatch batch = historicalImportRepository.findById(batchId)
                .orElseThrow(() -> new ResourceNotFoundException("Import batch not found: " + batchId));
        return inspectBatchConflicts(batch);
    }

    public HistoricalImportConflictReportDTO inspectBatchConflicts(HistoricalImportBatch batch) {
        ExtractedRosterDTO payload = stagingService.readJson(batch.getExtractedPayloadJson(), ExtractedRosterDTO.class);
        if (payload == null) {
            throw new BusinessException("Batch " + batch.getBatchCode() + " contains no staged extraction payload");
        }

        List<ImportValidationIssue> draftIssues = new ArrayList<>();
        List<CycleOverlapConflictDTO> cycleConflicts = new ArrayList<>();
        List<AssignmentConflictDTO> assignmentConflicts = new ArrayList<>();
        List<HolidayConflictDTO> holidayConflicts = new ArrayList<>();
        List<LeaveConflictDTO> leaveConflicts = new ArrayList<>();

        checkIncompleteSourceExtraction(payload, draftIssues);

        Map<Long, Employee> employeeCache = new HashMap<>();
        for (Employee e : employeeRepository.findAllByOrderByIdAsc()) {
            employeeCache.put(e.getId(), e);
        }

        Set<LocalDate> allDates = new TreeSet<>();
        Set<String> seenEmpDate = new HashSet<>();
        Map<LocalDate, Set<Long>> cycleEmployeeIdsByWeek = new TreeMap<>();
        Map<LocalDate, Integer> cycleAssignmentCountsByWeek = new TreeMap<>();

        List<ResolvedCell> validCellsToImport = new ArrayList<>();
        List<NormalizedRosterRowDTO> rows = payload.rows() != null ? payload.rows() : List.of();

        for (NormalizedRosterRowDTO row : rows) {
            EmployeeMatchResult match = row.employeeMatch();
            Long empId = match != null ? match.matchedEmployeeId() : null;
            Employee resolvedEmp = empId != null ? employeeCache.get(empId) : null;

            if (match == null || empId == null || resolvedEmp == null
                    || match.status() == EmployeeMatchStatus.AMBIGUOUS
                    || match.status() == EmployeeMatchStatus.FUZZY_SUGGESTION
                    || match.status() == EmployeeMatchStatus.UNMATCHED) {
                ImportIssueCode code = (match != null && match.status() == EmployeeMatchStatus.AMBIGUOUS)
                        ? ImportIssueCode.AMBIGUOUS_EMPLOYEE
                        : ImportIssueCode.UNKNOWN_EMPLOYEE;
                draftIssues.add(new ImportValidationIssue(
                        code,
                        ImportIssueSeverity.ERROR,
                        row.sheetName(),
                        row.rowNumber(),
                        1,
                        "Employee",
                        row.rawEmployeeName(),
                        "Employee mapping on row " + row.rowNumber() + " must be resolved to a valid WRMS employee before confirmation"
                ));
                continue;
            }

            for (NormalizedCellDTO cell : row.cells()) {
                if (cell.parsedDate() == null) {
                    draftIssues.add(new ImportValidationIssue(
                            ImportIssueCode.INVALID_DATE,
                            ImportIssueSeverity.ERROR,
                            cell.sheetName(),
                            cell.rowNumber(),
                            cell.columnIndex(),
                            cell.dateHeaderRaw(),
                            cell.rawValue(),
                            "Missing or invalid roster date in row " + cell.rowNumber()
                    ));
                    continue;
                }

                if (cell.validationStatus() == CellValidationStatus.BLANK) {
                    draftIssues.add(new ImportValidationIssue(
                            ImportIssueCode.EMPTY_SHIFT_CELL,
                            ImportIssueSeverity.WARNING,
                            cell.sheetName(),
                            cell.rowNumber(),
                            cell.columnIndex(),
                            cell.dateHeaderRaw(),
                            cell.rawValue(),
                            "Blank shift cell for " + resolvedEmp.getEmployeeCode() + " on " + cell.parsedDate()
                                    + " will be skipped unless filled"
                    ));
                    continue;
                }

                if (cell.validationStatus() != CellValidationStatus.VALID || cell.normalizedShift() == null) {
                    draftIssues.add(new ImportValidationIssue(
                            ImportIssueCode.UNKNOWN_SHIFT,
                            ImportIssueSeverity.ERROR,
                            cell.sheetName(),
                            cell.rowNumber(),
                            cell.columnIndex(),
                            cell.dateHeaderRaw(),
                            cell.rawValue(),
                            "Shift value '" + cell.rawValue() + "' for " + resolvedEmp.getEmployeeCode()
                                    + " on " + cell.parsedDate() + " must be resolved to a valid shift or OFF before confirmation"
                    ));
                    continue;
                }

                String empDateKey = resolvedEmp.getId() + "::" + cell.parsedDate();
                if (!seenEmpDate.add(empDateKey)) {
                    draftIssues.add(new ImportValidationIssue(
                            ImportIssueCode.DUPLICATE_ROW,
                            ImportIssueSeverity.ERROR,
                            cell.sheetName(),
                            cell.rowNumber(),
                            cell.columnIndex(),
                            cell.dateHeaderRaw(),
                            cell.rawValue(),
                            "Duplicate assignment inside import for employee " + resolvedEmp.getEmployeeCode()
                                    + " on " + cell.parsedDate()
                    ));
                    continue;
                }

                checkEmployeeEmploymentWindow(resolvedEmp, cell, draftIssues);

                LocalDate monday = cell.parsedDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                allDates.add(cell.parsedDate());
                cycleEmployeeIdsByWeek.computeIfAbsent(monday, k -> new HashSet<>()).add(resolvedEmp.getId());
                cycleAssignmentCountsByWeek.merge(monday, 1, Integer::sum);
                validCellsToImport.add(new ResolvedCell(resolvedEmp, monday, cell));
            }
        }

        if (validCellsToImport.isEmpty()) {
            draftIssues.add(new ImportValidationIssue(
                    ImportIssueCode.UNSUPPORTED_LAYOUT,
                    ImportIssueSeverity.ERROR,
                    null,
                    0,
                    0,
                    null,
                    null,
                    "No valid employee/date/shift assignments remain ready for confirmation"
            ));
        }

        if (!allDates.isEmpty()) {
            checkOverlappingPendingBatches(batch, allDates, validCellsToImport, draftIssues);

            LocalDate minDate = allDates.iterator().next();
            LocalDate maxDate = ((TreeSet<LocalDate>) allDates).last();

            // 1. Check cycle-level overlaps across all target Monday-Sunday weeks
            for (LocalDate weekMonday : cycleEmployeeIdsByWeek.keySet()) {
                LocalDate weekSunday = weekMonday.plusDays(6);
                List<RosterCycle> overlaps = cycleRepository.findOverlappingCycles(weekMonday, weekSunday);
                for (RosterCycle existing : overlaps) {
                    boolean exact = weekMonday.equals(existing.getStartDate()) && weekSunday.equals(existing.getEndDate());
                    String overlapType = exact ? "Exact date-range match" : "Partial overlap";
                    cycleConflicts.add(new CycleOverlapConflictDTO(
                            weekMonday,
                            weekSunday,
                            existing.getId(),
                            existing.getStartDate(),
                            existing.getEndDate(),
                            existing.getStatus() != null ? existing.getStatus().name() : "UNKNOWN",
                            ImportIssueSeverity.ERROR,
                            overlapType + " with existing " + existing.getStatus()
                                    + " roster cycle #" + existing.getId()
                                    + " (" + existing.getStartDate() + " to " + existing.getEndDate() + ")"
                    ));
                }
            }

            // 2. Check existing employee/date assignment conflicts
            Map<String, RosterAssignment> existingByEmpDate = new HashMap<>();
            for (RosterAssignment existing : assignmentRepository.findByRosterDateBetweenOrderByRosterDateAsc(minDate, maxDate)) {
                if (existing.getEmployee() != null && existing.getRosterDate() != null) {
                    existingByEmpDate.put(existing.getEmployee().getId() + "::" + existing.getRosterDate(), existing);
                }
            }

            // 3. Index active holidays
            Map<LocalDate, Holiday> holidaysByDate = new HashMap<>();
            if (holidayRepository != null) {
                for (Holiday h : holidayRepository.findByHolidayDateBetweenAndActiveTrue(minDate, maxDate)) {
                    if (h.getHolidayDate() != null) {
                        holidaysByDate.put(h.getHolidayDate(), h);
                    }
                }
            }

            // 4. Index approved leave requests
            Map<Long, List<LeaveRequest>> approvedLeavesByEmp = new HashMap<>();
            for (LeaveRequest lr : leaveRepository.findApprovedLeavesInCycle(LeaveStatus.APPROVED, minDate, maxDate)) {
                if (lr.getEmployee() != null) {
                    approvedLeavesByEmp.computeIfAbsent(lr.getEmployee().getId(), k -> new ArrayList<>()).add(lr);
                }
            }

            for (ResolvedCell item : validCellsToImport) {
                Employee emp = item.employee();
                LocalDate date = item.cell().parsedDate();
                ShiftType shiftType = item.cell().normalizedShift();

                RosterAssignment existingAsg = existingByEmpDate.get(emp.getId() + "::" + date);
                if (existingAsg != null) {
                    String existingShiftName = existingAsg.getShift() != null && existingAsg.getShift().getShiftType() != null
                            ? existingAsg.getShift().getShiftType().name()
                            : "UNKNOWN";
                    assignmentConflicts.add(new AssignmentConflictDTO(
                            emp.getId(),
                            emp.getEmployeeCode(),
                            buildFullName(emp),
                            date,
                            existingAsg.getId(),
                            existingAsg.getCycle() != null ? existingAsg.getCycle().getId() : null,
                            existingShiftName,
                            ImportIssueSeverity.ERROR,
                            "Existing assignment already exists for " + emp.getEmployeeCode()
                                    + " on " + date + " (shift: " + existingShiftName + ")"
                    ));
                }

                Holiday hol = holidaysByDate.get(date);
                if (hol != null && shiftType != ShiftType.OFF) {
                    holidayConflicts.add(new HolidayConflictDTO(
                            emp.getId(),
                            emp.getEmployeeCode(),
                            date,
                            hol.getName(),
                            shiftType.name(),
                            ImportIssueSeverity.WARNING,
                            "Active holiday '" + hol.getName() + "' falls on " + date
                                    + " while imported shift is " + shiftType
                    ));
                }

                List<LeaveRequest> empLeaves = approvedLeavesByEmp.getOrDefault(emp.getId(), List.of());
                for (LeaveRequest lr : empLeaves) {
                    if (!date.isBefore(lr.getStartDate()) && !date.isAfter(lr.getEndDate())) {
                        ImportIssueSeverity sev = (shiftType != ShiftType.OFF)
                                ? ImportIssueSeverity.ERROR
                                : ImportIssueSeverity.WARNING;
                        String msg = (shiftType != ShiftType.OFF)
                                ? "Conflict: " + emp.getEmployeeCode() + " has APPROVED leave #" + lr.getId()
                                        + " on " + date + " and cannot hold working shift " + shiftType
                                : "Note: " + emp.getEmployeeCode() + " has APPROVED leave #" + lr.getId()
                                        + " on " + date + " alongside OFF marker";
                        leaveConflicts.add(new LeaveConflictDTO(
                                emp.getId(),
                                emp.getEmployeeCode(),
                                date,
                                lr.getId(),
                                shiftType.name(),
                                sev,
                                msg
                        ));
                    }
                }
            }
        }

        List<ProposedCycleSummaryDTO> proposedCycles = new ArrayList<>();
        for (Map.Entry<LocalDate, Set<Long>> entry : cycleEmployeeIdsByWeek.entrySet()) {
            proposedCycles.add(new ProposedCycleSummaryDTO(
                    entry.getKey(),
                    entry.getKey().plusDays(6),
                    entry.getValue().size(),
                    cycleAssignmentCountsByWeek.getOrDefault(entry.getKey(), 0)
            ));
        }

        int errors = countBySeverity(draftIssues, ImportIssueSeverity.ERROR)
                + countBySeverity(cycleConflicts.stream().map(CycleOverlapConflictDTO::severity).toList(), ImportIssueSeverity.ERROR)
                + countBySeverity(assignmentConflicts.stream().map(AssignmentConflictDTO::severity).toList(), ImportIssueSeverity.ERROR)
                + countBySeverity(holidayConflicts.stream().map(HolidayConflictDTO::severity).toList(), ImportIssueSeverity.ERROR)
                + countBySeverity(leaveConflicts.stream().map(LeaveConflictDTO::severity).toList(), ImportIssueSeverity.ERROR);

        int warnings = countBySeverity(draftIssues, ImportIssueSeverity.WARNING)
                + countBySeverity(cycleConflicts.stream().map(CycleOverlapConflictDTO::severity).toList(), ImportIssueSeverity.WARNING)
                + countBySeverity(assignmentConflicts.stream().map(AssignmentConflictDTO::severity).toList(), ImportIssueSeverity.WARNING)
                + countBySeverity(holidayConflicts.stream().map(HolidayConflictDTO::severity).toList(), ImportIssueSeverity.WARNING)
                + countBySeverity(leaveConflicts.stream().map(LeaveConflictDTO::severity).toList(), ImportIssueSeverity.WARNING);

        int infos = countBySeverity(draftIssues, ImportIssueSeverity.INFO);

        boolean canConfirm = errors == 0 && !validCellsToImport.isEmpty();

        return new HistoricalImportConflictReportDTO(
                batch.getId(),
                batch.getBatchCode(),
                batch.getStatus(),
                batch.getVersion(),
                canConfirm,
                rows.size(),
                proposedCycles.size(),
                validCellsToImport.size(),
                errors,
                warnings,
                infos,
                List.copyOf(cycleConflicts),
                List.copyOf(assignmentConflicts),
                List.copyOf(holidayConflicts),
                List.copyOf(leaveConflicts),
                List.copyOf(draftIssues),
                List.copyOf(proposedCycles)
        );
    }

    /**
     * Blocks confirmation whenever source pages/images failed OCR or yielded unparsed/unreadable content,
     * ensuring incomplete documents never silently commit partial historical rosters.
     */
    private void checkIncompleteSourceExtraction(ExtractedRosterDTO payload, List<ImportValidationIssue> draftIssues) {
        Set<String> recordedKeys = new HashSet<>();
        if (payload.sourcePages() != null) {
            for (SourcePageSummaryDTO page : payload.sourcePages()) {
                String label = (page.sourceLabel() != null && !page.sourceLabel().isBlank())
                        ? page.sourceLabel()
                        : ("Page " + page.pageNumber());
                if (page.requiresOcr() && !page.ocrExecuted()) {
                    String msg = label + " requires OCR but extraction did not run ("
                            + (page.warningMessage() != null ? page.warningMessage() : "OCR engine unavailable")
                            + "). Incomplete documents cannot be confirmed silently.";
                    if (recordedKeys.add("OCR_UNAVAILABLE::" + label)) {
                        draftIssues.add(new ImportValidationIssue(
                                ImportIssueCode.OCR_UNAVAILABLE,
                                ImportIssueSeverity.ERROR,
                                label,
                                0,
                                0,
                                null,
                                null,
                                msg
                        ));
                    }
                } else if (page.extractedRowCount() == 0) {
                    boolean hasUnparsedText = page.rawTextPreview() != null && !page.rawTextPreview().isBlank();
                    ImportIssueCode code = hasUnparsedText ? ImportIssueCode.UNSUPPORTED_LAYOUT : ImportIssueCode.UNREADABLE_CONTENT;
                    String msg = label + " produced 0 structured roster rows ("
                            + (page.warningMessage() != null ? page.warningMessage()
                                    : (hasUnparsedText ? "recognized text did not match a roster table layout"
                                            : "page content was unreadable"))
                            + "). Incomplete documents cannot be confirmed silently.";
                    if (recordedKeys.add(code.name() + "::" + label)) {
                        draftIssues.add(new ImportValidationIssue(
                                code,
                                ImportIssueSeverity.ERROR,
                                label,
                                0,
                                0,
                                null,
                                null,
                                msg
                        ));
                    }
                }
            }
        }

        if (payload.validationResult() != null && payload.validationResult().issues() != null) {
            for (ImportValidationIssue issue : payload.validationResult().issues()) {
                if (issue.code() == ImportIssueCode.OCR_UNAVAILABLE
                        || issue.code() == ImportIssueCode.SCANNED_PAGE_REQUIRES_OCR
                        || issue.code() == ImportIssueCode.UNREADABLE_CONTENT
                        || issue.code() == ImportIssueCode.UNSUPPORTED_LAYOUT) {
                    String sheetKey = issue.sheetName() != null ? issue.sheetName() : "";
                    if (recordedKeys.add(issue.code().name() + "::" + sheetKey)) {
                        draftIssues.add(new ImportValidationIssue(
                                issue.code(),
                                ImportIssueSeverity.ERROR,
                                issue.sheetName(),
                                issue.rowNumber(),
                                issue.columnIndex(),
                                issue.columnHeader(),
                                issue.rawValue(),
                                issue.message()
                        ));
                    }
                }
            }
        }
    }

    private void checkOverlappingPendingBatches(HistoricalImportBatch currentBatch,
                                              Set<LocalDate> currentDates,
                                              List<ResolvedCell> validCellsToImport,
                                              List<ImportValidationIssue> draftIssues) {
        if (currentDates == null || currentDates.isEmpty()) {
            return;
        }
        Set<String> currentEmpDateKeys = new HashSet<>();
        for (ResolvedCell item : validCellsToImport) {
            currentEmpDateKeys.add(item.employee().getId() + "::" + item.cell().parsedDate());
        }

        List<HistoricalImportBatch> pendingOthers = historicalImportRepository
                .findByStatusOrderByUploadedAtDesc(ImportBatchStatus.PENDING_REVIEW, PageRequest.of(0, 50))
                .getContent();

        for (HistoricalImportBatch other : pendingOthers) {
            if (other.getId() == null || other.getId().equals(currentBatch.getId())) {
                continue;
            }
            ExtractedRosterDTO otherPayload;
            try {
                otherPayload = stagingService.readJson(other.getExtractedPayloadJson(), ExtractedRosterDTO.class);
            } catch (Exception ignored) {
                continue;
            }
            if (otherPayload == null || otherPayload.detectedDates() == null || otherPayload.detectedDates().isEmpty()) {
                continue;
            }

            List<LocalDate> sharedDates = new ArrayList<>();
            for (LocalDate d : otherPayload.detectedDates()) {
                if (currentDates.contains(d)) {
                    sharedDates.add(d);
                }
            }
            if (sharedDates.isEmpty()) {
                continue;
            }

            int overlappingAssignments = 0;
            if (otherPayload.rows() != null) {
                for (NormalizedRosterRowDTO row : otherPayload.rows()) {
                    Long empId = row.employeeMatch() != null ? row.employeeMatch().matchedEmployeeId() : null;
                    if (empId == null || row.cells() == null) {
                        continue;
                    }
                    for (NormalizedCellDTO c : row.cells()) {
                        if (c.parsedDate() != null && currentEmpDateKeys.contains(empId + "::" + c.parsedDate())) {
                            overlappingAssignments++;
                        }
                    }
                }
            }

            String msg = overlappingAssignments > 0
                    ? "Another staged batch (" + other.getBatchCode() + " — " + other.getSourceFilename()
                            + ") also stages " + overlappingAssignments + " assignment(s) across "
                            + sharedDates.size() + " overlapping date(s)"
                    : "Another staged batch (" + other.getBatchCode() + " — " + other.getSourceFilename()
                            + ") overlaps across " + sharedDates.size() + " date(s) starting " + sharedDates.get(0);
            draftIssues.add(new ImportValidationIssue(
                    ImportIssueCode.OVERLAPPING_STAGED_BATCH,
                    ImportIssueSeverity.WARNING,
                    null,
                    0,
                    0,
                    null,
                    other.getBatchCode(),
                    msg
            ));
        }
    }

    private void checkEmployeeEmploymentWindow(Employee emp,
                                               NormalizedCellDTO cell,
                                               List<ImportValidationIssue> draftIssues) {
        LocalDate d = cell.parsedDate();
        if (!emp.isActive()) {
            draftIssues.add(new ImportValidationIssue(
                    ImportIssueCode.INACTIVE_AT_DATE,
                    ImportIssueSeverity.WARNING,
                    cell.sheetName(),
                    cell.rowNumber(),
                    cell.columnIndex(),
                    cell.dateHeaderRaw(),
                    emp.getEmployeeCode(),
                    "Employee " + emp.getEmployeeCode() + " is currently inactive in WRMS; verify historical assignment on " + d
            ));
        } else if ((emp.getJoiningDate() != null && d.isBefore(emp.getJoiningDate()))
                || (emp.getResignationDate() != null && d.isAfter(emp.getResignationDate()))) {
            draftIssues.add(new ImportValidationIssue(
                    ImportIssueCode.INACTIVE_AT_DATE,
                    ImportIssueSeverity.WARNING,
                    cell.sheetName(),
                    cell.rowNumber(),
                    cell.columnIndex(),
                    cell.dateHeaderRaw(),
                    emp.getEmployeeCode(),
                    "Date " + d + " falls outside employee " + emp.getEmployeeCode() + " joining/resignation dates"
            ));
        }
    }

    private int countBySeverity(List<?> items, ImportIssueSeverity severity) {
        int count = 0;
        for (Object o : items) {
            if (o instanceof ImportValidationIssue i && i.severity() == severity) {
                count++;
            } else if (o instanceof ImportIssueSeverity s && s == severity) {
                count++;
            }
        }
        return count;
    }

    private String buildFullName(Employee e) {
        String f = e.getFirstName() != null ? e.getFirstName().trim() : "";
        String l = e.getLastName() != null ? e.getLastName().trim() : "";
        return l.isEmpty() ? f : (f + " " + l);
    }

    private record ResolvedCell(Employee employee, LocalDate weekMonday, NormalizedCellDTO cell) {
    }
}
