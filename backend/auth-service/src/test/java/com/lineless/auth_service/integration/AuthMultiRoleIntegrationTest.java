package com.lineless.auth_service.integration;

import com.lineless.auth_service.config.AbstractRedisIntegrationTest;
import com.lineless.auth_service.dto.response.AuthResponse;
import com.lineless.auth_service.entity.User;
import com.lineless.auth_service.entity.UserRole;
import com.lineless.auth_service.entity.UserRoleAssignment;
import com.lineless.auth_service.entity.UserStatus;
import com.lineless.auth_service.repository.RefreshTokenRepository;
import com.lineless.auth_service.repository.UserIdentityRepository;
import com.lineless.auth_service.repository.UserRepository;
import com.lineless.auth_service.repository.UserRoleAssignmentRepository;
import com.lineless.auth_service.service.GoogleTokenService;
import com.lineless.auth_service.service.GoogleUserInfo;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class AuthMultiRoleIntegrationTest extends AbstractRedisIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("lineless_test")
                    .withUsername("test")
                    .withPassword("test");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserRoleAssignmentRepository userRoleAssignmentRepository;
    @Autowired
    private RefreshTokenRepository refreshTokenRepository;
    @Autowired
    private UserIdentityRepository userIdentityRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JwtDecoder jwtDecoder;
    @MockitoBean
    private GoogleTokenService googleTokenService;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @BeforeEach
    void cleanDatabase() {
        refreshTokenRepository.deleteAll();
        userIdentityRepository.deleteAll();
        userRoleAssignmentRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void loginAndRefreshShouldReturnSortedCurrentRolesInResponseAndJwt() throws Exception {
        User user = new User();
        user.setName("Multi Role User");
        user.setEmail("multirole@example.com");
        user.setPasswordHash(passwordEncoder.encode("Password123"));
        user.setStatus(UserStatus.ACTIVE);
        user.setEmailVerified(true);
        User savedUser = userRepository.saveAndFlush(user);

        userRoleAssignmentRepository.saveAndFlush(new UserRoleAssignment(savedUser, UserRole.USER));
        userRoleAssignmentRepository.saveAndFlush(new UserRoleAssignment(savedUser, UserRole.BUSINESS_ADMIN));

        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "email": "multirole@example.com",
                                    "password": "Password123"
                                }
                                """))
                .andExpect(status().isOk())
                .andReturn();

        AuthResponse loginResponse = objectMapper.readValue(
                loginResult.getResponse().getContentAsString(),
                AuthResponse.class
        );
        assertThat(loginResponse.user().roles())
                .containsExactly("BUSINESS_ADMIN", "USER");

        Jwt loginJwt = jwtDecoder.decode(loginResponse.accessToken());
        assertThat(loginJwt.getClaimAsStringList("roles"))
                .containsExactly("BUSINESS_ADMIN", "USER");

        Cookie refreshCookie = loginResult.getResponse().getCookie("lineless_refresh");
        assertThat(refreshCookie).isNotNull();

        userRoleAssignmentRepository.saveAndFlush(new UserRoleAssignment(savedUser, UserRole.ADMIN));

        MvcResult refreshResult = mockMvc.perform(post("/api/auth/refresh")
                        .with(csrf())
                        .cookie(refreshCookie))
                .andExpect(status().isOk())
                .andReturn();

        AuthResponse refreshResponse = objectMapper.readValue(
                refreshResult.getResponse().getContentAsString(),
                AuthResponse.class
        );
        assertThat(refreshResponse.user().roles())
                .containsExactly("ADMIN", "BUSINESS_ADMIN", "USER");

        Jwt refreshJwt = jwtDecoder.decode(refreshResponse.accessToken());
        assertThat(refreshJwt.getClaimAsStringList("roles"))
                .containsExactly("ADMIN", "BUSINESS_ADMIN", "USER");
    }

    @Test
    void googleLoginShouldReturnUserRoleInResponseAndJwt() throws Exception {
        when(googleTokenService.validateAndExtractUserInfo("google-id-token"))
                .thenReturn(new GoogleUserInfo(
                        "google-subject-1",
                        "googleuser@example.com",
                        "Google User"
                ));

        MvcResult result = mockMvc.perform(post("/api/auth/google")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "idToken": "google-id-token"
                                }
                                """))
                .andExpect(status().isOk())
                .andReturn();

        AuthResponse response = objectMapper.readValue(
                result.getResponse().getContentAsString(),
                AuthResponse.class
        );
        assertThat(response.user().roles()).containsExactly("USER");

        Jwt jwt = jwtDecoder.decode(response.accessToken());
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("USER");
    }
}
