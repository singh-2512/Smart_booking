package com.smartbooking.auth;

import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** HTTP layer for registration and login; business rules live in {@link AuthService}. */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /** 202: the account may or may not have been created; see {@link AuthResponses.RegistrationAccepted}. */
    @PostMapping("/register")
    public ResponseEntity<AuthResponses.RegistrationAccepted> register(@Valid @RequestBody RegisterRequest request) {
        authService.register(request);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(AuthResponses.RegistrationAccepted.INSTANCE);
    }

    /** Token responses must never be cached by browsers or proxies (RFC 6749 section 5.1). */
    @PostMapping("/login")
    public ResponseEntity<AuthResponses.TokenResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("Pragma", "no-cache")
                .body(authService.login(request));
    }
}
