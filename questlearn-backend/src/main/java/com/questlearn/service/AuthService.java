package com.questlearn.service;

import com.questlearn.dto.AppUserPrincipal;
import com.questlearn.dto.AuthResponse;
import com.questlearn.dto.ChangePasswordRequest;
import com.questlearn.dto.LoginRequest;
import com.questlearn.dto.RegisterRequest;
import com.questlearn.dto.UserDto;
import com.questlearn.exception.ApiException;
import com.questlearn.mapper.DtoMapper;
import com.questlearn.model.Role;
import com.questlearn.model.User;
import com.questlearn.repository.UserRepository;
import com.questlearn.security.JwtUtil;
import com.questlearn.security.OneTimeTokens;
import com.questlearn.util.Emails;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final LoginAttemptService loginAttemptService;
    private final EmailVerificationService emailVerificationService;
    /**
     * BCrypt hash of a secret thrown away at startup. A sign-in for an address with
     * no account is compared against this, so it costs the same work as a real one.
     */
    private final String timingDecoyHash;
    private final String instructorInviteCode;
    private final String studentInviteCode;
    private final boolean requireStudentCode;

    public AuthService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       JwtUtil jwtUtil,
                       LoginAttemptService loginAttemptService,
                       EmailVerificationService emailVerificationService,
                       @Value("${questlearn.registration.instructor-invite-code:}") String instructorInviteCode,
                       @Value("${questlearn.registration.student-invite-code:}") String studentInviteCode,
                       @Value("${questlearn.registration.require-student-code:false}") boolean requireStudentCode) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtUtil = jwtUtil;
        this.loginAttemptService = loginAttemptService;
        this.emailVerificationService = emailVerificationService;
        this.timingDecoyHash = passwordEncoder.encode(OneTimeTokens.mint());
        this.instructorInviteCode = instructorInviteCode;
        this.studentInviteCode = studentInviteCode;
        this.requireStudentCode = requireStudentCode;
    }

    /**
     * Starts a sign-up: the profile is parked unconfirmed, and nothing more.
     *
     * <p>No credential is installed here. A password typed into this form was chosen
     * by whoever filled it in, which is not necessarily the owner of the address —
     * that is the pre-registration takeover: an attacker signs a victim up with a
     * password of their own, the victim later opens the emailed link, and the
     * account becomes usable with the attacker's password. Holding the credential
     * back until the address is confirmed closes it: the account carries an
     * unusable placeholder, and the confirmation link is the only thing that can
     * install a real password, chosen by the person who opens it.</p>
     *
     * <p>A confirmed address is left untouched, and the answer is the same either
     * way, so the endpoint still cannot be used to discover accounts. An unconfirmed
     * row belongs to nobody yet, so the newest sign-up for it replaces the earlier
     * one: a pre-registration cannot hold an address hostage, and its link stops
     * working.</p>
     */
    @Transactional
    public void register(RegisterRequest request) {
        // A missing role is the common case for a plain client, and STUDENT is the
        // only role open to self-registration, so defaulting is not a privilege.
        Role role = request.role() == null ? Role.STUDENT : request.role();

        if (role == Role.ADMIN) {
            throw ApiException.forbidden("Admin accounts cannot be self-registered");
        }
        if (role == Role.INSTRUCTOR) {
            assertInstructorInviteCode(request.inviteCode());
        }
        if (role == Role.STUDENT) {
            assertStudentInviteCode(request.inviteCode());
        }

        String email = Emails.normalise(request.email());
        String name = request.name().trim();

        User existing = userRepository.findByEmailIgnoreCase(email).orElse(null);
        if (existing != null && existing.isEmailVerified()) {
            // Never touch a confirmed account. An identical silent answer keeps this
            // indistinguishable from a fresh sign-up.
            return;
        }

        User user;
        if (existing == null) {
            user = User.builder()
                    .name(name)
                    .email(email)
                    .role(role)
                    .totalXp(0)
                    .currentLevel(1)
                    .streakDays(0)
                    .emailVerified(false)
                    .build();
        } else {
            // Unconfirmed means unclaimed: the latest sign-up owns the pending row.
            user = existing;
            user.setName(name);
            user.setRole(role);
        }
        user.setPasswordHash(unusablePasswordHash());
        userRepository.save(user);

        // Confirm first, then sign in: the link proves the address and gives its
        // owner the one place a password can be chosen.
        emailVerificationService.issue(user);
    }

    /**
     * A hash no submitted password can satisfy. It is a real BCrypt value of a
     * random secret that is thrown away immediately, so a login attempt against an
     * unconfirmed account still costs a full verification (no timing shortcut) and
     * can never succeed. Only redeeming the confirmation link replaces it.
     */
    private String unusablePasswordHash() {
        return passwordEncoder.encode(OneTimeTokens.mint());
    }

    @Transactional(readOnly = true)
    public AuthResponse login(LoginRequest request) {
        String email = Emails.normalise(request.email());
        loginAttemptService.assertNotLocked(email);

        User user = userRepository.findByEmailIgnoreCase(email).orElse(null);
        if (user == null) {
            // There is no hash to check, but the BCrypt work must still happen: an
            // answer that returned in microseconds would tell an attacker the address
            // has no account, which is exactly what the confirmation gate hides.
            passwordEncoder.matches(request.password(), timingDecoyHash);
            loginAttemptService.recordFailure(email);
            throw ApiException.unauthorized("Invalid email or password");
        }

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            loginAttemptService.recordFailure(email);
            throw ApiException.unauthorized("Invalid email or password");
        }
        // An unconfirmed address gets the same answer as a wrong password. A distinct
        // message would tell an attacker whether an address they are probing is new
        // (unconfirmed) or already exists (usually confirmed), which is the leak the
        // confirmation gate is meant to close.
        if (!user.isEmailVerified()) {
            loginAttemptService.recordFailure(email);
            throw ApiException.unauthorized("Invalid email or password");
        }
        loginAttemptService.recordSuccess(email);
        return toAuthResponse(user);
    }

    /**
     * Lets a signed-in learner or instructor rotate their own password without
     * waiting for an email round-trip.
     *
     * <p>Every other session is revoked by bumping the token version. The caller
     * is handed a fresh token so the browser that made the change stays signed in.</p>
     */
    @Transactional
    public AuthResponse changePassword(AppUserPrincipal principal, ChangePasswordRequest request) {
        User user = loadUser(principal.id());
        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw ApiException.badRequest("Current password is incorrect");
        }
        if (passwordEncoder.matches(request.newPassword(), user.getPasswordHash())) {
            throw ApiException.badRequest("New password must be different from the current one");
        }
        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        user.setTokenVersion(user.getTokenVersion() + 1);
        userRepository.save(user);
        return toAuthResponse(user);
    }

    @Transactional
    public UserDto setDeadlineEmails(AppUserPrincipal principal, boolean enabled) {
        User user = loadUser(principal.id());
        user.setNotifyDeadlines(enabled);
        return DtoMapper.toUserDto(userRepository.save(user));
    }

    @Transactional(readOnly = true)
    public UserDto currentUser(AppUserPrincipal principal) {
        return DtoMapper.toUserDto(loadUser(principal.id()));
    }

    public User loadUser(Long id) {
        return userRepository.findById(id)
                .orElseThrow(() -> ApiException.unauthorized("Account no longer exists"));
    }

    /**
     * Institution code gate for student sign-up. A deployment that requires the code
     * but has not configured one fails closed: an unset secret must never mean "everyone
     * may register". The two codes are independent, so a student code can never be used
     * to create an instructor.
     */
    private void assertStudentInviteCode(String supplied) {
        String configured = normaliseCode(studentInviteCode);
        if (configured.isEmpty()) {
            if (requireStudentCode) {
                throw ApiException.forbidden("Student sign-up is closed on this deployment.");
            }
            return;
        }
        if (!constantTimeEquals(configured, normaliseCode(supplied))) {
            throw ApiException.forbidden("Enter the institution code your teacher gave you.");
        }
    }

    /** Trims and case-folds so " AbC-123 " matches "abc-123". */
    private String normaliseCode(String code) {
        return code == null ? "" : code.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private boolean constantTimeEquals(String configured, String candidate) {
        return MessageDigest.isEqual(configured.getBytes(StandardCharsets.UTF_8),
                candidate.getBytes(StandardCharsets.UTF_8));
    }

    private void assertInstructorInviteCode(String supplied) {
        String configured = instructorInviteCode == null ? "" : instructorInviteCode.trim();
        if (configured.isEmpty()) {
            throw ApiException.forbidden(
                    "Instructor sign-up is disabled on this deployment. Ask an admin for an account.");
        }
        String candidate = supplied == null ? "" : supplied.trim();
        if (!constantTimeEquals(configured, candidate)) {
            throw ApiException.forbidden("Instructor sign-up needs a valid invite code");
        }
    }

    private AuthResponse toAuthResponse(User user) {
        return new AuthResponse(
                jwtUtil.generateToken(user),
                "Bearer",
                jwtUtil.getExpirationMs(),
                DtoMapper.toUserDto(user));
    }
}
