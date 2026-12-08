package com.questlearn.service;

import com.questlearn.dto.RegisterRequest;
import com.questlearn.email.EmailMessage;
import com.questlearn.email.LogEmailSender;
import com.questlearn.model.EmailVerificationToken;
import com.questlearn.model.Role;
import com.questlearn.model.User;
import com.questlearn.repository.EmailVerificationTokenRepository;
import com.questlearn.repository.UserRepository;
import com.questlearn.security.JwtUtil;
import com.questlearn.security.OneTimeTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The loop that matters on a machine with no mail provider: sign-up writes a
 * confirmation link to the log, and that link still verifies the account.
 */
class LogOnlyRegistrationTest {

    private static final Pattern LINK_TOKEN =
            Pattern.compile("/verify-email\\?token=([A-Za-z0-9_-]+)");

    private final UserRepository users = mock(UserRepository.class);
    private final EmailVerificationTokenRepository tokens =
            mock(EmailVerificationTokenRepository.class);
    private final JwtUtil jwt = mock(JwtUtil.class);
    private final LoginAttemptService loginAttempts = mock(LoginAttemptService.class);
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4);
    private final RecordingLogSender sender = new RecordingLogSender();

    private EmailVerificationService verification;
    private AuthService authService;
    private User capturedUser;

    @BeforeEach
    void setUp() {
        // The recipient guard is about fake domains; this test is about the log
        // transport itself, so the message must reach the sender.
        MailService mail = new MailService(
                sender, "no-reply@questlearn.dev", "http://localhost:5173", false);
        verification = new EmailVerificationService(
                users, tokens, mail, passwordEncoder, loginAttempts, 48, 3);
        authService = new AuthService(users, passwordEncoder, jwt,
                loginAttempts, verification, "", "", false);

        when(users.findByEmailIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(users.save(any(User.class))).thenAnswer(invocation -> {
            User user = invocation.getArgument(0);
            if (user.getId() == null) {
                user.setId(42L);
            }
            capturedUser = user;
            return user;
        });
        when(jwt.generateToken(any())).thenReturn("signed-token");
        when(jwt.getExpirationMs()).thenReturn(86_400_000L);
    }

    @Test
    void registrationAndVerificationStillWorkWhenMailIsOnlyLogged() {
        authService.register(new RegisterRequest(
                "Log Learner", "log.learner@questlearn.dev", Role.STUDENT, null));

        assertEquals("log.learner@questlearn.dev", capturedUser.getEmail());
        assertFalse(sender.isDeliveryConfigured());
        assertEquals(1, sender.messages.size());

        EmailMessage message = sender.messages.get(0);
        assertEquals("Confirm your QuestLearn email address", message.subject());
        assertEquals("log.learner@questlearn.dev", message.to());

        String rawToken = extractToken(message.text());
        User user = capturedUser;
        assertNotNull(user, "Registration must have saved the account");

        EmailVerificationToken stored = EmailVerificationToken.builder()
                .id(9L)
                .user(user)
                .tokenHash(OneTimeTokens.sha256(rawToken))
                .createdAt(Instant.now())
                .expiresAt(Instant.now().plus(Duration.ofHours(48)))
                .build();
        when(tokens.findByTokenHash(OneTimeTokens.sha256(rawToken)))
                .thenReturn(Optional.of(stored));
        when(tokens.claim(eq(9L), any(Instant.class))).thenReturn(1);

        verification.verify(rawToken, "chosen-at-confirmation");

        assertTrue(user.isEmailVerified());
        assertTrue(passwordEncoder.matches("chosen-at-confirmation", user.getPasswordHash()),
                "the link is what installs the password");
    }

    private static String extractToken(String text) {
        Matcher matcher = LINK_TOKEN.matcher(text);
        assertTrue(matcher.find(), "The logged email must contain a verification link");
        String token = matcher.group(1);
        assertNotNull(token);
        return token;
    }

    /** The log fallback, plus a copy of each message so the test can read the link. */
    private static final class RecordingLogSender extends LogEmailSender {
        private final List<EmailMessage> messages = new ArrayList<>();

        @Override
        public void send(EmailMessage message) {
            messages.add(message);
            super.send(message);
        }
    }
}
