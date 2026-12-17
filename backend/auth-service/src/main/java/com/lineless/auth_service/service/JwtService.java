
package com.lineless.auth_service.service;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import com.lineless.auth_service.entity.User;
import com.lineless.auth_service.entity.UserRole;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

    private final JwtEncoder jwtEncoder;
    private final String issuer;
    private final String audience;
    private final long accessTokenExpiration;

    public JwtService(
            JwtEncoder jwtEncoder,
            @Value("${app.jwt.issuer}") String issuer,
            @Value("${app.jwt.audience}") String audience,
            @Value("${app.jwt.access-token-expiration}") long accessTokenExpiration) {

        this.jwtEncoder = jwtEncoder;
        this.issuer = issuer;
        this.audience = audience;
        this.accessTokenExpiration = accessTokenExpiration;
    }

    public String generateAccessToken(User user, Collection<UserRole> roles) {

        Instant now = Instant.now();
        List<String> sortedRoles = roles == null
                ? List.of()
                : roles.stream()
                        .map(UserRole::name)
                        .distinct()
                        .sorted()
                        .toList();

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(user.getId().toString())
                .audience(List.of(audience))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(accessTokenExpiration))
                .id(UUID.randomUUID().toString())
                .claim("roles", sortedRoles)
                .build();

        return jwtEncoder.encode(
                JwtEncoderParameters.from(claims)
        ).getTokenValue();
    }

    public long getAccessTokenExpiration() {
        return accessTokenExpiration;
    }
}
