package com.lineless.queue_service.controller;

import com.lineless.queue_service.config.SecurityConfig;
import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.BusinessAdminAssignment;
import com.lineless.queue_service.entity.QueueAdminAssignment;
import com.lineless.queue_service.entity.QueueAdminBusinessAssignment;
import com.lineless.queue_service.exception.BusinessAccessDeniedException;
import com.lineless.queue_service.exception.QueueValidationCategory;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.security.AuthenticatedUser;
import com.lineless.queue_service.service.AdministratorAssignmentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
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

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AdministratorAssignmentController.class)
@Import({SecurityConfig.class, AuthenticatedUser.class,
        AdministratorAssignmentControllerTest.JwtConverterConfig.class})
class AdministratorAssignmentControllerTest {

    private static final String ROLE_ADMIN = "ROLE_ADMIN";
    private static final String ROLE_BUSINESS_ADMIN = "ROLE_BUSINESS_ADMIN";
    private static final String ROLE_QUEUE_ADMIN = "ROLE_QUEUE_ADMIN";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AdministratorAssignmentService assignmentService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void platformAdminCanGrantListAndRevokeBusinessAdmin() throws Exception {
        UUID businessId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        BusinessAdminAssignment assignment = businessAssignment(businessId, targetId, actorId);
        when(assignmentService.grantBusinessAdmin(businessId, targetId)).thenReturn(assignment);
        when(assignmentService.listBusinessAdmins(businessId, true)).thenReturn(List.of(assignment));

        mockMvc.perform(post("/api/v1/businesses/{businessId}/business-admin-assignments", businessId)
                        .with(jwtAs(actorId, ROLE_ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"adminUserId\":\"" + targetId + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assignmentId").value(assignment.getId().toString()))
                .andExpect(jsonPath("$.adminUserId").value(targetId.toString()))
                .andExpect(jsonPath("$.businessId").value(businessId.toString()))
                .andExpect(jsonPath("$.queueId").doesNotExist());
        mockMvc.perform(get("/api/v1/businesses/{businessId}/business-admin-assignments", businessId)
                        .param("includeRevoked", "true").with(jwtAs(actorId, ROLE_ADMIN)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].createdByUserId")
                        .value(actorId.toString()));
        mockMvc.perform(delete("/api/v1/businesses/{businessId}/business-admin-assignments/{id}",
                        businessId, assignment.getId()).with(jwtAs(actorId, ROLE_ADMIN)))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/businesses/{businessId}/business-admin-assignments/{id}",
                        businessId, assignment.getId()).with(jwtAs(actorId, ROLE_ADMIN)))
                .andExpect(status().isNoContent());

        verify(assignmentService).grantBusinessAdmin(businessId, targetId);
        verify(assignmentService).listBusinessAdmins(businessId, true);
        verify(assignmentService, org.mockito.Mockito.times(2))
                .revokeBusinessAdmin(businessId, assignment.getId());
    }

    @Test
    void assignedBusinessAdminCanManageQueueAdminParentAssignments() throws Exception {
        UUID businessId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        QueueAdminBusinessAssignment assignment = parentAssignment(businessId, targetId, actorId);
        when(assignmentService.grantQueueAdminBusiness(businessId, targetId)).thenReturn(assignment);
        when(assignmentService.listQueueAdminBusinessAssignments(businessId, false))
                .thenReturn(List.of(assignment));

        mockMvc.perform(post("/api/v1/businesses/{businessId}/queue-admin-business-assignments", businessId)
                        .with(jwtAs(actorId, ROLE_BUSINESS_ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"adminUserId\":\"" + targetId + "\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.adminUserId").value(targetId.toString()));
        mockMvc.perform(get("/api/v1/businesses/{businessId}/queue-admin-business-assignments", businessId)
                        .with(jwtAs(actorId, ROLE_BUSINESS_ADMIN)))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/businesses/{businessId}/queue-admin-business-assignments/{id}",
                        businessId, assignment.getId()).with(jwtAs(actorId, ROLE_BUSINESS_ADMIN)))
                .andExpect(status().isNoContent());
        verify(assignmentService).listQueueAdminBusinessAssignments(businessId, false);
    }

