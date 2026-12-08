package com.questlearn.dto;

import com.questlearn.model.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * A self-service sign-up.
 *
 * <p>Deliberately carries no password. A password sent here would be chosen by
 * whoever filled in the form, and that is not necessarily the owner of the
 * address: an attacker could sign a victim up and wait for the victim to open the
 * confirmation link. The account's password is instead chosen when that link is
 * redeemed (see {@link VerifyEmailRequest}), so a sign-up for someone else's
 * address can never leave a usable credential behind.</p>
 */
public record RegisterRequest(
        @NotBlank(message = "Name is required")
        @Size(max = 120)
        String name,

        @NotBlank(message = "Email is required")
        @Email(message = "Enter a valid email address")
        @Size(max = 180)
        String email,

    /**
     * Optional. An omitted role means STUDENT, so a client that only knows name,
     * email and password does not have to guess this enum. It is not a way to
     * escalate: ADMIN is rejected outright and INSTRUCTOR still needs an invite.
     */
    Role role,

    /**
     * Required only for INSTRUCTOR sign-up. Kept last so existing clients that post
     * name/email/role keep working unchanged.
     */
    String inviteCode
) {
}
