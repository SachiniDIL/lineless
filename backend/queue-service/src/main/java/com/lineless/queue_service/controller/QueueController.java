package com.lineless.queue_service.controller;

import com.lineless.queue_service.dto.requests.CreateQueueRequest;
import com.lineless.queue_service.dto.requests.UpdateQueueRequest;
import com.lineless.queue_service.dto.responses.QueueResponse;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.security.AuthenticatedUser;
import com.lineless.queue_service.service.QueueService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class QueueController {

    private final QueueService queueService;
    private final AuthenticatedUser authenticatedUser;

    @PostMapping("/businesses/{businessId}/queues")
    public ResponseEntity<QueueResponse> createQueue(
            @PathVariable UUID businessId,
            @Valid @RequestBody CreateQueueRequest request
    ) {
        Queue queue = queueService.createQueue(
                businessId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities(),
                request.getName(),
                request.getDescription(),
                request.getTicketPrefix(),
                request.getMaxCapacity(),
                request.getAverageServiceTimeMinutes(),
                request.getIsActive()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(queue));
    }

    @GetMapping("/businesses/{businessId}/queues")
    public List<QueueResponse> getQueuesVisibleToUser(
            @PathVariable UUID businessId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        UUID userId = jwt == null ? null : authenticatedUser.getUserId();
        return queueService.getQueuesVisibleToUser(businessId, userId)
                .stream()
                .map(QueueController::toResponse)
                .toList();
    }

    @GetMapping("/businesses/{businessId}/queues/active")
    public List<QueueResponse> getActiveQueuesByBusiness(@PathVariable UUID businessId) {
        return queueService.getActiveQueuesByBusiness(
                        businessId,
                        authenticatedUser.getUserId(),
                        authenticatedUser.getAuthorities()
                )
                .stream()
                .map(QueueController::toResponse)
                .toList();
    }

    @PutMapping("/queues/{queueId}")
    public QueueResponse updateQueue(
            @PathVariable UUID queueId,
            @Valid @RequestBody UpdateQueueRequest request
    ) {
        Queue queue = queueService.updateQueue(
                queueId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities(),
                request.getName(),
                request.getDescription(),
                request.getTicketPrefix(),
                request.getMaxCapacity(),
                request.getAverageServiceTimeMinutes(),
                request.getIsActive()
        );
        return toResponse(queue);
    }

    @PostMapping("/queues/{queueId}/activate")
    public ResponseEntity<Void> activateQueue(@PathVariable UUID queueId) {
        queueService.activateQueue(
                queueId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities()
        );
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/queues/{queueId}/deactivate")
    public ResponseEntity<Void> deactivateQueue(@PathVariable UUID queueId) {
        queueService.deactivateQueue(
                queueId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities()
        );
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/queues/{queueId}")
    public ResponseEntity<Void> deleteQueue(@PathVariable UUID queueId) {
        queueService.deleteQueue(
                queueId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities()
        );
        return ResponseEntity.noContent().build();
    }

    private static QueueResponse toResponse(Queue queue) {
        return new QueueResponse(
                queue.getId(),
                queue.getBusiness().getId(),
                queue.getName(),
                queue.getDescription(),
                queue.getTicketPrefix(),
                queue.getMaxCapacity(),
                queue.getAverageServiceTimeMinutes(),
                queue.isActive(),
                queue.getCreatedAt(),
                queue.getUpdatedAt()
        );
    }
}
