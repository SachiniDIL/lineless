package com.lineless.queue_service.controller;

import com.lineless.queue_service.config.SecurityConfig;
import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.exception.BusinessAccessDeniedException;
import com.lineless.queue_service.exception.BusinessNotFoundException;
import com.lineless.queue_service.security.AuthenticatedUser;
import com.lineless.queue_service.service.BusinessService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.beans.BeanUtils;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(BusinessController.class)
@Import({SecurityConfig.class, AuthenticatedUser.class, BusinessControllerTest.JwtConverterConfig.class})
class BusinessControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private BusinessService businessService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void shouldCreateBusinessUsingAuthenticatedOwnerIdAndReturnCreatedResponse() throws Exception {
        UUID ownerId = UUID.randomUUID();
        SimpleGrantedAuthority platformAdmin = new SimpleGrantedAuthority("ROLE_ADMIN");
        List<SimpleGrantedAuthority> authorities = List.of(platformAdmin);
        Business business = createBusiness(ownerId, "Cafe", false);
        when(businessService.createBusiness(
                eq(ownerId), eq(authorities), eq("Cafe"), isNull(), isNull(), isNull(), isNull(),
                isNull(), eq(false)
        )).thenReturn(business);

        mockMvc.perform(post("/api/v1/businesses")
                        .with(jwt().jwt(token -> token.subject(ownerId.toString()))
                                .authorities(platformAdmin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Cafe","isPublic":false}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(business.getId().toString()))
                .andExpect(jsonPath("$.name").value("Cafe"))
                .andExpect(jsonPath("$.isPublic").value(false))
                .andExpect(jsonPath("$.ownerUserId").doesNotExist());

        verify(businessService).createBusiness(
                ownerId, authorities, "Cafe", null, null, null, null, null, false
        );
    }

    @Test
    void shouldRejectInvalidCreateRequestBeforeCallingService() throws Exception {
        mockMvc.perform(post("/api/v1/businesses")
                        .with(jwt().jwt(token -> token.subject(UUID.randomUUID().toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\" \"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(businessService);
    }

    @Test
    void shouldRequireAuthenticationForOwnerBusinessOperations() throws Exception {
        mockMvc.perform(get("/api/v1/businesses/mine"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/businesses")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Cafe\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldRejectAuthenticatedNonAdminWhenCreatingBusiness() throws Exception {
        mockMvc.perform(post("/api/v1/businesses")
                        .with(jwt().jwt(token -> token.subject(UUID.randomUUID().toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_USER")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Cafe\"}"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(businessService);
    }

    @Test
    void shouldListPublicBusinessesWithoutAuthentication() throws Exception {
        Business business = createBusiness(UUID.randomUUID(), "Public Cafe", true);
        when(businessService.getPublicBusinesses()).thenReturn(List.of(business));

        mockMvc.perform(get("/api/v1/businesses/public"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(business.getId().toString()))
                .andExpect(jsonPath("$[0].isPublic").value(true))
                .andExpect(jsonPath("$[0].ownerUserId").doesNotExist());
    }

    @Test
    void shouldListMyBusinessesUsingAuthenticatedOwnerId() throws Exception {
        UUID ownerId = UUID.randomUUID();
        Business business = createBusiness(ownerId, "My Cafe", false);
        SimpleGrantedAuthority businessAdmin = new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN");
        when(businessService.getBusinessesByOwner(ownerId, List.of(businessAdmin)))
                .thenReturn(List.of(business));

        mockMvc.perform(get("/api/v1/businesses/mine")
                        .with(jwt().jwt(token -> token.subject(ownerId.toString()))
                                .authorities(businessAdmin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].name").value("My Cafe"));

        verify(businessService).getBusinessesByOwner(ownerId, List.of(businessAdmin));
    }

    @Test
    void shouldReturnForbiddenWhenAuthenticatedUserHasNoActiveBusinessAdminAssignment()
            throws Exception {
        UUID userId = UUID.randomUUID();
        SimpleGrantedAuthority businessAdmin = new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN");
        when(businessService.getBusinessesByOwner(userId, List.of(businessAdmin)))
                .thenThrow(new BusinessAccessDeniedException());

        mockMvc.perform(get("/api/v1/businesses/mine")
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(businessAdmin)))
                .andExpect(status().isForbidden());

        verify(businessService).getBusinessesByOwner(userId, List.of(businessAdmin));
    }

    @Test
    void shouldAllowAnonymousAccessToPublicBusinessAndPassNoUserId() throws Exception {
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), "Public Cafe", true);
        when(businessService.getBusinessVisibleToUser(businessId, null)).thenReturn(business);

        mockMvc.perform(get("/api/v1/businesses/{businessId}", businessId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Public Cafe"));

        verify(businessService).getBusinessVisibleToUser(businessId, null);
    }

    @Test
    void shouldReturnNotFoundWhenCreatorRequestsPrivateBusiness() throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        when(businessService.getBusinessVisibleToUser(businessId, ownerId))
                .thenThrow(new BusinessNotFoundException(businessId));

        mockMvc.perform(get("/api/v1/businesses/{businessId}", businessId)
                        .with(jwt().jwt(token -> token.subject(ownerId.toString()))))
                .andExpect(status().isNotFound());

        verify(businessService).getBusinessVisibleToUser(businessId, ownerId);
    }

    @Test
    void shouldUpdateBusinessUsingAuthenticatedOwnerId() throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(ownerId, "Updated Cafe", true);
        SimpleGrantedAuthority businessAdmin = new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN");
        when(businessService.updateBusiness(
                eq(businessId), eq(ownerId), eq(List.of(businessAdmin)),
                eq("Updated Cafe"), isNull(), isNull(),
                isNull(), isNull(), isNull(), eq(true)
        )).thenReturn(business);

        mockMvc.perform(put("/api/v1/businesses/{businessId}", businessId)
                        .with(jwt().jwt(token -> token.subject(ownerId.toString()))
                                .authorities(businessAdmin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Updated Cafe\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Updated Cafe"));

        verify(businessService).updateBusiness(
                businessId, ownerId, List.of(businessAdmin),
                "Updated Cafe", null, null, null, null, null, true
        );
    }

    @Test
    void shouldDeleteBusinessUsingAuthenticatedOwnerId() throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        SimpleGrantedAuthority platformAdmin = new SimpleGrantedAuthority("ROLE_ADMIN");

        mockMvc.perform(delete("/api/v1/businesses/{businessId}", businessId)
                        .with(jwt().jwt(token -> token.subject(ownerId.toString()))
                                .authorities(platformAdmin)))
                .andExpect(status().isNoContent());

        verify(businessService).deleteBusiness(businessId, ownerId, List.of(platformAdmin));
    }

    @Test
    void shouldRejectBusinessAdminFromDeletingBusiness() throws Exception {
        mockMvc.perform(delete("/api/v1/businesses/{businessId}", UUID.randomUUID())
                        .with(jwt().jwt(token -> token.subject(UUID.randomUUID().toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN"))))
                .andExpect(status().isForbidden());

        verifyNoInteractions(businessService);
    }

    @Test
    void shouldRejectUnauthenticatedBusinessDeletion() throws Exception {
        mockMvc.perform(delete("/api/v1/businesses/{businessId}", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(businessService);
    }

    private Business createBusiness(UUID ownerId, String name, boolean isPublic) {
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setId(UUID.randomUUID());
        business.setCreatedByUserId(ownerId);
        business.setName(name);
        business.setDescription("A business");
        business.setCategory("Cafe");
        business.setAddress("Main Street");
        business.setPhone("555-0100");
        business.setTimezone("Asia/Colombo");
        business.setPublic(isPublic);
        business.setCreatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        business.setUpdatedAt(Instant.parse("2026-01-02T00:00:00Z"));
        return business;
    }

    @TestConfiguration
    static class JwtConverterConfig {

        @Bean
        JwtAuthenticationConverter jwtAuthenticationConverter() {
            return new JwtAuthenticationConverter();
        }
    }
}
