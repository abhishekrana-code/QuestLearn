package com.questlearn.service;

import com.questlearn.dto.LoginRequest;
import com.questlearn.dto.RegisterRequest;
import com.questlearn.exception.ApiException;
import com.questlearn.model.EmailVerificationToken;
import com.questlearn.model.Role;
import com.questlearn.model.User;
import com.questlearn.repository.EmailVerificationTokenRepository;
import com.questlearn.repository.UserRepository;
import com.questlearn.security.JwtUtil;
import com.questlearn.util.Emails;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Regression cover for the pre-registration takeover found in the security review.
 *
 * <p>The hole: an attacker signed a victim's address up with a password of their
 * own. Nothing happened until the victim later opened the emailed confirmation
 * link — and that click flipped the account to confirmed while leaving the
 * attacker's password in place, handing them the account.</p>
 *
 * <p>The fix is that sign-up installs no credential at all and the confirmation
 * link is the only thing that does, using the password its holder chooses. These
 * tests drive the real {@link AuthService} and {@link EmailVerificationService}
 * together (only the repositories, mailer and JWT signer are stand-ins), so the
 * flow itself is what is under test rather than one method in isolation.</p>
 */
class RegistrationPreHijackTest {

    private static final String EMAIL = "victim@questlearn.dev";

    private final Map<String, User> usersByEmail = new HashMap<>();
    private final Map<Long, EmailVerificationToken> tokensById = new HashMap<>();
    private final Map<String, EmailVerificationToken> tokensByHash = new HashMap<>();
    private final AtomicLong nextUserId = new AtomicLong(1);
    private final AtomicLong nextTokenId = new AtomicLong(1);
    private final List<String> mailedTokens = new ArrayList<>();

