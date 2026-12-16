package com.org.dos.support.auth.security;

import com.org.dos.support.auth.service.CustomUserDetailsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

/**
 * Spring Security configuration enabling stateless JWT and method-level RBAC.
 * Traceability: FR-39, FR-41, NFR-01, NFR-17, SEC-05, SEC-06
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity(prePostEnabled = true)
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final CustomUserDetailsService userDetailsService;
    private final Environment environment;
    private final LoginRateLimitFilter loginRateLimitFilter;
    private final CsrfOriginValidationFilter csrfOriginValidationFilter;

    @Value("${dos.cors.allowed-origins:}")
    private String allowedOriginsConfig;

    public SecurityConfig(JwtAuthFilter jwtAuthFilter, CustomUserDetailsService userDetailsService) {
        this(jwtAuthFilter, userDetailsService, null, null, null);
    }

    public SecurityConfig(
            JwtAuthFilter jwtAuthFilter,
            CustomUserDetailsService userDetailsService,
            Environment environment) {
        this(jwtAuthFilter, userDetailsService, environment, null, null);
    }

    @Autowired
    public SecurityConfig(
            JwtAuthFilter jwtAuthFilter,
            CustomUserDetailsService userDetailsService,
            @Autowired(required = false) Environment environment,
            @Autowired(required = false) LoginRateLimitFilter loginRateLimitFilter,
            @Autowired(required = false) CsrfOriginValidationFilter csrfOriginValidationFilter) {
        this.jwtAuthFilter = jwtAuthFilter;
        this.userDetailsService = userDetailsService;
        this.environment = environment;
        this.loginRateLimitFilter = loginRateLimitFilter;
        this.csrfOriginValidationFilter = csrfOriginValidationFilter;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        boolean isProd = environment != null && Arrays.asList(environment.getActiveProfiles()).contains("prod");
        boolean isDev = environment != null && Arrays.asList(environment.getActiveProfiles()).contains("dev");

        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                        // Public authentication endpoints
                        auth.requestMatchers(
                                "/api/v1/auth/login",
                                "/api/v1/auth/refresh",
                                "/api/v1/auth/logout",
                                "/api/v1/integrations/assignment/callback",
                                "/api/v1/integrations/jira/webhook",
                                "/api/v1/integrations/ado/webhook"
                        ).permitAll();
                        // Dev-login endpoint strictly permitted only in active dev profile (C-4)
                        if (isDev) {
                            auth.requestMatchers("/api/v1/auth/dev-login").permitAll();
                        } else {
                            auth.requestMatchers("/api/v1/auth/dev-login").denyAll();
                        }
                        // Swagger & OpenAPI documentation: disabled in prod profile (NFR-08 / SEC-06)
                        if (isProd) {
                            auth.requestMatchers(
                                    "/swagger-ui/**",
                                    "/swagger-ui.html",
                                    "/v3/api-docs/**"
                            ).denyAll();
                        } else {
                            auth.requestMatchers(
                                    "/swagger-ui/**",
                                    "/swagger-ui.html",
                                    "/v3/api-docs/**"
                            ).permitAll();
                        }
                        // Minimum health endpoint required for Docker container healthchecks (SEC-06)
                        auth.requestMatchers(
                                "/actuator/health",
                                "/actuator/health/**"
                        ).permitAll()
                        // Sensitive actuator endpoints require administrator authentication (SEC-06)
                        .requestMatchers("/actuator/**").hasRole("ADMINISTRATOR")
                        // All other APIs require authentication
                        .anyRequest().authenticated();
                })
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) -> {
                            response.setStatus(jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED);
                            response.setContentType(org.springframework.http.MediaType.APPLICATION_JSON_VALUE);
                            response.getWriter().write("{\"errorCode\":\"INVALID_TOKEN\",\"message\":\"Authentication required\"}");
                        })
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            response.setStatus(jakarta.servlet.http.HttpServletResponse.SC_FORBIDDEN);
                            response.setContentType(org.springframework.http.MediaType.APPLICATION_JSON_VALUE);
                            response.getWriter().write("{\"errorCode\":\"ACCESS_DENIED\",\"message\":\"Access denied\"}");
                        })
                )
                .authenticationProvider(authenticationProvider())
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        if (csrfOriginValidationFilter != null) {
            http.addFilterBefore(csrfOriginValidationFilter, JwtAuthFilter.class);
        }
        if (loginRateLimitFilter != null) {
            http.addFilterBefore(loginRateLimitFilter, JwtAuthFilter.class);
        }

        return http.build();
    }

    @Bean
    public DaoAuthenticationProvider authenticationProvider() {
        DaoAuthenticationProvider authProvider = new DaoAuthenticationProvider();
        authProvider.setUserDetailsService(userDetailsService);
        authProvider.setPasswordEncoder(passwordEncoder());
        return authProvider;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();

        List<String> origins = (allowedOriginsConfig != null && !allowedOriginsConfig.isBlank())
                ? Arrays.stream(allowedOriginsConfig.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toList()
                : List.of();

        boolean isProd = environment != null && Arrays.asList(environment.getActiveProfiles()).contains("prod");

        if (origins.isEmpty()) {
            if (isProd) {
                // In production, fallback to explicit local Docker ingress origins if unspecified
                origins = List.of("http://localhost", "http://localhost:80", "https://localhost");
            } else {
                origins = List.of(
                        "http://localhost",
                        "http://localhost:80",
                        "http://localhost:5173",
                        "http://localhost:3000",
                        "http://127.0.0.1",
                        "http://127.0.0.1:80",
                        "http://127.0.0.1:5173"
                );
            }
        }

        if (isProd && origins.stream().anyMatch(o -> o.contains("*"))) {
            throw new IllegalStateException("Production startup failed: Wildcard '*' CORS origin is not permitted with allowCredentials=true (SEC-05). Specify explicit trusted origin domains in CORS_ALLOWED_ORIGINS.");
        }

        configuration.setAllowedOriginPatterns(origins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("*"));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
