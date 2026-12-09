package com.questlearn.controller;

import com.questlearn.dto.AppUserPrincipal;
import com.questlearn.exception.GlobalExceptionHandler;
import com.questlearn.model.Role;
import com.questlearn.service.AuthService;
import com.questlearn.service.EmailVerificationService;
import com.questlearn.service.IpRateLimiter;
import com.questlearn.service.PasswordResetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The public endpoints, and the signed-in confirmation resend, answer 429 once one
 * client address has used up its window, and the refused request never reaches the
 * service behind it.
 */
class AuthControllerRateLimitTest {

    private final AuthService authService = mock(AuthService.class);
    private final PasswordResetService passwordResetService = mock(PasswordResetService.class);
    private final EmailVerificationService emailVerificationService =
            mock(EmailVerificationService.class);
    private final IpRateLimiter limiter = new IpRateLimiter(60, 2, 2, 2, 2, 2, 2, 20_000);

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        AuthController controller = new AuthController(authService, passwordResetService,
                emailVerificationService, limiter);
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .build();
    }

    @AfterEach
    void clearSubject() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void theThirdSignUpFromOneAddressIsRefusedBeforeAnyWork() throws Exception {
        for (int attempt = 1; attempt <= 2; attempt++) {
            mvc.perform(signUp("203.0.113.10", "learner" + attempt + "@it.test"))
                    .andExpect(status().isAccepted());
        }

        mvc.perform(signUp("203.0.113.10", "learner3@it.test"))
                .andExpect(status().isTooManyRequests());

        // No third registration: a refused request must not hash or mail anything.
        verify(authService, times(2)).register(any());
    }

    @Test
    void anotherAddressKeepsItsOwnSignUpBudget() throws Exception {
        for (int attempt = 1; attempt <= 2; attempt++) {
            mvc.perform(signUp("203.0.113.10", "learner" + attempt + "@it.test"))
                    .andExpect(status().isAccepted());
        }

        mvc.perform(signUp("203.0.113.11", "somebody@it.test"))
                .andExpect(status().isAccepted());
    }

    @Test
    void confirmationRequestsAreCappedPerAddressAcrossDifferentEmails() throws Exception {
        for (int attempt = 1; attempt <= 2; attempt++) {
            mvc.perform(emailRequest("/api/v1/auth/verify-email/request",
                            "198.51.100.4", "learner" + attempt + "@it.test"))
                    .andExpect(status().isAccepted());
        }

        mvc.perform(emailRequest("/api/v1/auth/verify-email/request",
                        "198.51.100.4", "learner3@it.test"))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void resetRequestsAreCappedPerAddressAcrossDifferentEmails() throws Exception {
        for (int attempt = 1; attempt <= 2; attempt++) {
            mvc.perform(emailRequest("/api/v1/auth/password-reset/request",
                            "198.51.100.5", "learner" + attempt + "@it.test"))
                    .andExpect(status().isAccepted());
        }

        mvc.perform(emailRequest("/api/v1/auth/password-reset/request",
                        "198.51.100.5", "learner3@it.test"))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void confirmationLinkRedemptionsAreCappedPerAddress() throws Exception {
        for (int attempt = 1; attempt <= 2; attempt++) {
            mvc.perform(confirmRequest("/api/v1/auth/verify-email",
                            "192.0.2.20", "token-" + attempt))
                    .andExpect(status().isOk());
        }

        // A fresh token per attempt, exactly what guessing looks like, is refused
        // before the service can look it up or hash the chosen password.
        mvc.perform(confirmRequest("/api/v1/auth/verify-email", "192.0.2.20", "token-3"))
                .andExpect(status().isTooManyRequests());

        verify(emailVerificationService, times(2)).verify(any(), any());
    }

    @Test
    void resetLinkRedemptionsAreCappedPerAddress() throws Exception {
        for (int attempt = 1; attempt <= 2; attempt++) {
            mvc.perform(confirmRequest("/api/v1/auth/password-reset/confirm",
                            "192.0.2.21", "token-" + attempt))
                    .andExpect(status().isNoContent());
        }

        mvc.perform(confirmRequest("/api/v1/auth/password-reset/confirm",
                        "192.0.2.21", "token-3"))
                .andExpect(status().isTooManyRequests());

        verify(passwordResetService, times(2)).confirm(any(), any());
    }

    @Test
    void resendsFromOneAddressAreCappedEvenForSignedInAccounts() throws Exception {
        signIn("first@it.test");
        for (int attempt = 1; attempt <= 2; attempt++) {
            mvc.perform(resend("198.51.100.7")).andExpect(status().isAccepted());
        }

        // A second account on the same network must not get a fresh budget, and the
        // refused request must not reach the service, so nothing is mailed.
        signIn("second@it.test");
        mvc.perform(resend("198.51.100.7")).andExpect(status().isTooManyRequests());

        verify(emailVerificationService, times(2)).resend(any());
    }

    @Test
    void anotherAddressCanStillResendForItsOwnAccount() throws Exception {
        signIn("first@it.test");
        for (int attempt = 1; attempt <= 2; attempt++) {
            mvc.perform(resend("198.51.100.8")).andExpect(status().isAccepted());
        }

        mvc.perform(resend("198.51.100.9")).andExpect(status().isAccepted());
    }

    @Test
    void redeemingALinkDoesNotSpendTheRequestBudget() throws Exception {
        // The two halves of each flow are counted apart: a learner who mistyped a
        // confirmation and then asked for a new link is not locked out of either.
        for (int attempt = 1; attempt <= 2; attempt++) {
            mvc.perform(confirmRequest("/api/v1/auth/verify-email",
                            "192.0.2.22", "token-" + attempt))
                    .andExpect(status().isOk());
        }

        mvc.perform(emailRequest("/api/v1/auth/verify-email/request",
                        "192.0.2.22", "learner@it.test"))
                .andExpect(status().isAccepted());
    }

    private MockHttpServletRequestBuilder signUp(String address, String email) {
        return post("/api/v1/auth/register")
                .with(remoteAddress(address))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Learner\",\"email\":\"" + email + "\",\"role\":\"STUDENT\"}");
    }

    private MockHttpServletRequestBuilder confirmRequest(String path, String address, String token) {
        return post(path)
                .with(remoteAddress(address))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\",\"password\":\"correct-horse-1\"}");
    }

    private MockHttpServletRequestBuilder resend(String address) {
        return post("/api/v1/auth/verify-email/resend").with(remoteAddress(address));
    }

    /** Signs the next request in as an unconfirmed account on the current subject. */
    private static void signIn(String email) {
        AppUserPrincipal principal = new AppUserPrincipal(7L, email, Role.STUDENT);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, java.util.List.of()));
    }

    private MockHttpServletRequestBuilder emailRequest(String path, String address, String email) {
        return post(path)
                .with(remoteAddress(address))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\"}");
    }

    private static RequestPostProcessor remoteAddress(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }
}