    @Test
    void assignedBusinessAdminCanManageQueueAssignments() throws Exception {
        UUID businessId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        QueueAdminAssignment assignment = childAssignment(businessId, queueId, targetId, actorId);
        when(assignmentService.grantQueueAdminQueue(businessId, queueId, targetId)).thenReturn(assignment);
        when(assignmentService.listQueueAdminQueueAssignments(businessId, true)).thenReturn(List.of(assignment));

        mockMvc.perform(post("/api/v1/businesses/{businessId}/queues/{queueId}/queue-admin-assignments",
                        businessId, queueId).with(jwtAs(actorId, ROLE_BUSINESS_ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"adminUserId\":\"" + targetId + "\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.queueId").value(queueId.toString()));
        mockMvc.perform(get("/api/v1/businesses/{businessId}/queue-admin-assignments", businessId)
                        .param("includeRevoked", "true").with(jwtAs(actorId, ROLE_BUSINESS_ADMIN)))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/businesses/{businessId}/queues/{queueId}/queue-admin-assignments/{id}",
                        businessId, queueId, assignment.getId()).with(jwtAs(actorId, ROLE_BUSINESS_ADMIN)))
                .andExpect(status().isNoContent());
        verify(assignmentService).listQueueAdminQueueAssignments(businessId, true);
    }

    @Test
    void securityRejectsWrongRolesAndAnonymousBeforeService() throws Exception {
        UUID businessId = UUID.randomUUID();
        String businessAdminPath = "/api/v1/businesses/" + businessId + "/business-admin-assignments";
        String queueAdminPath = "/api/v1/businesses/" + businessId + "/queue-admin-business-assignments";
        mockMvc.perform(get(businessAdminPath).with(jwtAs(UUID.randomUUID(), ROLE_BUSINESS_ADMIN)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(queueAdminPath).with(jwtAs(UUID.randomUUID(), ROLE_ADMIN)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(queueAdminPath).with(jwtAs(UUID.randomUUID(), ROLE_QUEUE_ADMIN)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(businessAdminPath)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(queueAdminPath)).andExpect(status().isUnauthorized());
        verifyNoInteractions(assignmentService);
    }

    @Test
    void invalidBodyAndUuidAreBadRequest() throws Exception {
        UUID businessId = UUID.randomUUID();
        mockMvc.perform(post("/api/v1/businesses/{businessId}/business-admin-assignments", businessId)
                        .with(jwtAs(UUID.randomUUID(), ROLE_ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/businesses/{businessId}/business-admin-assignments", businessId)
                        .with(jwtAs(UUID.randomUUID(), ROLE_ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"adminUserId\":\"not-a-uuid\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/businesses/not-a-uuid/business-admin-assignments")
                        .with(jwtAs(UUID.randomUUID(), ROLE_ADMIN)))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(assignmentService);
    }

    @Test
    void serviceExceptionsUseExistingHttpMappingsAndIncludeRevokedDefaultsToFalse() throws Exception {
        UUID businessId = UUID.randomUUID();
        when(assignmentService.listBusinessAdmins(businessId, false)).thenReturn(List.of());
        mockMvc.perform(get("/api/v1/businesses/{businessId}/business-admin-assignments", businessId)
                        .with(jwtAs(UUID.randomUUID(), ROLE_ADMIN)))
                .andExpect(status().isOk());
        verify(assignmentService).listBusinessAdmins(businessId, false);

        when(assignmentService.grantBusinessAdmin(eq(businessId), any(UUID.class)))
                .thenThrow(new QueueValidationException("Duplicate", QueueValidationCategory.CONFLICT));
        mockMvc.perform(post("/api/v1/businesses/{businessId}/business-admin-assignments", businessId)
                        .with(jwtAs(UUID.randomUUID(), ROLE_ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"adminUserId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isConflict());

        when(assignmentService.listQueueAdminBusinessAssignments(businessId, false))
                .thenThrow(new BusinessAccessDeniedException(businessId));
        mockMvc.perform(get("/api/v1/businesses/{businessId}/queue-admin-business-assignments", businessId)
                        .with(jwtAs(UUID.randomUUID(), ROLE_BUSINESS_ADMIN)))
                .andExpect(status().isForbidden());
    }

    private static BusinessAdminAssignment businessAssignment(UUID businessId, UUID target, UUID actor) {
        BusinessAdminAssignment assignment = BeanUtils.instantiateClass(BusinessAdminAssignment.class);
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setId(businessId);
        assignment.setBusiness(business);
        assignment.setAdminUserId(target);
        assignment.setCreatedByUserId(actor);
        assignment.setCreatedAt(Instant.now());
        assignment.setId(UUID.randomUUID());
        return assignment;
    }

    private static QueueAdminBusinessAssignment parentAssignment(UUID businessId, UUID target, UUID actor) {
        QueueAdminBusinessAssignment assignment = BeanUtils.instantiateClass(QueueAdminBusinessAssignment.class);
        assignment.setBusinessId(businessId);
        assignment.setAdminUserId(target);
        assignment.setCreatedByUserId(actor);
        assignment.setCreatedAt(Instant.now());
        assignment.setId(UUID.randomUUID());
        return assignment;
    }

    private static QueueAdminAssignment childAssignment(
            UUID businessId, UUID queueId, UUID target, UUID actor
    ) {
        QueueAdminBusinessAssignment parent = parentAssignment(businessId, target, actor);
        QueueAdminAssignment assignment = BeanUtils.instantiateClass(QueueAdminAssignment.class);
        assignment.setQueueAdminBusinessAssignment(parent);
        assignment.setBusinessId(businessId);
        assignment.setQueueId(queueId);
        assignment.setCreatedByUserId(actor);
        assignment.setCreatedAt(Instant.now());
        assignment.setId(UUID.randomUUID());
        return assignment;
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor jwtAs(
            UUID subject, String role
    ) {
        return jwt().jwt(token -> token.subject(subject.toString()))
                .authorities(new SimpleGrantedAuthority(role));
    }

    @TestConfiguration
    static class JwtConverterConfig {
        @Bean
        JwtAuthenticationConverter jwtAuthenticationConverter() {
            return new JwtAuthenticationConverter();
        }
    }
}
