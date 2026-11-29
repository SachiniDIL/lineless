package com.lineless.queue_service.config;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtConfigTest {

    private static final String ISSUER = "https://lineless-auth";
    private static final String AUDIENCE = "lineless-api";

    private final JwtConfig jwtConfig = new JwtConfig();
    private KeyPair keyPair;
    private JwtDecoder decoder;

    @BeforeEach
    void setUp() throws Exception {
        keyPair = generateRsaKeyPair();
        decoder = jwtConfig.jwtDecoder((RSAPublicKey) keyPair.getPublic(), ISSUER, AUDIENCE);
    }

    @Test
    void shouldLoadPublicKeyFromX509PemFile(@TempDir Path tempDirectory) throws Exception {
        Path publicKeyFile = tempDirectory.resolve("jwt-public.pem");
        String encodedKey = Base64.getMimeEncoder(64, new byte[]{'\n'})
                .encodeToString(keyPair.getPublic().getEncoded());
        Files.writeString(publicKeyFile,
                "-----BEGIN PUBLIC KEY-----\n" + encodedKey + "\n-----END PUBLIC KEY-----\n");

        RSAPublicKey loadedKey = jwtConfig.jwtPublicKey(publicKeyFile.toString());

        assertThat(loadedKey.getEncoded()).containsExactly(keyPair.getPublic().getEncoded());
    }

    @Test
    void shouldAcceptCanonicalUuidSubjectAndValidateIssuerAndAudience() {
        UUID userId = UUID.randomUUID();
        String token = createToken(keyPair, userId.toString(), ISSUER, AUDIENCE,
                Instant.now().plusSeconds(300), List.of("USER"));

        Jwt jwt = decoder.decode(token);

        assertThat(jwt.getSubject()).isEqualTo(userId.toString());
        assertThat(jwt.getIssuer().toString()).isEqualTo(ISSUER);
        assertThat(jwt.getAudience()).containsExactly(AUDIENCE);
    }

    @Test
    void shouldRejectJwtWithMissingSubject() {
        assertInvalidSubject(null);
    }

    @Test
    void shouldRejectJwtWithBlankSubject() {
        assertInvalidSubject("  ");
    }

    @Test
    void shouldRejectJwtWithMalformedUuidSubject() {
        assertInvalidSubject("not-a-uuid");
    }

    @Test
    void shouldRejectJwtWithNonCanonicalUuidSubject() {
        assertInvalidSubject("1-1-1-1-1");
    }

    @Test
    void shouldRejectJwtWithInvalidSignature() throws Exception {
        KeyPair otherKeyPair = generateRsaKeyPair();
        String token = createToken(otherKeyPair, UUID.randomUUID().toString(), ISSUER,
                AUDIENCE, Instant.now().plusSeconds(300), List.of("USER"));

        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void shouldRejectJwtWithWrongIssuer() {
        String token = createToken(keyPair, UUID.randomUUID().toString(), "https://wrong-issuer",
                AUDIENCE, Instant.now().plusSeconds(300), List.of("USER"));

        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void shouldRejectJwtWithWrongAudience() {
        String token = createToken(keyPair, UUID.randomUUID().toString(), ISSUER,
                "another-api", Instant.now().plusSeconds(300), List.of("USER"));

        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void shouldRejectExpiredJwt() {
        String token = createToken(keyPair, UUID.randomUUID().toString(), ISSUER,
                AUDIENCE, Instant.now().minusSeconds(120), List.of("USER"));

        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void shouldConvertUserAndAdminRolesToRoleAuthorities() {
        String token = createToken(keyPair, UUID.randomUUID().toString(), ISSUER,
                AUDIENCE, Instant.now().plusSeconds(300), List.of("USER", "ADMIN"));
        Jwt jwt = decoder.decode(token);
        JwtAuthenticationConverter converter = jwtConfig.jwtAuthenticationConverter();

        assertThat(converter.convert(jwt).getAuthorities())
                .extracting(authority -> authority.getAuthority())
                .contains("ROLE_USER", "ROLE_ADMIN");
    }

    private String createToken(
            KeyPair signingKeyPair,
            String subject,
            String issuer,
            String audience,
            Instant expiresAt,
            List<String> roles
    ) {
        RSAPublicKey publicKey = (RSAPublicKey) signingKeyPair.getPublic();
        RSAPrivateKey privateKey = (RSAPrivateKey) signingKeyPair.getPrivate();
        RSAKey rsaKey = new RSAKey.Builder(publicKey).privateKey(privateKey).build();
        JWKSource<SecurityContext> jwkSource =
                new ImmutableJWKSet<>(new JWKSet(rsaKey));
        JwtEncoder encoder = new NimbusJwtEncoder(jwkSource);

        Instant now = Instant.now();
        Instant issuedAt = expiresAt.isBefore(now) ? expiresAt.minusSeconds(300) : now;
        JwtClaimsSet.Builder claimsBuilder = JwtClaimsSet.builder()
                .issuer(issuer)
                .audience(List.of(audience))
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .claim("roles", roles);
        if (subject != null) {
            claimsBuilder.subject(subject);
        }
        JwtClaimsSet claims = claimsBuilder.build();
        JwsHeader headers = JwsHeader.with(SignatureAlgorithm.RS256).build();
        return encoder.encode(JwtEncoderParameters.from(headers, claims)).getTokenValue();
    }

    private void assertInvalidSubject(String subject) {
        String token = createToken(keyPair, subject, ISSUER, AUDIENCE,
                Instant.now().plusSeconds(300), List.of("USER"));

        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(JwtValidationException.class)
                .satisfies(exception -> assertThat(
                        ((JwtValidationException) exception).getErrors()
                ).extracting(error -> error.getErrorCode()).contains("invalid_token"));
    }

    private KeyPair generateRsaKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }
}