    private final UserRepository userRepository = mock(UserRepository.class);
    private final EmailVerificationTokenRepository tokenRepository =
            mock(EmailVerificationTokenRepository.class);
    private final MailService mailService = mock(MailService.class);
    private final JwtUtil jwtUtil = mock(JwtUtil.class);
    private final LoginAttemptService loginAttemptService = mock(LoginAttemptService.class);
    /** Low cost factor keeps the suite fast; production uses the default. */
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4);

    private AuthService authService;
    private EmailVerificationService verification;

    @BeforeEach
    void setUp() {
        verification = new EmailVerificationService(userRepository, tokenRepository, mailService,
                passwordEncoder, loginAttemptService, 48, 3);
        authService = new AuthService(userRepository, passwordEncoder, jwtUtil,
                loginAttemptService, verification, "", "", false);

        when(jwtUtil.generateToken(any())).thenReturn("signed-token");
        when(jwtUtil.getExpirationMs()).thenReturn(86_400_000L);

        when(userRepository.findByEmailIgnoreCase(anyString())).thenAnswer(call ->
                Optional.ofNullable(usersByEmail.get(Emails.normalise(call.getArgument(0)))));
        when(userRepository.save(any(User.class))).thenAnswer(call -> {
            User user = call.getArgument(0);
            if (user.getId() == null) {
                user.setId(nextUserId.getAndIncrement());
            }
            usersByEmail.put(user.getEmail(), user);
            return user;
        });

        when(mailService.sendEmailVerification(any(User.class), anyString(), any()))
                .thenAnswer(call -> {
                    mailedTokens.add(call.getArgument(1));
                    return true;
                });

        when(tokenRepository.save(any(EmailVerificationToken.class))).thenAnswer(call -> {
            EmailVerificationToken token = call.getArgument(0);
            if (token.getId() == null) {
                token.setId(nextTokenId.getAndIncrement());
            }
            tokensById.put(token.getId(), token);
            tokensByHash.put(token.getTokenHash(), token);
            return token;
        });
        when(tokenRepository.findByTokenHash(anyString())).thenAnswer(call ->
                Optional.ofNullable(tokensByHash.get(call.getArgument(0))));
        when(tokenRepository.claim(anyLong(), any(Instant.class))).thenAnswer(call -> {
            EmailVerificationToken token = tokensById.get(call.getArgument(0));
            if (token == null || token.getUsedAt() != null) {
                return 0;
            }
            token.setUsedAt(call.getArgument(1));
            return 1;
        });
        when(tokenRepository.invalidateAllForUser(anyLong(), any(Instant.class)))
                .thenAnswer(call -> {
                    Long userId = call.getArgument(0);
                    Instant usedAt = call.getArgument(1);
                    int invalidated = 0;
                    for (EmailVerificationToken token : tokensById.values()) {
                        if (token.getUser().getId().equals(userId) && token.getUsedAt() == null) {
                            token.setUsedAt(usedAt);
                            invalidated++;
                        }
                    }
                    return invalidated;
                });
    }

    @Test
    void aNewSignUpHasNoPasswordUntilTheLinkHolderChoosesOne() {
        // The attacker knows the victim's address and signs it up.
        authService.register(new RegisterRequest("Not the Victim", EMAIL, Role.STUDENT, null));
        String link = latestMailedToken();

        // Nothing can be signed into yet, so there is no password of the attacker's
        // to inherit when the victim clicks.
        assertUnauthorised(EMAIL, "attacker-chosen-password");

        // The victim opens the link and chooses the password they will use.
        verification.verify(link, "victim-chosen-password");

        assertUnauthorised(EMAIL, "attacker-chosen-password");
        assertEquals("signed-token",
                authService.login(new LoginRequest(EMAIL, "victim-chosen-password")).token());
    }

    @Test
    void confirmingReplacesAPasswordLeftByAnEarlierPreRegistration() {
        // Exactly the state the old code left behind: the account was already
        // carrying the attacker's password while the address was still unconfirmed.
        User preRegistered = User.builder()
                .id(nextUserId.getAndIncrement())
                .name("Not the Victim")
                .email(EMAIL)
                .passwordHash(passwordEncoder.encode("attacker-chosen-password"))
                .role(Role.STUDENT)
                .totalXp(0)
                .currentLevel(1)
                .streakDays(0)
                .emailVerified(false)
                .build();
        usersByEmail.put(EMAIL, preRegistered);
        assertTrue(verification.issue(preRegistered));

        verification.verify(latestMailedToken(), "victim-chosen-password");

        // The victim's click no longer activates the password the attacker set.
        assertUnauthorised(EMAIL, "attacker-chosen-password");
        assertEquals("signed-token",
                authService.login(new LoginRequest(EMAIL, "victim-chosen-password")).token());
    }

    @Test
    void theOwnersOwnSignUpSupersedesTheAttackersLink() {
        authService.register(new RegisterRequest("Not the Victim", EMAIL, Role.STUDENT, null));
        String attackersLink = latestMailedToken();

        // The victim signs up for the address that was pre-registered against them.
        authService.register(new RegisterRequest("The Victim", EMAIL, Role.STUDENT, null));
        String victimsLink = latestMailedToken();
        assertNotEquals(attackersLink, victimsLink);

        // The earlier sign-up is gone, so its link cannot activate anything.
        assertThrows(ApiException.class,
                () -> verification.verify(attackersLink, "attacker-chosen-password"));
        verification.verify(victimsLink, "victim-chosen-password");

        assertEquals("The Victim", usersByEmail.get(EMAIL).getName());
        assertEquals("signed-token",
                authService.login(new LoginRequest(EMAIL, "victim-chosen-password")).token());
    }

    @Test
    void aConfirmedAccountIsLeftAloneByALaterSignUp() {
        authService.register(new RegisterRequest("The Victim", EMAIL, Role.STUDENT, null));
        verification.verify(latestMailedToken(), "victim-chosen-password");
        int linksSent = mailedTokens.size();

        authService.register(new RegisterRequest("An Attacker", EMAIL, Role.STUDENT, null));

        assertEquals(linksSent, mailedTokens.size(),
                "a confirmed address must not be mailed another sign-up link");
        assertEquals("The Victim", usersByEmail.get(EMAIL).getName());
        assertEquals("signed-token",
                authService.login(new LoginRequest(EMAIL, "victim-chosen-password")).token());
    }

    private String latestMailedToken() {
        assertTrue(!mailedTokens.isEmpty(), "the sign-up should have mailed a confirmation link");
        return mailedTokens.get(mailedTokens.size() - 1);
    }

    private void assertUnauthorised(String email, String password) {
        ApiException error = assertThrows(ApiException.class,
                () -> authService.login(new LoginRequest(email, password)));
        assertEquals(HttpStatus.UNAUTHORIZED, error.getStatus());
        assertEquals("Invalid email or password", error.getMessage());
    }
}
