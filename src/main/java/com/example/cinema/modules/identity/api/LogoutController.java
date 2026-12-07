package com.example.cinema.modules.identity.api;

import com.example.cinema.config.JwtRevocationService;
import com.example.cinema.shared.api.ErrorResponse;
import com.example.cinema.shared.api.RequestIdFilter;
import io.lettuce.core.RedisException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@ConditionalOnProperty(name = "cinema.jwt.revocation.enabled", havingValue = "true")
public class LogoutController {
    private final JwtRevocationService revocationService;

    public LogoutController(JwtRevocationService revocationService) {
        this.revocationService = revocationService;
    }

    @PostMapping("/logout")
    @Operation(summary = "Log out", description = "Revokes the current bearer token until its expiration.",
            security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Token revoked"),
            @ApiResponse(responseCode = "401", description = "Bearer token is missing, invalid, or revoked"),
            @ApiResponse(responseCode = "503", description = "Redis revocation store is unavailable")
    })
    public ResponseEntity<Void> logout(@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) {
        revocationService.revoke(authorization.substring("Bearer ".length()));
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(RedisException.class)
    ResponseEntity<ErrorResponse> redisUnavailable(RedisException exception, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse.of(
                "TOKEN_REVOCATION_UNAVAILABLE", "Logout is temporarily unavailable", RequestIdFilter.get(request)));
    }

    @ExceptionHandler(JwtException.class)
    ResponseEntity<ErrorResponse> tokenExpired(JwtException exception, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ErrorResponse.of(
                "UNAUTHORIZED", "Bearer token is invalid", RequestIdFilter.get(request)));
    }
}
