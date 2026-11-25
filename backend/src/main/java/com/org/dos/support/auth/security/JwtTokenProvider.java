package com.org.dos.support.auth.security;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import io.jsonwebtoken.*;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.security.Key;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;

/**
 * JJWT-based {@link TokenProvider} supporting HS256 signing, {@code kid}-based key rotation
 * via {@code dos.auth.jwt-secrets}, and strict 256-bit / non-default production secret validation.
 * Traceability: FR-39, FR-40, NFR-17, SEC-01, §3.2
 */
@Component
public class JwtTokenProvider implements TokenProvider {

    public static final String KNOWN_DEV_SECRET =
            "c2VjdXJlX2p3dF9zZWNyZXRfa2V5X2Zvcl9kb3Nfc3VwcG9ydF9idWdfcmFpc2luZ19hcHBsaWNhdGlvbl8yMDI2IQ==";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final String activeKid;
    private final SecretKey activeSigningKey;
    private final Map<String, SecretKey> verificationKeys;
    private final long accessTokenExpirationMs;

    public JwtTokenProvider(String jwtSecret, long accessTokenExpirationMs) {
        this(jwtSecret, "", accessTokenExpirationMs, null);
    }

    public JwtTokenProvider(String jwtSecret, long accessTokenExpirationMs, Environment environment) {
        this(jwtSecret, "", accessTokenExpirationMs, environment);
    }

    @Autowired
    public JwtTokenProvider(
            @Value("${dos.auth.jwt-secret:}") String jwtSecret,
            @Value("${dos.auth.jwt-secrets:}") String jwtSecrets,
            @Value("${dos.auth.access-token-expiration-ms:900000}") long accessTokenExpirationMs,
            Environment environment) {
        this.accessTokenExpirationMs = accessTokenExpirationMs;
        boolean isProd = environment != null && List.of(environment.getActiveProfiles()).contains("prod");

        Map<String, SecretKey> parsed = new LinkedHashMap<>();
        if (jwtSecrets != null && !jwtSecrets.isBlank()) {
            String[] entries = jwtSecrets.split(",");
            int idx = 1;
            for (String rawEntry : entries) {
                String trimmed = rawEntry.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String kid;
                String secretVal;
                int colon = trimmed.indexOf(':');
                if (colon > 0 && colon < trimmed.length() - 1) {
                    kid = trimmed.substring(0, colon).trim();
                    secretVal = trimmed.substring(colon + 1).trim();
                } else {
                    kid = "k" + idx;
                    secretVal = trimmed;
                }
                parsed.put(kid, validateAndDecodeKey(secretVal, isProd));
                idx++;
            }
        }

        if (parsed.isEmpty()) {
            parsed.put("v1", validateAndDecodeKey(jwtSecret, isProd));
        }

        Map.Entry<String, SecretKey> first = parsed.entrySet().iterator().next();
        this.activeKid = first.getKey();
        this.activeSigningKey = first.getValue();
        this.verificationKeys = Collections.unmodifiableMap(parsed);
    }

