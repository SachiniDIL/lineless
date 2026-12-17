package com.lineless.auth_service.integration;

import com.lineless.auth_service.config.AbstractRedisIntegrationTest;
import com.lineless.auth_service.dto.response.AuthResponse;
import com.lineless.auth_service.entity.*;
import com.lineless.auth_service.repository.*;
import com.lineless.auth_service.service.JwtService;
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
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers @SpringBootTest @AutoConfigureMockMvc
class UserRoleManagementIntegrationTest extends AbstractRedisIntegrationTest {
    @Container static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("lineless_test").withUsername("test").withPassword("test");
    @DynamicPropertySource static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",postgres::getJdbcUrl); r.add("spring.datasource.username",postgres::getUsername); r.add("spring.datasource.password",postgres::getPassword);
    }
    @Autowired MockMvc mvc; @Autowired ObjectMapper mapper; @Autowired UserRepository users;
    @Autowired UserRoleAssignmentRepository assignments; @Autowired RefreshTokenRepository tokens;
    @Autowired UserIdentityRepository identities; @Autowired PasswordEncoder encoder;
    @Autowired JwtService jwtService; @Autowired @Qualifier("jwtDecoder") JwtDecoder decoder;
    User admin, target, ordinary;
    @BeforeEach void clean() {
        tokens.deleteAll(); identities.deleteAll(); assignments.deleteAll(); users.deleteAll();
        admin=create("admin@roles.test"); target=create("target@roles.test"); ordinary=create("user@roles.test");
        assignments.save(new UserRoleAssignment(admin,UserRole.USER)); assignments.save(new UserRoleAssignment(admin,UserRole.ADMIN));
        assignments.save(new UserRoleAssignment(target,UserRole.USER)); assignments.save(new UserRoleAssignment(ordinary,UserRole.USER));
    }
    User create(String email) { User u=new User(); u.setName("Test"); u.setEmail(email); u.setPasswordHash(encoder.encode("Password123")); u.setStatus(UserStatus.ACTIVE); u.setEmailVerified(true); return users.saveAndFlush(u); }
    String bearer(User u, List<UserRole> roles) { return "Bearer "+jwtService.generateAccessToken(u,roles); }
    String path() { return "/api/auth/admin/users/"+target.getId()+"/roles"; }
    String body(String role) { return "{\"role\":\""+role+"\"}"; }

    @Test void adminCanGrantAndRevokeEveryPrivilegedRole() throws Exception {
        for(String role: List.of("ADMIN","BUSINESS_ADMIN","QUEUE_ADMIN")) {
            mvc.perform(put(path()).with(csrf()).header("Authorization",bearer(admin,List.of(UserRole.USER,UserRole.ADMIN))).contentType(MediaType.APPLICATION_JSON).content(body(role))).andExpect(status().isNoContent());
            assertThat(assignments.findRolesByUserId(target.getId())).contains(UserRole.valueOf(role));
            mvc.perform(delete(path()).with(csrf()).header("Authorization",bearer(admin,List.of(UserRole.USER,UserRole.ADMIN))).contentType(MediaType.APPLICATION_JSON).content(body(role))).andExpect(status().isNoContent());
            assertThat(assignments.findRolesByUserId(target.getId())).doesNotContain(UserRole.valueOf(role));
        }
    }
    @Test void rejectsNonAdminUnauthenticatedUnknownAndUserRoleRequests() throws Exception {
        mvc.perform(put(path()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body("ADMIN"))).andExpect(status().isUnauthorized());
        mvc.perform(put(path()).with(csrf()).header("Authorization",bearer(ordinary,List.of(UserRole.USER))).contentType(MediaType.APPLICATION_JSON).content(body("ADMIN"))).andExpect(status().isForbidden());
        mvc.perform(delete(path()).with(csrf()).header("Authorization",bearer(ordinary,List.of(UserRole.USER))).contentType(MediaType.APPLICATION_JSON).content(body("ADMIN"))).andExpect(status().isForbidden());
        String auth=bearer(admin,List.of(UserRole.ADMIN,UserRole.USER));
        mvc.perform(put("/api/auth/admin/users/"+UUID.randomUUID()+"/roles").with(csrf()).header("Authorization",auth).contentType(MediaType.APPLICATION_JSON).content(body("ADMIN"))).andExpect(status().isNotFound());
        mvc.perform(put(path()).with(csrf()).header("Authorization",auth).contentType(MediaType.APPLICATION_JSON).content(body("USER"))).andExpect(status().isBadRequest());
        mvc.perform(delete(path()).with(csrf()).header("Authorization",auth).contentType(MediaType.APPLICATION_JSON).content(body("USER"))).andExpect(status().isBadRequest());
    }
    @Test void duplicateGrantAndUnassignedRevocationAreNoOps() throws Exception {
        String auth=bearer(admin,List.of(UserRole.ADMIN)); String b=body("BUSINESS_ADMIN");
        for(int i=0;i<2;i++) mvc.perform(put(path()).with(csrf()).header("Authorization",auth).contentType(MediaType.APPLICATION_JSON).content(b)).andExpect(status().isNoContent());
        assertThat(assignments.findRolesByUserId(target.getId()).stream().filter(r->r==UserRole.BUSINESS_ADMIN).count()).isEqualTo(1);
        mvc.perform(delete(path()).with(csrf()).header("Authorization",auth).contentType(MediaType.APPLICATION_JSON).content(body("QUEUE_ADMIN"))).andExpect(status().isNoContent());
        assertThat(assignments.findRolesByUserId(target.getId())).containsExactlyInAnyOrder(UserRole.USER,UserRole.BUSINESS_ADMIN);
    }
    @Test void roleChangesAppearInLaterLoginResponsesAndJwt() throws Exception {
        String auth=bearer(admin,List.of(UserRole.ADMIN,UserRole.USER));
        mvc.perform(put(path()).with(csrf()).header("Authorization",auth).contentType(MediaType.APPLICATION_JSON).content(body("BUSINESS_ADMIN"))).andExpect(status().isNoContent());
        MvcResult login=mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"target@roles.test\",\"password\":\"Password123\"}")).andExpect(status().isOk()).andReturn();
        AuthResponse response=mapper.readValue(login.getResponse().getContentAsString(),AuthResponse.class);
        assertThat(response.user().roles()).containsExactly("BUSINESS_ADMIN","USER");
        Jwt jwt=decoder.decode(response.accessToken()); assertThat(jwt.getClaimAsStringList("roles")).containsExactly("BUSINESS_ADMIN","USER");
        mvc.perform(delete(path()).with(csrf()).header("Authorization",auth).contentType(MediaType.APPLICATION_JSON).content(body("BUSINESS_ADMIN"))).andExpect(status().isNoContent());
        MvcResult next=mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"target@roles.test\",\"password\":\"Password123\"}")).andExpect(status().isOk()).andReturn();
        AuthResponse nextResponse=mapper.readValue(next.getResponse().getContentAsString(),AuthResponse.class);
        assertThat(nextResponse.user().roles()).containsExactly("USER");
        assertThat(decoder.decode(nextResponse.accessToken()).getClaimAsStringList("roles")).containsExactly("USER");
    }
}
