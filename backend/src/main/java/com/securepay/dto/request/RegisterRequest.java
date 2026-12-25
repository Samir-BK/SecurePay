package com.securepay.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(

    @NotBlank(message = "First name is required")
    @Size(max = 100)
    String firstName,

    @NotBlank(message = "Last name is required")
    @Size(max = 100)
    String lastName,

    @NotBlank(message = "Email is required")
    @Email(message = "Invalid email address")
    @Size(max = 254)
    String email,

    @NotBlank(message = "Password is required")
    @Size(min = 12, max = 72,
          message = "Password must be between 12 and 72 characters")
    String password

) {
    @Override public String toString() { return "RegisterRequest[redacted]"; }
}