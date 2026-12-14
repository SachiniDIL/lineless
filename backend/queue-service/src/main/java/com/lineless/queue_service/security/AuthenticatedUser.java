package com.lineless.queue_service.security;

import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Component
public class AuthenticatedUser {

    public Collection<GrantedAuthority> getAuthorities() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)
                || !jwtAuthentication.isAuthenticated()) {
            throw new AuthenticationCredentialsNotFoundException(
                    "A validated JWT authentication is required"
            );
        }

        return List.copyOf(jwtAuthentication.getAuthorities());
    }

    public UUID getUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)) {
            throw new AuthenticationCredentialsNotFoundException(
                    "A validated JWT authentication is required"
            );
        }

        String subject = jwtAuthentication.getToken().getSubject();
        try {
            UUID userId = UUID.fromString(subject);
            if (!userId.toString().equals(subject)) {
                throw new IllegalArgumentException("JWT subject is not a canonical UUID");
            }
            return userId;
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new BadCredentialsException(
                    "Authenticated JWT subject is not a valid user UUID",
                    exception
            );
        }
    }
}
