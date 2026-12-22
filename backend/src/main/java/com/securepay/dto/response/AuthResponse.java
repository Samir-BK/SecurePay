package com.securepay.dto.response;

public record AuthResponse(

    String accessToken,
    String tokenType,
    long expiresIn,
    UserResponse user

) {
    @Override public String toString() { return "AuthResponse[redacted]"; }
}