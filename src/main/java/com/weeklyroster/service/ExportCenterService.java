package com.weeklyroster.service;

import com.weeklyroster.dto.request.ExportReportRequest;
import com.weeklyroster.dto.response.*;
import com.weeklyroster.entity.*;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@Service
@Transactional(readOnly = true)
public class ExportCenterService {

    private final RosterCycleRepository cycleRepository;
    private final RosterAssignmentRepository assignmentRepository;
    private final EmployeeRepository employeeRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final AuditLogRepository auditLogRepository;
    private final WorkloadAnalyticsService workloadAnalyticsService;
    private final RosterValidatorService rosterValidatorService;
    private final ShiftRepository shiftRepository;
    private final WorkDayReportService workDayReportService;
    private final HolidayRepository holidayRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private EmployeeReportService employeeReportService;

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public ExportCenterService(RosterCycleRepository cycleRepository,
                               RosterAssignmentRepository assignmentRepository,
                               EmployeeRepository employeeRepository,
                               LeaveRequestRepository leaveRequestRepository,
                               AuditLogRepository auditLogRepository,
                               WorkloadAnalyticsService workloadAnalyticsService,
                               RosterValidatorService rosterValidatorService,
                               ShiftRepository shiftRepository,
                               WorkDayReportService workDayReportService,
                               HolidayRepository holidayRepository) {
        this.cycleRepository = cycleRepository;
        this.assignmentRepository = assignmentRepository;
        this.employeeRepository = employeeRepository;
        this.leaveRequestRepository = leaveRequestRepository;
        this.auditLogRepository = auditLogRepository;
        this.workloadAnalyticsService = workloadAnalyticsService;
        this.rosterValidatorService = rosterValidatorService;
        this.shiftRepository = shiftRepository;
        this.workDayReportService = workDayReportService;
        this.holidayRepository = holidayRepository;
    }

    private static final int PREVIEW_ROW_LIMIT = 500;

    private record ReportPayload(String title, String reportType, List<String[]> rows) {}

    public record ExportPreviewSheet(String name, List<String> headers, List<List<String>> rows) {}

    public record ExportPreviewData(
            String title,
            String reportType,
            String format,
            boolean previewSupported,
            String message,
            int totalRows,
            boolean truncated,
            int previewRowLimit,
            List<ExportPreviewSheet> sheets
    ) {}

    public byte[] generateExport(ExportReportRequest req) {
        String format = req.format() != null ? req.format().toLowerCase(Locale.ROOT) : "xlsx";
        String reportType = req.reportType() != null ? req.reportType().toUpperCase(Locale.ROOT) : "WEEKLY_ROSTER";
        if (employeeReportService != null && isEmployeeAnalyticsReportType(reportType)) {
            var filter = toEmployeeReportFilter(req, reportType);
            var period = employeeReportService.resolvePeriod(filter);
            List<ExportPreviewSheet> sheets = employeeReportService.buildExportSheets(filter);
            String title = "WRMS " + reportType.replace("_", " ") + " (" + period.startDate() + " to " + period.endDate() + ")";
            return generateMultiSheetExport(title, format, sheets);
        }
        ReportPayload payload = buildReportPayload(req);
        try {
            if ("csv".equalsIgnoreCase(format)) {
                return buildCsv(payload.title(), payload.rows());
            } else if ("pdf".equalsIgnoreCase(format)) {
                return com.weeklyroster.export.EnterprisePdfExporter.generatePdf(payload.title(), payload.rows());
            } else if ("png".equalsIgnoreCase(format) || "jpg".equalsIgnoreCase(format) || "jpeg".equalsIgnoreCase(format)) {
                return com.weeklyroster.export.EnterpriseImageExporter.generateImage(payload.title(), payload.rows(), format);
            } else {
                return buildExcelXml(payload.title(), payload.rows());
            }
        } catch (Exception e) {
            throw new BusinessException("Failed to generate " + format.toUpperCase(Locale.ROOT) + " export: " + e.getMessage());
        }
    }

    public byte[] generateMultiSheetExport(String title, String format, List<ExportPreviewSheet> sheets) {
        if (sheets == null || sheets.isEmpty()) {
            throw new BusinessException("No report data available for the selected criteria.");
        }
        String fmt = format != null ? format.toLowerCase(Locale.ROOT).trim() : "xlsx";
        try {
            if ("xlsx".equals(fmt)) {
                return buildMultiSheetExcelXml(sheets);
            }
            List<String[]> flatRows = flattenSheetsToRows(sheets);
            if (flatRows.size() <= 1) {
                throw new BusinessException("No rows available for the selected report criteria.");
            }
            if ("csv".equals(fmt)) {
                return buildCsv(title, flatRows);
            } else if ("pdf".equals(fmt)) {
                return com.weeklyroster.export.EnterprisePdfExporter.generatePdf(title, flatRows);
            } else if ("png".equals(fmt) || "jpg".equals(fmt) || "jpeg".equals(fmt)) {
                return com.weeklyroster.export.EnterpriseImageExporter.generateImage(title, flatRows, fmt);
            } else {
                return buildMultiSheetExcelXml(sheets);
            }
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            throw new BusinessException("Failed to generate " + fmt.toUpperCase(Locale.ROOT) + " export: " + e.getMessage());
        }
    }

