package com.weeklyroster.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.weeklyroster.entity.Role;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {
    private static final ObjectMapper SECURITY_JSON = new ObjectMapper();
    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final ApiKeyAuthenticationFilter apiKeyAuthenticationFilter;
    private final CorrelationIdFilter correlationIdFilter;
    private final RateLimitFilter rateLimitFilter;
    private final CustomUserDetailsService userDetailsService;

    @Value("${app.cors.allowed-origins:}")
    private String allowedOrigins;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter,
                          ApiKeyAuthenticationFilter apiKeyAuthenticationFilter,
                          CorrelationIdFilter correlationIdFilter,
                          RateLimitFilter rateLimitFilter,
                          CustomUserDetailsService userDetailsService) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.apiKeyAuthenticationFilter = apiKeyAuthenticationFilter;
        this.correlationIdFilter = correlationIdFilter;
        this.rateLimitFilter = rateLimitFilter;
        this.userDetailsService = userDetailsService;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http.cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/", "/index.html", "/styles.css", "/app.js", "/enterprise-app.js", "/js/**", "/fonts/**", "/firebase-messaging-sw.js", "/favicon.ico", "/error").permitAll()
                        .requestMatchers("/api/auth/login", "/api/auth/login/**", "/api/auth/admin/recovery/**", "/api/public/**", "/api/visitor-stats", "/api/visitor-stats/**", "/swagger-ui/**", "/swagger-ui.html", "/v3/api-docs/**").permitAll()
                        .requestMatchers("/api/external/v1/ping").hasAnyAuthority("ROLE_EXTERNAL_CLIENT", Role.ROLE_ADMIN.name())
                        .requestMatchers("/api/external/v1/**").hasAnyAuthority("ROLE_EXTERNAL_CLIENT", Role.ROLE_ADMIN.name())
                        .requestMatchers("/api/admin/external-clients", "/api/admin/external-clients/**").hasAuthority(Role.ROLE_ADMIN.name())
                        .requestMatchers("/api/auth/me", "/api/auth/change-password", "/api/auth/logout").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers(HttpMethod.POST, "/api/leaves").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers(HttpMethod.POST, "/api/leaves/*/modification", "/api/leaves/*/cancellation").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers("/api/leaves/my/*", "/api/leaves/my/**").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers("/api/rosters/employee/*", "/api/rosters/employee/**").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers("/api/rosters/my-duty/today", "/api/rosters/effective-duty").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers("/api/notifications", "/api/notifications/**").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers("/api/activities", "/api/activities/**").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers("/api/profile-change-requests", "/api/profile-change-requests/**").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers("/api/employees/me", "/api/employees/me/**").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers(HttpMethod.GET, "/api/preferences", "/api/preferences/**").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers(HttpMethod.POST, "/api/preferences", "/api/preferences/**").hasAuthority(Role.ROLE_ADMIN.name())
                        .requestMatchers(HttpMethod.PUT, "/api/preferences", "/api/preferences/**").hasAuthority(Role.ROLE_ADMIN.name())
                        .requestMatchers(HttpMethod.DELETE, "/api/preferences", "/api/preferences/**").hasAuthority(Role.ROLE_ADMIN.name())
                        .requestMatchers("/api/handovers", "/api/handovers/**").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers("/api/roster-review/admin", "/api/roster-review/admin/**").hasAuthority(Role.ROLE_ADMIN.name())
                        .requestMatchers("/api/roster-review", "/api/roster-review/**").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers("/api/workload/me").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers(HttpMethod.GET, "/api/shifts", "/api/holidays", "/api/holidays/upcoming", "/api/holidays/*", "/api/employees", "/api/employees/*", "/api/employees/**", "/api/rosters/cycle/*/export/*", "/api/dashboard/day-view", "/api/dashboard/employee-view").hasAnyAuthority(Role.ROLE_ADMIN.name(), Role.ROLE_EMPLOYEE.name())
                        .requestMatchers("/api/**").hasAuthority(Role.ROLE_ADMIN.name())
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) -> {
                            response.setContentType("application/json;charset=UTF-8");
                            response.setStatus(jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED);
                            if (request.getRequestURI().startsWith("/api/external/")) {
                                String reqId = (String) request.getAttribute(CorrelationIdFilter.ATTRIBUTE_REQUEST_ID);
                                if (reqId == null) reqId = request.getHeader(CorrelationIdFilter.HEADER_REQUEST_ID);
                                if (reqId == null) reqId = "n/a";
                                Map<String, Object> errorObj = new LinkedHashMap<>();
                                errorObj.put("code", "UNAUTHORIZED");
                                errorObj.put("message", "Authentication required. Provide a valid API key via 'X-API-Key' header or 'Authorization: Bearer <key>'.");
                                errorObj.put("details", "Authentication required");
                                Map<String, Object> meta = new LinkedHashMap<>();
                                meta.put("timestamp", java.time.LocalDateTime.now().toString());
                                meta.put("requestId", reqId);
                                meta.put("version", "v1");
                                Map<String, Object> body = new LinkedHashMap<>();
                                body.put("success", false);
                                body.put("data", null);
                                body.put("error", errorObj);
                                body.put("meta", meta);
                                response.getWriter().write(SECURITY_JSON.writeValueAsString(body));
                            } else {
                                Map<String, Object> body = new LinkedHashMap<>();
                                body.put("timestamp", java.time.LocalDateTime.now().toString());
                                body.put("status", 401);
                                body.put("error", "Unauthorized");
                                body.put("message", "Authentication required to access this resource");
                                body.put("path", request.getRequestURI());
                                response.getWriter().write(SECURITY_JSON.writeValueAsString(body));
                            }
                            response.getWriter().flush();
                        })
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            response.setContentType("application/json;charset=UTF-8");
                            response.setStatus(jakarta.servlet.http.HttpServletResponse.SC_FORBIDDEN);
                            if (request.getRequestURI().startsWith("/api/external/")) {
                                String reqId = (String) request.getAttribute(CorrelationIdFilter.ATTRIBUTE_REQUEST_ID);
                                if (reqId == null) reqId = request.getHeader(CorrelationIdFilter.HEADER_REQUEST_ID);
                                if (reqId == null) reqId = "n/a";
                                Map<String, Object> errorObj = new LinkedHashMap<>();
                                errorObj.put("code", "FORBIDDEN");
                                errorObj.put("message", "Access denied: Client lacks the required scope or permission for this operation");
                                errorObj.put("details", "Access denied");
                                Map<String, Object> meta = new LinkedHashMap<>();
                                meta.put("timestamp", java.time.LocalDateTime.now().toString());
                                meta.put("requestId", reqId);
                                meta.put("version", "v1");
                                Map<String, Object> body = new LinkedHashMap<>();
                                body.put("success", false);
                                body.put("data", null);
                                body.put("error", errorObj);
                                body.put("meta", meta);
                                response.getWriter().write(SECURITY_JSON.writeValueAsString(body));
                            } else {
                                Map<String, Object> body = new LinkedHashMap<>();
                                body.put("timestamp", java.time.LocalDateTime.now().toString());
                                body.put("status", 403);
                                body.put("error", "Forbidden");
                                body.put("message", "Access denied: Insufficient permissions for this resource");
                                body.put("path", request.getRequestURI());
                                response.getWriter().write(SECURITY_JSON.writeValueAsString(body));
                            }
                            response.getWriter().flush();
                        }))
                .authenticationProvider(authenticationProvider())
                .addFilterBefore(correlationIdFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(rateLimitFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(apiKeyAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    public org.springframework.web.cors.CorsConfigurationSource corsConfigurationSource() {
        org.springframework.web.cors.CorsConfiguration configuration = new org.springframework.web.cors.CorsConfiguration();
        List<String> explicitOrigins = (allowedOrigins == null || allowedOrigins.isBlank())
                ? List.of()
                : Arrays.stream(allowedOrigins.split(",")).map(String::trim).filter(s -> !s.isBlank()).toList();
        if (!explicitOrigins.isEmpty() && !explicitOrigins.contains("*")) {
            configuration.setAllowedOrigins(explicitOrigins);
            configuration.setAllowCredentials(true);
        } else {
            configuration.setAllowedOriginPatterns(List.of("*"));
            configuration.setAllowCredentials(false);
        }
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS", "PATCH"));
        configuration.setAllowedHeaders(List.of("*"));
        org.springframework.web.cors.UrlBasedCorsConfigurationSource source = new org.springframework.web.cors.UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    @Bean
    public AuthenticationProvider authenticationProvider() {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider();
        provider.setUserDetailsService(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder());
        return provider;
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration configuration) throws Exception {
        return configuration.getAuthenticationManager();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