    private SecretKey validateAndDecodeKey(String jwtSecret, boolean isProd) {
        if (jwtSecret == null || jwtSecret.isBlank()) {
            throw new IllegalStateException(
                    "JWT signing secret is missing. Configure JWT_SECRET / dos.auth.jwt-secret (or dos.auth.jwt-secrets).");
        }
        if (isProd && KNOWN_DEV_SECRET.equals(jwtSecret.trim())) {
            throw new IllegalStateException(
                    "Production profile cannot use the default development/sample key for JWT signing.");
        }
        byte[] keyBytes;
        try {
            keyBytes = Decoders.BASE64.decode(jwtSecret.trim());
        } catch (IllegalArgumentException e) {
            keyBytes = jwtSecret.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        if (keyBytes.length < 32) {
            throw new IllegalStateException(
                    "JWT signing secret must be at least 256 bits (32 bytes); provided " + (keyBytes.length * 8) + " bits.");
        }
        return Keys.hmacShaKeyFor(keyBytes);
    }

    @Override
    public String generateAccessToken(User user) {
        long nowMs = System.currentTimeMillis();
        if (user.getTokenRevokedBefore() != null) {
            long minIatMs = (user.getTokenRevokedBefore().getEpochSecond() + 1) * 1000L;
            if (nowMs < minIatMs) {
                nowMs = minIatMs;
            }
        }
        Date now = new Date(nowMs);
        Date expiryDate = new Date(System.currentTimeMillis() + accessTokenExpirationMs);
        String jti = UUID.randomUUID().toString();

        List<String> roleNames = user.getRoles().stream()
                .map(Role::name)
                .toList();

        return Jwts.builder()
                .header()
                .keyId(activeKid)
                .and()
                .id(jti)
                .subject(user.getUsername())
                .claim("userId", user.getId())
                .claim("employeeId", user.getEmployeeId())
                .claim("fullName", user.getFullName())
                .claim("email", user.getEmail())
                .claim("department", user.getDepartment())
                .claim("roles", roleNames)
                .issuedAt(now)
                .expiration(expiryDate)
                .signWith(activeSigningKey)
                .compact();
    }

    @Override
    public String generateRefreshToken() {
        byte[] randomBytes = new byte[48];
        SECURE_RANDOM.nextBytes(randomBytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
    }

    @Override
    public boolean validateToken(String token) {
        try {
            parseRawClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException ex) {
            return false;
        }
    }

    @Override
    public String getUsernameFromToken(String token) {
        return parseClaims(token).subject();
    }

    @Override
    public Long getUserIdFromToken(String token) {
        return parseClaims(token).userId();
    }

    @Override
    public String getTokenId(String token) {
        return parseClaims(token).jti();
    }

    @Override
    public long getRemainingValidityMs(String token) {
        Instant expiration = parseClaims(token).expiresAt();
        return expiration != null ? Math.max(0, expiration.toEpochMilli() - System.currentTimeMillis()) : 0L;
    }

    @Override
    public Instant getIssuedAt(String token) {
        return parseClaims(token).issuedAt();
    }

    @Override
    public long getAccessTokenExpirationMs() {
        return accessTokenExpirationMs;
    }

    @Override
    public TokenClaims parseClaims(String token) {
        Claims claims = parseRawClaims(token);
        Number userIdNum = claims.get("userId", Number.class);
        Long userId = userIdNum != null ? userIdNum.longValue() : null;
        Date iat = claims.getIssuedAt();
        Date exp = claims.getExpiration();
        @SuppressWarnings("unchecked")
        List<String> roles = claims.get("roles", List.class);

        return new TokenClaims(
                claims.getSubject(),
                userId,
                claims.getId(),
                iat != null ? iat.toInstant() : null,
                exp != null ? exp.toInstant() : null,
                claims.get("employeeId", String.class),
                claims.get("fullName", String.class),
                claims.get("email", String.class),
                claims.get("department", String.class),
                roles != null ? List.copyOf(roles) : List.of()
        );
    }

    private Claims parseRawClaims(String token) {
        JwtParser parser = Jwts.parser()
                .keyLocator(new Locator<>() {
                    @Override
                    public Key locate(Header header) {
                        if (header instanceof JwsHeader jwsHeader) {
                            String kid = jwsHeader.getKeyId();
                            if (kid != null && !kid.isBlank()) {
                                return verificationKeys.get(kid);
                            }
                        }
                        return activeSigningKey;
                    }
                })
                .build();

        try {
            return parser.parseSignedClaims(token).getPayload();
        } catch (io.jsonwebtoken.security.SignatureException ex) {
            // Fallback for tokens without kid signed by a previously rotated key
            for (SecretKey key : verificationKeys.values()) {
                if (key == activeSigningKey) {
                    continue;
                }
                try {
                    return Jwts.parser()
                            .verifyWith(key)
                            .build()
                            .parseSignedClaims(token)
                            .getPayload();
                } catch (io.jsonwebtoken.security.SignatureException ignored) {
                    // try next key
                }
            }
            throw ex;
        }
    }
}