    public ExportPreviewData buildMultiSheetPreviewData(String title, String reportType, String format, List<ExportPreviewSheet> sheets) {
        String fmt = format != null ? format.toLowerCase(Locale.ROOT).trim() : "xlsx";
        Set<String> supported = Set.of("xlsx", "csv", "pdf", "png", "jpg", "jpeg");
        if (!supported.contains(fmt)) {
            return new ExportPreviewData(title, reportType, fmt, false,
                    "Preview is not supported for format '" + fmt + "'. Please download the file instead.",
                    0, false, PREVIEW_ROW_LIMIT, List.of());
        }
        if ("pdf".equals(fmt) || "png".equals(fmt) || "jpg".equals(fmt) || "jpeg".equals(fmt)) {
            int total = sheets.stream().mapToInt(s -> s.rows() != null ? s.rows().size() : 0).sum();
            return new ExportPreviewData(title, reportType, "jpeg".equals(fmt) ? "jpg" : fmt,
                    true, "Binary preview available via inline preview endpoint.", total, false, PREVIEW_ROW_LIMIT, List.of());
        }

        if ("csv".equals(fmt)) {
            List<String[]> flat = flattenSheetsToRows(sheets);
            byte[] csvBytes = buildCsv(title, flat);
            List<List<String>> parsed = parseCsvBytes(csvBytes);
            List<String> hdrs = parsed.isEmpty() ? List.of() : parsed.get(0);
            List<List<String>> data = parsed.size() > 1 ? parsed.subList(1, parsed.size()) : List.of();
            boolean truncated = data.size() > PREVIEW_ROW_LIMIT;
            List<List<String>> limited = truncated ? data.subList(0, PREVIEW_ROW_LIMIT) : data;
            return new ExportPreviewData(title, reportType, fmt, true,
                    truncated ? "Showing first " + PREVIEW_ROW_LIMIT + " of " + data.size() + " rows." : null,
                    data.size(), truncated, PREVIEW_ROW_LIMIT,
                    List.of(new ExportPreviewSheet("CSV View", hdrs, limited)));
        }

        int totalRows = 0;
        boolean anyTruncated = false;
        List<ExportPreviewSheet> limitedSheets = new ArrayList<>();
        for (ExportPreviewSheet s : sheets) {
            List<List<String>> rows = s.rows() != null ? s.rows() : List.of();
            totalRows += rows.size();
            if (rows.size() > PREVIEW_ROW_LIMIT) {
                anyTruncated = true;
                limitedSheets.add(new ExportPreviewSheet(s.name(), s.headers(), rows.subList(0, PREVIEW_ROW_LIMIT)));
            } else {
                limitedSheets.add(s);
            }
        }
        return new ExportPreviewData(
                title, reportType, fmt, true,
                anyTruncated ? "Some sheets exceed " + PREVIEW_ROW_LIMIT + " rows and were truncated for preview. Download Excel for complete data." : null,
                totalRows, anyTruncated, PREVIEW_ROW_LIMIT, limitedSheets
        );
    }

    private boolean isEmployeeAnalyticsReportType(String reportType) {
        return Set.of(
                "CONSOLIDATED_EMPLOYEE_REPORT",
                "WORKLOAD_FAIRNESS",
                "REST_HOURS_REPORT",
                "LEAVE_HOLIDAY_IMPACT",
                "SCHEDULED_HOURS_REPORT",
                "ROSTER_HISTORY",
                "EMPLOYEE_PROFILE"
        ).contains(reportType);
    }

    private EmployeeReportService.ReportFilter toEmployeeReportFilter(ExportReportRequest req, String reportType) {
        return new EmployeeReportService.ReportFilter(
                req.employeeId(),
                null,
                (req.startDate() != null || req.endDate() != null) ? "CUSTOM" : "MONTHLY",
                req.startDate(),
                req.endDate(),
                null,
                null,
                null,
                null,
                null,
                null,
                reportType
        );
    }

