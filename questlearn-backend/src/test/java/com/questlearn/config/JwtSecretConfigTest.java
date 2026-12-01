package com.questlearn.config;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The signing key must come from the environment. A default committed here would
 * let anyone mint a token for any account, so this test fails if one comes back.
 */
class JwtSecretConfigTest {

    @Test
    void theDefaultProfileHasNoCommittedSigningSecret() throws Exception {
        Properties properties = new Properties();
        try (InputStream input = getClass().getClassLoader()
                .getResourceAsStream("application.properties")) {
            properties.load(input);
        }

        assertEquals("${JWT_SECRET}", properties.getProperty("questlearn.jwt.secret"),
                "startup must fail when JWT_SECRET is missing, and no key may be committed");
    }
}
