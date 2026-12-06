package com.weeklyroster.controller;

import com.weeklyroster.entity.LeaveStatus;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.service.EmployeeReportService;
import com.weeklyroster.service.ExportCenterService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

@RestController
@RequestMapping("/api/admin/employee-reports")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
@Tag(name = "Employee Reports & Analytics", description = "Admin-only employee work-history, hours, leave/holiday impact, rest-hours, and workload fairness reports")
public class EmployeeReportController {

    private final EmployeeReportService reportService;
    private final ExportCenterService exportCenterService;

    public EmployeeReportController(EmployeeReportService reportService, ExportCenterService exportCenterService) {
        this.reportService = reportService;
        this.exportCenterService = exportCenterService;
    }

    @GetMapping("/summary")
    @Operation(summary = "Generate complete Employee Reports & Analytics bundle with filters")
    public ResponseEntity<EmployeeReportService.EmployeeReportBundle> getSummary(
            @RequestParam(required = false) Long employeeId,
            @RequestParam(required = false) String department,
            @RequestParam(defaultValue = "MONTHLY") String periodType,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month,
            @RequestParam(required = false) Integer quarter,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate weekStart,
            @RequestParam(required = false) ShiftType shiftType,
            @RequestParam(required = false) LeaveStatus leaveStatus,
            @RequestParam(defaultValue = "COMPLETE_EMPLOYEE_REPORT") String category) {
        var filter = new EmployeeReportService.ReportFilter(
                employeeId, department, periodType, startDate, endDate, year, month, quarter, weekStart, shiftType, leaveStatus, category);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(reportService.generateReportBundle(filter));
    }

    @GetMapping(value = "/preview-data", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Return structured preview tables/sheets matching Employee Report export payload")
    public ResponseEntity<ExportCenterService.ExportPreviewData> getPreviewData(
            @RequestParam(required = false) Long employeeId,
            @RequestParam(required = false) String department,
            @RequestParam(defaultValue = "MONTHLY") String periodType,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month,
            @RequestParam(required = false) Integer quarter,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate weekStart,
            @RequestParam(required = false) ShiftType shiftType,
            @RequestParam(required = false) LeaveStatus leaveStatus,
            @RequestParam(defaultValue = "COMPLETE_EMPLOYEE_REPORT") String category,
            @RequestParam(defaultValue = "xlsx") String format) {
        var filter = new EmployeeReportService.ReportFilter(
                employeeId, department, periodType, startDate, endDate, year, month, quarter, weekStart, shiftType, leaveStatus, category);
        List<ExportCenterService.ExportPreviewSheet> sheets = reportService.buildExportSheets(filter);
        var period = reportService.resolvePeriod(filter);
        String title = "WRMS " + category.replace("_", " ") + " (" + period.startDate() + " to " + period.endDate() + ")";
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(exportCenterService.buildMultiSheetPreviewData(title, category, format, sheets));
    }

    @GetMapping("/preview")
    @Operation(summary = "Preview Employee Report inline in browser (.pdf, .png, .jpg, .xlsx, .csv)")
    public ResponseEntity<byte[]> previewReport(
            @RequestParam(required = false) Long employeeId,
            @RequestParam(required = false) String department,
            @RequestParam(defaultValue = "MONTHLY") String periodType,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month,
            @RequestParam(required = false) Integer quarter,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate weekStart,
            @RequestParam(required = false) ShiftType shiftType,
            @RequestParam(required = false) LeaveStatus leaveStatus,
            @RequestParam(defaultValue = "COMPLETE_EMPLOYEE_REPORT") String category,
            @RequestParam(defaultValue = "pdf") String format) {
        return buildExportResponse(employeeId, department, periodType, startDate, endDate, year, month, quarter, weekStart, shiftType, leaveStatus, category, format, false);
    }

    @GetMapping("/export")
    @Operation(summary = "Download Employee Report in requested format (.xlsx, .pdf, .csv, .png, .jpg)")
    public ResponseEntity<byte[]> exportReport(
            @RequestParam(required = false) Long employeeId,
            @RequestParam(required = false) String department,
            @RequestParam(defaultValue = "MONTHLY") String periodType,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month,
            @RequestParam(required = false) Integer quarter,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate weekStart,
            @RequestParam(required = false) ShiftType shiftType,
            @RequestParam(required = false) LeaveStatus leaveStatus,
            @RequestParam(defaultValue = "COMPLETE_EMPLOYEE_REPORT") String category,
            @RequestParam(defaultValue = "xlsx") String format) {
        return buildExportResponse(employeeId, department, periodType, startDate, endDate, year, month, quarter, weekStart, shiftType, leaveStatus, category, format, true);
    }

    private ResponseEntity<byte[]> buildExportResponse(
            Long employeeId, String department, String periodType, LocalDate startDate, LocalDate endDate,
            Integer year, Integer month, Integer quarter, LocalDate weekStart, ShiftType shiftType,
            LeaveStatus leaveStatus, String category, String format, boolean attachment) {
        var filter = new EmployeeReportService.ReportFilter(
                employeeId, department, periodType, startDate, endDate, year, month, quarter, weekStart, shiftType, leaveStatus, category);
        var period = reportService.resolvePeriod(filter);
        List<ExportCenterService.ExportPreviewSheet> sheets = reportService.buildExportSheets(filter);
        String title = "WRMS " + category.replace("_", " ") + " (" + period.startDate() + " to " + period.endDate() + ")";
        byte[] bytes = exportCenterService.generateMultiSheetExport(title, format, sheets);

        String ext = format != null ? format.toLowerCase(Locale.ROOT).trim() : "xlsx";
        String contentType;
        if ("csv".equals(ext)) contentType = "text/csv; charset=UTF-8";
        else if ("pdf".equals(ext)) contentType = "application/pdf";
        else if ("png".equals(ext)) contentType = "image/png";
        else if ("jpg".equals(ext) || "jpeg".equals(ext)) { contentType = "image/jpeg"; ext = "jpg"; }
        else { contentType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"; ext = "xlsx"; }

        String filename = "WRMS_" + category.toLowerCase(Locale.ROOT) + "_" + period.startDate() + "_to_" + period.endDate() + "." + ext;
        String disp = (attachment ? "attachment" : "inline") + "; filename=\"" + filename + "\"";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disp)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.parseMediaType(contentType))
                .body(bytes);
    }
}