    /**
     * Generates structured preview metadata and rows from the same export payload
     * used for downloadable files, without altering export output bytes.
     */
    public ExportPreviewData generatePreviewData(ExportReportRequest req) {
        String format = req.format() != null ? req.format().toLowerCase(Locale.ROOT).trim() : "xlsx";
        String reportType = req.reportType() != null ? req.reportType().toUpperCase(Locale.ROOT) : "WEEKLY_ROSTER";
        if (employeeReportService != null && isEmployeeAnalyticsReportType(reportType)) {
            var filter = toEmployeeReportFilter(req, reportType);
            var period = employeeReportService.resolvePeriod(filter);
            List<ExportPreviewSheet> sheets = employeeReportService.buildExportSheets(filter);
            String title = "WRMS " + reportType.replace("_", " ") + " (" + period.startDate() + " to " + period.endDate() + ")";
            return buildMultiSheetPreviewData(title, reportType, format, sheets);
        }
        ReportPayload payload = buildReportPayload(req);
        Set<String> supported = Set.of("xlsx", "csv", "pdf", "png", "jpg", "jpeg");
        if (!supported.contains(format)) {
            return new ExportPreviewData(
                    payload.title(),
                    payload.reportType(),
                    format,
                    false,
                    "Preview is not supported for format '" + format + "'. Please download the file instead.",
                    0,
                    false,
                    PREVIEW_ROW_LIMIT,
                    List.of()
            );
        }

        if ("pdf".equals(format) || "png".equals(format) || "jpg".equals(format) || "jpeg".equals(format)) {
            int dataCount = Math.max(0, payload.rows().size() - 1);
            return new ExportPreviewData(
                    payload.title(),
                    payload.reportType(),
                    "jpeg".equals(format) ? "jpg" : format,
                    true,
                    "Binary preview available via inline preview endpoint.",
                    dataCount,
                    false,
                    PREVIEW_ROW_LIMIT,
                    List.of()
            );
        }

        List<String> headers = new ArrayList<>();
        List<List<String>> allDataRows = new ArrayList<>();
        if ("csv".equals(format)) {
            byte[] csvBytes = buildCsv(payload.title(), payload.rows());
            List<List<String>> parsed = parseCsvBytes(csvBytes);
            if (!parsed.isEmpty()) {
                headers = parsed.get(0);
                for (int i = 1; i < parsed.size(); i++) {
                    allDataRows.add(parsed.get(i));
                }
            }
        } else {
            List<String[]> rawRows = payload.rows();
            if (!rawRows.isEmpty()) {
                headers = Arrays.stream(rawRows.get(0)).map(v -> v != null ? v : "").toList();
                for (int i = 1; i < rawRows.size(); i++) {
                    String[] r = rawRows.get(i);
                    List<String> rowList = new ArrayList<>(r.length);
                    for (String cell : r) {
                        rowList.add(cell != null ? cell : "");
                    }
                    allDataRows.add(rowList);
                }
            }
        }

        int totalRows = allDataRows.size();
        boolean truncated = totalRows > PREVIEW_ROW_LIMIT;
        List<List<String>> previewRows = truncated ? allDataRows.subList(0, PREVIEW_ROW_LIMIT) : allDataRows;
        ExportPreviewSheet sheet = new ExportPreviewSheet("Report", headers, previewRows);
        String msg = truncated
                ? "Showing first " + PREVIEW_ROW_LIMIT + " of " + totalRows + " rows. Download the file to view all rows."
                : null;
        return new ExportPreviewData(
                payload.title(),
                payload.reportType(),
                format,
                true,
                msg,
                totalRows,
                truncated,
                PREVIEW_ROW_LIMIT,
                List.of(sheet)
        );
    }

