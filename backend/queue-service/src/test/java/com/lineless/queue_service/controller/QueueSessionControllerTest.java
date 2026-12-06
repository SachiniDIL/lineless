package com.lineless.queue_service.controller;

import com.lineless.queue_service.config.SecurityConfig;
import com.lineless.queue_service.dto.responses.MyQueueEntryResponse;
import com.lineless.queue_service.dto.responses.QueueSessionSummaryResponse;
import com.lineless.queue_service.dto.responses.QueueSessionDiscoveryResponse;
import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.entity.QueueSession;
import com.lineless.queue_service.enums.QueueEntryStatus;
import com.lineless.queue_service.enums.QueueSessionStatus;
import com.lineless.queue_service.exception.BusinessAccessDeniedException;
import com.lineless.queue_service.exception.QueueNotFoundException;
import com.lineless.queue_service.exception.QueueValidationCategory;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.security.AuthenticatedUser;
import com.lineless.queue_service.service.QueueEntryService;
import com.lineless.queue_service.service.QueueSessionService;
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
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(QueueSessionController.class)
@Import({SecurityConfig.class, AuthenticatedUser.class,
        QueueSessionControllerTest.JwtConverterConfig.class})
class QueueSessionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private QueueSessionService queueSessionService;

    @MockitoBean
    private QueueEntryService queueEntryService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void shouldOpenSessionAndReturnCreatedResponse() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        SimpleGrantedAuthority businessAdmin =
                new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN");
        QueueSession session = createSession(queueId);
        when(queueSessionService.openSession(
                eq(queueId), eq(userId), eq(List.of(businessAdmin)),
                eq(LocalDate.of(2026, 12, 1)),
                eq(Instant.parse("2026-12-01T10:00:00Z"))
        )).thenReturn(session);

        mockMvc.perform(post("/api/v1/queues/{queueId}/sessions", queueId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(businessAdmin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionDate":"2026-12-01","scheduledStartAt":"2026-12-01T10:00:00Z"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(session.getId().toString()))
                .andExpect(jsonPath("$.queueId").value(queueId.toString()))
                .andExpect(jsonPath("$.sessionDate").value("2026-12-01"))
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.capacity").value(12))
                .andExpect(jsonPath("$.nextTicketNumber").value(3));

        verify(queueSessionService).openSession(
                queueId,
                userId,
                List.of(businessAdmin),
                LocalDate.of(2026, 12, 1),
                Instant.parse("2026-12-01T10:00:00Z")
        );
    }

    @Test
    void shouldRejectOpenRequestWithMissingRequiredFields() throws Exception {
        mockMvc.perform(post("/api/v1/queues/{queueId}/sessions", UUID.randomUUID())
                        .with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(queueSessionService, queueEntryService);
    }

    @Test
    void shouldPauseResumeAndCloseSessionUsingAuthenticatedUserId() throws Exception {
        UUID userId = UUID.randomUUID();
        SimpleGrantedAuthority businessAdmin =
                new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN");
        QueueSession session = createSession(UUID.randomUUID());
        UUID sessionId = session.getId();
        when(queueSessionService.pauseSession(sessionId, userId, List.of(businessAdmin)))
                .thenReturn(session);
        when(queueSessionService.resumeSession(sessionId, userId, List.of(businessAdmin)))
                .thenReturn(session);
        when(queueSessionService.closeSession(sessionId, userId, List.of(businessAdmin)))
                .thenReturn(session);

        mockMvc.perform(post("/api/v1/sessions/{sessionId}/pause", sessionId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(businessAdmin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(sessionId.toString()));
        mockMvc.perform(post("/api/v1/sessions/{sessionId}/resume", sessionId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(businessAdmin)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/sessions/{sessionId}/close", sessionId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(businessAdmin)))
                .andExpect(status().isOk());

        verify(queueSessionService).pauseSession(sessionId, userId, List.of(businessAdmin));
        verify(queueSessionService).resumeSession(sessionId, userId, List.of(businessAdmin));
        verify(queueSessionService).closeSession(sessionId, userId, List.of(businessAdmin));
    }

    @Test
    void shouldCancelSessionUsingAuthenticatedUserIdAndReason() throws Exception {
        UUID userId = UUID.randomUUID();
        SimpleGrantedAuthority businessAdmin =
                new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN");
        QueueSession session = createSession(UUID.randomUUID());
        session.setCancellationReason("Service unavailable");
        when(queueSessionService.cancelSession(
                session.getId(), userId, List.of(businessAdmin), "Service unavailable"
        )).thenReturn(session);

        mockMvc.perform(post("/api/v1/sessions/{sessionId}/cancel", session.getId())
                        .with(jwt().jwt(token -> token.subject(userId.toString()))
                                .authorities(businessAdmin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cancellationReason":"Service unavailable"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cancellationReason").value("Service unavailable"));

        verify(queueSessionService).cancelSession(
                session.getId(), userId, List.of(businessAdmin), "Service unavailable"
        );
    }

    @Test
    void shouldReturnForbiddenWhenSessionManagementIsUnauthorized() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        SimpleGrantedAuthority platformAdmin = new SimpleGrantedAuthority("ROLE_ADMIN");
        List<SimpleGrantedAuthority> authorities = List.of(platformAdmin);
        doThrow(new BusinessAccessDeniedException())
                .when(queueSessionService).openSession(
                        eq(queueId), eq(userId), eq(authorities),
                        eq(LocalDate.of(2026, 12, 1)),
                        eq(Instant.parse("2026-12-01T10:00:00Z"))
                );
        doThrow(new BusinessAccessDeniedException())
                .when(queueSessionService).pauseSession(sessionId, userId, authorities);
        doThrow(new BusinessAccessDeniedException())
                .when(queueSessionService).resumeSession(sessionId, userId, authorities);
        doThrow(new BusinessAccessDeniedException())
                .when(queueSessionService).closeSession(sessionId, userId, authorities);
        doThrow(new BusinessAccessDeniedException())
                .when(queueSessionService).cancelSession(
                        sessionId, userId, authorities, "Unauthorized"
                );

        var auth = jwt().jwt(token -> token.subject(userId.toString()))
                .authorities(platformAdmin);
        mockMvc.perform(post("/api/v1/queues/{queueId}/sessions", queueId)
                        .with(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionDate":"2026-12-01","scheduledStartAt":"2026-12-01T10:00:00Z"}
                                """))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/sessions/{sessionId}/pause", sessionId).with(auth))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/sessions/{sessionId}/resume", sessionId).with(auth))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/sessions/{sessionId}/close", sessionId).with(auth))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/sessions/{sessionId}/cancel", sessionId)
                        .with(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cancellationReason\":\"Unauthorized\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void shouldRejectBlankCancellationReasonBeforeCallingService() throws Exception {
        mockMvc.perform(post("/api/v1/sessions/{sessionId}/cancel", UUID.randomUUID())
                        .with(jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cancellationReason\":\" \"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(queueSessionService);
    }

    @Test
    void shouldAllowAnonymousAccessToSessionSummaryAndPassNullUserId() throws Exception {
        UUID sessionId = UUID.randomUUID();
        QueueSessionSummaryResponse summary = createSummary(sessionId);
        when(queueEntryService.getSessionSummaryVisibleToUser(sessionId, null)).thenReturn(summary);

        mockMvc.perform(get("/api/v1/sessions/{sessionId}/summary", sessionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(sessionId.toString()))
                .andExpect(jsonPath("$.activeTicketCount").value(2));

        verify(queueEntryService).getSessionSummaryVisibleToUser(sessionId, null);
    }

    @Test
    void shouldPassAuthenticatedUserIdToSessionSummaryService() throws Exception {
        UUID sessionId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        when(queueEntryService.getSessionSummaryVisibleToUser(sessionId, userId))
                .thenReturn(createSummary(sessionId));

        mockMvc.perform(get("/api/v1/sessions/{sessionId}/summary", sessionId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))))
                .andExpect(status().isOk());

        verify(queueEntryService).getSessionSummaryVisibleToUser(sessionId, userId);
    }

    @Test
    void shouldReturnNotFoundWhenCreatorRequestsPrivateSessionSummary() throws Exception {
        UUID sessionId = UUID.randomUUID();
        UUID creatorId = UUID.randomUUID();
        when(queueEntryService.getSessionSummaryVisibleToUser(sessionId, creatorId))
                .thenThrow(new QueueValidationException(
                        "Queue session not found: " + sessionId,
                        QueueValidationCategory.NOT_FOUND
                ));

        mockMvc.perform(get("/api/v1/sessions/{sessionId}/summary", sessionId)
                        .with(jwt().jwt(token -> token.subject(creatorId.toString()))))
                .andExpect(status().isNotFound());

        verify(queueEntryService).getSessionSummaryVisibleToUser(sessionId, creatorId);
    }

    @Test
    void shouldReturnAuthenticatedCustomersOwnEntries() throws Exception {
        UUID sessionId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        List<MyQueueEntryResponse> entries = List.of(new MyQueueEntryResponse(
                UUID.randomUUID(), 4, "Q004", QueueEntryStatus.WAITING,
                Instant.parse("2026-12-01T09:00:00Z"), null, null
        ));
        when(queueEntryService.getMyQueueEntries(sessionId)).thenReturn(entries);

        mockMvc.perform(get("/api/v1/sessions/{sessionId}/entries/mine", sessionId)
                        .with(jwt().jwt(token -> token.subject(customerId.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].ticketCode").value("Q004"))
                .andExpect(jsonPath("$[0].status").value("WAITING"));

        verify(queueEntryService).getMyQueueEntries(sessionId);
    }

    @Test
    void shouldRejectPlatformAdminWithoutUserRoleFromOwnEntries() throws Exception {
        UUID sessionId = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/sessions/{sessionId}/entries/mine", sessionId)
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isForbidden());

        verifyNoInteractions(queueEntryService);
    }

    @Test
    void shouldRejectBusinessAdminWithoutUserRoleFromOwnEntries() throws Exception {
        UUID sessionId = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/sessions/{sessionId}/entries/mine", sessionId)
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN"))))
                .andExpect(status().isForbidden());

        verifyNoInteractions(queueEntryService);
    }

    @Test
    void shouldRejectQueueAdminWithoutUserRoleFromOwnEntries() throws Exception {
        UUID sessionId = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/sessions/{sessionId}/entries/mine", sessionId)
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_QUEUE_ADMIN"))))
                .andExpect(status().isForbidden());

        verifyNoInteractions(queueEntryService);
    }

    @Test
    void shouldAllowUserCombinedWithPlatformAdminToRetrieveOwnEntries() throws Exception {
        UUID sessionId = UUID.randomUUID();
        when(queueEntryService.getMyQueueEntries(sessionId)).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/sessions/{sessionId}/entries/mine", sessionId)
                        .with(jwt().authorities(
                                new SimpleGrantedAuthority("ROLE_USER"),
                                new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk());

        verify(queueEntryService).getMyQueueEntries(sessionId);
    }

    @Test
    void shouldAllowUserCombinedWithBusinessAdminToRetrieveOwnEntries() throws Exception {
        UUID sessionId = UUID.randomUUID();
        when(queueEntryService.getMyQueueEntries(sessionId)).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/sessions/{sessionId}/entries/mine", sessionId)
                        .with(jwt().authorities(
                                new SimpleGrantedAuthority("ROLE_USER"),
                                new SimpleGrantedAuthority("ROLE_BUSINESS_ADMIN"))))
                .andExpect(status().isOk());

        verify(queueEntryService).getMyQueueEntries(sessionId);
    }

    @Test
    void shouldAllowUserCombinedWithQueueAdminToRetrieveOwnEntries() throws Exception {
        UUID sessionId = UUID.randomUUID();
        when(queueEntryService.getMyQueueEntries(sessionId)).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/sessions/{sessionId}/entries/mine", sessionId)
                        .with(jwt().authorities(
                                new SimpleGrantedAuthority("ROLE_USER"),
                                new SimpleGrantedAuthority("ROLE_QUEUE_ADMIN"))))
                .andExpect(status().isOk());

        verify(queueEntryService).getMyQueueEntries(sessionId);
    }

    @Test
    void shouldAllowAnonymousSessionDiscoveryAndReturnCapacitySummary() throws Exception {
        UUID queueId = UUID.randomUUID();
        LocalDate fromDate = LocalDate.of(2026, 12, 1);
        LocalDate toDate = LocalDate.of(2026, 12, 31);
        QueueSessionDiscoveryResponse response = new QueueSessionDiscoveryResponse(
                UUID.randomUUID(), queueId, fromDate, QueueSessionStatus.CLOSED,
                Instant.parse("2026-12-01T10:00:00Z"), 10, 4, 6
        );
        when(queueSessionService.getSessionsVisibleToUser(queueId, null, fromDate, toDate))
                .thenReturn(List.of(response));

        mockMvc.perform(get("/api/v1/queues/{queueId}/sessions", queueId)
                        .param("fromDate", "2026-12-01")
                        .param("toDate", "2026-12-31"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].sessionId").value(response.sessionId().toString()))
                .andExpect(jsonPath("$[0].queueId").value(queueId.toString()))
                .andExpect(jsonPath("$[0].status").value("CLOSED"))
                .andExpect(jsonPath("$[0].occupiedPlaces").value(4))
                .andExpect(jsonPath("$[0].availablePlaces").value(6));

        verify(queueSessionService).getSessionsVisibleToUser(queueId, null, fromDate, toDate);
    }

    @Test
    void shouldUseAuthenticatedIdentityForSessionDiscovery() throws Exception {
        UUID queueId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        when(queueSessionService.getSessionsVisibleToUser(queueId, userId, null, null))
                .thenReturn(List.of());

        mockMvc.perform(get("/api/v1/queues/{queueId}/sessions", queueId)
                        .with(jwt().jwt(token -> token.subject(userId.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));

        verify(queueSessionService).getSessionsVisibleToUser(queueId, userId, null, null);
    }

    @Test
    void shouldReturnNotFoundWhenCreatorDiscoversSessionsOfPrivateQueue() throws Exception {
        UUID queueId = UUID.randomUUID();
        UUID creatorId = UUID.randomUUID();
        when(queueSessionService.getSessionsVisibleToUser(queueId, creatorId, null, null))
                .thenThrow(new QueueNotFoundException(queueId));

        mockMvc.perform(get("/api/v1/queues/{queueId}/sessions", queueId)
                        .with(jwt().jwt(token -> token.subject(creatorId.toString()))))
                .andExpect(status().isNotFound());

        verify(queueSessionService).getSessionsVisibleToUser(queueId, creatorId, null, null);
    }

    @Test
    void shouldRejectInvalidSessionDiscoveryDateParameter() throws Exception {
        mockMvc.perform(get("/api/v1/queues/{queueId}/sessions", UUID.randomUUID())
                        .param("fromDate", "not-a-date"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(queueSessionService, queueEntryService);
    }

    @Test
    void shouldRequireAuthenticationForLifecycleAndOwnEntryEndpoints() throws Exception {
        UUID queueId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/queues/{queueId}/sessions", queueId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/sessions/{sessionId}/pause", sessionId))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/sessions/{sessionId}/resume", sessionId))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/sessions/{sessionId}/close", sessionId))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/sessions/{sessionId}/cancel", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/sessions/{sessionId}/entries/mine", sessionId))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(queueSessionService, queueEntryService);
    }

    private QueueSession createSession(UUID queueId) {
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setId(UUID.randomUUID());
        business.setCreatedByUserId(UUID.randomUUID());
        business.setName("Business");
        business.setTimezone("Asia/Colombo");

        Queue queue = BeanUtils.instantiateClass(Queue.class);
        queue.setId(queueId);
        queue.setBusiness(business);
        queue.setName("Queue");

        QueueSession session = BeanUtils.instantiateClass(QueueSession.class);
        session.setId(UUID.randomUUID());
        session.setQueue(queue);
        session.setSessionDate(LocalDate.of(2026, 12, 1));
        session.setStatus(QueueSessionStatus.OPEN);
        session.setScheduledStartAt(Instant.parse("2026-12-01T10:00:00Z"));
        session.setCapacity(12);
        session.setNextTicketNumber(3);
        session.setOpenedAt(Instant.parse("2026-12-01T09:55:00Z"));
        session.setCreatedAt(Instant.parse("2026-12-01T09:55:00Z"));
        return session;
    }

    private QueueSessionSummaryResponse createSummary(UUID sessionId) {
        return new QueueSessionSummaryResponse(
                sessionId,
                QueueSessionStatus.OPEN,
                LocalDate.of(2026, 12, 1),
                Instant.parse("2026-12-01T10:00:00Z"),
                12,
                2,
                10,
                false,
                3,
                "Q003"
        );
    }

    @TestConfiguration
    static class JwtConverterConfig {

        @Bean
        JwtAuthenticationConverter jwtAuthenticationConverter() {
            return new JwtAuthenticationConverter();
        }
    }
}
