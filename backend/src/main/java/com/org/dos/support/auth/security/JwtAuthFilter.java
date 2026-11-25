package com.org.dos.support.auth.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.common.error.ErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;

/**
 * Stateless JWT authentication filter enforcing signature, JTI denylist,
 * per-user {@code tokenRevokedBefore} watermark, and live account {@code active}/{@code locked} checks.
 * Traceability: FR-39, NFR-17, §3.2
 */
@Component
public class JwtAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthFilter.class);

    private final TokenProvider tokenProvider;
    private final TokenDenylistService denylistService;
    private final UserDetailsService userDetailsService;
    private final ObjectMapper objectMapper;

    public JwtAuthFilter(TokenProvider tokenProvider,
                         TokenDenylistService denylistService,
                         UserDetailsService userDetailsService,
                         ObjectMapper objectMapper) {
        this.tokenProvider = tokenProvider;
        this.denylistService = denylistService;
        this.userDetailsService = userDetailsService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        try {
            String jwt = extractJwtFromRequest(request);
            if (StringUtils.hasText(jwt) && tokenProvider.validateToken(jwt)) {
                TokenClaims claims = tokenProvider.parseClaims(jwt);
                String jti = claims.jti();
                Long userId = claims.userId();
                Instant issuedAt = claims.issuedAt();

                if (jti != null && denylistService.isRevoked(jti)) {
                    log.debug("Rejected revoked JWT token jti={}", jti);
                    writeUnauthorized(response, ErrorCode.TOKEN_REVOKED, "Token has been revoked", request);
                    return;
                }

                if (userId != null && issuedAt != null && denylistService.isUserTokenRevoked(userId, issuedAt)) {
                    log.debug("Rejected token invalidated by denylist watermark for userId={}", userId);
                    writeUnauthorized(response, ErrorCode.TOKEN_REVOKED, "Session has been revoked", request);
                    return;
                }

                String username = claims.subject();
                UserDetails userDetails = userDetailsService.loadUserByUsername(username);

                if (!userDetails.isEnabled() || !userDetails.isAccountNonLocked()) {
                    log.warn("Rejected JWT for disabled or locked account username={}", username);
                    writeUnauthorized(response, ErrorCode.INVALID_TOKEN, "User account is inactive or locked", request);
                    return;
                }

                if (userDetails instanceof UserPrincipal principal) {
                    Instant dbRevokedBefore = principal.getTokenRevokedBefore();
                    if (dbRevokedBefore != null && issuedAt != null && !issuedAt.isAfter(dbRevokedBefore)) {
                        log.debug("Rejected token issued at {} before DB revocation watermark {} for user={}",
                                issuedAt, dbRevokedBefore, username);
                        writeUnauthorized(response, ErrorCode.TOKEN_REVOKED, "Token invalidated by password change or admin revocation", request);
                        return;
                    }
                }

                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(userDetails, null, userDetails.getAuthorities());
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        } catch (Exception ex) {
            log.error("Could not set user authentication in security context: {}", ex.getMessage());
            SecurityContextHolder.clearContext();
        }

        filterChain.doFilter(request, response);
    }

    private void writeUnauthorized(HttpServletResponse response,
                                   ErrorCode errorCode,
                                   String message,
                                   HttpServletRequest request) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ErrorResponse body = new ErrorResponse(
                HttpServletResponse.SC_UNAUTHORIZED,
                "Unauthorized",
                errorCode.name(),
                message,
                request.getRequestURI(),
                null
        );
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }

    private String extractJwtFromRequest(HttpServletRequest request) {
        String bearerToken = request.getHeader("Authorization");
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return null;
    }
}
