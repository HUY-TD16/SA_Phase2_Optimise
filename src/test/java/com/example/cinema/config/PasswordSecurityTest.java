package com.example.cinema.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.cinema.modules.identity.api.CredentialsRequest;
import com.example.cinema.modules.identity.business.AccountPolicy;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

class PasswordSecurityTest {
    private final PasswordEncoder encoder = new SecurityConfig().passwordEncoder();

    @Test
    void hashesAll128CharactersWithoutBcryptTruncation() {
        String password = "a".repeat(127) + "!";
        String changedSuffix = "a".repeat(127) + "?";
        String hash = encoder.encode(password);

        assertThat(hash).startsWith("{pbkdf2}");
        assertThat(encoder.matches(password, hash)).isTrue();
        assertThat(encoder.matches(changedSuffix, hash)).isFalse();
        assertThat(AccountPolicy.isValidPassword(password)).isTrue();
        assertThat(AccountPolicy.isValidPassword("a".repeat(129))).isFalse();
    }

    @Test
    void acceptsUnicodeCodePointsAndExistingBcryptHashes() {
        String password = "🔒".repeat(128);
        try (var validatorFactory = Validation.buildDefaultValidatorFactory()) {
            assertThat(validatorFactory.getValidator().validate(new CredentialsRequest("alice", password))).isEmpty();
            assertThat(validatorFactory.getValidator().validate(new CredentialsRequest("alice", password + "🔒")))
                    .isNotEmpty();
        }
        String legacyHash = new BCryptPasswordEncoder().encode("old-password");
        assertThat(encoder.matches("old-password", legacyHash)).isTrue();
    }
}
