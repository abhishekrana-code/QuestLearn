package com.questlearn.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

/** Asks for a new confirmation link without being signed in. */
public record EmailVerificationRequest(
        @NotBlank @Email String email
) {
}
