package com.securepay.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.securepay.dto.request.LoginRequest;
import com.securepay.dto.request.RegisterRequest;
import com.securepay.dto.response.AuthResponse;
import com.securepay.dto.response.UserResponse;
import com.securepay.security.JwtService;
import com.securepay.service.AuthService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final JwtService jwtService;

    public AuthController(
            AuthService authService,
            JwtService jwtService) {

        this.authService = authService;
        this.jwtService = jwtService;
    }

    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(
            @Valid @RequestBody RegisterRequest request) {

        UserResponse user = authService.register(request);

        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(user);
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(
            @Valid @RequestBody LoginRequest request) {

        UserResponse user = authService.authenticate(request);

        String accessToken = jwtService.generateToken(user);

        AuthResponse response = new AuthResponse(
                accessToken,
                "Bearer",
                jwtService.getExpirationSeconds(),
                user
        );

        return ResponseEntity.ok(response);
    }
}