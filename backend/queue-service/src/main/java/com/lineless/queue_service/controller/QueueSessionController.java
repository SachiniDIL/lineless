package com.lineless.queue_service.controller;

import com.lineless.queue_service.dto.requests.CancelSessionRequest;
import com.lineless.queue_service.dto.requests.OpenSessionRequest;
import com.lineless.queue_service.dto.responses.MyQueueEntryResponse;
import com.lineless.queue_service.dto.responses.QueueSessionResponse;
import com.lineless.queue_service.dto.responses.QueueSessionDiscoveryResponse;
import com.lineless.queue_service.dto.responses.QueueSessionSummaryResponse;
import com.lineless.queue_service.entity.QueueSession;
import com.lineless.queue_service.security.AuthenticatedUser;
import com.lineless.queue_service.service.QueueEntryService;
import com.lineless.queue_service.service.QueueSessionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class QueueSessionController {

    private final QueueSessionService queueSessionService;
    private final QueueEntryService queueEntryService;
    private final AuthenticatedUser authenticatedUser;

    @GetMapping("/queues/{queueId}/sessions")
    public List<QueueSessionDiscoveryResponse> discoverSessions(
            @PathVariable UUID queueId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @AuthenticationPrincipal Jwt jwt
    ) {
        UUID userId = jwt == null ? null : authenticatedUser.getUserId();
        return queueSessionService.getSessionsVisibleToUser(queueId, userId, fromDate, toDate);
    }

    @PostMapping("/queues/{queueId}/sessions")
    public ResponseEntity<QueueSessionResponse> openSession(
            @PathVariable UUID queueId,
            @Valid @RequestBody OpenSessionRequest request
    ) {
        QueueSession session = queueSessionService.openSession(
                queueId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities(),
                request.sessionDate(),
                request.scheduledStartAt()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(session));
    }

    @PostMapping("/sessions/{sessionId}/pause")
    public QueueSessionResponse pauseSession(@PathVariable UUID sessionId) {
        return toResponse(queueSessionService.pauseSession(
                sessionId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities()
        ));
    }

    @PostMapping("/sessions/{sessionId}/resume")
    public QueueSessionResponse resumeSession(@PathVariable UUID sessionId) {
        return toResponse(queueSessionService.resumeSession(
                sessionId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities()
        ));
    }

    @PostMapping("/sessions/{sessionId}/close")
    public QueueSessionResponse closeSession(@PathVariable UUID sessionId) {
        return toResponse(queueSessionService.closeSession(
                sessionId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities()
        ));
    }

    @PostMapping("/sessions/{sessionId}/cancel")
    public QueueSessionResponse cancelSession(
            @PathVariable UUID sessionId,
            @Valid @RequestBody CancelSessionRequest request
    ) {
        return toResponse(queueSessionService.cancelSession(
                sessionId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities(),
                request.cancellationReason()
        ));
    }

    @GetMapping("/sessions/{sessionId}/summary")
    public QueueSessionSummaryResponse getSessionSummary(
            @PathVariable UUID sessionId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        UUID userId = jwt == null ? null : authenticatedUser.getUserId();
        return queueEntryService.getSessionSummaryVisibleToUser(sessionId, userId);
    }

    @GetMapping("/sessions/{sessionId}/entries/mine")
    public List<MyQueueEntryResponse> getMyQueueEntries(@PathVariable UUID sessionId) {
        return queueEntryService.getMyQueueEntries(sessionId, authenticatedUser.getUserId());
    }

    private static QueueSessionResponse toResponse(QueueSession session) {
        return new QueueSessionResponse(
                session.getId(),
                session.getQueue().getId(),
                session.getSessionDate(),
                session.getStatus(),
                session.getScheduledStartAt(),
                session.getCapacity(),
                session.getNextTicketNumber(),
                session.getCancellationReason(),
                session.getOpenedAt(),
                session.getClosedAt(),
                session.getCreatedAt()
        );
    }
}
