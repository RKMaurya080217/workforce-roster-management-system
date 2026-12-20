package com.weeklyroster.controller;

import com.weeklyroster.dto.request.RosterOverrideRequest;
import com.weeklyroster.dto.request.ShiftChangeRequest;
import com.weeklyroster.dto.response.EmailDeliveryLogResponse;
import com.weeklyroster.dto.response.RosterAssignmentResponse;
import com.weeklyroster.dto.request.RosterGenerateRequest;
import com.weeklyroster.dto.response.RosterCycleResponse;
import com.weeklyroster.dto.response.RosterFairnessReport;
import com.weeklyroster.dto.response.ShiftExplanationResponse;

import com.weeklyroster.dto.response.TodayDutyResponse;
import com.weeklyroster.entity.GenerationMode;
import com.weeklyroster.entity.RosterCycle;
import com.weeklyroster.entity.RosterStatus;
import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.service.RosterEmailService;
import com.weeklyroster.service.RosterService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/rosters")
public class RosterController {
    private final RosterService rosterService;
    private final RosterEmailService rosterEmailService;
    private final com.weeklyroster.service.RosterSchedulerService rosterSchedulerService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.weeklyroster.repository.RosterCycleRepository cycleRepository;

    @org.springframework.beans.factory.annotation.Autowired
    public RosterController(RosterService rosterService,
                            RosterEmailService rosterEmailService,
                            @org.springframework.beans.factory.annotation.Autowired(required = false) com.weeklyroster.service.RosterSchedulerService rosterSchedulerService) {
        this.rosterService = rosterService;
        this.rosterEmailService = rosterEmailService;
        this.rosterSchedulerService = rosterSchedulerService;
    }

    public RosterController(RosterService rosterService, RosterEmailService rosterEmailService) {
        this(rosterService, rosterEmailService, null);
    }

