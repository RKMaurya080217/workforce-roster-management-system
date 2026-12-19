package com.weeklyroster.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.weeklyroster.dto.external.v1.ExternalApiResponse;
import com.weeklyroster.entity.ApiClient;
import com.weeklyroster.service.ApiKeyService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class RateLimitFilter extends OncePerRequestFilter {

    public static final int DEFAULT_LIMIT_PER_MINUTE = 60;
    private final ConcurrentHashMap<String, RequestCounter> clientCounters = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper;
    private final ApiKeyService apiKeyService;

    @Value("${wrms.external-api.rate-limit.default-per-minute:60}")
    private int externalRateLimitPerMinute = DEFAULT_LIMIT_PER_MINUTE;

    @Value("${app.security.auth-rate-limit-per-minute:120}")
    private int authRateLimitPerMinute = 120;

    @Value("${app.security.recovery-rate-limit-per-minute:25}")
    private int recoveryRateLimitPerMinute = 25;

    @Value("${app.security.trust-forwarded-for:false}")
    private boolean trustForwardedFor = false;

    public RateLimitFilter() {
        this(null);
    }

    @Autowired
    public RateLimitFilter(@Autowired(required = false) ApiKeyService apiKeyService) {
        this.apiKeyService = apiKeyService;
        this.objectMapper = new ObjectMapper();
        this.objectMapper.registerModule(new JavaTimeModule());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String uri = request.getRequestURI();

        boolean isExternal = uri.startsWith("/api/external/");
        boolean isRecovery = uri.startsWith("/api/auth/admin/recovery/");
        boolean isLogin = uri.startsWith("/api/auth/login");

        if (!isExternal && !isRecovery && !isLogin) {
            filterChain.doFilter(request, response);
            return;
        }

        int limit;
        String clientIdentifier;
        if (isExternal) {
            Optional<ApiClient> activeClient = resolveAuthenticatedExternalClient(request);
            if (activeClient.isPresent()) {
                ApiClient client = activeClient.get();
                limit = (client.getRateLimitPerMinute() != null && client.getRateLimitPerMinute() > 0)
                        ? client.getRateLimitPerMinute()
                        : Math.max(1, externalRateLimitPerMinute);
                clientIdentifier = "client:" + client.getId() + ":" + client.getApiKeyHash();
            } else {
                limit = Math.max(1, externalRateLimitPerMinute);
                clientIdentifier = "ip:" + resolveClientIp(request);
            }
        } else {
            limit = isRecovery ? Math.max(1, recoveryRateLimitPerMinute) : Math.max(1, authRateLimitPerMinute);
            clientIdentifier = (isRecovery ? "rec:" : "auth:") + resolveClientIp(request);
        }
        long currentMinute = System.currentTimeMillis() / 60000;

        RequestCounter counter = clientCounters.compute(clientIdentifier, (k, existing) -> {
            if (existing == null || existing.minute.get() != currentMinute) {
                return new RequestCounter(currentMinute, 1);
            }
            existing.count.incrementAndGet();
            return existing;
        });

        int currentCount = counter.count.get();

        response.setHeader("X-RateLimit-Limit", String.valueOf(limit));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(Math.max(0, limit - currentCount)));

        if (currentCount > limit) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setHeader("Retry-After", "60");

            if (isExternal) {
                String requestId = (String) request.getAttribute(CorrelationIdFilter.ATTRIBUTE_REQUEST_ID);
                if (requestId == null) requestId = request.getHeader(CorrelationIdFilter.HEADER_REQUEST_ID);
                if (requestId == null) requestId = "n/a";

                ExternalApiResponse<Void> errorResponse = ExternalApiResponse.error(
                        "RATE_LIMIT_EXCEEDED",
                        "Rate limit exceeded. Maximum " + limit + " requests per minute allowed.",
                        "Please wait 60 seconds before sending additional requests.",
                        requestId
                );

                response.getWriter().write(objectMapper.writeValueAsString(errorResponse));
            } else {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("timestamp", java.time.LocalDateTime.now().toString());
                err.put("status", 429);
                err.put("error", "Too Many Requests");
                err.put("message", "Too many authentication or recovery requests. Please wait 60 seconds before trying again.");
                err.put("path", uri);
                response.getWriter().write(objectMapper.writeValueAsString(err));
            }
            response.getWriter().flush();
            return;
        }

        // Periodic cleanup of stale counters if size grows
        if (clientCounters.size() > 5000) {
            clientCounters.entrySet().removeIf(entry -> entry.getValue().minute.get() < currentMinute - 5);
        }

        filterChain.doFilter(request, response);
    }

    private Optional<ApiClient> resolveAuthenticatedExternalClient(HttpServletRequest request) {
        if (apiKeyService == null) {
            return Optional.empty();
        }
        String rawApiKey = extractExternalApiKey(request);
        if (rawApiKey == null || rawApiKey.isBlank()) {
            return Optional.empty();
        }
        return apiKeyService.findActiveClientReadOnly(rawApiKey);
    }

    private String extractExternalApiKey(HttpServletRequest request) {
        String apiKey = request.getHeader("X-API-Key");
        if (apiKey != null && !apiKey.isBlank()) {
            return apiKey.trim();
        }
        String authHeader = request.getHeader("Authorization");
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            String candidate = authHeader.substring(7).trim();
            if (!looksLikeJwt(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private boolean looksLikeJwt(String token) {
        if (token == null || token.isBlank() || token.startsWith("wrms_")) {
            return false;
        }
        int dots = 0;
        for (int i = 0; i < token.length(); i++) {
            if (token.charAt(i) == '.') {
                dots++;
            }
        }
        return dots == 2;
    }

    private String resolveClientIp(HttpServletRequest request) {
        if (trustForwardedFor) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String[] parts = forwarded.split(",");
                for (int i = parts.length - 1; i >= 0; i--) {
                    String candidate = parts[i].trim();
                    if (!candidate.isEmpty()) {
                        return candidate;
                    }
                }
            }
        }
        return request.getRemoteAddr();
    }

    private static class RequestCounter {
        final AtomicLong minute;
        final AtomicInteger count;

        RequestCounter(long minute, int initialCount) {
            this.minute = new AtomicLong(minute);
            this.count = new AtomicInteger(initialCount);
        }
    }
}
