package com.weeklyroster.controller;

import com.weeklyroster.dto.request.ExportReportRequest;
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
import java.util.Locale;

@RestController
@RequestMapping("/api/admin/exports")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
@Tag(name = "Admin Export Center", description = "Admin endpoints for exporting and previewing enterprise reports in Excel, PDF, CSV, and Image formats")
public class ExportCenterController {

    private final ExportCenterService exportCenterService;

    public ExportCenterController(ExportCenterService exportCenterService) {
        this.exportCenterService = exportCenterService;
    }

    @GetMapping("/download")
    @Operation(summary = "Download enterprise report in requested format (.xlsx, .pdf, .csv, .png, .jpg)")
    public ResponseEntity<byte[]> downloadReport(
            @RequestParam(defaultValue = "WEEKLY_ROSTER") String reportType,
            @RequestParam(defaultValue = "xlsx") String format,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) Long cycleId,
            @RequestParam(required = false) Long employeeId,
            @RequestParam(required = false) String shiftType) {
        return buildFileResponse(reportType, format, startDate, endDate, cycleId, employeeId, shiftType, true);
    }

    @GetMapping("/preview")
    @Operation(summary = "Preview enterprise report inline in browser without auto-downloading")
    public ResponseEntity<byte[]> previewReport(
            @RequestParam(defaultValue = "pdf") String format,
            @RequestParam(defaultValue = "WEEKLY_ROSTER") String reportType,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) Long cycleId,
            @RequestParam(required = false) Long employeeId,
            @RequestParam(required = false) String shiftType) {
        return buildFileResponse(reportType, format, startDate, endDate, cycleId, employeeId, shiftType, false);
    }

    @GetMapping(value = "/preview-data", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Return structured sheet/table preview data matching the export payload")
    public ResponseEntity<ExportCenterService.ExportPreviewData> previewReportData(
            @RequestParam(defaultValue = "WEEKLY_ROSTER") String reportType,
            @RequestParam(defaultValue = "xlsx") String format,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) Long cycleId,
            @RequestParam(required = false) Long employeeId,
            @RequestParam(required = false) String shiftType) {
        ExportReportRequest req = new ExportReportRequest(reportType, format, startDate, endDate, cycleId, employeeId, shiftType);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(exportCenterService.generatePreviewData(req));
    }

    private ResponseEntity<byte[]> buildFileResponse(
            String reportType,
            String format,
            LocalDate startDate,
            LocalDate endDate,
            Long cycleId,
            Long employeeId,
            String shiftType,
            boolean attachment) {
        ExportReportRequest req = new ExportReportRequest(reportType, format, startDate, endDate, cycleId, employeeId, shiftType);
        byte[] data = exportCenterService.generateExport(req);

        FormatSpec spec = resolveFormatSpec(format);
        String safeType = (reportType != null ? reportType : "WEEKLY_ROSTER").toLowerCase(Locale.ROOT);
        String filename = "WRMS_" + safeType + "_" + (startDate != null ? startDate : "current") + "." + spec.ext();
        String disposition = (attachment ? "attachment" : "inline") + "; filename=\"" + filename + "\"";

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.parseMediaType(spec.contentType()))
                .body(data);
    }

    private FormatSpec resolveFormatSpec(String format) {
        String ext = format != null ? format.toLowerCase(Locale.ROOT).trim() : "xlsx";
        return switch (ext) {
            case "csv" -> new FormatSpec("csv", "text/csv; charset=UTF-8");
            case "pdf" -> new FormatSpec("pdf", "application/pdf");
            case "png" -> new FormatSpec("png", "image/png");
            case "jpg", "jpeg" -> new FormatSpec("jpg", "image/jpeg");
            default -> new FormatSpec("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        };
    }

    private record FormatSpec(String ext, String contentType) {}
}