    @GetMapping(value = "/scheduler/status", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> schedulerStatus() {
        if (rosterSchedulerService != null) {
            return ResponseEntity.ok(rosterSchedulerService.getSchedulerStatus());
        }
        return ResponseEntity.ok(Map.of("status", "UNAVAILABLE"));
    }

    @GetMapping(value = "/scheduler/preview", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> schedulerPreview() {
        if (rosterSchedulerService != null) {
            return ResponseEntity.ok(rosterSchedulerService.previewUpcomingCycle());
        }
        return ResponseEntity.ok(Map.of("status", "UNAVAILABLE"));
    }

    @PostMapping(value = "/generate", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RosterCycleResponse> generate(
            @RequestParam(name = "startDate", required = false) String startDate,
            @RequestParam(name = "workingDays", required = false, defaultValue = "6") Integer workingDays,
            @org.springframework.web.bind.annotation.RequestBody(required = false) RosterGenerateRequest request) {
        java.time.LocalDate defaultMonday = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
                .with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        java.time.LocalDate parsedDate = com.weeklyroster.util.DateParser.parse(startDate, defaultMonday);
        int validWorkingDays = (workingDays != null && workingDays == 5) ? 5 : 6;
        java.util.Map<Long, java.util.Map<String, String>> pinnedSlots = request != null ? request.pinnedSlots() : null;
        return ResponseEntity.ok(rosterService.generateWeeklyRoster(parsedDate, GenerationMode.MANUAL, validWorkingDays, pinnedSlots));
    }

    public ResponseEntity<RosterCycleResponse> generate(java.time.LocalDate startDate) {
        return generate(startDate, 6);
    }

    public ResponseEntity<RosterCycleResponse> generate(java.time.LocalDate startDate, int workingDays) {
        int validWorkingDays = (workingDays == 5) ? 5 : 6;
        return ResponseEntity.ok(rosterService.generateWeeklyRoster(startDate, GenerationMode.MANUAL, validWorkingDays));
    }

    @GetMapping("/check-existing")
    public ResponseEntity<Map<String, Object>> checkExisting(
            @RequestParam(name = "startDate", required = false) String startDate) {
        java.time.LocalDate defaultMonday = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
                .with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        java.time.LocalDate parsedDate = com.weeklyroster.util.DateParser.parse(startDate, defaultMonday);
        return ResponseEntity.ok(rosterService.checkExistingCycle(parsedDate));
    }

    @GetMapping(value = "/cycle/{id}/export/excel", produces = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    public ResponseEntity<byte[]> exportExcel(@PathVariable("id") Long id, org.springframework.security.core.Authentication auth) {
        RosterCycleResponse cycle = rosterService.cycle(id);
        enforcePublishedAccessForEmployee(cycle, auth);
        byte[] bytes = rosterService.exportExcel(id);
        String filename = "WRMS_Roster_" + cycle.startDate() + "_to_" + cycle.endDate() + ".xlsx";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .header(HttpHeaders.CONTENT_TYPE, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                .body(bytes);
    }

    @GetMapping(value = "/cycle/{id}/export/image", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> exportImage(@PathVariable("id") Long id, org.springframework.security.core.Authentication auth) {
        RosterCycleResponse cycle = rosterService.cycle(id);
        enforcePublishedAccessForEmployee(cycle, auth);
        byte[] bytes = rosterService.exportImage(id);
        String filename = "WRMS_Roster_" + cycle.startDate() + "_to_" + cycle.endDate() + ".png";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + filename + "\"")
                .header(HttpHeaders.CONTENT_TYPE, MediaType.IMAGE_PNG_VALUE)
                .body(bytes);
    }

    private void enforcePublishedAccessForEmployee(RosterCycleResponse cycle, org.springframework.security.core.Authentication auth) {
        boolean isAdmin = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
        if (isAdmin) {
            return;
        }
        RosterStatus status = cycle != null ? cycle.status() : null;
        boolean employeeVisible = status == RosterStatus.FINAL
                || status == RosterStatus.PUBLISHED
                || status == RosterStatus.LOCKED;
        if (!employeeVisible) {
            throw new org.springframework.security.access.AccessDeniedException("Access denied: Roster cycle is not yet published.");
        }
    }

    @PostMapping(value = "/generate-candidates", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<List<com.weeklyroster.dto.response.RosterCandidateResponse>> generateCandidates(
            @RequestParam(name = "startDate", required = false) String startDate,
            @RequestParam(name = "workingDays", required = false, defaultValue = "6") Integer workingDays,
            @RequestParam(name = "count", required = false, defaultValue = "5") Integer count,
            @org.springframework.web.bind.annotation.RequestBody(required = false) RosterGenerateRequest request) {
        java.time.LocalDate defaultMonday = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
                .with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        java.time.LocalDate parsedDate = com.weeklyroster.util.DateParser.parse(startDate, defaultMonday);
        int validWorkingDays = (workingDays != null && workingDays == 5) ? 5 : 6;
        int validCount = (count != null && count >= 3 && count <= 5) ? count : 5;
        java.util.Map<Long, java.util.Map<String, String>> pinnedSlots = request != null ? request.pinnedSlots() : null;
        return ResponseEntity.ok(rosterService.generateMultipleCandidates(parsedDate, validWorkingDays, validCount, pinnedSlots));
    }

    @GetMapping(value = "/candidates", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<List<com.weeklyroster.dto.response.RosterCandidateResponse>> getCandidates(
            @RequestParam(name = "startDate", required = false) String startDate) {
        java.time.LocalDate defaultMonday = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
                .with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        java.time.LocalDate parsedDate = com.weeklyroster.util.DateParser.parse(startDate, defaultMonday);
        return ResponseEntity.ok(rosterService.getCachedCandidates(parsedDate));
    }

    @PostMapping(value = "/candidates/{candidateId}/select", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RosterCycleResponse> selectCandidate(
            @PathVariable("candidateId") String candidateId,
            @RequestParam(name = "startDate", required = false) String startDate) {
        java.time.LocalDate defaultMonday = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
                .with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        java.time.LocalDate parsedDate = com.weeklyroster.util.DateParser.parse(startDate, defaultMonday);
        return ResponseEntity.ok(rosterService.selectCandidate(parsedDate, candidateId));
    }

    @PostMapping(value = "/select-candidate", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RosterCycleResponse> selectCandidateParam(
            @RequestParam("candidateId") String candidateId,
            @RequestParam(name = "startDate", required = false) String startDate) {
        java.time.LocalDate defaultMonday = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
                .with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        java.time.LocalDate parsedDate = com.weeklyroster.util.DateParser.parse(startDate, defaultMonday);
        return ResponseEntity.ok(rosterService.selectCandidate(parsedDate, candidateId));
    }

    @PostMapping(value = "/cycle/{id}/email", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<List<EmailDeliveryLogResponse>> sendEmail(
            @PathVariable("id") Long id,
            @RequestBody(required = false) Map<String, String> body,
            @RequestParam(name = "adminMessage", required = false) String adminMessageParam) {
        RosterCycleResponse cycleResponse = rosterService.cycle(id);
        if (cycleResponse.status() != RosterStatus.PUBLISHED 
                && cycleResponse.status() != RosterStatus.FINAL 
                && cycleResponse.status() != RosterStatus.LOCKED) {
            throw new BusinessException("Cannot distribute roster emails: Cycle #" + id + " is in " 
                    + cycleResponse.status() + " status. Emails can ONLY be sent after the roster is Finalized & Published.");
        }

        RosterCycle cycle = new RosterCycle();
        cycle.setId(cycleResponse.id());
        cycle.setStartDate(cycleResponse.startDate());
        cycle.setEndDate(cycleResponse.endDate());
        cycle.setStatus(cycleResponse.status());
        cycle.setGeneratedAt(cycleResponse.generatedAt());
        cycle.setGenerationMode(cycleResponse.generationMode());

        String message = null;
        if (body != null && body.containsKey("adminMessage")) {
            message = body.get("adminMessage");
        } else if (body != null && body.containsKey("message")) {
            message = body.get("message");
        } else if (adminMessageParam != null && !adminMessageParam.isBlank()) {
            message = adminMessageParam;
        }

        List<EmailDeliveryLogResponse> logs = rosterEmailService.distributeRosterEmails(cycle, cycleResponse, GenerationMode.MANUAL, message);
        return ResponseEntity.ok(logs);
    }

    public ResponseEntity<List<EmailDeliveryLogResponse>> sendEmail(Long id) {
        return sendEmail(id, null, null);
    }

    @PostMapping(value = "/cycle/{id}/email/retry", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<List<EmailDeliveryLogResponse>> retryEmail(@PathVariable("id") Long id) {
        RosterCycleResponse cycleResponse = rosterService.cycle(id);
        if (cycleResponse.status() != RosterStatus.PUBLISHED
                && cycleResponse.status() != RosterStatus.FINAL
                && cycleResponse.status() != RosterStatus.LOCKED) {
            throw new BusinessException("Cannot retry roster emails: Cycle #" + id + " is in "
                    + cycleResponse.status() + " status. Emails can ONLY be sent or retried after the roster is Finalized & Published.");
        }
        return ResponseEntity.ok(rosterEmailService.retryFailedEmails(id));
    }

    @GetMapping(value = "/cycle/{id}/email/logs", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<EmailDeliveryLogResponse>> emailLogs(@PathVariable("id") Long id) {
        return ResponseEntity.ok(rosterEmailService.getEmailLogs(id));
    }

    @PostMapping(value = "/email/test", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<Map<String, Object>> testEmail(@RequestParam(name = "to", required = false) String to) {
        return ResponseEntity.ok(rosterEmailService.sendTestEmail(to));
    }

    @GetMapping({"", "/cycles"})
    public ResponseEntity<List<RosterCycleResponse>> all() {
        return ResponseEntity.ok(rosterService.allCycles());
    }

    @PostMapping(value = "/cycle/{id}/optimize", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RosterCycleResponse> optimizeCycle(@PathVariable("id") Long id) {
        return ResponseEntity.ok(rosterService.reoptimizeCycle(id, "Admin requested optimization via web interface"));
    }

    @GetMapping("/cycle/{id}")
    public ResponseEntity<RosterCycleResponse> cycle(@PathVariable("id") Long id) {
        return ResponseEntity.ok(rosterService.cycle(id));
    }

    @GetMapping("/my-duty/today")
    public ResponseEntity<TodayDutyResponse> myTodayDuty() {
        return ResponseEntity.ok(rosterService.getMyTodayDuty());
    }

    @GetMapping("/effective-duty")
    public ResponseEntity<TodayDutyResponse> effectiveDuty(
            @RequestParam("employeeId") Long employeeId,
            @RequestParam(name = "date", required = false) String date) {
        java.time.LocalDate parsedDate = com.weeklyroster.util.DateParser.parse(date, java.time.LocalDate.now());
        return ResponseEntity.ok(rosterService.getTodayEffectiveDuty(employeeId, parsedDate, java.time.LocalDateTime.now()));
    }

    @GetMapping("/employee/{employeeId}")
    public ResponseEntity<List<RosterAssignmentResponse>> employeeRoster(@PathVariable("employeeId") Long employeeId) {
        return ResponseEntity.ok(rosterService.employeeRoster(employeeId));
    }

    @PutMapping("/{id}/shift")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RosterAssignmentResponse> changeShift(@PathVariable("id") Long id,
                                                                @Valid @RequestBody ShiftChangeRequest request) {
        return ResponseEntity.ok(rosterService.changeShift(id, request));
    }

    @PutMapping("/{id}/off")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RosterAssignmentResponse> markOff(@PathVariable("id") Long id,
                                                            @Valid @RequestBody ShiftChangeRequest request) {
        return ResponseEntity.ok(rosterService.markWeeklyOff(id, request));
    }

    @PostMapping("/overrides")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RosterAssignmentResponse> override(@Valid @RequestBody RosterOverrideRequest request) {
        return ResponseEntity.ok(rosterService.override(request));
    }

    @PostMapping("/swap")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<List<RosterAssignmentResponse>> swap(@Valid @RequestBody com.weeklyroster.dto.request.RosterSwapRequest request) {
        return ResponseEntity.ok(rosterService.swapShifts(request.assignmentId1(), request.assignmentId2(), request.reason()));
    }

    @GetMapping(value = "/cycle/{id}/validate", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RosterService.FinalValidationResult> validateCycle(@PathVariable("id") Long id) {
        return ResponseEntity.ok(rosterService.validateCycle(id));
    }

    @GetMapping(value = "/cycle/{id}/fairness", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RosterFairnessReport> getCycleFairness(@PathVariable("id") Long id) {
        return ResponseEntity.ok(rosterService.evaluateRosterFairness(id));
    }

    @PostMapping(value = "/cycle/{id}/finalize", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RosterCycleResponse> finalizeCycle(
            @PathVariable("id") Long id,
            @RequestBody(required = false) Map<String, String> body,
            @RequestParam(name = "adminMessage", required = false) String adminMessageParam) {
        String message = null;
        if (body != null && body.containsKey("adminMessage")) message = body.get("adminMessage");
        else if (body != null && body.containsKey("message")) message = body.get("message");
        else if (adminMessageParam != null && !adminMessageParam.isBlank()) message = adminMessageParam;

        return ResponseEntity.ok(rosterService.finalizeRoster(id, message));
    }

    @PostMapping("/cycle/{id}/publish")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RosterCycleResponse> publishCycle(
            @PathVariable("id") Long id,
            @RequestBody(required = false) Map<String, String> body,
            @RequestParam(name = "adminMessage", required = false) String adminMessageParam) {
        String message = null;
        if (body != null && body.containsKey("adminMessage")) message = body.get("adminMessage");
        else if (body != null && body.containsKey("message")) message = body.get("message");
        else if (adminMessageParam != null && !adminMessageParam.isBlank()) message = adminMessageParam;

        return ResponseEntity.ok(rosterService.publishRoster(id, message));
    }

    @PostMapping("/cycle/{id}/lock")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RosterCycleResponse> lockCycle(@PathVariable("id") Long id) {
        return ResponseEntity.ok(rosterService.lockRoster(id));
    }

    @PostMapping("/cycle/{id}/unlock")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RosterCycleResponse> unlockCycle(@PathVariable("id") Long id,
                                                           @Valid @RequestBody com.weeklyroster.dto.request.UnlockRosterRequest request) {
        return ResponseEntity.ok(rosterService.unlockRoster(id, request));
    }

    @GetMapping(value = "/assignments/{assignmentId}/explanation", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ShiftExplanationResponse> getShiftExplanation(@PathVariable("assignmentId") Long assignmentId) {
        return ResponseEntity.ok(rosterService.getShiftExplanation(assignmentId));
    }

    @GetMapping(value = "/{cycleId}/assignments/{assignmentId}/explanation", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ShiftExplanationResponse> getCycleShiftExplanation(
            @PathVariable("cycleId") Long cycleId,
            @PathVariable("assignmentId") Long assignmentId) {
        return ResponseEntity.ok(rosterService.getShiftExplanation(cycleId, assignmentId));
    }

    @GetMapping("/cycle/{id}/health")
    public ResponseEntity<com.weeklyroster.dto.response.RosterHealthReport> getCycleHealth(@PathVariable("id") Long id) {
        return ResponseEntity.ok(rosterService.getRosterHealth(id));
    }

    @org.springframework.web.bind.annotation.DeleteMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable("id") Long id) {
        rosterService.deleteCycle(id);
        return ResponseEntity.ok(Map.of("success", true, "message", "Roster cycle deleted successfully"));
    }

    @org.springframework.web.bind.annotation.DeleteMapping(value = "/cycle/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<Map<String, Object>> deleteCycle(@PathVariable("id") Long id) {
        rosterService.deleteCycle(id);
        return ResponseEntity.ok(Map.of("success", true, "message", "Roster cycle deleted successfully"));
    }

    // =========================================================================
    // BATCH 102: MANUAL ROSTER BUILDER ENDPOINTS
    // =========================================================================

    @GetMapping(value = "/manual/matrix", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.ManualRosterMatrixResponse> getManualMatrix(
            @RequestParam(name = "cycleId", required = false) Long cycleId,
            @RequestParam(name = "startDate", required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate startDate) {
        return ResponseEntity.ok(rosterService.getManualRosterMatrix(cycleId, startDate));
    }

    @PostMapping(value = "/manual/assignment", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.ManualRosterMatrixResponse> saveManualAssignment(
            @Valid @RequestBody com.weeklyroster.dto.request.ManualAssignmentRequest request,
            org.springframework.security.core.Authentication auth) {
        return ResponseEntity.ok(rosterService.saveManualAssignment(request, auth != null ? auth.getName() : "Admin"));
    }

    @PostMapping(value = "/manual/bulk-assignment", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.ManualRosterMatrixResponse> bulkManualAssignment(
            @Valid @RequestBody com.weeklyroster.dto.request.BulkManualAssignmentRequest request,
            org.springframework.security.core.Authentication auth) {
        return ResponseEntity.ok(rosterService.bulkAssignManual(request, auth != null ? auth.getName() : "Admin"));
    }

    @org.springframework.web.bind.annotation.DeleteMapping(value = "/manual/assignment", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.ManualRosterMatrixResponse> clearManualAssignment(
            @RequestParam(name = "cycleId", required = false) Long cycleId,
            @RequestParam(name = "employeeId") Long employeeId,
            @RequestParam(name = "date") @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate date,
            org.springframework.security.core.Authentication auth) {
        return ResponseEntity.ok(rosterService.clearManualAssignment(cycleId, employeeId, date, auth != null ? auth.getName() : "Admin"));
    }

    @PostMapping(value = "/manual/copy-week", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.ManualRosterMatrixResponse> copyPreviousWeek(
            @Valid @RequestBody com.weeklyroster.dto.request.CopyPreviousWeekRequest request,
            org.springframework.security.core.Authentication auth) {
        return ResponseEntity.ok(rosterService.copyPreviousWeek(request, auth != null ? auth.getName() : "Admin"));
    }

    @PostMapping(value = "/manual/copy-week/preview", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.CopyWeekPreviewResponse> previewCopyWeek(
            @Valid @RequestBody com.weeklyroster.dto.request.CopyPreviousWeekRequest request) {
        return ResponseEntity.ok(rosterService.previewCopyWeek(request));
    }

    @PostMapping(value = "/manual/clear/preview", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.ClearRosterPreviewResponse> previewClearRoster(
            @Valid @RequestBody com.weeklyroster.dto.request.ClearManualRosterRequest request) {
        return ResponseEntity.ok(rosterService.previewClearRoster(request));
    }

    @PostMapping(value = "/manual/clear", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.ManualRosterMatrixResponse> clearManualRoster(
            @Valid @RequestBody com.weeklyroster.dto.request.ClearManualRosterRequest request,
            org.springframework.security.core.Authentication auth) {
        return ResponseEntity.ok(rosterService.clearManualRoster(request, auth != null ? auth.getName() : "Admin"));
    }

    @PostMapping(value = "/manual/swap/preview", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.ManualShiftSwapPreviewResponse> previewShiftSwap(
            @Valid @RequestBody com.weeklyroster.dto.request.ManualShiftSwapRequest request) {
        return ResponseEntity.ok(rosterService.previewShiftSwap(request));
    }

    @PostMapping(value = "/manual/swap", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.ManualRosterMatrixResponse> swapManualShifts(
            @Valid @RequestBody com.weeklyroster.dto.request.ManualShiftSwapRequest request,
            org.springframework.security.core.Authentication auth) {
        return ResponseEntity.ok(rosterService.swapManualShifts(request, auth != null ? auth.getName() : "Admin"));
    }

    @PostMapping(value = "/manual/undo", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.UndoOperationResponse> undoLastManualOperation(
            @RequestParam(name = "cycleId") Long cycleId,
            org.springframework.security.core.Authentication auth) {
        return ResponseEntity.ok(rosterService.undoLastManualOperation(cycleId, auth != null ? auth.getName() : "Admin"));
    }

    @GetMapping(value = "/manual/undo/status", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<java.util.Map<String, Object>> getUndoStatus(
            @RequestParam(name = "cycleId") Long cycleId) {
        return ResponseEntity.ok(rosterService.getUndoStatus(cycleId));
    }

    @GetMapping(value = "/manual/compare", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.WeekComparisonResponse> compareWeeks(
            @RequestParam(name = "weekA") @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate weekA,
            @RequestParam(name = "weekB") @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate weekB) {
        return ResponseEntity.ok(rosterService.compareWeeks(weekA, weekB));
    }

    @PostMapping(value = "/manual/auto-save", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.ManualRosterMatrixResponse> autoSaveDraft(
            @Valid @RequestBody com.weeklyroster.dto.request.AutoSaveDraftRequest request,
            org.springframework.security.core.Authentication auth) {
        return ResponseEntity.ok(rosterService.autoSaveDraft(request, auth != null ? auth.getName() : "Admin"));
    }

    @PostMapping(value = "/manual/generate-unassigned", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.ManualRosterMatrixResponse> generateUnassignedOnly(
            @RequestParam(name = "cycleId", required = false) Long cycleId,
            @RequestParam(name = "startDate", required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate startDate,
            org.springframework.security.core.Authentication auth) {
        return ResponseEntity.ok(rosterService.generateUnassignedOnly(cycleId, startDate, auth != null ? auth.getName() : "Admin"));
    }

    @PostMapping(value = "/manual/publish", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<com.weeklyroster.dto.response.ManualRosterMatrixResponse> publishManualRoster(
            @RequestParam(name = "cycleId") Long cycleId,
            org.springframework.security.core.Authentication auth) {
        return ResponseEntity.ok(rosterService.publishManualRoster(cycleId, auth != null ? auth.getName() : "Admin"));
    }

    @PostMapping(value = "/email/test-smtp", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<Map<String, Object>> testSmtpEmail(@RequestParam(name = "toEmail", required = false) String toEmail) {
        return ResponseEntity.ok(rosterEmailService.sendTestEmail(toEmail));
    }
}
