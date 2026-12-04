package com.example.Ai_Expense_Tracker.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.util.Arrays;
import java.util.Date;

@Slf4j
@Service
public class JwtService {

    private static final int MIN_SECRET_BYTES = 32;

    private final Key key;
    private final long expirationMs;

    @Autowired
    public JwtService(
            @Value("${jwt.secret:${JWT_SECRET:}}") String secret,
            @Value("${jwt.expiration-ms:86400000}") long expirationMs,
            Environment environment) {
        this.expirationMs = expirationMs > 0 ? expirationMs : 86400000L;
        boolean isProd = environment != null
                && Arrays.stream(environment.getActiveProfiles()).anyMatch("prod"::equalsIgnoreCase);

        if (secret != null && !secret.isBlank()) {
            byte[] keyBytes = secret.trim().getBytes(StandardCharsets.UTF_8);
            if (keyBytes.length < MIN_SECRET_BYTES) {
                throw new IllegalStateException(
                        "JWT secret must be at least " + MIN_SECRET_BYTES + " bytes.");
            }
            this.key = Keys.hmacShaKeyFor(keyBytes);
        } else if (isProd) {
            throw new IllegalStateException(
                    "JWT_SECRET environment variable / jwt.secret property is required in production.");
        } else {
            log.warn("JWT_SECRET / jwt.secret is not configured; generating an ephemeral signing key for non-production runtime.");
            this.key = Keys.secretKeyFor(SignatureAlgorithm.HS256);
        }
    }

    JwtService(String secret, long expirationMs) {
        this(secret, expirationMs, null);
    }

    public String generateToken(String username) {

        return Jwts.builder()
                .setSubject(username)
                .setIssuedAt(new Date())
                .setExpiration(
                        new Date(System.currentTimeMillis() + expirationMs)
                )
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }

    public String extractUsername(String token) {

        Claims claims = Jwts.parserBuilder()
                .setSigningKey(key)
                .build()
                .parseClaimsJws(token)
                .getBody();

        return claims.getSubject();
    }
}
