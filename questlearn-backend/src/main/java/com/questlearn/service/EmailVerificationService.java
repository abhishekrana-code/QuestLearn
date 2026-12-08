package com.questlearn.service;

import com.questlearn.dto.AppUserPrincipal;
import com.questlearn.exception.ApiException;
import com.questlearn.model.EmailVerificationToken;
import com.questlearn.model.User;
import com.questlearn.repository.EmailVerificationTokenRepository;
import com.questlearn.repository.UserRepository;
import com.questlearn.security.OneTimeTokens;
import com.questlearn.util.Emails;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Issues and redeems the link that proves an address belongs to its owner.
 *
 * <p>Login is refused until the address is confirmed, so a new sign-up cannot be
 * used to probe whether an address already has an account. Seeded demo accounts,
 * bootstrapped admins and accounts created by an administrator start confirmed.</p>
 *
 * <p>Redeeming the link is also where the account gets its password. Sign-up never
 * installs one, because whoever filled in the sign-up form is not necessarily the
 * person who owns the inbox; the person holding the link is, so they choose the
 * password they will sign in with. That is what stops an attacker pre-registering
 * a victim's address and waiting for the victim's click to activate a password the
 * attacker already knows.</p>
 *
 * <p>Tokens follow the reset-link rules: 32 random bytes, only their SHA-256 hash
 * at rest, absolute expiry, single use through a conditional claim, and a newer
 * link kills the older ones. Resends are throttled per account so one signed-in
 * browser cannot be used to flood an inbox.</p>
 */
@Service
public class EmailVerificationService {

    private final UserRepository userRepository;
    private final EmailVerificationTokenRepository tokenRepository;
    private final MailService mailService;
    private final PasswordEncoder passwordEncoder;
    private final LoginAttemptService loginAttemptService;
    private final Duration tokenTtl;
    private final int maxRequestsPerHour;

    /** Recent resends per address. In-memory: correct for one instance. */
    private final Map<String, Deque<Instant>> recentRequests = new ConcurrentHashMap<>();

    public EmailVerificationService(UserRepository userRepository,
                                    EmailVerificationTokenRepository tokenRepository,
                                    MailService mailService,
                                    PasswordEncoder passwordEncoder,
                                    LoginAttemptService loginAttemptService,
                                    @Value("${questlearn.auth.verification-token-hours:48}") long tokenTtlHours,
                                    @Value("${questlearn.auth.verification-max-per-hour:3}") int maxRequestsPerHour) {
        this.userRepository = userRepository;
        this.tokenRepository = tokenRepository;
        this.mailService = mailService;
        this.passwordEncoder = passwordEncoder;
        this.loginAttemptService = loginAttemptService;
        this.tokenTtl = Duration.ofHours(Math.max(1, tokenTtlHours));
        this.maxRequestsPerHour = Math.max(1, maxRequestsPerHour);
    }

    public long tokenTtlHours() {
        return tokenTtl.toHours();
    }

    /**
     * Creates a fresh link and mails it. Used both by sign-up and by an explicit
     * resend; the caller decides whether the per-account throttle applies.
     *
     * <p>The mail goes out before the token is written, so a transport failure
     * returns {@code false} without touching the link the learner already has.</p>
     *
     * @return whether the mail transport accepted the message.
     */
    @Transactional
    public boolean issue(User user) {
        Instant now = Instant.now();
        String rawToken = OneTimeTokens.mint();
        if (!mailService.sendEmailVerification(user, rawToken, tokenTtl)) {
            return false;
        }
        // A delivered link supersedes older ones, so a forwarded email stops working.
        tokenRepository.invalidateAllForUser(user.getId(), now);
        tokenRepository.save(EmailVerificationToken.builder()
                .user(user)
                .tokenHash(OneTimeTokens.sha256(rawToken))
                .createdAt(now)
                .expiresAt(now.plus(tokenTtl))
                .build());
        return true;
    }

    /**
     * Asks for a new link from a signed-out browser. Only an existing, unconfirmed
     * account receives mail; a verified or unknown address, and a transport failure,
     * all get the same silent answer. The throttle applies to every address, so even
     * the 429 cannot be used to test whether an account exists.
     */
    @Transactional
    public void request(String email) {
        String normalised = Emails.normalise(email);
        if (!allowRequest(normalised)) {
            throw ApiException.tooManyRequests(
                    "Too many confirmation emails for this address. Try again in an hour.");
        }
        userRepository.findByEmailIgnoreCase(normalised)
                .filter(user -> !user.isEmailVerified())
                .ifPresent(this::issue);
    }

    /**
     * Sends another link to the signed-in account. Refuses a confirmed address so
     * the endpoint cannot be used to keep mailing someone who already acted.
     */
    @Transactional
    public void resend(AppUserPrincipal principal) {
        User user = userRepository.findById(principal.id())
                .orElseThrow(() -> ApiException.unauthorized("Account no longer exists"));

        if (user.isEmailVerified()) {
            throw ApiException.badRequest("This email address is already confirmed.");
        }
        if (!allowRequest(user.getEmail())) {
            throw ApiException.tooManyRequests(
                    "Too many confirmation emails for this account. Try again in an hour.");
        }
        // issue() joins this transaction, so throwing rolls back the new token and
        // the invalidation of the old one. A failed send therefore leaves the
        // learner with whatever working link they already had.
        if (!issue(user)) {
            throw ApiException.badGateway(
                    "The mail server could not be reached, so the confirmation link was not sent. Try again in a moment.");
        }
    }

    /**
     * Redeems a link and installs the password its holder chose.
     *
     * <p>A token that was already used, superseded or has expired is refused with
     * the same message, so the caller cannot learn which it was. The password comes
     * from this request rather than from sign-up, because possession of the link is
     * the proof of address ownership; anything chosen before that was chosen by
     * someone who may not own the inbox.</p>
     */
    @Transactional
    public User verify(String rawToken, String password) {
        Instant now = Instant.now();
        EmailVerificationToken token = tokenRepository
                .findByTokenHash(OneTimeTokens.sha256(rawToken.trim()))
                .orElseThrow(EmailVerificationService::invalidToken);

        if (token.getUsedAt() != null || !token.getExpiresAt().isAfter(now)) {
            throw invalidToken();
        }

        User user = token.getUser();
        // A link that outlived its purpose must never rewrite a confirmed account's
        // password.
        if (user.isEmailVerified()) {
            throw invalidToken();
        }

        if (tokenRepository.claim(token.getId(), now) != 1) {
            throw invalidToken();
        }
        tokenRepository.invalidateAllForUser(user.getId(), now);

        user.setPasswordHash(passwordEncoder.encode(password));
        user.setEmailVerified(true);
        userRepository.save(user);

        // Confirming proves the inbox, so a lockout collected while the account was
        // unusable no longer applies.
        loginAttemptService.recordSuccess(user.getEmail());
        return user;
    }

    private boolean allowRequest(String email) {
        String key = Emails.normalise(email);
        Instant cutoff = Instant.now().minus(Duration.ofHours(1));
        if (recentRequests.size() > 10_000) {
            recentRequests.clear();
        }
        Deque<Instant> hits = recentRequests.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (hits) {
            while (!hits.isEmpty() && hits.peekFirst().isBefore(cutoff)) {
                hits.pollFirst();
            }
            if (hits.size() >= maxRequestsPerHour) {
                return false;
            }
            hits.addLast(Instant.now());
            return true;
        }
    }

    private static ApiException invalidToken() {
        return ApiException.badRequest(
                "This confirmation link is invalid or has expired. Request a new one.");
    }
}
