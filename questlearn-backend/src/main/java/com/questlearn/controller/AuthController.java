package com.questlearn.controller;

import com.questlearn.dto.AppUserPrincipal;
import com.questlearn.dto.AuthResponse;
import com.questlearn.dto.ChangePasswordRequest;
import com.questlearn.dto.EmailVerificationRequest;
import com.questlearn.dto.LoginRequest;
import com.questlearn.dto.NotificationPreferenceRequest;
import com.questlearn.dto.PasswordResetConfirmRequest;
import com.questlearn.dto.PasswordResetRequest;
import com.questlearn.dto.RegisterRequest;
import com.questlearn.dto.UserDto;
import com.questlearn.dto.VerifyEmailRequest;
import com.questlearn.security.ClientAddresses;
import com.questlearn.service.AuthService;
import com.questlearn.service.EmailVerificationService;
import com.questlearn.service.IpRateLimiter;
import com.questlearn.service.PasswordResetService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
@Tag(name = "Authentication", description = "Registration, login and profile")
public class AuthController {

    private final AuthService authService;
    private final PasswordResetService passwordResetService;
    private final EmailVerificationService emailVerificationService;
    private final IpRateLimiter ipRateLimiter;

    /**
     * Parks the sign-up and mails a confirmation link. No session starts and no
     * password is accepted: the link is where its owner chooses one, which is what
     * lets a new and an already-registered address get the exact same answer.
     *
     * <p>One client address may only start so many sign-ups in a window, counted
     * before the row is written or the mail is sent; a sign-up costs a BCrypt hash
     * and a message even when the address is already registered.</p>
     */
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Register a Student or Instructor account")
    public Map<String, String> register(@Valid @RequestBody RegisterRequest request,
                                        HttpServletRequest http) {
        assertWithinLimit(IpRateLimiter.Action.REGISTER, http);
        authService.register(request);
        return Map.of("message",
                "If that email is new, check your inbox: the link confirms your address "
                        + "and lets you choose your password.");
    }

    @PostMapping("/login")
    @Operation(summary = "Exchange credentials for a JWT")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    @GetMapping("/me")
    @Operation(summary = "Current user profile with live XP, level and streak")
    public UserDto me(@AuthenticationPrincipal AppUserPrincipal principal) {
        return authService.currentUser(principal);
    }

    /**
     * Step one of recovery. Always the same answer, whether or not the address has
     * an account, so this endpoint cannot be used to enumerate registered emails.
     */
    @PostMapping("/password-reset/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Request a single-use password reset link")
    public Map<String, String> requestPasswordReset(@Valid @RequestBody PasswordResetRequest request,
                                                    HttpServletRequest http) {
        // The per-address throttle below cannot see an attacker cycling addresses, so
        // the caller's network gets its own ceiling too.
        assertWithinLimit(IpRateLimiter.Action.PASSWORD_RESET_REQUEST, http);
        passwordResetService.request(request.email());
        return Map.of("message",
                "If that email belongs to an account, a reset link is on its way. "
                        + "It expires in " + passwordResetService.tokenTtlMinutes()
                        + " minutes and can be used once.");
    }

    /**
     * Step two: redeem the token and set a new password. Signs other sessions out.
     *
     * <p>Public, so the caller's network gets a ceiling of its own: a submitted token
     * costs a lookup and a BCrypt hash whether or not it exists.</p>
     */
    @PostMapping("/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Set a new password using a reset token")
    public void confirmPasswordReset(@Valid @RequestBody PasswordResetConfirmRequest request,
                                     HttpServletRequest http) {
        assertWithinLimit(IpRateLimiter.Action.PASSWORD_RESET_CONFIRM, http);
        passwordResetService.confirm(request.token(), request.password());
    }

    /**
     * Redeems an address-confirmation link and sets the password its holder chose.
     * Public because the link may be opened in a browser that is not signed in;
     * possession of the token is the proof, and it is the only thing that may
     * install a credential on an account that sign-up left passwordless. Because it
     * is public and every submitted token costs a hash, one client address may only
     * make so many attempts in a window.
     */
    @PostMapping("/verify-email")
    @Operation(summary = "Confirm an email address and choose its password")
    public Map<String, String> verifyEmail(@Valid @RequestBody VerifyEmailRequest request,
                                           HttpServletRequest http) {
        assertWithinLimit(IpRateLimiter.Action.VERIFY_EMAIL_CONFIRM, http);
        emailVerificationService.verify(request.token(), request.password());
        return Map.of("message", "Email confirmed. Sign in with the password you just chose.");
    }

    /**
     * Asks for a fresh confirmation link when the original was lost or expired.
     * Public because an unconfirmed account cannot sign in to use the authenticated
     * resend below. The answer never says whether the address has an account.
     */
    @PostMapping("/verify-email/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Request a new confirmation link for an unconfirmed address")
    public Map<String, String> requestEmailVerification(
            @Valid @RequestBody EmailVerificationRequest request, HttpServletRequest http) {
        assertWithinLimit(IpRateLimiter.Action.VERIFY_EMAIL_REQUEST, http);
        emailVerificationService.request(request.email());
        return Map.of("message",
                "If that address belongs to an unconfirmed account, a new confirmation link is on its way. "
                        + "It expires in " + emailVerificationService.tokenTtlHours() + " hours.");
    }

    /**
     * Sends a fresh confirmation link to the signed-in account. Only an unconfirmed
     * address may ask. The per-account throttle stops one inbox from being flooded,
     * and the per-address window stops one network from cycling accounts to flood
     * many inboxes; both are counted before any mail is sent.
     */
    @PostMapping("/verify-email/resend")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Resend the confirmation link to your own address")
    public Map<String, String> resendEmailVerification(
            HttpServletRequest http, @AuthenticationPrincipal AppUserPrincipal principal) {
        assertWithinLimit(IpRateLimiter.Action.VERIFY_EMAIL_RESEND, http);
        emailVerificationService.resend(principal);
        return Map.of("message", "A new confirmation link is on its way. It expires in "
                + emailVerificationService.tokenTtlHours() + " hours.");
    }

    @PatchMapping("/password")
    @Operation(summary = "Change your own password and receive a fresh token")
    public AuthResponse changePassword(@Valid @RequestBody ChangePasswordRequest request,
                                       @AuthenticationPrincipal AppUserPrincipal principal) {
        return authService.changePassword(principal, request);
    }

    /** Counts the call against the caller's network, before the endpoint does any work. */
    private void assertWithinLimit(IpRateLimiter.Action action, HttpServletRequest http) {
        ipRateLimiter.assertAllowed(action, ClientAddresses.resolve(http));
    }

    @PatchMapping("/notification-preferences")
    @Operation(summary = "Turn the daily deadline digest on or off for your own account")
    public UserDto updateNotificationPreferences(
            @Valid @RequestBody NotificationPreferenceRequest request,
            @AuthenticationPrincipal AppUserPrincipal principal) {
        return authService.setDeadlineEmails(principal, request.deadlineEmails());
    }
}
