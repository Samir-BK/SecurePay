package com.securepay.service;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.securepay.dto.request.LoginRequest;
import com.securepay.dto.request.RegisterRequest;
import com.securepay.dto.response.UserResponse;
import com.securepay.entity.User;
import com.securepay.enums.Role;
import com.securepay.enums.UserStatus;
import com.securepay.exception.DuplicateEmailException;
import com.securepay.exception.InvalidCredentialsException;
import com.securepay.exception.InvalidPasswordException;
import com.securepay.repository.UserRepository;

class AuthServiceTest {

    private UserRepository userRepository;
    private PasswordEncoder passwordEncoder;
    private AuthService authService;

    private final String email = "samir@example.com";
    private final String password = "SecurePay@12345";
    private final String passwordHash = "mock-password-hash";

    @BeforeEach
    void setUp() {

        userRepository = mock(UserRepository.class);
        passwordEncoder = mock(PasswordEncoder.class);

        when(passwordEncoder.encode("dummy-password-not-for-login"))
                .thenReturn("dummy-hash");

        authService = new AuthService(
                userRepository,
                passwordEncoder
        );
    }

    @Test
    void shouldRegisterUserSuccessfully() {

        RegisterRequest request = new RegisterRequest(
                "Samir", "BK", email, password
        );

        when(userRepository.existsByEmail(email))
                .thenReturn(false);

        when(passwordEncoder.encode(password))
                .thenReturn(passwordHash);

        when(userRepository.saveAndFlush(any(User.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        UserResponse response = authService.register(request);

        assertEquals(email, response.email());
        assertEquals(Role.CUSTOMER, response.role());
        assertEquals(UserStatus.ACTIVE, response.status());

        verify(userRepository).saveAndFlush(any(User.class));
    }

    @Test
    void shouldRejectDuplicateEmail() {

        RegisterRequest request = new RegisterRequest(
                "Samir", "BK", email, password
        );

        when(userRepository.existsByEmail(email))
                .thenReturn(true);

        assertThrows(
                DuplicateEmailException.class,
                () -> authService.register(request)
        );

        verify(userRepository, never()).saveAndFlush(any(User.class));
    }

    @Test
    void shouldNormalizeEmail() {

        RegisterRequest request = new RegisterRequest(
                "Samir", "BK", " SAMIR@EXAMPLE.COM ", password
        );

        when(passwordEncoder.encode(password))
                .thenReturn(passwordHash);

        when(userRepository.saveAndFlush(any(User.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        UserResponse response = authService.register(request);

        assertEquals(email, response.email());

        verify(userRepository).existsByEmail(email);
    }

    @Test
    void shouldStoreHashedPassword() {

        RegisterRequest request = new RegisterRequest(
                "Samir", "BK", email, password
        );

        when(passwordEncoder.encode(password))
                .thenReturn(passwordHash);

        when(userRepository.saveAndFlush(any(User.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        authService.register(request);

        verify(userRepository).saveAndFlush(argThat(user ->
                passwordHash.equals(user.getPasswordHash())
                && !password.equals(user.getPasswordHash())
        ));
    }

    @Test
    void shouldRejectShortPassword() {

        RegisterRequest request = new RegisterRequest(
                "Samir", "BK", email, "short"
        );

        assertThrows(
                InvalidPasswordException.class,
                () -> authService.register(request)
        );

        verifyNoInteractions(userRepository);
    }

    @Test
    void shouldRejectPasswordExceeding72Bytes() {

        RegisterRequest request = new RegisterRequest(
                "Samir", "BK", email, "é".repeat(37)
        );

        assertThrows(
                InvalidPasswordException.class,
                () -> authService.register(request)
        );

        verifyNoInteractions(userRepository);
    }

    @Test
    void shouldAuthenticateValidUser() {

        User user = new User(
                "Samir", "BK", email, passwordHash
        );

        when(userRepository.findByEmail(email))
                .thenReturn(Optional.of(user));

        when(passwordEncoder.matches(password, passwordHash))
                .thenReturn(true);

        UserResponse response = authService.authenticate(
                new LoginRequest(email, password)
        );

        assertEquals(email, response.email());
        assertEquals(Role.CUSTOMER, response.role());
    }

    @Test
    void shouldRejectIncorrectPassword() {

        User user = new User(
                "Samir", "BK", email, passwordHash
        );

        when(userRepository.findByEmail(email))
                .thenReturn(Optional.of(user));

        when(passwordEncoder.matches("WrongPassword", passwordHash))
                .thenReturn(false);

        assertThrows(
                InvalidCredentialsException.class,
                () -> authService.authenticate(
                        new LoginRequest(email, "WrongPassword")
                )
        );
    }

    @Test
    void shouldRejectNonexistentUser() {

        when(userRepository.findByEmail(email))
                .thenReturn(Optional.empty());

        assertThrows(
                InvalidCredentialsException.class,
                () -> authService.authenticate(
                        new LoginRequest(email, password)
                )
        );

        verify(passwordEncoder).matches(password, "dummy-hash");
    }

    @Test
    void shouldRejectSuspendedUser() {

        User user = mock(User.class);

        when(user.getPasswordHash()).thenReturn(passwordHash);
        when(user.getStatus()).thenReturn(UserStatus.SUSPENDED);

        when(userRepository.findByEmail(email))
                .thenReturn(Optional.of(user));

        when(passwordEncoder.matches(password, passwordHash))
                .thenReturn(true);

        assertThrows(
                InvalidCredentialsException.class,
                () -> authService.authenticate(
                        new LoginRequest(email, password)
                )
        );
    }
}