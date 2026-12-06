package com.lineless.queue_service.controller;

import com.lineless.queue_service.config.SecurityConfig;
import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.exception.BusinessAccessDeniedException;
import com.lineless.queue_service.exception.BusinessNotFoundException;
import com.lineless.queue_service.exception.QueueAccessDeniedException;
import com.lineless.queue_service.security.AuthenticatedUser;
import com.lineless.queue_service.service.QueueService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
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

@WebMvcTest(QueueController.class)
@Import({SecurityConfig.class, AuthenticatedUser.class, QueueControllerTest.JwtConverterConfig.class})
class QueueControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private QueueService queueService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void shouldCreateQueueUsingAuthenticatedUserIdAndAuthorities() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        SimpleGrantedAuthority businessAdmin = new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN");
        Queue queue = createQueue(businessId, "Main Queue", true);
        when(queueService.createQueue(
                eq(businessId), eq(userId), eq(List.of(businessAdmin)),
                eq("Main Queue"), isNull(), isNull(),
                eq(25), eq(10), eq(true)
        )).thenReturn(queue);

        mockMvc.perform(post("/api/v1/businesses/{businessId}/queues", businessId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(businessAdmin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Main Queue","maxCapacity":25,"averageServiceTimeMinutes":10}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(queue.getId().toString()))
                .andExpect(jsonPath("$.businessId").value(businessId.toString()))
                .andExpect(jsonPath("$.name").value("Main Queue"))
                .andExpect(jsonPath("$.maxCapacity").value(25))
                .andExpect(jsonPath("$.averageServiceTimeMinutes").value(10))
                .andExpect(jsonPath("$.isActive").value(true));

        verify(queueService).createQueue(
                businessId, userId, List.of(businessAdmin),
                "Main Queue", null, null, 25, 10, true
        );
    }

    @Test
    void shouldReturnForbiddenWhenCreateQueueIsUnauthorized() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        SimpleGrantedAuthority businessAdmin = new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN");
        when(queueService.createQueue(
                eq(businessId), eq(userId), eq(List.of(businessAdmin)),
                eq("Main Queue"), isNull(), isNull(),
                eq(25), eq(10), eq(true)
        )).thenThrow(new BusinessAccessDeniedException(businessId));

        mockMvc.perform(post("/api/v1/businesses/{businessId}/queues", businessId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(businessAdmin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Main Queue","maxCapacity":25,"averageServiceTimeMinutes":10}
                                """))
                .andExpect(status().isForbidden());

        verify(queueService).createQueue(
                businessId, userId, List.of(businessAdmin),
                "Main Queue", null, null, 25, 10, true
        );
    }

    @Test
    void shouldRejectInvalidCreateRequestBeforeCallingService() throws Exception {
        mockMvc.perform(post("/api/v1/businesses/{businessId}/queues", UUID.randomUUID())
                        .with(jwt().jwt(token -> token.subject(UUID.randomUUID().toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\" \",\"maxCapacity\":0}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(queueService);
    }

    @Test
    void shouldListVisibleQueuesUsingAuthenticatedUserId() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Queue queue = createQueue(businessId, "Public Queue", false);
        when(queueService.getQueuesVisibleToUser(businessId, userId)).thenReturn(List.of(queue));

        mockMvc.perform(get("/api/v1/businesses/{businessId}/queues", businessId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].businessId").value(businessId.toString()))
                .andExpect(jsonPath("$[0].isActive").value(false));

        verify(queueService).getQueuesVisibleToUser(businessId, userId);
    }

    @Test
    void shouldAllowAnonymousRequestToListVisibleQueuesAndPassNullUserId() throws Exception {
        UUID businessId = UUID.randomUUID();
        Queue queue = createQueue(businessId, "Public Queue", true);
        when(queueService.getQueuesVisibleToUser(businessId, null)).thenReturn(List.of(queue));

        mockMvc.perform(get("/api/v1/businesses/{businessId}/queues", businessId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].name").value("Public Queue"));

        verify(queueService).getQueuesVisibleToUser(businessId, null);
    }

    @Test
    void shouldReturnNotFoundWhenCreatorRequestsQueuesOfPrivateBusiness() throws Exception {
        UUID creatorId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        when(queueService.getQueuesVisibleToUser(businessId, creatorId))
                .thenThrow(new BusinessNotFoundException(businessId));

        mockMvc.perform(get("/api/v1/businesses/{businessId}/queues", businessId)
                        .with(jwt().jwt(token -> token.subject(creatorId.toString()))))
                .andExpect(status().isNotFound());

        verify(queueService).getQueuesVisibleToUser(businessId, creatorId);
    }

    @Test
    void shouldListActiveQueuesUsingAuthenticatedUserId() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        SimpleGrantedAuthority queueAdmin = new SimpleGrantedAuthority("ROLE_QUEUE_ADMIN");
        Queue queue = createQueue(businessId, "Active Queue", true);
        when(queueService.getActiveQueuesByBusiness(
                businessId, userId, List.of(queueAdmin)
        )).thenReturn(List.of(queue));

        mockMvc.perform(get("/api/v1/businesses/{businessId}/queues/active", businessId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(queueAdmin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].name").value("Active Queue"));

        verify(queueService).getActiveQueuesByBusiness(
                businessId, userId, List.of(queueAdmin)
        );
    }

    @Test
    void shouldReturnForbiddenWhenActiveQueueListingIsUnauthorized() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        SimpleGrantedAuthority platformAdmin = new SimpleGrantedAuthority("ROLE_ADMIN");
        when(queueService.getActiveQueuesByBusiness(
                businessId, userId, List.of(platformAdmin)
        )).thenThrow(new BusinessAccessDeniedException(businessId));

        mockMvc.perform(get("/api/v1/businesses/{businessId}/queues/active", businessId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(platformAdmin)))
                .andExpect(status().isForbidden());

        verify(queueService).getActiveQueuesByBusiness(
                businessId, userId, List.of(platformAdmin)
        );
    }

    @Test
    void shouldUpdateQueueUsingAuthenticatedUserIdAndAuthorities() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        SimpleGrantedAuthority businessAdmin = new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN");
        Queue queue = createQueue(UUID.randomUUID(), "Updated Queue", false);
        queue.setId(queueId);
        when(queueService.updateQueue(
                eq(queueId), eq(userId), eq(List.of(businessAdmin)),
                eq("Updated Queue"), isNull(), isNull(),
                eq(30), eq(12), eq(false)
        )).thenReturn(queue);

        mockMvc.perform(put("/api/v1/queues/{queueId}", queueId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(businessAdmin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Updated Queue","maxCapacity":30,
                                 "averageServiceTimeMinutes":12,"isActive":false}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(queueId.toString()))
                .andExpect(jsonPath("$.isActive").value(false));

        verify(queueService).updateQueue(
                queueId, userId, List.of(businessAdmin),
                "Updated Queue", null, null, 30, 12, false
        );
    }

    @Test
    void shouldReturnForbiddenWhenUpdateQueueIsUnauthorized() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        SimpleGrantedAuthority queueAdmin = new SimpleGrantedAuthority("ROLE_QUEUE_ADMIN");
        when(queueService.updateQueue(
                eq(queueId), eq(userId), eq(List.of(queueAdmin)),
                eq("Updated Queue"), isNull(), isNull(),
                eq(30), eq(12), eq(false)
        )).thenThrow(new QueueAccessDeniedException(queueId));

        mockMvc.perform(put("/api/v1/queues/{queueId}", queueId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(queueAdmin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Updated Queue","maxCapacity":30,
                                 "averageServiceTimeMinutes":12,"isActive":false}
                                """))
                .andExpect(status().isForbidden());

        verify(queueService).updateQueue(
                queueId, userId, List.of(queueAdmin),
                "Updated Queue", null, null, 30, 12, false
        );
    }

    @Test
    void shouldActivateAndDeactivateQueueWithNoContentResponses() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        SimpleGrantedAuthority queueAdmin = new SimpleGrantedAuthority("ROLE_QUEUE_ADMIN");

        mockMvc.perform(post("/api/v1/queues/{queueId}/activate", queueId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(queueAdmin)))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/api/v1/queues/{queueId}/deactivate", queueId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(queueAdmin)))
                .andExpect(status().isNoContent());

        verify(queueService).activateQueue(queueId, userId, List.of(queueAdmin));
        verify(queueService).deactivateQueue(queueId, userId, List.of(queueAdmin));
    }

    @Test
    void shouldReturnForbiddenWhenActivateOrDeactivateIsUnauthorized() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        SimpleGrantedAuthority platformAdmin = new SimpleGrantedAuthority("ROLE_ADMIN");
        when(queueService.activateQueue(queueId, userId, List.of(platformAdmin)))
                .thenThrow(new QueueAccessDeniedException(queueId));
        when(queueService.deactivateQueue(queueId, userId, List.of(platformAdmin)))
                .thenThrow(new QueueAccessDeniedException(queueId));

        mockMvc.perform(post("/api/v1/queues/{queueId}/activate", queueId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(platformAdmin)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/queues/{queueId}/deactivate", queueId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(platformAdmin)))
                .andExpect(status().isForbidden());
    }

    @Test
    void shouldDeleteQueueWithNoContentResponseUsingAuthenticatedUserIdAndAuthorities()
            throws Exception {
        UUID userId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        SimpleGrantedAuthority businessAdmin = new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN");

        mockMvc.perform(delete("/api/v1/queues/{queueId}", queueId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(businessAdmin)))
                .andExpect(status().isNoContent());

        verify(queueService).deleteQueue(queueId, userId, List.of(businessAdmin));
    }

    @Test
    void shouldReturnForbiddenWhenDeleteQueueIsUnauthorized() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        SimpleGrantedAuthority businessAdmin = new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN");
        doThrow(new QueueAccessDeniedException(queueId))
                .when(queueService)
                .deleteQueue(queueId, userId, List.of(businessAdmin));

        mockMvc.perform(delete("/api/v1/queues/{queueId}", queueId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(businessAdmin)))
                .andExpect(status().isForbidden());

        verify(queueService).deleteQueue(queueId, userId, List.of(businessAdmin));
    }

    @Test
    void shouldRequireAuthenticationForQueueEndpoints() throws Exception {
        UUID businessId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/businesses/{businessId}/queues/active", businessId))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/businesses/{businessId}/queues", businessId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(put("/api/v1/queues/{queueId}", queueId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/queues/{queueId}/activate", queueId))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/queues/{queueId}/deactivate", queueId))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/v1/queues/{queueId}", queueId))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(queueService);
    }

    private Queue createQueue(UUID businessId, String name, boolean isActive) {
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setId(businessId);
        business.setCreatedByUserId(UUID.randomUUID());
        business.setName("Business");
        business.setTimezone("Asia/Colombo");

        Queue queue = BeanUtils.instantiateClass(Queue.class);
        queue.setId(UUID.randomUUID());
        queue.setBusiness(business);
        queue.setName(name);
        queue.setDescription("Queue description");
        queue.setTicketPrefix("Q");
        queue.setMaxCapacity(25);
        queue.setAverageServiceTimeMinutes(10);
        queue.setActive(isActive);
        queue.setCreatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        queue.setUpdatedAt(Instant.parse("2026-01-02T00:00:00Z"));
        return queue;
    }

    @TestConfiguration
    static class JwtConverterConfig {

        @Bean
        JwtAuthenticationConverter jwtAuthenticationConverter() {
            return new JwtAuthenticationConverter();
        }
    }
}
