package com.lineless.queue_service.controller;

import com.lineless.queue_service.dto.responses.MyQueueEntryResponse;
import com.lineless.queue_service.entity.QueueEntry;
import com.lineless.queue_service.security.AuthenticatedUser;
import com.lineless.queue_service.service.QueueEntryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class QueueEntryController {

    private final QueueEntryService queueEntryService;
    private final AuthenticatedUser authenticatedUser;

    @PostMapping("/sessions/{sessionId}/entries")
    public ResponseEntity<MyQueueEntryResponse> joinQueue(@PathVariable UUID sessionId) {
        QueueEntry entry = queueEntryService.joinQueue(
                sessionId,
                authenticatedUser.getUserId()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(entry));
    }

    @PostMapping("/sessions/{sessionId}/entries/{entryId}/leave")
    public MyQueueEntryResponse leaveQueue(
            @PathVariable UUID sessionId,
            @PathVariable UUID entryId
    ) {
        QueueEntry entry = queueEntryService.leaveQueue(
                sessionId,
                entryId,
                authenticatedUser.getUserId()
        );
        return toResponse(entry);
    }

    @PostMapping("/sessions/{sessionId}/entries/call-next")
    public MyQueueEntryResponse callNext(@PathVariable UUID sessionId) {
        QueueEntry entry = queueEntryService.callNext(
                sessionId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities()
        );
        return toResponse(entry);
    }

    @PostMapping("/sessions/{sessionId}/entries/{entryId}/complete")
    public MyQueueEntryResponse completeEntry(
            @PathVariable UUID sessionId,
            @PathVariable UUID entryId
    ) {
        QueueEntry entry = queueEntryService.completeEntry(
                sessionId,
                entryId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities()
        );
        return toResponse(entry);
    }

    @PostMapping("/sessions/{sessionId}/entries/{entryId}/skip")
    public MyQueueEntryResponse skipEntry(
            @PathVariable UUID sessionId,
            @PathVariable UUID entryId
    ) {
        QueueEntry entry = queueEntryService.skipEntry(
                sessionId,
                entryId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities()
        );
        return toResponse(entry);
    }

    @PostMapping("/sessions/{sessionId}/entries/{entryId}/recall")
    public MyQueueEntryResponse recallEntry(
            @PathVariable UUID sessionId,
            @PathVariable UUID entryId
    ) {
        QueueEntry entry = queueEntryService.recallEntry(
                sessionId,
                entryId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities()
        );
        return toResponse(entry);
    }

    private static MyQueueEntryResponse toResponse(QueueEntry entry) {
        return new MyQueueEntryResponse(
                entry.getId(),
                entry.getTicketNumber(),
                entry.getTicketCode(),
                entry.getStatus(),
                entry.getJoinedAt(),
                entry.getCalledAt(),
                entry.getCompletedAt()
        );
    }
}
