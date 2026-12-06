package com.lineless.queue_service.controller;

import com.lineless.queue_service.config.SecurityConfig;
import com.lineless.queue_service.entity.QueueEntry;
import com.lineless.queue_service.enums.QueueEntryStatus;
import com.lineless.queue_service.exception.QueueAccessDeniedException;
import com.lineless.queue_service.security.AuthenticatedUser;
import com.lineless.queue_service.service.QueueEntryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(QueueEntryController.class)
@Import({SecurityConfig.class, AuthenticatedUser.class,
        QueueEntryControllerTest.JwtConverterConfig.class})
class QueueEntryControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private QueueEntryService queueEntryService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void shouldJoinQueueAndReturnCustomerEntryResponse() throws Exception {
        UUID sessionId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        QueueEntry entry = createEntry();
        when(queueEntryService.joinQueue(sessionId, customerId)).thenReturn(entry);

        mockMvc.perform(post("/api/v1/sessions/{sessionId}/entries", sessionId)
                        .with(jwt().jwt(token -> token.subject(customerId.toString()))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.entryId").value(entry.getId().toString()))
                .andExpect(jsonPath("$.ticketNumber").value(7))
                .andExpect(jsonPath("$.ticketCode").value("Q007"))
                .andExpect(jsonPath("$.status").value("WAITING"))
                .andExpect(jsonPath("$.joinedAt").value("2026-12-01T09:00:00Z"))
                .andExpect(jsonPath("$.calledAt").doesNotExist())
                .andExpect(jsonPath("$.completedAt").doesNotExist())
                .andExpect(jsonPath("$.customerUserId").doesNotExist());

        verify(queueEntryService).joinQueue(sessionId, customerId);
    }

    @Test
    void shouldLeaveQueueAndReturnCustomerEntryResponse() throws Exception {
        UUID sessionId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        QueueEntry entry = createEntry();
        entry.setId(entryId);
        entry.setStatus(QueueEntryStatus.LEFT);
        when(queueEntryService.leaveQueue(sessionId, entryId, customerId)).thenReturn(entry);

        mockMvc.perform(post(
                        "/api/v1/sessions/{sessionId}/entries/{entryId}/leave",
                        sessionId,
                        entryId
                ).with(jwt().jwt(token -> token.subject(customerId.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entryId").value(entryId.toString()))
                .andExpect(jsonPath("$.ticketNumber").value(7))
                .andExpect(jsonPath("$.ticketCode").value("Q007"))
                .andExpect(jsonPath("$.status").value("LEFT"))
                .andExpect(jsonPath("$.customerUserId").doesNotExist());

        verify(queueEntryService).leaveQueue(sessionId, entryId, customerId);
    }

    @Test
    void shouldCallCompleteSkipAndRecallWithAuthenticatedIdentityAndAuthorities()
            throws Exception {
        UUID sessionId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        SimpleGrantedAuthority queueAdmin = new SimpleGrantedAuthority("ROLE_QUEUE_ADMIN");
        List<SimpleGrantedAuthority> authorities = List.of(queueAdmin);
        QueueEntry entry = createEntry();
        entry.setId(entryId);
        entry.setStatus(QueueEntryStatus.CALLED);
        when(queueEntryService.callNext(sessionId, userId, authorities)).thenReturn(entry);
        when(queueEntryService.completeEntry(sessionId, entryId, userId, authorities))
                .thenReturn(entry);
        when(queueEntryService.skipEntry(sessionId, entryId, userId, authorities))
                .thenReturn(entry);
        when(queueEntryService.recallEntry(sessionId, entryId, userId, authorities))
                .thenReturn(entry);

        var authenticatedRequest = jwt().jwt(token -> token.subject(userId.toString()))
                .authorities(queueAdmin);
        mockMvc.perform(post("/api/v1/sessions/{sessionId}/entries/call-next", sessionId)
                        .with(authenticatedRequest))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entryId").value(entryId.toString()));
        mockMvc.perform(post(
                        "/api/v1/sessions/{sessionId}/entries/{entryId}/complete",
                        sessionId, entryId
                ).with(authenticatedRequest))
                .andExpect(status().isOk());
        mockMvc.perform(post(
                        "/api/v1/sessions/{sessionId}/entries/{entryId}/skip",
                        sessionId, entryId
                ).with(authenticatedRequest))
                .andExpect(status().isOk());
        mockMvc.perform(post(
                        "/api/v1/sessions/{sessionId}/entries/{entryId}/recall",
                        sessionId, entryId
                ).with(authenticatedRequest))
                .andExpect(status().isOk());

        verify(queueEntryService).callNext(sessionId, userId, authorities);
        verify(queueEntryService).completeEntry(sessionId, entryId, userId, authorities);
        verify(queueEntryService).skipEntry(sessionId, entryId, userId, authorities);
        verify(queueEntryService).recallEntry(sessionId, entryId, userId, authorities);
    }

    @Test
    void shouldReturnForbiddenForUnauthorizedAdministratorOperations() throws Exception {
        UUID sessionId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        SimpleGrantedAuthority platformAdmin = new SimpleGrantedAuthority("ROLE_ADMIN");
        List<SimpleGrantedAuthority> authorities = List.of(platformAdmin);
        doThrow(new QueueAccessDeniedException(UUID.randomUUID()))
                .when(queueEntryService).callNext(sessionId, userId, authorities);
        doThrow(new QueueAccessDeniedException(UUID.randomUUID()))
                .when(queueEntryService).completeEntry(sessionId, entryId, userId, authorities);
        doThrow(new QueueAccessDeniedException(UUID.randomUUID()))
                .when(queueEntryService).skipEntry(sessionId, entryId, userId, authorities);
        doThrow(new QueueAccessDeniedException(UUID.randomUUID()))
                .when(queueEntryService).recallEntry(sessionId, entryId, userId, authorities);
        var authenticatedRequest = jwt().jwt(token -> token.subject(userId.toString()))
                .authorities(platformAdmin);

        mockMvc.perform(post("/api/v1/sessions/{sessionId}/entries/call-next", sessionId)
                        .with(authenticatedRequest))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(
                        "/api/v1/sessions/{sessionId}/entries/{entryId}/complete",
                        sessionId, entryId
                ).with(authenticatedRequest))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(
                        "/api/v1/sessions/{sessionId}/entries/{entryId}/skip",
                        sessionId, entryId
                ).with(authenticatedRequest))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(
                        "/api/v1/sessions/{sessionId}/entries/{entryId}/recall",
                        sessionId, entryId
                ).with(authenticatedRequest))
                .andExpect(status().isForbidden());
    }

    @Test
    void shouldRejectAnonymousJoinAndLeaveRequests() throws Exception {
        UUID sessionId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/sessions/{sessionId}/entries", sessionId))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(
                        "/api/v1/sessions/{sessionId}/entries/{entryId}/leave",
                        sessionId,
                        entryId
                ))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/sessions/{sessionId}/entries/call-next", sessionId))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(
                        "/api/v1/sessions/{sessionId}/entries/{entryId}/complete",
                        sessionId, entryId
                ))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(
                        "/api/v1/sessions/{sessionId}/entries/{entryId}/skip",
                        sessionId, entryId
                ))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(
                        "/api/v1/sessions/{sessionId}/entries/{entryId}/recall",
                        sessionId, entryId
                ))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(queueEntryService);
    }

    private QueueEntry createEntry() {
        QueueEntry entry = BeanUtils.instantiateClass(QueueEntry.class);
        entry.setId(UUID.randomUUID());
        entry.setCustomerUserId(UUID.randomUUID());
        entry.setTicketNumber(7);
        entry.setTicketCode("Q007");
        entry.setStatus(QueueEntryStatus.WAITING);
        entry.setJoinedAt(Instant.parse("2026-12-01T09:00:00Z"));
        return entry;
    }

    @TestConfiguration
    static class JwtConverterConfig {

        @Bean
        JwtAuthenticationConverter jwtAuthenticationConverter() {
            return new JwtAuthenticationConverter();
        }
    }
}
