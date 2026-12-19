package com.weeklyroster.service;

import com.weeklyroster.dto.response.EmailDeliveryLogResponse;
import com.weeklyroster.dto.response.RosterAssignmentResponse;
import com.weeklyroster.dto.response.RosterCycleResponse;
import com.weeklyroster.entity.EmailDeliveryLog;
import com.weeklyroster.entity.EmailDeliveryStatus;
import com.weeklyroster.entity.EmailType;
import com.weeklyroster.entity.Employee;
import com.weeklyroster.entity.GenerationMode;
import com.weeklyroster.entity.RosterCycle;
import com.weeklyroster.entity.Shift;
import com.weeklyroster.entity.ShiftType;
import com.weeklyroster.export.RosterExcelExporter;
import com.weeklyroster.export.RosterImageExporter;
import com.weeklyroster.repository.EmailDeliveryLogRepository;
import com.weeklyroster.repository.EmployeeRepository;
import com.weeklyroster.repository.RosterAssignmentRepository;
import com.weeklyroster.repository.RosterCycleRepository;
import com.weeklyroster.repository.ShiftRepository;
import com.weeklyroster.service.email.EmailAttachment;
import com.weeklyroster.service.email.EmailDeliveryResult;
import com.weeklyroster.service.email.EmailMessage;
import com.weeklyroster.service.email.EmailService;
import com.weeklyroster.service.email.BrevoEmailService;
import com.weeklyroster.service.email.SmtpEmailService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class RosterEmailService {

    private static final Logger log = LoggerFactory.getLogger(RosterEmailService.class);
    private static final DateTimeFormatter DISPLAY_DATE_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy");

    private final EmailDeliveryLogRepository emailLogRepository;
    private final EmployeeRepository employeeRepository;
    private final RosterCycleRepository cycleRepository;
    private final RosterAssignmentRepository assignmentRepository;
    private final ShiftRepository shiftRepository;
    private final EmailService emailService;
    private final com.weeklyroster.service.push.NotificationPushService pushService;

    @Value("${roster.auto-email.enabled:true}")
    private boolean autoEmailEnabled;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private <T> T readInShortTransaction(java.util.function.Supplier<T> action) {
        if (transactionManager == null) {
            return action.get();
        }
        org.springframework.transaction.support.TransactionTemplate template =
                new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        template.setReadOnly(true);
        return template.execute(status -> action.get());
    }

    private record DistributionContext(
            List<Employee> activeEmployees,
            List<Shift> shifts,
            Map<Long, EmailDeliveryLogResponse> alreadySentByEmpId
    ) {}

    private record RetryRecipient(Employee employee, GenerationMode mode) {}

    private record RetryContext(
            RosterCycle cycle,
            List<Shift> shifts,
            RosterCycleResponse cycleResponse,
            List<RetryRecipient> recipients
    ) {}

    @Value("${spring.mail.username:${MAIL_USERNAME:${SPRING_MAIL_USERNAME:${SMTP_USERNAME:}}}}")
    private String mailUsername;

    @Value("${spring.mail.password:${MAIL_APP_PASSWORD:${SPRING_MAIL_PASSWORD:${MAIL_PASSWORD:}}}}")
    private String mailPassword;

    private volatile boolean isShuttingDown = false;

    @jakarta.annotation.PreDestroy
    public void onShutdown() {
        this.isShuttingDown = true;
        log.info("[WRMS EMAIL] System shutting down. Stopping all background and scheduled email operations.");
    }

    @Autowired
    public RosterEmailService(EmailDeliveryLogRepository emailLogRepository,
                              EmployeeRepository employeeRepository,
                              RosterCycleRepository cycleRepository,
                              RosterAssignmentRepository assignmentRepository,
                              ShiftRepository shiftRepository,
                              EmailService emailService,
                              @Autowired(required = false) com.weeklyroster.service.push.NotificationPushService pushService) {
        this.emailLogRepository = emailLogRepository;
        this.employeeRepository = employeeRepository;
        this.cycleRepository = cycleRepository;
        this.assignmentRepository = assignmentRepository;
        this.shiftRepository = shiftRepository;
        this.emailService = emailService != null ? emailService : new EmailService(new BrevoEmailService(), new SmtpEmailService(null));
        this.pushService = pushService;
    }

    public RosterEmailService(EmailDeliveryLogRepository emailLogRepository,
                              EmployeeRepository employeeRepository,
                              RosterCycleRepository cycleRepository,
                              RosterAssignmentRepository assignmentRepository,
                              ShiftRepository shiftRepository,
                              EmailService emailService) {
        this(emailLogRepository, employeeRepository, cycleRepository, assignmentRepository, shiftRepository, emailService, null);
    }

    public RosterEmailService(EmailDeliveryLogRepository emailLogRepository,
                              EmployeeRepository employeeRepository,
                              RosterCycleRepository cycleRepository,
                              RosterAssignmentRepository assignmentRepository,
                              ShiftRepository shiftRepository) {
        this(emailLogRepository, employeeRepository, cycleRepository, assignmentRepository, shiftRepository,
                new EmailService(new BrevoEmailService(), new SmtpEmailService(null)), null);
    }

    /**
     * Global validation: Checks if given cycle dates match the immediate upcoming Monday to Sunday cycle.
     */
    public List<EmailDeliveryLogResponse> distributeTentativeRosterEmails(RosterCycle cycle, RosterCycleResponse cycleResponse, GenerationMode mode) {
        return distributeTentativeRosterEmails(cycle, cycleResponse, mode, null);
    }

    public List<EmailDeliveryLogResponse> distributeTentativeRosterEmails(RosterCycle cycle, RosterCycleResponse cycleResponse, GenerationMode mode, String adminMessage) {
        if (cycle != null) {
            cycle.setStatus(com.weeklyroster.entity.RosterStatus.TENTATIVE);
        }
        return distributeRosterEmails(cycle, cycleResponse, mode, adminMessage);
    }

    public List<EmailDeliveryLogResponse> distributeFinalRosterEmails(RosterCycle cycle, RosterCycleResponse cycleResponse, GenerationMode mode) {
        return distributeFinalRosterEmails(cycle, cycleResponse, mode, null);
    }

    public List<EmailDeliveryLogResponse> distributeFinalRosterEmails(RosterCycle cycle, RosterCycleResponse cycleResponse, GenerationMode mode, String adminMessage) {
        if (cycle != null && cycle.getStatus() != com.weeklyroster.entity.RosterStatus.PUBLISHED && cycle.getStatus() != com.weeklyroster.entity.RosterStatus.LOCKED) {
            cycle.setStatus(com.weeklyroster.entity.RosterStatus.FINAL);
        }
        return distributeRosterEmails(cycle, cycleResponse, mode, adminMessage);
    }

    public boolean isImmediateUpcomingWeek(LocalDate startDate, LocalDate endDate) {
        if (startDate == null || endDate == null) return false;
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        LocalDate currentStart = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
        LocalDate upcomingStart = currentStart.plusDays(7);
        LocalDate upcomingEnd = upcomingStart.plusDays(6);
        return startDate.equals(upcomingStart) && endDate.equals(upcomingEnd);
    }

    public List<EmailDeliveryLogResponse> distributeRosterEmails(RosterCycle cycle, RosterCycleResponse cycleResponse, GenerationMode mode) {
        return distributeRosterEmails(cycle, cycleResponse, mode, null);
    }

    public List<EmailDeliveryLogResponse> distributeRosterEmails(RosterCycle cycle, RosterCycleResponse cycleResponse, GenerationMode mode, String adminMessage) {
        if (isShuttingDown) {
            log.warn("[WRMS EMAIL] Email distribution rejected: system shutdown in progress.");
            return List.of();
        }

        if (cycle == null) {
            log.warn("[WRMS EMAIL] Email distribution skipped: null cycle");
            return List.of();
        }

        // BATCH 94: Manual generation draft safety rule.
        // Draft, candidate, selected, or un-finalized rosters must NEVER trigger emails to employees.
        if (mode == GenerationMode.MANUAL) {
            if (cycle.getStatus() != null && cycle.getStatus() != com.weeklyroster.entity.RosterStatus.PUBLISHED 
                    && cycle.getStatus() != com.weeklyroster.entity.RosterStatus.FINAL 
                    && cycle.getStatus() != com.weeklyroster.entity.RosterStatus.LOCKED
                    && cycle.getStatus() != com.weeklyroster.entity.RosterStatus.TENTATIVE) {
                log.warn("[WRMS EMAIL] Manual email distribution rejected for cycle #{} (status: {}). "
                        + "Manual roster emails are STRICTLY RESTRICTED to PUBLISHED, FINAL, or LOCKED cycles. "
                        + "Draft / Candidate / Selected rosters must NEVER send emails.",
                        cycle.getId(), cycle.getStatus());
                return List.of();
            }
        }

        if (mode == GenerationMode.AUTOMATIC && !isImmediateUpcomingWeek(cycle.getStartDate(), cycle.getEndDate())) {
            log.warn("[WRMS EMAIL] Automatic email distribution skipped for cycle #{} ({} to {}). "
                    + "Automatic distribution is STRICTLY RESTRICTED to the immediate upcoming week.",
                    cycle.getId(), cycle.getStartDate(), cycle.getEndDate());
            return List.of();
        }

        log.info("[WRMS EMAIL] Distributing weekly roster emails for cycle #{} ({} to {}) in mode {}...",
                cycle.getId(), cycle.getStartDate(), cycle.getEndDate(), mode);

        // Short read-only transaction: load DB state and release connection before attachment rendering & external email I/O
        EmailType targetEmailType = resolveEmailType(cycle, mode);
        DistributionContext distCtx = readInShortTransaction(() -> {
            List<Employee> emps = employeeRepository.findByActiveTrueOrderByIdAsc();
            List<Shift> activeShifts = shiftRepository.findByActiveTrueOrderByIdAsc();
            List<EmailDeliveryLog> existingSentLogs = emailLogRepository.findByCycleAndStatus(cycle, EmailDeliveryStatus.SENT);
            Map<Long, EmailDeliveryLogResponse> sentMap = new HashMap<>();
            if (existingSentLogs != null) {
                for (EmailDeliveryLog existing : existingSentLogs) {
                    if (existing.getEmployee() == null) continue;
                    boolean typeMatch = existing.getEmailType() == targetEmailType
                            || (targetEmailType == EmailType.FINAL_ROSTER && existing.getEmailType() == EmailType.WEEKLY_ROSTER_DISTRIBUTION);
                    if (typeMatch) {
                        sentMap.putIfAbsent(existing.getEmployee().getId(), toResponse(existing));
                    }
                }
            }
            return new DistributionContext(emps, activeShifts, sentMap);
        });
        List<Employee> activeEmployees = distCtx.activeEmployees();
        List<Shift> shifts = distCtx.shifts();
        Map<Long, EmailDeliveryLogResponse> sentByEmployeeId = distCtx.alreadySentByEmpId();

        byte[] excelBytes = null;
        try {
            excelBytes = RosterExcelExporter.exportToExcel(cycleResponse, shifts);
        } catch (Exception ex) {
            log.error("Failed to generate roster Excel attachment: {}", ex.getMessage());
        }

        byte[] imageBytes = null;
        try {
            imageBytes = RosterImageExporter.exportToImage(cycleResponse, shifts);
        } catch (Exception ex) {
            log.error("Failed to generate roster PNG attachment: {}", ex.getMessage());
        }

        Map<Long, List<RosterAssignmentResponse>> assignmentsByEmp = cycleResponse.assignments() != null
                ? cycleResponse.assignments().stream().collect(Collectors.groupingBy(RosterAssignmentResponse::employeeId))
                : Map.of();

        List<EmailDeliveryLogResponse> results = new ArrayList<>();

        for (Employee emp : activeEmployees) {
            EmailDeliveryLogResponse alreadySent = sentByEmployeeId.get(emp.getId());
            if (alreadySent != null) {
                log.info("[WRMS EMAIL] Employee {} <{}> already received {} email for cycle #{}. Skipping duplicate dispatch.",
                        emp.getEmployeeCode(), emp.getEmail(), targetEmailType, cycle.getId());
                results.add(alreadySent);
                continue;
            }
            List<RosterAssignmentResponse> myShifts = assignmentsByEmp.getOrDefault(emp.getId(), List.of());
            EmailDeliveryLog deliveryLog = sendToEmployee(cycle, emp, myShifts, shifts, excelBytes, imageBytes, mode, adminMessage, false);
            results.add(toResponse(deliveryLog));
        }

        return results;
    }

    private static final java.util.regex.Pattern VALID_EMAIL_PATTERN =
            java.util.regex.Pattern.compile("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    private static boolean isValidEmail(String email) {
        return email != null && !email.isBlank() && VALID_EMAIL_PATTERN.matcher(email.trim()).matches();
    }

    public List<EmailDeliveryLogResponse> retryFailedEmails(Long cycleId) {
        // Short read-only transaction: load DB state and release connection before attachment rendering & external email I/O
        RetryContext retryCtx = readInShortTransaction(() -> {
            RosterCycle cycle = cycleRepository.findById(cycleId).orElse(null);
            if (cycle == null) {
                log.warn("Cannot retry emails: cycle #{} not found", cycleId);
                return null;
            }
            if (cycle.getStatus() == com.weeklyroster.entity.RosterStatus.DRAFT) {
                throw new com.weeklyroster.exception.BusinessException(
                        "Cannot retry roster emails: Cycle #" + cycleId + " is in "
                                + cycle.getStatus() + " status. Publish or finalize the roster first.");
            }

            List<EmailDeliveryLog> failedLogs = emailLogRepository.findByCycleAndStatus(cycle, EmailDeliveryStatus.FAILED);
            if (failedLogs == null || failedLogs.isEmpty()) {
                log.info("No failed email delivery logs found for cycle #{}", cycleId);
                return new RetryContext(cycle, List.of(), null, List.of());
            }

            List<EmailDeliveryLog> sentLogs = emailLogRepository.findByCycleAndStatus(cycle, EmailDeliveryStatus.SENT);
            Map<Long, Set<EmailType>> alreadySentByEmp = new HashMap<>();
            if (sentLogs != null) {
                for (EmailDeliveryLog s : sentLogs) {
                    if (s.getEmployee() != null && s.getEmailType() != null) {
                        alreadySentByEmp.computeIfAbsent(s.getEmployee().getId(), k -> new HashSet<>()).add(s.getEmailType());
                    }
                }
            }

            // Deduplicate per active employee and exclude recipients who have already succeeded for that email type
            Map<Long, RetryRecipient> uniqueFailedByEmp = new LinkedHashMap<>();
            for (EmailDeliveryLog failedLog : failedLogs) {
                Employee emp = failedLog.getEmployee();
                if (emp == null || !emp.isActive()) {
                    continue;
                }
                // Touch fields needed after transaction closes
                emp.getFirstName();
                emp.getLastName();
                emp.getEmail();
                emp.getEmployeeCode();
                EmailType effectiveType = failedLog.getEmailType() != null
                        ? failedLog.getEmailType()
                        : resolveEmailType(cycle, failedLog.getMode());
                Set<EmailType> sentTypes = alreadySentByEmp.getOrDefault(emp.getId(), Set.of());
                boolean alreadySent = sentTypes.contains(effectiveType)
                        || (effectiveType == EmailType.FINAL_ROSTER && sentTypes.contains(EmailType.WEEKLY_ROSTER_DISTRIBUTION));
                if (alreadySent) {
                    continue;
                }
                uniqueFailedByEmp.putIfAbsent(emp.getId(), new RetryRecipient(emp, failedLog.getMode()));
            }

            if (uniqueFailedByEmp.isEmpty()) {
                log.info("All previously failed recipients for cycle #{} have already succeeded or are inactive.", cycleId);
                return new RetryContext(cycle, List.of(), null, List.of());
            }

            List<Shift> activeShifts = shiftRepository.findByActiveTrueOrderByIdAsc();
            RosterCycleResponse builtCycleResponse = buildCycleResponse(cycle);
            return new RetryContext(cycle, activeShifts, builtCycleResponse, new ArrayList<>(uniqueFailedByEmp.values()));
        });

        if (retryCtx == null || retryCtx.recipients().isEmpty()) {
            return List.of();
        }

        RosterCycle cycle = retryCtx.cycle();
        List<Shift> shifts = retryCtx.shifts();
        RosterCycleResponse cycleResponse = retryCtx.cycleResponse();
        log.info("Retrying {} unique failed email recipient(s) for cycle #{}...", retryCtx.recipients().size(), cycleId);

        byte[] excelBytes = null;
        try {
            excelBytes = RosterExcelExporter.exportToExcel(cycleResponse, shifts);
        } catch (Exception ex) {
            log.error("Failed to generate roster Excel attachment for retry: {}", ex.getMessage());
        }

        byte[] imageBytes = null;
        try {
            imageBytes = RosterImageExporter.exportToImage(cycleResponse, shifts);
        } catch (Exception ex) {
            log.error("Failed to generate roster PNG attachment for retry: {}", ex.getMessage());
        }

        Map<Long, List<RosterAssignmentResponse>> assignmentsByEmp = cycleResponse.assignments() != null
                ? cycleResponse.assignments().stream().collect(Collectors.groupingBy(RosterAssignmentResponse::employeeId))
                : Map.of();

        List<EmailDeliveryLogResponse> retryResults = new ArrayList<>();

        for (RetryRecipient recipient : retryCtx.recipients()) {
            Employee emp = recipient.employee();
            List<RosterAssignmentResponse> myShifts = assignmentsByEmp.getOrDefault(emp.getId(), List.of());
            EmailDeliveryLog retried = sendToEmployee(cycle, emp, myShifts, shifts, excelBytes, imageBytes, recipient.mode(), null, false);
            retryResults.add(toResponse(retried));
        }

        return retryResults;
    }

    @Transactional(readOnly = true)
    public List<EmailDeliveryLogResponse> getEmailLogs(Long cycleId) {
        RosterCycle cycle = cycleRepository.findById(cycleId).orElse(null);
        if (cycle == null) {
            return List.of();
        }
        return emailLogRepository.findByCycleOrderBySentAtDesc(cycle)
                .stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    EmailDeliveryLog sendToEmployee(RosterCycle cycle, Employee emp,
                                    List<RosterAssignmentResponse> myShifts,
                                    List<Shift> shifts,
                                    byte[] excelBytes,
                                    byte[] imageBytes,
                                    GenerationMode mode) {
        return sendToEmployee(cycle, emp, myShifts, shifts, excelBytes, imageBytes, mode, null);
    }

    EmailDeliveryLog sendToEmployee(RosterCycle cycle, Employee emp,
                                    List<RosterAssignmentResponse> myShifts,
                                    List<Shift> shifts,
                                    byte[] excelBytes,
                                    byte[] imageBytes,
                                    GenerationMode mode,
                                    String adminMessage) {
        return sendToEmployee(cycle, emp, myShifts, shifts, excelBytes, imageBytes, mode, adminMessage, true);
    }

    private EmailType resolveEmailType(RosterCycle cycle, GenerationMode mode) {
        return (mode == GenerationMode.AUTOMATIC && (cycle.getStatus() == com.weeklyroster.entity.RosterStatus.TENTATIVE || cycle.getStatus() == com.weeklyroster.entity.RosterStatus.GENERATED))
                ? EmailType.TENTATIVE_ROSTER
                : ((cycle.getStatus() == com.weeklyroster.entity.RosterStatus.FINAL || cycle.getStatus() == com.weeklyroster.entity.RosterStatus.LOCKED)
                ? EmailType.FINAL_ROSTER
                : EmailType.WEEKLY_ROSTER_DISTRIBUTION);
    }

    private String safeFullName(Employee emp) {
        if (emp == null) return "Employee";
        String first = emp.getFirstName() != null ? emp.getFirstName().trim() : "";
        String last = emp.getLastName() != null ? emp.getLastName().trim() : "";
        String full = (first + " " + last).trim();
        return full.isEmpty() ? (emp.getEmployeeCode() != null ? emp.getEmployeeCode() : "Employee") : full;
    }

    EmailDeliveryLog sendToEmployee(RosterCycle cycle, Employee emp,
                                    List<RosterAssignmentResponse> myShifts,
                                    List<Shift> shifts,
                                    byte[] excelBytes,
                                    byte[] imageBytes,
                                    GenerationMode mode,
                                    String adminMessage,
                                    boolean checkSentCache) {

        EmailType targetEmailType = resolveEmailType(cycle, mode);
        String employeeFullName = safeFullName(emp);

        if (checkSentCache) {
            List<EmailDeliveryLog> sentForEmp = emailLogRepository.findByCycleAndEmployeeAndEmailTypeAndStatus(cycle, emp, targetEmailType, EmailDeliveryStatus.SENT);
            if (sentForEmp == null || sentForEmp.isEmpty()) {
                List<EmailDeliveryLog> allSent = emailLogRepository.findByCycleAndStatus(cycle, EmailDeliveryStatus.SENT);
                if (allSent != null) {
                    sentForEmp = allSent.stream()
                            .filter(l -> l.getEmployee() != null && l.getEmployee().getId().equals(emp.getId()))
                            .filter(l -> l.getEmailType() == targetEmailType || (targetEmailType == EmailType.FINAL_ROSTER && l.getEmailType() == EmailType.WEEKLY_ROSTER_DISTRIBUTION))
                            .toList();
                }
            }
            if (sentForEmp != null && !sentForEmp.isEmpty()) {
                log.info("[WRMS EMAIL] Employee {} <{}> already received {} email for cycle #{}. Skipping duplicate dispatch.",
                        emp.getEmployeeCode(), emp.getEmail(), targetEmailType, cycle.getId());
                return sentForEmp.get(0);
            }
        }

        String rawEmail = emp.getEmail() != null ? emp.getEmail().trim() : "";

        EmailDeliveryLog deliveryLog = new EmailDeliveryLog();
        deliveryLog.setCycle(cycle);
        deliveryLog.setEmployee(emp);
        deliveryLog.setRecipientEmail(rawEmail.isEmpty() ? "(missing)" : rawEmail);
        deliveryLog.setSentAt(LocalDateTime.now());
        deliveryLog.setMode(mode != null ? mode : GenerationMode.MANUAL);

        EmailType emailType = targetEmailType;
        deliveryLog.setEmailType(emailType);

        if (!isValidEmail(rawEmail)) {
            deliveryLog.setStatus(EmailDeliveryStatus.FAILED);
            deliveryLog.setErrorMessage("Missing or invalid recipient email address for employee " + emp.getEmployeeCode());
            log.warn("[WRMS EMAIL] Skipping email dispatch for employee {} ({}): invalid or missing email address '{}'",
                    emp.getEmployeeCode(), employeeFullName, rawEmail);
            return emailLogRepository.save(deliveryLog);
        }

        String subject;
        String emailBody;
        String personalSchedule = buildPersonalSchedule(cycle.getStartDate(), cycle.getEndDate(), myShifts, shifts);
        String dateRange = cycle.getStartDate().format(DISPLAY_DATE_FMT) + " to " + cycle.getEndDate().format(DISPLAY_DATE_FMT);

        if (emailType == EmailType.TENTATIVE_ROSTER) {
            subject = "TENTATIVE WRMS Weekly Roster — " + dateRange + " — SUBJECT TO CHANGE";
            emailBody = "=======================================================\n"
                    + "  🟠 TENTATIVE ROSTER — SUBJECT TO CHANGE\n"
                    + "=======================================================\n\n"
                    + "Dear " + employeeFullName + ",\n\n"
                    + "This is a tentative roster for the upcoming cycle (" + dateRange + ").\n"
                    + "Employees may review their assigned shifts and submit eligible change/leave requests before the review deadline.\n"
                    + "Review Deadline: Sunday 4:00 PM IST.\n"
                    + "The final roster will be issued after the review period.\n\n"
                    + "YOUR TENTATIVE SCHEDULE:\n"
                    + personalSchedule + "\n"
                    + "STATUS: TENTATIVE — SUBJECT TO CHANGE\n\n"
                    + "To submit shift preferences or leave requests, please visit the WRMS Employee Portal.\n\n"
                    + "Attached:\n"
                    + "  1. Tentative Weekly Roster (.xlsx)\n"
                    + "  2. Tentative Schedule Card (.png)\n\n"
                    + "Best regards,\n"
                    + "Weekly Roster Management System (WRMS)";
        } else if (emailType == EmailType.FINAL_ROSTER) {
            subject = "FINAL WRMS Weekly Roster — " + dateRange + " — LOCKED";
            emailBody = "=======================================================\n"
                    + "  🟢 FINAL ROSTER — LOCKED\n"
                    + "=======================================================\n\n"
                    + "Dear " + employeeFullName + ",\n\n"
                    + "This is the final roster for the upcoming week (" + dateRange + ").\n"
                    + "The roster has been finalized after the employee review period and approved changes.\n"
                    + "No further changes will be accepted through the normal employee request workflow.\n\n"
                    + "YOUR FINAL LOCKED SCHEDULE:\n"
                    + personalSchedule + "\n"
                    + "STATUS: FINAL — LOCKED\n"
                    + "Finalized At: Sunday 4:00 PM IST\n\n"
                    + "Attached:\n"
                    + "  1. Final Weekly Roster (.xlsx)\n"
                    + "  2. Final Schedule Card (.png)\n\n"
                    + "Best regards,\n"
                    + "Weekly Roster Management System (WRMS)";
        } else {
            subject = "WRMS Weekly Roster — " + dateRange;
            emailBody = "Dear " + employeeFullName + ",\n\n"
                    + "Here is your duty roster for the weekly cycle (" + dateRange + "):\n\n"
                    + personalSchedule + "\n"
                    + "Attached please find:\n"
                    + "  1. Complete Weekly Roster Spreadsheet (.xlsx)\n"
                    + "  2. Complete Weekly Roster Schedule Card (.png)\n\n"
                    + "Best regards,\n"
                    + "Weekly Roster Management System (WRMS)";
        }

        if (adminMessage != null && !adminMessage.trim().isEmpty()) {
            emailBody = "=======================================================\n"
                    + "  📢 MESSAGE FROM ADMINISTRATOR\n"
                    + "=======================================================\n"
                    + adminMessage.trim() + "\n\n"
                    + emailBody;
        }

        log.info("Preparing weekly roster email for {} <{}> (Subject: '{}')",
                employeeFullName, deliveryLog.getRecipientEmail(), subject);

        // Build HTML template
        String htmlBody = buildHtmlEmailTemplate(emailType, emp, dateRange, personalSchedule, adminMessage);

        // Build EmailMessage
        EmailMessage.Builder msgBuilder = EmailMessage.builder()
                .to(deliveryLog.getRecipientEmail(), employeeFullName)
                .from(mailUsername != null && !mailUsername.isBlank() ? mailUsername : "noreply@weeklyroster.local", "WRMS")
                .subject(subject)
                .textBody(emailBody)
                .htmlBody(htmlBody);

        String dateRangeStr = cycle.getStartDate().toString() + "_to_" + cycle.getEndDate().toString();
        if (excelBytes != null && excelBytes.length > 0) {
            msgBuilder.addAttachment(new EmailAttachment(
                    "WRMS_Roster_" + dateRangeStr + ".xlsx",
                    excelBytes,
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            ));
        }
        if (imageBytes != null && imageBytes.length > 0) {
            msgBuilder.addAttachment(new EmailAttachment(
                    "WRMS_Roster_" + dateRangeStr + ".png",
                    imageBytes,
                    "image/png"
            ));
        }

        EmailDeliveryResult result = emailService.sendEmail(msgBuilder.build());

        if (result.isSuccess()) {
            deliveryLog.setStatus(EmailDeliveryStatus.SENT);
            deliveryLog.setErrorMessage(null);
            triggerPushNotification(cycle, emp, emailType, dateRange);
        } else {
            deliveryLog.setStatus(EmailDeliveryStatus.FAILED);
            deliveryLog.setErrorMessage(result.getErrorMessage() != null ? result.getErrorMessage() : "Email delivery failed");
        }

        java.time.ZoneId istZone = java.time.ZoneId.of("Asia/Kolkata");
        java.time.ZonedDateTime nowIst = java.time.ZonedDateTime.now(istZone);
        java.time.ZonedDateTime nowUtc = nowIst.withZoneSameInstant(java.time.ZoneId.of("UTC"));
        String instanceInfo = java.lang.management.ManagementFactory.getRuntimeMXBean().getName();

        log.info("[WRMS EMAIL]\n" +
                 "  Time: {} IST (UTC: {})\n" +
                 "  Trigger: {}\n" +
                 "  Instance: {}\n" +
                 "  Cycle: {} -> {}\n" +
                 "  Recipient: {}\n" +
                 "  Email Type: {}\n" +
                 "  Status: {}",
                nowIst.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")),
                nowUtc.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")),
                mode == GenerationMode.AUTOMATIC ? "WeeklyRosterScheduler" : "AdminManual",
                instanceInfo,
                cycle.getStartDate(), cycle.getEndDate(),
                deliveryLog.getRecipientEmail(),
                emailType != null ? emailType.name() : "WEEKLY_ROSTER_DISTRIBUTION",
                deliveryLog.getStatus());

        return emailLogRepository.save(deliveryLog);
    }

    private void triggerPushNotification(RosterCycle cycle, Employee emp, EmailType emailType, String dateRange) {
        if (pushService == null || cycle == null || emp == null) return;
        try {
            boolean isFinal = (emailType == EmailType.FINAL_ROSTER);
            pushService.sendRosterNotification(cycle, emp, isFinal, dateRange);
        } catch (Exception ex) {
            log.warn("[WRMS PUSH] Failed to trigger push notification for employee {}: {}", emp.getEmployeeCode(), ex.getMessage());
        }
    }

    private String buildHtmlEmailTemplate(EmailType emailType, Employee emp, String dateRange, String personalSchedule) {
        return buildHtmlEmailTemplate(emailType, emp, dateRange, personalSchedule, null);
    }

    private String buildHtmlEmailTemplate(EmailType emailType, Employee emp, String dateRange, String personalSchedule, String adminMessage) {
        String badgeColor = "#2563eb";
        String badgeTitle = "WEEKLY DUTY ROSTER";
        String statusNote = "Please review your scheduled shifts below.";

        if (emailType == EmailType.TENTATIVE_ROSTER) {
            badgeColor = "#d97706";
            badgeTitle = "🟠 TENTATIVE ROSTER — SUBJECT TO CHANGE";
            statusNote = "This is a tentative schedule for employee review. Review deadline: <strong>Sunday 4:00 PM IST</strong>.";
        } else if (emailType == EmailType.FINAL_ROSTER) {
            badgeColor = "#16a34a";
            badgeTitle = "🟢 FINAL ROSTER — LOCKED";
            statusNote = "This is the final locked schedule. Approved changes have been applied.";
        }

        String scheduleHtml = personalSchedule.replace("\n", "<br/>");

        String adminNoticeHtml = "";
        if (adminMessage != null && !adminMessage.trim().isEmpty()) {
            String sanitized = escapeHtml(adminMessage.trim()).replace("\n", "<br/>");
            adminNoticeHtml = "<div style='background:#fffbeb;border-left:4px solid #f59e0b;padding:14px 18px;border-radius:6px;margin:18px 0;font-size:13px;line-height:1.5;color:#92400e;'>"
                    + "<strong style='display:block;margin-bottom:6px;color:#78350f;font-size:12px;letter-spacing:0.5px;text-transform:uppercase;'>📢 Message from Administrator:</strong>"
                    + "<strong style='font-size:14px;color:#1e293b;line-height:1.5;display:block;'>" + sanitized + "</strong>"
                    + "</div>";
        }

        return "<!DOCTYPE html><html><head><meta charset='UTF-8'><style>"
                + "body{font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif;margin:0;padding:20px;background-color:#f8fafc;color:#1e293b;}"
                + ".container{max-width:600px;margin:0 auto;background:#ffffff;border-radius:10px;overflow:hidden;border:1px solid #e2e8f0;box-shadow:0 4px 6px -1px rgba(0,0,0,0.05);}"
                + ".header{background:#0f172a;padding:24px 28px;text-align:center;color:#ffffff;}"
                + ".header h1{margin:0;font-size:20px;font-weight:700;letter-spacing:-0.5px;}"
                + ".header p{margin:6px 0 0 0;font-size:13px;color:#94a3b8;}"
                + ".badge-banner{background:" + badgeColor + ";color:#ffffff;padding:10px 20px;text-align:center;font-weight:700;font-size:13px;letter-spacing:0.5px;}"
                + ".content{padding:28px;}"
                + ".greeting{font-size:16px;font-weight:600;margin-bottom:14px;color:#0f172a;}"
                + ".notice-box{background:#f1f5f9;border-left:4px solid " + badgeColor + ";padding:12px 16px;border-radius:4px;margin-bottom:20px;font-size:13px;line-height:1.5;}"
                + ".schedule-card{background:#fafafa;border:1px solid #e5e7eb;border-radius:8px;padding:18px;margin:20px 0;font-family:monospace;font-size:13px;line-height:1.6;color:#334155;}"
                + ".attachments-box{background:#f8fafc;border:1px dashed #cbd5e1;border-radius:8px;padding:14px 18px;margin-top:20px;font-size:13px;color:#475569;}"
                + ".footer{background:#f8fafc;padding:20px 28px;border-top:1px solid #e2e8f0;text-align:center;font-size:12px;color:#64748b;}"
                + "</style></head><body>"
                + "<div class='container'>"
                + "<div class='header'><h1>Weekly Roster Management System</h1><p>Cycle: " + dateRange + "</p></div>"
                + "<div class='badge-banner'>" + badgeTitle + "</div>"
                + "<div class='content'>"
                + "<div class='greeting'>Dear " + escapeHtml(emp.getFirstName()) + " " + escapeHtml(emp.getLastName()) + ",</div>"
                + adminNoticeHtml
                + "<div class='notice-box'>" + statusNote + "</div>"
                + "<div class='schedule-card'><strong>YOUR SCHEDULE:</strong><br/><br/>" + scheduleHtml + "</div>"
                + "<div class='attachments-box'><strong>Attached Documents:</strong><br/>• Complete Weekly Roster Spreadsheet (.xlsx)<br/>• Weekly Roster Schedule Card (.png)</div>"
                + "</div>"
                + "<div class='footer'><p>This is an automated notification from Weekly Roster Management System (WRMS).</p></div>"
                + "</div></body></html>";
    }

    private String escapeHtml(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    /**
     * Admin-controlled transactional email test.
     */
    public Map<String, Object> sendTestEmail(String toEmail) {
        String from = (mailUsername != null && !mailUsername.isBlank()) ? mailUsername : "noreply@weeklyroster.local";
        String recipient = (toEmail != null && !toEmail.isBlank()) ? toEmail : from;
        String subject = "WRMS Transactional Email Test";
        String body = "WRMS Transactional Email configuration is working successfully via " + emailService.getActiveProviderName() + ".";
        String html = "<p><strong>WRMS Transactional Email</strong> configuration is working successfully via <code>" + emailService.getActiveProviderName() + "</code>.</p>";

        EmailMessage message = EmailMessage.builder()
                .to(recipient)
                .from(from, "WRMS")
                .subject(subject)
                .textBody(body)
                .htmlBody(html)
                .build();

        EmailDeliveryResult result = emailService.sendEmail(message);

        return Map.of(
                "status", result.isSuccess() ? "SUCCESS" : "FAILED",
                "provider", result.getProvider(),
                "sender", from,
                "recipient", recipient,
                "subject", subject,
                "messageId", result.getMessageId() != null ? result.getMessageId() : "N/A",
                "message", result.isSuccess() ? "Test email sent successfully via " + result.getProvider() : result.getErrorMessage(),
                "timestamp", LocalDateTime.now().toString()
        );
    }

    public String buildPersonalSchedule(LocalDate startDate, LocalDate endDate,
                                         List<RosterAssignmentResponse> myShifts,
                                         List<Shift> allShifts) {
        Map<ShiftType, Shift> shiftMap = allShifts != null ? allShifts.stream()
                .filter(s -> s.getShiftType() != null)
                .collect(Collectors.toMap(Shift::getShiftType, s -> s, (a, b) -> a)) : Map.of();

        Map<LocalDate, RosterAssignmentResponse> map = myShifts != null ? myShifts.stream()
                .filter(a -> a.rosterDate() != null)
                .collect(Collectors.toMap(RosterAssignmentResponse::rosterDate, a -> a, (a, b) -> a)) : Map.of();

        StringBuilder sb = new StringBuilder();
        DateTimeFormatter displayFmt = DateTimeFormatter.ofPattern("dd-MMM-yyyy");
        LocalDate curr = startDate;
        while (!curr.isAfter(endDate)) {
            String dayName = curr.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH);
            String dateStr = curr.format(displayFmt);
            RosterAssignmentResponse assign = map.get(curr);

            if (assign != null) {
                if (assign.onLeave()) {
                    sb.append(String.format("  • %s (%s): ON LEAVE%n", dayName, dateStr));
                } else if (assign.weeklyOff() || assign.shiftType() == ShiftType.OFF) {
                    sb.append(String.format("  • %s (%s): WEEKLY OFF%n", dayName, dateStr));
                } else if (assign.shiftType() != null) {
                    Shift s = shiftMap.get(assign.shiftType());
                    if (s != null && s.getStartTime() != null && s.getEndTime() != null) {
                        String timing = s.isEffectiveOvernight()
                                ? String.format("%s–%s next day", s.getStartTime().toString(), s.getEndTime().toString())
                                : String.format("%s–%s", s.getStartTime().toString(), s.getEndTime().toString());
                        sb.append(String.format("  • %s (%s): %s (%s)%n", dayName, dateStr, assign.shiftType().name(), timing));
                    } else {
                        sb.append(String.format("  • %s (%s): %s%n", dayName, dateStr, assign.shiftType().name()));
                    }
                } else {
                    sb.append(String.format("  • %s (%s): WEEKLY OFF%n", dayName, dateStr));
                }
            } else {
                sb.append(String.format("  • %s (%s): WEEKLY OFF%n", dayName, dateStr));
            }
            curr = curr.plusDays(1);
        }
        return sb.toString();
    }

    private RosterCycleResponse buildCycleResponse(RosterCycle cycle) {
        List<com.weeklyroster.entity.RosterAssignment> assignments = assignmentRepository.findByCycleOrderByRosterDateAscEmployeeIdAsc(cycle);
        List<RosterAssignmentResponse> assignmentResponses = assignments != null ? assignments.stream().map(a ->
                new RosterAssignmentResponse(
                        a.getId(),
                        a.getCycle() != null ? a.getCycle().getId() : null,
                        a.getRosterDate(),
                        a.getEmployee() != null ? a.getEmployee().getId() : null,
                        a.getEmployee() != null ? a.getEmployee().getEmployeeCode() : "EMP",
                        a.getEmployee() != null ? (a.getEmployee().getFirstName() + " " + a.getEmployee().getLastName()) : "Unknown",
                        a.getEmployee() != null ? a.getEmployee().getGender() : null,
                        a.getShift() != null ? a.getShift().getShiftType() : null,
                        a.isWeeklyOff(),
                        a.isOnLeave(),
                        a.isOverridden(),
                        a.getAssignmentReason()
                )
        ).collect(Collectors.toList()) : List.of();

        return new RosterCycleResponse(
                cycle.getId(),
                cycle.getStartDate(),
                cycle.getEndDate(),
                cycle.getGeneratedAt(),
                cycle.getGenerationMode(),
                cycle.getStatus() != null ? cycle.getStatus().name() : "GENERATED",
                assignmentResponses,
                null
        );
    }

    private EmailDeliveryLogResponse toResponse(EmailDeliveryLog log) {
        return new EmailDeliveryLogResponse(
                log.getId(),
                log.getCycle() != null ? log.getCycle().getId() : null,
                log.getEmployee() != null ? log.getEmployee().getId() : null,
                log.getEmployee() != null ? log.getEmployee().getEmployeeCode() : "EMP",
                log.getEmployee() != null ? (log.getEmployee().getFirstName() + " " + log.getEmployee().getLastName()) : "Unknown",
                log.getRecipientEmail(),
                log.getSentAt() != null ? log.getSentAt().toString() : null,
                log.getStatus(),
                log.getErrorMessage(),
                log.getMode(),
                log.getEmailType()
        );
    }
}
