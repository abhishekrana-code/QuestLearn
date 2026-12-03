package com.questlearn.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Controllers answer with {@code UserDto}, which has no hash field, so the entity
 * itself is never sent today. This guards the backstop: if an endpoint ever returns
 * a {@link User} directly, the hash must not ride along.
 */
class UserJsonTest {

    // The same mapper Spring MVC would use, rather than a bare one, so the test
    // covers the configuration that would actually serialise the entity.
    private final ObjectMapper objectMapper = Jackson2ObjectMapperBuilder.json().build();

    @Test
    void thePasswordHashIsNeverSerialised() throws Exception {
        User user = User.builder()
                .id(7L)
                .name("Ada")
                .email("ada@questlearn.dev")
                .passwordHash("$2a$10$abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJ")
                .role(Role.STUDENT)
                .totalXp(120)
                .currentLevel(2)
                .streakDays(3)
                .tokenVersion(1)
                .emailVerified(true)
                .lastActivityDate(LocalDate.of(2026, 12, 3))
                .createdAt(Instant.parse("2026-01-02T03:04:05Z"))
                .build();

        String json = objectMapper.writeValueAsString(user);

        // The rest of the account is still there: the annotation must hide one field
        // rather than fail the whole mapping.
        assertThat(json)
                .contains("\"email\":\"ada@questlearn.dev\"")
                .contains("\"role\":\"STUDENT\"");
        assertThat(json)
                .doesNotContain("passwordHash")
                .doesNotContain("password_hash")
                .doesNotContain("$2a$10$");
    }
}
