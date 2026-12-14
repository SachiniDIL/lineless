package com.lineless.queue_service.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.Collection;
import java.util.List;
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

    @Test
    void shouldReturnAuthoritiesFromAuthenticatedJwt() {
        setAuthenticatedJwtWithAuthorities(
                new SimpleGrantedAuthority("ROLE_USER"),
                new SimpleGrantedAuthority("ROLE_QUEUE_ADMIN")
        );

        assertThat(authenticatedUser.getAuthorities())
                .extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_USER", "ROLE_QUEUE_ADMIN");
    }

    @Test
    void shouldReturnEmptyAuthoritiesWhenAuthenticatedJwtHasNoAuthorities() {
        Jwt jwt = Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .subject(UUID.randomUUID().toString())
                .build();

        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of()) {
                    @Override
                    public boolean isAuthenticated() {
                        return true;
                    }
                }
        );

        assertThat(authenticatedUser.getAuthorities()).isEmpty();
    }

    @Test
    void shouldReturnAnUnmodifiableAuthoritiesCollection() {
        setAuthenticatedJwtWithAuthorities(new SimpleGrantedAuthority("ROLE_ADMIN"));

        Collection<GrantedAuthority> authorities = authenticatedUser.getAuthorities();

        assertThatThrownBy(() -> authorities.add(new SimpleGrantedAuthority("ROLE_USER")))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void shouldRejectAuthoritiesWhenThereIsNoAuthenticatedJwt() {
        assertThatThrownBy(authenticatedUser::getAuthorities)
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }

    @Test
    void shouldRejectAuthoritiesForUnexpectedAuthenticationType() {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        "user",
                        "credentials",
                        List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                )
        );

        assertThatThrownBy(authenticatedUser::getAuthorities)
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }

    @Test
    void shouldRejectAuthoritiesForUnauthenticatedJwt() {
        Jwt jwt = Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .subject(UUID.randomUUID().toString())
                .build();

        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt)
        );

        assertThatThrownBy(authenticatedUser::getAuthorities)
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

    private void setAuthenticatedJwtWithAuthorities(SimpleGrantedAuthority... authorities) {
        Jwt jwt = Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .subject(UUID.randomUUID().toString())
                .build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(authorities))
        );
    }
}
