package com.weeklyroster.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Validates notification subsystem configuration once on application startup
 * and logs clear, non-fatal diagnostics for both built-in In-App/SSE delivery
 * and optional external Firebase Cloud Messaging (FCM) Web Push.
 */
@Component
public class NotificationStartupDiagnosticLogger implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(NotificationStartupDiagnosticLogger.class);

    private final FirebaseConfig firebaseConfig;

    public NotificationStartupDiagnosticLogger(FirebaseConfig firebaseConfig) {
        this.firebaseConfig = firebaseConfig;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.info("[WRMS NOTIFICATIONS] Built-in In-App + Real-Time SSE stream (/api/notifications/stream): ACTIVE");
        boolean enabled = firebaseConfig.isEnabled();
        boolean webConfigured = firebaseConfig.isWebConfigured();
        boolean serverConfigured = firebaseConfig.isServerConfigured();

        if (!enabled) {
            log.info("[WRMS NOTIFICATIONS] External FCM Push is disabled via configuration; running in In-App + Browser Notification mode.");
        } else if (webConfigured && serverConfigured) {
            log.info("[WRMS NOTIFICATIONS] External FCM Push (Web + HTTP v1 Server): CONFIGURED (projectId={})",
                    firebaseConfig.getProjectId());
        } else if (webConfigured || serverConfigured) {
            log.warn("[WRMS NOTIFICATIONS] External FCM Push partially configured (webConfigured={}, serverConfigured={}). Set missing environment variables or rely on built-in In-App SSE + Browser Notifications.",
                    webConfigured, serverConfigured);
        } else {
            log.info("[WRMS NOTIFICATIONS] Optional external FCM credentials are not set; built-in In-App SSE + Browser Notifications remain fully operational.");
        }
    }
}
