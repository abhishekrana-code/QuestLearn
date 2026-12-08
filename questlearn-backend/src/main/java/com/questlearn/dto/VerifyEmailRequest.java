package com.questlearn.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * The token carried by the confirmation link, plus the password the address owner
 * chooses while redeeming it.
 *
 * <p>The password belongs here, not on the sign-up form: only the person holding
 * the emailed link has proved they own the address, so they are the only one who
 * may decide what the account's credential is.</p>
 */
public record VerifyEmailRequest(
        @NotBlank(message = "Confirmation token is required")
        @Size(max = 200)
        String token,

        @NotBlank(message = "Choose a password for your account")
        @Size(min = 8, max = 72, message = "Password must be between 8 and 72 characters")
        String password
) {
}
