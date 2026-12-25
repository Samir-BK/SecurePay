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
import com.securepay.service.AuthSessionService;
import com.securepay.config.AuthSessionProperties;
import com.securepay.exception.AuthSessionException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseCookie;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.security.web.csrf.CsrfToken;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.UUID;
import com.securepay.service.AuthService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final AuthSessionService sessions;
    private final AuthSessionProperties properties;
    public static final String REFRESH_COOKIE="securepay_refresh";
    public record CsrfResponse(String token) {}

    public AuthController(
            AuthService authService,
            AuthSessionService sessions,AuthSessionProperties properties) {

        this.authService = authService;
        this.sessions=sessions;this.properties=properties;
    }

    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(
            @Valid @RequestBody RegisterRequest request) {

        UserResponse user = authService.register(request);

        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(user);
    }

    @GetMapping("/csrf")
    public ResponseEntity<CsrfResponse> csrf(CsrfToken token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new CsrfResponse(token.getToken()));
    }

    @PostMapping(value="/login",consumes="application/json")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request,HttpServletRequest http) {
        UserResponse user=authService.authenticate(request);
        var issued=sessions.login(user,cookie(http));
        return response(issued);
    }

    @PostMapping("/refresh")
    public ResponseEntity<AuthResponse> refresh(HttpServletRequest request,
            @RequestHeader(value="X-Session-Id",required=false) UUID expectedSession) {
        return response(sessions.refresh(cookie(request),expectedSession));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request,
            @RequestHeader(value="X-Session-Id",required=false) UUID expectedSession) {
        sessions.logout(cookie(request),expectedSession);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE,refreshCookie("",0).toString()).build();
    }
    private ResponseEntity<AuthResponse> response(AuthSessionService.Issued issued) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE,refreshCookie(issued.refreshToken(),issued.maxAge()).toString()).body(issued.auth());
    }
    private ResponseCookie refreshCookie(String value,long seconds) {
        return ResponseCookie.from(REFRESH_COOKIE,value).httpOnly(true).secure(properties.secureCookie())
            .sameSite("Strict").path("/api/auth").maxAge(Duration.ofSeconds(seconds)).build();
    }
    private String cookie(HttpServletRequest request) {
        String value=null;
        if(request.getCookies()!=null) for(var cookie:request.getCookies()) if(cookie.getName().equals(REFRESH_COOKIE)) {
            if(value!=null) throw new AuthSessionException();value=cookie.getValue();
        }
        return value;
    }
}