    private ReportPayload buildReportPayload(ExportReportRequest req) {
        String reportType = req.reportType() != null ? req.reportType().toUpperCase(Locale.ROOT) : "WEEKLY_ROSTER";
        String format = req.format() != null ? req.format().toLowerCase(Locale.ROOT) : "xlsx";

        LocalDate start = req.startDate();
        LocalDate end = req.endDate();

        if (req.cycleId() != null) {
            RosterCycle cycle = cycleRepository.findById(req.cycleId()).orElse(null);
            if (cycle != null) {
                if (start == null) start = cycle.getStartDate();
                if (end == null) end = cycle.getEndDate();
            }
        }

        if (start == null || end == null) {
            List<RosterCycle> allCycles = cycleRepository.findAll();
            if (!allCycles.isEmpty()) {
                RosterCycle latestCycle = allCycles.stream()
                        .filter(c -> c.getStatus() == RosterStatus.ACTIVE || c.getStatus() == RosterStatus.PUBLISHED)
                        .reduce((first, second) -> second)
                        .orElse(allCycles.get(allCycles.size() - 1));
                if (start == null) start = latestCycle.getStartDate();
                if (end == null) end = latestCycle.getEndDate();
            }
        }

        if (start == null) start = LocalDate.now().minusWeeks(1);
        if (end == null) end = LocalDate.now().plusWeeks(1);

        List<String[]> rows = new ArrayList<>();
        String title;

        switch (reportType) {
            case "WEEKLY_ROSTER" -> {
                title = "WRMS Weekly Roster Export (" + start + " to " + end + ")";
                rows.add(new String[]{"Date", "Employee Code", "Employee Name", "Gender", "Shift Type", "Shift Timing", "Status", "Overridden"});
                List<RosterAssignment> assignments = (req.cycleId() != null)
                        ? assignmentRepository.findByCycleIdOrderByRosterDateAsc(req.cycleId())
                        : assignmentRepository.findByRosterDateBetweenOrderByRosterDateAsc(start, end);
                if (assignments.isEmpty() && req.cycleId() == null && req.startDate() == null && req.endDate() == null) {
                    List<RosterCycle> cycles = cycleRepository.findAll();
                    for (int i = cycles.size() - 1; i >= 0; i--) {
                        RosterCycle c = cycles.get(i);
                        List<RosterAssignment> cycleAssignments = assignmentRepository.findByRosterDateBetweenOrderByRosterDateAsc(c.getStartDate(), c.getEndDate());
                        if (!cycleAssignments.isEmpty()) {
                            assignments = cycleAssignments;
                            break;
                        }
                    }
                    if (assignments.isEmpty()) {
                        assignments = assignmentRepository.findAll();
                    }
                }
                for (RosterAssignment a : assignments) {
                    if (req.employeeId() != null && (a.getEmployee() == null || !a.getEmployee().getId().equals(req.employeeId()))) {
                        continue;
                    }
                    Shift s = a.getShift();
                    if (req.shiftType() != null && !req.shiftType().isBlank()) {
                        String actualType = a.isOnLeave() ? "LEAVE" : (a.isWeeklyOff() ? "OFF" : (s != null && s.getShiftType() != null ? s.getShiftType().name() : "OFF"));
                        if (!req.shiftType().trim().equalsIgnoreCase(actualType)) {
                            continue;
                        }
                    }
                    Employee e = a.getEmployee();
                    String statusStr = a.isOnLeave() ? "ON_LEAVE" : (a.isWeeklyOff() ? "WEEKLY_OFF" : "WORKING");
                    String timingStr = (s != null && !a.isWeeklyOff() && !a.isOnLeave()) ? a.resolveTimingDisplay() : "-";
                    rows.add(new String[]{
                            a.getRosterDate() != null ? a.getRosterDate().toString() : "-",
                            e != null ? e.getEmployeeCode() : "-",
                            e != null ? e.getFirstName() + " " + (e.getLastName() != null ? e.getLastName() : "") : "-",
                            e != null && e.getGender() != null ? e.getGender().name() : "-",
                            s != null ? s.getShiftType().name() : "-",
                            timingStr,
                            statusStr,
                            a.isOverridden() ? "YES" : "NO"
                    });
                }
            }
            case "EMPLOYEE_SCHEDULE" -> {
                title = "WRMS Employee Work Schedule (" + start + " to " + end + ")";
                rows.add(new String[]{"Employee Code", "Employee Name", "Email", "Date", "Shift", "Working/Off", "Notes"});
                List<RosterAssignment> assignments = (req.cycleId() != null)
                        ? assignmentRepository.findByCycleIdOrderByRosterDateAsc(req.cycleId())
                        : assignmentRepository.findByRosterDateBetweenOrderByRosterDateAsc(start, end);
                if (assignments.isEmpty() && req.cycleId() == null && req.startDate() == null && req.endDate() == null) {
                    List<RosterCycle> cycles = cycleRepository.findAll();
                    for (int i = cycles.size() - 1; i >= 0; i--) {
                        RosterCycle c = cycles.get(i);
                        List<RosterAssignment> cycleAssignments = assignmentRepository.findByRosterDateBetweenOrderByRosterDateAsc(c.getStartDate(), c.getEndDate());
                        if (!cycleAssignments.isEmpty()) {
                            assignments = cycleAssignments;
                            break;
                        }
                    }
                    if (assignments.isEmpty()) {
                        assignments = assignmentRepository.findAll();
                    }
                }
                for (RosterAssignment a : assignments) {
                    if (req.shiftType() != null && !req.shiftType().isBlank()) {
                        String actualType = a.isOnLeave() ? "LEAVE" : (a.isWeeklyOff() ? "OFF" : (a.getShift() != null && a.getShift().getShiftType() != null ? a.getShift().getShiftType().name() : "OFF"));
                        if (!req.shiftType().trim().equalsIgnoreCase(actualType)) {
                            continue;
                        }
                    }
                    if (req.employeeId() == null || (a.getEmployee() != null && a.getEmployee().getId().equals(req.employeeId()))) {
                        Employee e = a.getEmployee();
                        Shift s = a.getShift();
                        rows.add(new String[]{
                                e != null ? e.getEmployeeCode() : "-",
                                e != null ? e.getFirstName() + " " + (e.getLastName() != null ? e.getLastName() : "") : "-",
                                e != null && e.getEmail() != null ? e.getEmail() : "-",
                                a.getRosterDate() != null ? a.getRosterDate().toString() : "-",
                                s != null ? s.getShiftType().name() : (a.isWeeklyOff() ? "OFF" : "LEAVE"),
                                a.isWeeklyOff() ? "OFF" : (a.isOnLeave() ? "LEAVE" : "DUTY"),
                                a.isOverridden() ? "Manual Override" : "Standard Assignment"
                        });
                    }
                }
            }
            case "EMPLOYEE_MASTER" -> {
                title = "WRMS Employee Master Directory";
                rows.add(new String[]{"Employee Code", "Full Name", "Email", "Gender", "Contact Number", "System Role", "Status"});
                List<Employee> employees = employeeRepository.findAll();
                for (Employee e : employees) {
                    String roleStr = (e.getUser() != null && e.getUser().getRole() != null) ? e.getUser().getRole().name() : "ROLE_EMPLOYEE";
                    rows.add(new String[]{
                            e.getEmployeeCode(),
                            e.getFirstName() + " " + (e.getLastName() != null ? e.getLastName() : ""),
                            e.getEmail() != null ? e.getEmail() : "-",
                            e.getGender() != null ? e.getGender().name() : "-",
                            e.getContactNumber() != null ? e.getContactNumber() : "-",
                            roleStr,
                            e.isActive() ? "ACTIVE" : "INACTIVE"
                    });
                }
            }
            case "LEAVE_REGISTER", "LEAVE_REPORT" -> {
                title = "WRMS Leave Register (" + start + " to " + end + ")";
                rows.add(new String[]{"Leave ID", "Employee Code", "Employee Name", "Start Date", "End Date", "Reason", "Status", "Requested At", "Reviewed At"});
                List<LeaveRequest> leaves = leaveRequestRepository.findByStartDateLessThanEqualAndEndDateGreaterThanEqual(end, start);
                if (leaves.isEmpty() && req.startDate() == null && req.endDate() == null) {
                    leaves = leaveRequestRepository.findAll();
                }
                for (LeaveRequest l : leaves) {
                    if (req.employeeId() == null || (l.getEmployee() != null && l.getEmployee().getId().equals(req.employeeId()))) {
                        Employee e = l.getEmployee();
                        rows.add(new String[]{
                                "#" + l.getId(),
                                e != null ? e.getEmployeeCode() : "-",
                                e != null ? e.getFirstName() + " " + (e.getLastName() != null ? e.getLastName() : "") : "-",
                                l.getStartDate() != null ? l.getStartDate().toString() : "-",
                                l.getEndDate() != null ? l.getEndDate().toString() : "-",
                                l.getReason() != null ? l.getReason() : "-",
                                l.getStatus() != null ? l.getStatus().name() : "-",
                                l.getRequestedAt() != null ? l.getRequestedAt().format(TIME_FMT) : "-",
                                l.getReviewedAt() != null ? l.getReviewedAt().format(TIME_FMT) : "-"
                        });
                    }
                }
            }
            case "WORKLOAD_REPORT" -> {
                title = "WRMS Employee Workload Analysis Report (" + start + " to " + end + ")";
                rows.add(new String[]{"Employee Code", "Employee Name", "Working Days", "OFF Days", "Morning", "General", "Evening", "Night", "Weekend Duties", "Holiday Duties", "Consecutive Days", "Workload Score", "Rating"});
                WorkloadReportResponse wr = workloadAnalyticsService.calculateWorkload(start, end, req.employeeId());
                if (wr != null && wr.employeeWorkloads() != null) {
                    for (EmployeeWorkloadMetric m : wr.employeeWorkloads()) {
                        rows.add(new String[]{
                                m.employeeCode(),
                                m.employeeName(),
                                String.valueOf(m.workingDays()),
                                String.valueOf(m.offDays()),
                                String.valueOf(m.morningShifts()),
                                String.valueOf(m.generalShifts()),
                                String.valueOf(m.eveningShifts()),
                                String.valueOf(m.nightShifts()),
                                String.valueOf(m.weekendDuties()),
                                String.valueOf(m.holidayDuties()),
                                String.valueOf(m.maxConsecutiveWorkDays()),
                                String.valueOf(m.workloadScore()),
                                m.workloadRating()
                        });
                    }
                }
            }
            case "AUDIT_REPORT" -> {
                title = "WRMS System Audit Trail Report";
                rows.add(new String[]{"Log ID", "Action", "Entity Name", "Entity ID", "Employee", "Old Value", "New Value", "Reason", "Source", "Timestamp"});
                List<AuditLog> logs = auditLogRepository.findRecentLogs();
                if (logs.isEmpty()) {
                    logs = auditLogRepository.findAll();
                }
                for (AuditLog l : logs) {
                    rows.add(new String[]{
                            "#" + l.getId(),
                            l.getAction() != null ? l.getAction().name() : "-",
                            l.getEntityType() != null ? l.getEntityType() : "-",
                            l.getEntityId() != null ? String.valueOf(l.getEntityId()) : "-",
                            l.getEmployeeName() != null ? l.getEmployeeName() : "-",
                            l.getOldValue() != null ? l.getOldValue() : "-",
                            l.getNewValue() != null ? l.getNewValue() : "-",
                            l.getReason() != null ? l.getReason() : "-",
                            l.getSource() != null ? l.getSource() : "-",
                            l.getTimestamp() != null ? l.getTimestamp().format(TIME_FMT) : "-"
                    });
                }
            }
            case "SHIFT_CAPACITY" -> {
                title = "WRMS Operational Shift Definitions & Capacity Config";
                rows.add(new String[]{"Shift ID", "Shift Type", "Capacity", "Timing", "Overnight", "Status"});
                List<Shift> shifts = shiftRepository.findAll();
                for (Shift s : shifts) {
                    rows.add(new String[]{
                            "#" + s.getId(),
                            s.getShiftType() != null ? s.getShiftType().name() : "-",
                            String.valueOf(s.getCapacity()),
                            s.getTimingDisplay() != null ? s.getTimingDisplay() : "-",
                            s.isOvernight() ? "YES" : "NO",
                            s.isActive() ? "ACTIVE" : "INACTIVE"
                    });
                }
            }
            case "VALIDATION_REPORT" -> {
                title = "WRMS Roster Validation Audit Report";
                rows.add(new String[]{"Rule Code", "Rule Description", "Severity", "Employee", "Date", "Message", "Guidance"});
                Long cid = req.cycleId();
                if (cid == null) {
                    List<RosterCycle> cycles = cycleRepository.findAll();
                    if (!cycles.isEmpty()) {
                        cid = cycles.get(cycles.size() - 1).getId();
                    }
                }
                if (cid != null) {
                    RosterValidationResponse vr = rosterValidatorService.validateRoster(cid);
                    if (vr != null && vr.findings() != null) {
                        for (RosterValidationFinding f : vr.findings()) {
                            rows.add(new String[]{
                                    f.ruleCode(),
                                    f.ruleName(),
                                    f.severity() != null ? f.severity().name() : "-",
                                    f.employeeName() != null ? f.employeeName() + " (" + f.employeeCode() + ")" : "All Personnel",
                                    f.date() != null ? f.date().toString() : "Whole Cycle",
                                    f.message(),
                                    f.details()
                            });
                        }
                    }
                }
                if (rows.size() == 1) {
                    rows.add(new String[]{
                            "CLEAN",
                            "No Policy Violations",
                            "INFO",
                            "All Personnel",
                            start.toString() + " to " + end.toString(),
                            "The selected roster passed all compliance rules and operational constraints with 0 violations.",
                            "Compliant Roster"
                    });
                }
            }
            case "WORK_DAY_REPORT", "WORK_REPORT" -> {
                title = "WRMS Employee Work-Day Report (" + start + " to " + end + ")";
                rows.add(new String[]{"Employee Code", "Employee Name", "Gender", "Worked Days", "Holiday Days", "Leave Days", "Weekly Off Days", "Period Total Days"});
                WorkDayReportResponse report = workDayReportService.generateReport(start, end, req.employeeId(), null);
                if (report != null && report.employeeSummaries() != null) {
                    for (EmployeeWorkDaySummary s : report.employeeSummaries()) {
                        rows.add(new String[]{
                                s.employeeCode(),
                                s.employeeName(),
                                s.gender() != null ? s.gender().name() : "-",
                                String.valueOf(s.workedDays()),
                                String.valueOf(s.holidayDays()),
                                String.valueOf(s.leaveDays()),
                                String.valueOf(s.weeklyOffDays()),
                                String.valueOf(s.totalPeriodDays())
                        });
                    }
                }
            }
            case "HOLIDAY_CALENDAR", "HOLIDAYS" -> {
                title = "WRMS Official Holiday Calendar";
                rows.add(new String[]{"Date", "Day of Week", "Holiday Name", "Description", "Active"});
                List<Holiday> holidays = holidayRepository.findAllByOrderByHolidayDateAsc();
                for (Holiday h : holidays) {
                    rows.add(new String[]{
                            h.getHolidayDate() != null ? h.getHolidayDate().toString() : "-",
                            h.getHolidayDate() != null ? h.getHolidayDate().getDayOfWeek().name() : "-",
                            h.getName() != null ? h.getName() : "-",
                            h.getDescription() != null ? h.getDescription() : "-",
                            h.isActive() ? "YES" : "NO"
                    });
                }
            }
            default -> {
                title = "WRMS " + reportType + " Export";
                rows.add(new String[]{"Item", "Value"});
            }
        }

        if (rows.size() <= 1) {
            throw new BusinessException("No data available for the selected criteria.");
        }
        return new ReportPayload(title, reportType, rows);
    }

