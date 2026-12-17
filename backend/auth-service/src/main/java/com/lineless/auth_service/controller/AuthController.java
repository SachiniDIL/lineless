package com.lineless.auth_service.controller;

import com.lineless.auth_service.dto.request.*;
import com.lineless.auth_service.dto.response.AuthResponse;
import com.lineless.auth_service.dto.response.UserResponse;
import com.lineless.auth_service.dto.request.RoleManagementRequest;
import com.lineless.auth_service.entity.User;
import com.lineless.auth_service.entity.UserRole;
import com.lineless.auth_service.repository.UserRoleAssignmentRepository;
import com.lineless.auth_service.service.*;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import java.util.UUID;

import java.util.List;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Validated
public class AuthController {

    private final LoginService loginService;
    private final JwtService jwtService;
    private final RefreshTokenService refreshTokenService;
    private final RefreshTokenCookieService refreshTokenCookieService;
    private final GoogleAuthenticationService googleAuthenticationService;
    private final RegistrationWorkflowService registrationWorkflowService;
    private final ForgotPasswordService forgotPasswordService;
    private final ResetPasswordService resetPasswordService;
    private final UserRoleAssignmentRepository userRoleAssignmentRepository;
    private final UserRoleManagementService userRoleManagementService;
    private final com.lineless.auth_service.repository.UserRepository userRepository;

    @PutMapping("/admin/users/{userId}/roles")
    public ResponseEntity<Void> grantRole(@PathVariable UUID userId,
            @Valid @RequestBody RoleManagementRequest request,
            @AuthenticationPrincipal Jwt caller) {
        User grantedBy = userRepository.findById(UUID.fromString(caller.getSubject())).orElseThrow();
        userRoleManagementService.grant(userId, request.role(), grantedBy);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/admin/users/{userId}/roles")
    public ResponseEntity<Void> revokeRole(@PathVariable UUID userId,
            @Valid @RequestBody RoleManagementRequest request) {
        userRoleManagementService.revoke(userId, request.role());
        return ResponseEntity.noContent().build();
    }

    @Value("${app.auth.refresh-cookie.name}")
    private String refreshCookieName;

    @PostMapping("/register")
    public ResponseEntity<Void> register(
            @Valid @RequestBody RegisterRequest request,
            HttpServletRequest httpRequest) {

        registrationWorkflowService.register(
                request,
                httpRequest.getRemoteAddr()
        );

        return ResponseEntity.accepted().build();
    }


    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest) {

        var user = loginService.login(
                request,
                httpRequest.getRemoteAddr()
        );

        String refreshToken = refreshTokenService.createRefreshToken(user);
        AuthResponse response = buildAuthResponse(user);

        HttpHeaders headers = new HttpHeaders();
        refreshTokenCookieService.addRefreshTokenCookie(headers, refreshToken);

        return ResponseEntity.ok().headers(headers).body(response);
    }


    @PostMapping("/google")
    public ResponseEntity<AuthResponse> googleLogin(
            @Valid @RequestBody GoogleLoginRequest request) {

        // Authenticate using Google's verified identity.
        var user = googleAuthenticationService.authenticate(
                request.idToken()
        );

        // Create LineLess refresh token.
        String refreshToken = refreshTokenService.createRefreshToken(user);

        // Build the same response used by normal login.
        AuthResponse response = buildAuthResponse(user);

        // Store refresh token in an HttpOnly cookie.
        HttpHeaders headers = new HttpHeaders();
        refreshTokenCookieService.addRefreshTokenCookie(
                headers,
                refreshToken
        );

        return ResponseEntity.ok()
                .headers(headers)
                .body(response);
    }

    @PostMapping("/refresh")
    public ResponseEntity<AuthResponse> refresh(
            HttpServletRequest request) {

        String rawRefreshToken = null;

        // Read the refresh token from the HttpOnly cookie.
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (refreshCookieName.equals(cookie.getName())) {
                    rawRefreshToken = cookie.getValue();
                    break;
                }
            }
        }

        // Rotate the refresh token and retrieve its owner.
        var refreshResult =
                refreshTokenService.rotateRefreshToken(rawRefreshToken);

        var user = refreshResult.user();

        AuthResponse response = buildAuthResponse(user);

        // Send the replacement refresh token as an HttpOnly cookie.
        HttpHeaders headers = new HttpHeaders();
        refreshTokenCookieService.addRefreshTokenCookie(
                headers,
                refreshResult.refreshToken()
        );

        return ResponseEntity.ok()
                .headers(headers)
                .body(response);
    }

    private AuthResponse buildAuthResponse(User user) {
        List<UserRole> roles =
                userRoleAssignmentRepository.findRolesByUserId(user.getId());
        List<String> sortedRoleNames = roles.stream()
                .map(UserRole::name)
                .distinct()
                .sorted()
                .toList();
        String accessToken = jwtService.generateAccessToken(user, roles);

        return new AuthResponse(
                accessToken,
                "Bearer",
                jwtService.getAccessTokenExpiration(),
                new UserResponse(
                        user.getId(),
                        user.getName(),
                        user.getEmail(),
                        sortedRoleNames
                )
        );
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {

        String refreshToken = null;

        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (refreshCookieName.equals(cookie.getName())) {
                    refreshToken = cookie.getValue();
                    break;
                }
            }
        }

        refreshTokenService.revokeRefreshToken(refreshToken);

        HttpHeaders headers = new HttpHeaders();
        refreshTokenCookieService.clearRefreshTokenCookie(headers);

        return ResponseEntity.noContent()
                .headers(headers)
                .build();
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<Void> forgotPassword(
            @Valid @RequestBody ForgotPasswordRequest request,
            HttpServletRequest httpRequest) {

        forgotPasswordService.requestPasswordReset(
                request,
                httpRequest.getRemoteAddr()
        );

        return ResponseEntity.ok().build();
    }

    @PostMapping("/reset-password")
    public ResponseEntity<Void> resetPassword(
            @Valid @RequestBody ResetPasswordRequest request) {

        resetPasswordService.resetPassword(request);

        return ResponseEntity.noContent().build();
    }

}
