package com.securepay.dto.response;

import java.time.Instant;
import java.util.UUID;

import com.securepay.enums.Role;
import com.securepay.enums.UserStatus;

public record UserResponse(

    UUID id,
    String firstName,
    String lastName,
    String email,
    Role role,
    UserStatus status,
    Instant createdAt

) {}