    private List<List<String>> parseCsvBytes(byte[] csvBytes) {
        String text = new String(csvBytes, StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\ufeff') {
            text = text.substring(1);
        }
        List<List<String>> records = new ArrayList<>();
        List<String> currentRow = new ArrayList<>();
        StringBuilder currentCell = new StringBuilder();
        boolean inQuotes = false;
        boolean atLineStart = true;

        int i = 0;
        int len = text.length();
        while (i < len) {
            char ch = text.charAt(i);
            if (!inQuotes && atLineStart) {
                if (ch == '#') {
                    while (i < len && text.charAt(i) != '\n') {
                        i++;
                    }
                    if (i < len && text.charAt(i) == '\n') {
                        i++;
                    }
                    continue;
                }
                if (ch == '\r' || ch == '\n') {
                    i++;
                    continue;
                }
                atLineStart = false;
            }

            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < len && text.charAt(i + 1) == '"') {
                        currentCell.append('"');
                        i += 2;
                    } else {
                        inQuotes = false;
                        i++;
                    }
                } else {
                    currentCell.append(ch);
                    i++;
                }
            } else {
                if (ch == '"' && currentCell.isEmpty()) {
                    inQuotes = true;
                    i++;
                } else if (ch == ',') {
                    currentRow.add(currentCell.toString());
                    currentCell.setLength(0);
                    i++;
                } else if (ch == '\r' || ch == '\n') {
                    if (ch == '\r' && i + 1 < len && text.charAt(i + 1) == '\n') {
                        i += 2;
                    } else {
                        i++;
                    }
                    currentRow.add(currentCell.toString());
                    currentCell.setLength(0);
                    records.add(currentRow);
                    currentRow = new ArrayList<>();
                    atLineStart = true;
                } else {
                    currentCell.append(ch);
                    i++;
                }
            }
        }
        if (!currentCell.isEmpty() || !currentRow.isEmpty()) {
            currentRow.add(currentCell.toString());
            records.add(currentRow);
        }
        return records;
    }

    private byte[] buildCsv(String title, List<String[]> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append('\ufeff');
        sb.append("# ").append(title).append("\n");
        sb.append("# Generated on: ").append(LocalDateTime.now().format(TIME_FMT)).append("\n\n");

        for (String[] row : rows) {
            for (int i = 0; i < row.length; i++) {
                String val = sanitizeCsvCell(row[i] != null ? row[i] : "");
                if (val.contains(",") || val.contains("\"") || val.contains("\n") || val.contains("\r")) {
                    sb.append("\"").append(val.replace("\"", "\"\"")).append("\"");
                } else {
                    sb.append(val);
                }
                if (i < row.length - 1) sb.append(",");
            }
            sb.append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private String sanitizeCsvCell(String val) {
        if (val == null || val.isEmpty()) return "";
        char c = val.charAt(0);
        if (c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r') {
            return "'" + val;
        }
        return val;
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        return s.substring(0, max - 2) + "..";
    }

    private List<String[]> flattenSheetsToRows(List<ExportPreviewSheet> sheets) {
        List<String[]> out = new ArrayList<>();
        if (sheets.size() == 1) {
            ExportPreviewSheet s = sheets.get(0);
            if (s.headers() != null && !s.headers().isEmpty()) {
                out.add(s.headers().toArray(new String[0]));
            }
            if (s.rows() != null) {
                for (List<String> r : s.rows()) {
                    out.add(r.toArray(new String[0]));
                }
            }
            return out;
        }
        ExportPreviewSheet primary = sheets.get(0);
        int maxCols = primary.headers() != null ? primary.headers().size() : 1;
        for (ExportPreviewSheet s : sheets) {
            if (s.headers() != null) maxCols = Math.max(maxCols, s.headers().size());
        }
        String[] rootHdr = new String[maxCols];
        Arrays.fill(rootHdr, "");
        if (primary.headers() != null) {
            for (int i = 0; i < primary.headers().size(); i++) rootHdr[i] = primary.headers().get(i);
        }
        out.add(rootHdr);
        for (int idx = 0; idx < sheets.size(); idx++) {
            ExportPreviewSheet s = sheets.get(idx);
            if (idx > 0) {
                String[] secHdr = new String[maxCols];
                Arrays.fill(secHdr, "");
                secHdr[0] = "=== " + s.name().toUpperCase(Locale.ROOT) + " ===";
                out.add(secHdr);
                if (s.headers() != null && !s.headers().isEmpty()) {
                    String[] hRow = new String[maxCols];
                    Arrays.fill(hRow, "");
                    for (int i = 0; i < s.headers().size(); i++) hRow[i] = s.headers().get(i);
                    out.add(hRow);
                }
            }
            if (s.rows() != null) {
                for (List<String> r : s.rows()) {
                    String[] dRow = new String[maxCols];
                    Arrays.fill(dRow, "");
                    for (int i = 0; i < Math.min(maxCols, r.size()); i++) dRow[i] = r.get(i);
                    out.add(dRow);
                }
            }
        }
        return out;
    }

    private byte[] buildExcelXml(String title, List<String[]> rows) throws IOException {
        List<String> headers = rows.isEmpty() ? List.of() : Arrays.asList(rows.get(0));
        List<List<String>> data = new ArrayList<>();
        for (int i = 1; i < rows.size(); i++) {
            data.add(Arrays.asList(rows.get(i)));
        }
        return buildMultiSheetExcelXml(List.of(new ExportPreviewSheet("Report", headers, data)));
    }

    private byte[] buildMultiSheetExcelXml(List<ExportPreviewSheet> sheets) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            StringBuilder ct = new StringBuilder();
            ct.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
              .append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">\n")
              .append("  <Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>\n")
              .append("  <Default Extension=\"xml\" ContentType=\"application/xml\"/>\n")
              .append("  <Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>\n");
            for (int i = 1; i <= sheets.size(); i++) {
                ct.append("  <Override PartName=\"/xl/worksheets/sheet").append(i)
                  .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>\n");
            }
            ct.append("  <Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>\n")
              .append("</Types>");
            addZip(zos, "[Content_Types].xml", ct.toString());

            addZip(zos, "_rels/.rels",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
                    + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">\n"
                    + "  <Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>\n"
                    + "</Relationships>");

            StringBuilder wbRels = new StringBuilder();
            wbRels.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
                  .append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">\n");
            for (int i = 1; i <= sheets.size(); i++) {
                wbRels.append("  <Relationship Id=\"rId").append(i)
                      .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet")
                      .append(i).append(".xml\"/>\n");
            }
            wbRels.append("  <Relationship Id=\"rId").append(sheets.size() + 1)
                  .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>\n")
                  .append("</Relationships>");
            addZip(zos, "xl/_rels/workbook.xml.rels", wbRels.toString());

            StringBuilder wb = new StringBuilder();
            wb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
              .append("<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">\n")
              .append("  <sheets>\n");
            Set<String> usedNames = new HashSet<>();
            for (int i = 0; i < sheets.size(); i++) {
                String safeName = sanitizeSheetName(sheets.get(i).name(), i + 1, usedNames);
                wb.append("    <sheet name=\"").append(escapeXml(safeName)).append("\" sheetId=\"").append(i + 1)
                  .append("\" r:id=\"rId").append(i + 1).append("\"/>\n");
            }
            wb.append("  </sheets>\n</workbook>");
            addZip(zos, "xl/workbook.xml", wb.toString());

            addZip(zos, "xl/styles.xml",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
                    + "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">\n"
                    + "  <fonts count=\"2\">\n"
                    + "    <font><sz val=\"10\"/><name val=\"Arial\"/></font>\n"
                    + "    <font><b/><sz val=\"10\"/><name val=\"Arial\"/></font>\n"
                    + "  </fonts>\n"
                    + "  <fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>\n"
                    + "  <borders count=\"1\"><border><left/><right/><top/><bottom/></border></borders>\n"
                    + "  <cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>\n"
                    + "  <cellXfs count=\"2\">\n"
                    + "    <xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>\n"
                    + "    <xf numFmtId=\"0\" fontId=\"1\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyFont=\"1\"/>\n"
                    + "  </cellXfs>\n"
                    + "</styleSheet>");

            for (int sIdx = 0; sIdx < sheets.size(); sIdx++) {
                ExportPreviewSheet sheet = sheets.get(sIdx);
                StringBuilder sheetXml = new StringBuilder();
                sheetXml.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n");
                sheetXml.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">\n");
                sheetXml.append("  <sheetData>\n");

                int rowIdx = 1;
                if (sheet.headers() != null && !sheet.headers().isEmpty()) {
                    appendWorksheetRow(sheetXml, rowIdx++, sheet.headers(), 1);
                }
                if (sheet.rows() != null) {
                    for (List<String> row : sheet.rows()) {
                        appendWorksheetRow(sheetXml, rowIdx++, row, 0);
                    }
                }
                sheetXml.append("  </sheetData>\n</worksheet>");
                addZip(zos, "xl/worksheets/sheet" + (sIdx + 1) + ".xml", sheetXml.toString());
            }
        }
        return baos.toByteArray();
    }

    private void appendWorksheetRow(StringBuilder sheetXml, int rowIdx, List<String> cells, int style) {
        sheetXml.append("    <row r=\"").append(rowIdx).append("\">\n");
        for (int colIdx = 0; colIdx < cells.size(); colIdx++) {
            String cellRef = getColLetter(colIdx + 1) + rowIdx;
            String val = escapeXml(cells.get(colIdx) != null ? cells.get(colIdx) : "");
            sheetXml.append("      <c r=\"").append(cellRef).append("\" t=\"inlineStr\" s=\"").append(style)
                    .append("\"><is><t>").append(val).append("</t></is></c>\n");
        }
        sheetXml.append("    </row>\n");
    }

    private String sanitizeSheetName(String raw, int index, Set<String> usedNames) {
        String clean = (raw != null && !raw.isBlank() ? raw : "Sheet" + index)
                .replaceAll("[\\\\/?*\\[\\]:]", " ")
                .trim();
        if (clean.length() > 31) clean = clean.substring(0, 31).trim();
        if (clean.isEmpty()) clean = "Sheet" + index;
        String candidate = clean;
        int suffix = 2;
        while (usedNames.contains(candidate.toLowerCase(Locale.ROOT))) {
            String tag = " (" + suffix++ + ")";
            int keep = Math.max(1, 31 - tag.length());
            candidate = clean.substring(0, Math.min(clean.length(), keep)) + tag;
        }
        usedNames.add(candidate.toLowerCase(Locale.ROOT));
        return candidate;
    }

    private String getColLetter(int col) {
        StringBuilder sb = new StringBuilder();
        while (col > 0) {
            int rem = (col - 1) % 26;
            sb.insert(0, (char) ('A' + rem));
            col = (col - 1) / 26;
        }
        return sb.toString();
    }

    private void addZip(ZipOutputStream zos, String name, String content) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        zos.putNextEntry(entry);
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private String escapeXml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }
}
