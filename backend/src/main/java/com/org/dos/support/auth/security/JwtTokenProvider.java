package com.org.dos.support.auth.security;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import io.jsonwebtoken.*;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Standard JJWT implementation of TokenProvider.
 * Issues signed access tokens carrying user metadata and single-use refresh token hashes.
 * Traceability: FR-39, FR-40, FR-42, NFR-17
 */
@Component
public class JwtTokenProvider implements TokenProvider {

    private static final Logger log = LoggerFactory.getLogger(JwtTokenProvider.class);

    private final SecretKey key;
    private final long accessTokenValidityMs;
    private final JwtParser jwtParser;

    public JwtTokenProvider(
            @Value("${dos.auth.jwt-secret}") String secretKey,
            @Value("${dos.auth.access-token-expiration-ms:900000}") long accessTokenValidityMs) {
        byte[] keyBytes = Decoders.BASE64.decode(secretKey);
        this.key = Keys.hmacShaKeyFor(keyBytes);
        this.accessTokenValidityMs = accessTokenValidityMs;
        this.jwtParser = Jwts.parser().verifyWith(this.key).build();
    }

    @Override
    public String generateAccessToken(User user) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + accessTokenValidityMs);
        String jti = UUID.randomUUID().toString();

        List<String> roleNames = user.getRoles().stream()
                .map(Role::name)
                .collect(Collectors.toList());

        return Jwts.builder()
                .subject(user.getUsername())
                .id(jti)
                .claim("userId", user.getId())
                .claim("employeeId", user.getEmployeeId())
                .claim("fullName", user.getFullName())
                .claim("email", user.getEmail())
                .claim("department", user.getDepartment())
                .claim("roles", roleNames)
                .issuedAt(now)
                .expiration(expiryDate)
                .signWith(key, Jwts.SIG.HS256)
                .compact();
    }

    @Override
    public String generateRefreshToken() {
        return UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
    }

    @Override
    public boolean validateToken(String token) {
        try {
            jwtParser.parseSignedClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("Invalid JWT token: {}", e.getMessage());
            return false;
        }
    }

    @Override
    public String getUsernameFromToken(String token) {
        return parseClaims(token).getSubject();
    }

    @Override
    public Long getUserIdFromToken(String token) {
        Number userId = parseClaims(token).get("userId", Number.class);
        return userId != null ? userId.longValue() : null;
    }

    @Override
    public String getTokenId(String token) {
        return parseClaims(token).getId();
    }

    @Override
    public long getRemainingValidityMs(String token) {
        Date expiration = parseClaims(token).getExpiration();
        long diff = expiration.getTime() - System.currentTimeMillis();
        return Math.max(0, diff);
    }

    @Override
    public Claims parseClaims(String token) {
        return jwtParser.parseSignedClaims(token).getPayload();
    }
}
