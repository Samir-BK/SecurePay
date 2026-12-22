package com.securepay.service;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.securepay.dto.request.LoginRequest;
import com.securepay.dto.request.RegisterRequest;
import com.securepay.dto.response.UserResponse;
import com.securepay.entity.User;
import com.securepay.enums.UserStatus;
import com.securepay.exception.DuplicateEmailException;
import com.securepay.exception.InvalidCredentialsException;
import com.securepay.exception.InvalidPasswordException;
import com.securepay.mapper.UserMapper;
import com.securepay.repository.UserRepository;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final String dummyPasswordHash;

    public AuthService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder) {

        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.dummyPasswordHash =
                passwordEncoder.encode("dummy-password-not-for-login");
    }

    @Transactional
    public UserResponse register(RegisterRequest request) {

        String email = normalizeEmail(request.email());

        validatePassword(request.password());

        if (userRepository.existsByEmail(email)) {
            throw new DuplicateEmailException();
        }

        String passwordHash =
                passwordEncoder.encode(request.password());

        User user = new User(
                request.firstName().strip(),
                request.lastName().strip(),
                email,
                passwordHash
        );

        User savedUser;
        try { savedUser = userRepository.saveAndFlush(user); }
        catch (org.springframework.dao.DataIntegrityViolationException failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof org.hibernate.exception.ConstraintViolationException constraint
                        && "uk_users_email".equals(constraint.getConstraintName())) throw new DuplicateEmailException();
            }
            throw failure;
        }

        return UserMapper.toResponse(savedUser);
    }

    @Transactional(readOnly = true)
    public UserResponse authenticate(LoginRequest request) {

        String email = normalizeEmail(request.email());

        if (request.password() == null ||
                request.password().getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new InvalidCredentialsException();
        }

        User user = userRepository.findByEmail(email)
                .orElse(null);

        String hash = user == null
                ? dummyPasswordHash
                : user.getPasswordHash();

        boolean passwordMatches =
                passwordEncoder.matches(request.password(), hash);

        if (user == null ||
                !passwordMatches ||
                user.getStatus() != UserStatus.ACTIVE) {

            throw new InvalidCredentialsException();
        }

        return UserMapper.toResponse(user);
    }

    private String normalizeEmail(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    public static void validatePassword(String password) {

        if (password == null ||
                password.isBlank() ||
                password.length() < 12) {

            throw new InvalidPasswordException(
                    "Password must contain at least 12 characters"
            );
        }

        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {

            throw new InvalidPasswordException(
                    "Password must not exceed 72 UTF-8 bytes"
            );
        }
    }
}