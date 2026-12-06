package com.lineless.queue_service.controller;

import com.lineless.queue_service.dto.requests.CreateBusinessRequest;
import com.lineless.queue_service.dto.requests.UpdateBusinessRequest;
import com.lineless.queue_service.dto.responses.BusinessResponse;
import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.security.AuthenticatedUser;
import com.lineless.queue_service.service.BusinessService;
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
@RequestMapping("/api/v1/businesses")
@RequiredArgsConstructor
public class BusinessController {

    private final BusinessService businessService;
    private final AuthenticatedUser authenticatedUser;

    @PostMapping
    public ResponseEntity<BusinessResponse> createBusiness(
            @Valid @RequestBody CreateBusinessRequest request
    ) {
        Business business = businessService.createBusiness(
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities(),
                request.getName(),
                request.getDescription(),
                request.getCategory(),
                request.getAddress(),
                request.getPhone(),
                request.getTimezone(),
                request.getIsPublic()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(business));
    }

    @GetMapping("/public")
    public List<BusinessResponse> getPublicBusinesses() {
        return businessService.getPublicBusinesses().stream()
                .map(BusinessController::toResponse)
                .toList();
    }

    @GetMapping("/mine")
    public List<BusinessResponse> getMyBusinesses() {
        return businessService.getBusinessesByOwner(
                        authenticatedUser.getUserId(),
                        authenticatedUser.getAuthorities()
                ).stream()
                .map(BusinessController::toResponse)
                .toList();
    }

    @GetMapping("/{businessId}")
    public BusinessResponse getBusinessById(
            @PathVariable UUID businessId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        UUID userId = jwt == null ? null : authenticatedUser.getUserId();
        return toResponse(businessService.getBusinessVisibleToUser(businessId, userId));
    }

    @PutMapping("/{businessId}")
    public BusinessResponse updateBusiness(
            @PathVariable UUID businessId,
            @Valid @RequestBody UpdateBusinessRequest request
    ) {
        Business business = businessService.updateBusiness(
                businessId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities(),
                request.getName(),
                request.getDescription(),
                request.getCategory(),
                request.getAddress(),
                request.getPhone(),
                request.getTimezone(),
                request.getIsPublic()
        );
        return toResponse(business);
    }

    @DeleteMapping("/{businessId}")
    public ResponseEntity<Void> deleteBusiness(@PathVariable UUID businessId) {
        businessService.deleteBusiness(
                businessId,
                authenticatedUser.getUserId(),
                authenticatedUser.getAuthorities()
        );
        return ResponseEntity.noContent().build();
    }

    private static BusinessResponse toResponse(Business business) {
        return new BusinessResponse(
                business.getId(),
                business.getName(),
                business.getDescription(),
                business.getCategory(),
                business.getAddress(),
                business.getPhone(),
                business.getTimezone(),
                business.isPublic(),
                business.getCreatedAt(),
                business.getUpdatedAt()
        );
    }
}
