package com.example.cinema.config;

import com.example.cinema.shared.api.ErrorResponse;
import com.example.cinema.shared.api.RequestIdFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.security.config.Customizer;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration
public class SecurityConfig {

    @Bean
    PasswordEncoder passwordEncoder() {
        BCryptPasswordEncoder legacyBcrypt = new BCryptPasswordEncoder();
        DelegatingPasswordEncoder encoder = new DelegatingPasswordEncoder("pbkdf2", Map.of(
                "pbkdf2", Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8(),
                "bcrypt", legacyBcrypt));
        encoder.setDefaultPasswordEncoderForMatches(legacyBcrypt);
        return encoder;
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(
            @Value("${cinema.cors.allowed-origins:}") String allowedOrigins) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(Arrays.stream(allowedOrigins.split(","))
                .map(String::trim).filter(origin -> !origin.isEmpty()).toList());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", "X-Request-Id"));
        cors.setExposedHeaders(List.of("X-Request-Id", "Retry-After"));
        cors.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        return source;
    }

    @Bean
    JwtTokenService jwtTokenService(
            @Value("${cinema.jwt.secret}") String secret,
            @Value("${cinema.jwt.expiration-seconds}") long expirationSeconds
    ) {
        return new JwtTokenService(secret, expirationSeconds, Clock.systemUTC());
    }

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            ObjectMapper objectMapper,
            Environment environment,
            JwtTokenService jwtTokenService,
            ObjectProvider<AuthRateLimitingFilter> authRateLimitingFilter,
            ObjectProvider<JwtRevocationService> jwtRevocationService
    ) throws Exception {
        boolean docsPublic = environment.acceptsProfiles(Profiles.of("local", "test"));
        var paths = PathPatternRequestMatcher.withDefaults();
        List<RequestMatcher> publicMatchers = new ArrayList<>(List.of(
                paths.matcher(HttpMethod.POST, "/api/v1/auth/register"),
                paths.matcher(HttpMethod.POST, "/api/v1/auth/login"),
                paths.matcher(HttpMethod.GET, "/actuator/health/liveness"),
                paths.matcher(HttpMethod.GET, "/actuator/health/readiness"),
                paths.matcher(HttpMethod.GET, "/actuator/prometheus"),
                paths.matcher(HttpMethod.GET, "/api/v1/movies"),
                paths.matcher(HttpMethod.GET, "/api/v1/movies/*"),
                paths.matcher(HttpMethod.GET, "/api/v1/showtimes"),
                paths.matcher(HttpMethod.GET, "/api/v1/showtimes/*/seats"),
                paths.matcher(HttpMethod.GET, "/api/v1/showtimes/*")));
        if (docsPublic) {
            publicMatchers.addAll(List.of(
                    paths.matcher("/swagger-ui.html"), paths.matcher("/swagger-ui/**"),
                    paths.matcher("/v3/api-docs"), paths.matcher("/v3/api-docs/**")));
        }
        RequestMatcher publicRoutes = new OrRequestMatcher(publicMatchers);
        AuthenticationEntryPoint authenticationEntryPoint = (request, response, exception) ->
                writeError(request, response, objectMapper, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is required");
        AuthRateLimitingFilter rateFilter = authRateLimitingFilter.getIfAvailable();
        if (rateFilter != null) {
            http.addFilterBefore(rateFilter, UsernamePasswordAuthenticationFilter.class);
        }
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(
                                "default-src 'self'; base-uri 'self'; object-src 'none'; " +
                                        "frame-ancestors 'none'; style-src 'self' 'unsafe-inline'"))
                        .frameOptions(frame -> frame.deny())
                        .httpStrictTransportSecurity(hsts -> hsts.includeSubDomains(true).maxAgeInSeconds(31536000)))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler((request, response, exception) ->
                                writeError(request, response, objectMapper, HttpStatus.FORBIDDEN, "FORBIDDEN", "Access is denied")))
                .authorizeHttpRequests(authorize -> {
                    authorize.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
                    authorize.requestMatchers(publicRoutes).permitAll();
                    authorize.requestMatchers("/api/v1/admin/**").hasRole("ADMIN");
                    authorize.anyRequest().authenticated();
                })
                .addFilterBefore(new JwtAuthenticationFilter(jwtTokenService, authenticationEntryPoint, publicRoutes,
                                jwtRevocationService.getIfAvailable(), objectMapper),
                        UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    private static void writeError(
            HttpServletRequest request,
            HttpServletResponse response,
            ObjectMapper objectMapper,
            HttpStatus status,
            String code,
            String message
    ) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), ErrorResponse.of(code, message, RequestIdFilter.get(request)));
    }
}
