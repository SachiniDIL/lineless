package com.lineless.queue_service.controller;

import com.lineless.queue_service.dto.requests.GrantAdministratorAssignmentRequest;
import com.lineless.queue_service.dto.responses.AdministratorAssignmentResponse;
import com.lineless.queue_service.entity.BusinessAdminAssignment;
import com.lineless.queue_service.entity.QueueAdminAssignment;
import com.lineless.queue_service.entity.QueueAdminBusinessAssignment;
import com.lineless.queue_service.service.AdministratorAssignmentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/businesses/{businessId}")
@RequiredArgsConstructor
public class AdministratorAssignmentController {

    private final AdministratorAssignmentService assignmentService;

    @PostMapping("/business-admin-assignments")
    public ResponseEntity<AdministratorAssignmentResponse> grantBusinessAdmin(
            @PathVariable UUID businessId,
            @Valid @RequestBody GrantAdministratorAssignmentRequest request
    ) {
        BusinessAdminAssignment assignment = assignmentService.grantBusinessAdmin(
                businessId, request.adminUserId()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(assignment));
    }

    @GetMapping("/business-admin-assignments")
    public List<AdministratorAssignmentResponse> listBusinessAdmins(
            @PathVariable UUID businessId,
            @RequestParam(defaultValue = "false") boolean includeRevoked
    ) {
        return assignmentService.listBusinessAdmins(businessId, includeRevoked).stream()
                .map(AdministratorAssignmentController::toResponse).toList();
    }

    @DeleteMapping("/business-admin-assignments/{assignmentId}")
    public ResponseEntity<Void> revokeBusinessAdmin(
            @PathVariable UUID businessId, @PathVariable UUID assignmentId
    ) {
        assignmentService.revokeBusinessAdmin(businessId, assignmentId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/queue-admin-business-assignments")
    public ResponseEntity<AdministratorAssignmentResponse> grantQueueAdminBusiness(
            @PathVariable UUID businessId,
            @Valid @RequestBody GrantAdministratorAssignmentRequest request
    ) {
        QueueAdminBusinessAssignment assignment = assignmentService.grantQueueAdminBusiness(
                businessId, request.adminUserId()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(assignment));
    }

    @GetMapping("/queue-admin-business-assignments")
    public List<AdministratorAssignmentResponse> listQueueAdminBusinessAssignments(
            @PathVariable UUID businessId,
            @RequestParam(defaultValue = "false") boolean includeRevoked
    ) {
        return assignmentService.listQueueAdminBusinessAssignments(businessId, includeRevoked)
                .stream().map(AdministratorAssignmentController::toResponse).toList();
    }

    @DeleteMapping("/queue-admin-business-assignments/{assignmentId}")
    public ResponseEntity<Void> revokeQueueAdminBusiness(
            @PathVariable UUID businessId, @PathVariable UUID assignmentId
    ) {
        assignmentService.revokeQueueAdminBusiness(businessId, assignmentId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/queues/{queueId}/queue-admin-assignments")
    public ResponseEntity<AdministratorAssignmentResponse> grantQueueAdminQueue(
            @PathVariable UUID businessId,
            @PathVariable UUID queueId,
            @Valid @RequestBody GrantAdministratorAssignmentRequest request
    ) {
        QueueAdminAssignment assignment = assignmentService.grantQueueAdminQueue(
                businessId, queueId, request.adminUserId()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(assignment));
    }

    @GetMapping("/queue-admin-assignments")
    public List<AdministratorAssignmentResponse> listQueueAdminQueueAssignments(
            @PathVariable UUID businessId,
            @RequestParam(defaultValue = "false") boolean includeRevoked
    ) {
        return assignmentService.listQueueAdminQueueAssignments(businessId, includeRevoked)
                .stream().map(AdministratorAssignmentController::toResponse).toList();
    }

    @DeleteMapping("/queues/{queueId}/queue-admin-assignments/{assignmentId}")
    public ResponseEntity<Void> revokeQueueAdminQueue(
            @PathVariable UUID businessId, @PathVariable UUID queueId,
            @PathVariable UUID assignmentId
    ) {
        assignmentService.revokeQueueAdminQueue(businessId, queueId, assignmentId);
        return ResponseEntity.noContent().build();
    }

    private static AdministratorAssignmentResponse toResponse(BusinessAdminAssignment assignment) {
        return new AdministratorAssignmentResponse(
                assignment.getId(), assignment.getAdminUserId(), assignment.getBusiness().getId(),
                null, assignment.getCreatedByUserId(), assignment.getCreatedAt(),
                assignment.getRevokedByUserId(), assignment.getRevokedAt()
        );
    }

    private static AdministratorAssignmentResponse toResponse(
            QueueAdminBusinessAssignment assignment
    ) {
        return new AdministratorAssignmentResponse(
                assignment.getId(), assignment.getAdminUserId(), assignment.getBusinessId(),
                null, assignment.getCreatedByUserId(), assignment.getCreatedAt(),
                assignment.getRevokedByUserId(), assignment.getRevokedAt()
        );
    }

    private static AdministratorAssignmentResponse toResponse(QueueAdminAssignment assignment) {
        return new AdministratorAssignmentResponse(
                assignment.getId(), assignment.getQueueAdminBusinessAssignment().getAdminUserId(),
                assignment.getBusinessId(), assignment.getQueueId(), assignment.getCreatedByUserId(),
                assignment.getCreatedAt(), assignment.getRevokedByUserId(), assignment.getRevokedAt()
        );
    }
}
