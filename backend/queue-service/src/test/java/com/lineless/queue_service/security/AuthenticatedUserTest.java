package com.lineless.queue_service.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthenticatedUserTest {

    private final AuthenticatedUser authenticatedUser = new AuthenticatedUser();

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void shouldExtractUserUuidFromAuthenticatedJwtSubject() {
        UUID userId = UUID.randomUUID();
        setAuthenticatedJwtSubject(userId.toString());

        assertThat(authenticatedUser.getUserId()).isEqualTo(userId);
    }

    @Test
    void shouldRejectInvalidUuidSubject() {
        setAuthenticatedJwtSubject("not-a-uuid");

        assertThatThrownBy(authenticatedUser::getUserId)
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void shouldRejectNonCanonicalUuidSubject() {
        setAuthenticatedJwtSubject("1-1-1-1-1");

        assertThatThrownBy(authenticatedUser::getUserId)
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void shouldRejectWhenThereIsNoAuthenticatedJwt() {
        assertThatThrownBy(authenticatedUser::getUserId)
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }

    private void setAuthenticatedJwtSubject(String subject) {
        Jwt jwt = Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .subject(subject)
                .build();
        SecurityContextHolder.getContext()
                .setAuthentication(new JwtAuthenticationToken(jwt));
    }
}
