package com.weeklyroster.security;

import java.nio.charset.StandardCharsets;
import java.util.Date;

import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

@Service
public class JwtService {
    private static final String DEFAULT_PLACEHOLDER_PREFIX = "change-this-secret-in-production";
    private static final int MIN_PROD_SECRET_BYTES = 32;

    private final String secret;
    private final long expirationMs;

    public JwtService(String secret, long expirationMs) {
        this(secret, expirationMs, null);
    }

    @Autowired
    public JwtService(@Value("${app.jwt.secret}") String secret,
                      @Value("${app.jwt.expiration-ms}") long expirationMs,
                      Environment environment) {
        validateSecretForProfile(secret, environment);
        this.secret = secret;
        this.expirationMs = expirationMs;
    }

    private void validateSecretForProfile(String candidateSecret, Environment environment) {
        boolean isProd = environment != null && environment.acceptsProfiles(Profiles.of("prod", "production"));
        if (!isProd) {
            return;
        }
        if (candidateSecret == null || candidateSecret.isBlank()) {
            throw new IllegalStateException("Production startup aborted: JWT_SECRET environment variable must be set and non-blank.");
        }
        String trimmed = candidateSecret.trim();
        if (trimmed.startsWith(DEFAULT_PLACEHOLDER_PREFIX)) {
            throw new IllegalStateException("Production startup aborted: JWT_SECRET must not use the default placeholder secret.");
        }
        if (trimmed.getBytes(StandardCharsets.UTF_8).length < MIN_PROD_SECRET_BYTES) {
            throw new IllegalStateException("Production startup aborted: JWT_SECRET must be at least " + MIN_PROD_SECRET_BYTES + " bytes long.");
        }
    }

    public String generateToken(UserPrincipal principal) {
        Date now = new Date();
        return Jwts.builder()
                .subject(principal.getUsername())
                .claim("role", principal.user().getRole().name())
                .issuedAt(now)
                .expiration(new Date(now.getTime() + expirationMs))
                .signWith(signingKey())
                .compact();
    }

    public String extractUsername(String token) {
        return claims(token).getSubject();
    }

    public boolean isValid(String token, UserDetails userDetails) {
        return userDetails.isEnabled()
                && userDetails.isAccountNonLocked()
                && userDetails.getUsername().equals(extractUsername(token))
                && claims(token).getExpiration().after(new Date());
    }

    private Claims claims(String token) {
        return Jwts.parser().verifyWith(signingKey()).build().parseSignedClaims(token).getPayload();
    }

    private SecretKey signingKey() {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }
}
