package com.lineless.queue_service.service;

import com.lineless.queue_service.config.AbstractRepositoryTest;
import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.BusinessAdminAssignment;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.entity.QueueAdminAssignment;
import com.lineless.queue_service.entity.QueueAdminBusinessAssignment;
import com.lineless.queue_service.exception.BusinessInUseException;
import com.lineless.queue_service.exception.QueueInUseException;
import com.lineless.queue_service.repository.BusinessAdminAssignmentRepository;
import com.lineless.queue_service.repository.BusinessRepository;
import com.lineless.queue_service.repository.QueueAdminAssignmentRepository;
import com.lineless.queue_service.repository.QueueAdminBusinessAssignmentRepository;
import com.lineless.queue_service.repository.QueueRepository;
import com.lineless.queue_service.security.AuthenticatedUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;

@Import({BusinessService.class, QueueService.class, AdministratorAuthorizationService.class,
        AuthenticatedUser.class, ResourceDeletionAssignmentConstraintTest.TestClock.class})
class ResourceDeletionAssignmentConstraintTest extends AbstractRepositoryTest {

    private UUID cleanupBusinessId;
    private UUID cleanupQueueId;
    private UUID cleanupAssignmentId;
    private UUID cleanupParentId;

    @Autowired BusinessService businessService;
    @Autowired QueueService queueService;
    @Autowired BusinessRepository businessRepository;
    @Autowired QueueRepository queueRepository;
    @Autowired BusinessAdminAssignmentRepository businessAdminAssignmentRepository;
    @Autowired QueueAdminBusinessAssignmentRepository queueAdminBusinessAssignmentRepository;
    @Autowired QueueAdminAssignmentRepository queueAdminAssignmentRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired DataSource dataSource;

    @MockitoSpyBean
    BusinessAdminAssignmentRepository businessAdminAssignmentRepositorySpy;

    @MockitoSpyBean
    QueueAdminAssignmentRepository queueAdminAssignmentRepositorySpy;

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
        if (cleanupQueueId != null) {
            jdbcTemplate.update("DELETE FROM queue_admin_assignments WHERE id = ?", cleanupAssignmentId);
            jdbcTemplate.update("DELETE FROM queue_admin_business_assignments WHERE id = ?", cleanupParentId);
            jdbcTemplate.update("DELETE FROM business_admin_assignments WHERE business_id = ?", cleanupBusinessId);
            jdbcTemplate.update("DELETE FROM queues WHERE id = ?", cleanupQueueId);
            jdbcTemplate.update("DELETE FROM businesses WHERE id = ?", cleanupBusinessId);
        } else if (cleanupAssignmentId != null) {
            jdbcTemplate.update("DELETE FROM business_admin_assignments WHERE id = ?", cleanupAssignmentId);
            jdbcTemplate.update("DELETE FROM businesses WHERE id = ?", cleanupBusinessId);
        }
        cleanupBusinessId = null;
        cleanupQueueId = null;
        cleanupAssignmentId = null;
        cleanupParentId = null;
    }

    @Test
    void activeAndRevokedBusinessAssignmentsBlockBusinessDeletionAndPreserveHistory() {
        for (boolean revoked : new boolean[]{false, true}) {
            Business business = createBusiness();
            BusinessAdminAssignment assignment = createBusinessAdminAssignment(business);
            if (revoked) revoke(assignment);
            authenticate("ROLE_ADMIN");

            assertThatThrownBy(() -> businessService.deleteBusiness(
                    business.getId(), actorId(), authorities("ROLE_ADMIN")))
                    .isInstanceOf(BusinessInUseException.class);
            assertThat(businessRepository.existsById(business.getId())).isTrue();
            assertThat(businessAdminAssignmentRepository.existsById(assignment.getId())).isTrue();
        }
    }

    @Test
    void activeAndRevokedQueueAdminParentAssignmentsBlockBusinessDeletion() {
        for (boolean revoked : new boolean[]{false, true}) {
            Business business = createBusiness();
            QueueAdminBusinessAssignment assignment = createParentAssignment(business);
            if (revoked) revoke(assignment);
            authenticate("ROLE_ADMIN");

            assertThatThrownBy(() -> businessService.deleteBusiness(
                    business.getId(), actorId(), authorities("ROLE_ADMIN")))
                    .isInstanceOf(BusinessInUseException.class);
            assertThat(businessRepository.existsById(business.getId())).isTrue();
            assertThat(queueAdminBusinessAssignmentRepository.existsById(assignment.getId())).isTrue();
        }
    }

    @Test
    void activeAndRevokedQueueAdminChildAssignmentsBlockQueueDeletion() {
        for (boolean revoked : new boolean[]{false, true}) {
            Business business = createBusiness();
            Queue queue = createQueue(business);
            UUID actor = UUID.randomUUID();
            businessAdminAssignmentRepository.saveAndFlush(createBusinessAdminAssignment(business, actor));
            QueueAdminBusinessAssignment parent = createParentAssignment(business);
            QueueAdminAssignment child = createChildAssignment(business, queue, parent);
            if (revoked) revoke(child);
            authenticate("ROLE_BUSINESS_ADMIN", actor);

            assertThatThrownBy(() -> queueService.deleteQueue(
                    queue.getId(), actor, authorities("ROLE_BUSINESS_ADMIN")))
                    .isInstanceOf(QueueInUseException.class);
            assertThat(queueRepository.existsById(queue.getId())).isTrue();
            assertThat(queueAdminAssignmentRepository.existsById(child.getId())).isTrue();
        }
    }

    @Test
    void businessAndQueueWithoutAssignmentReferencesCanBeDeleted() {
        Business business = createBusiness();
        Queue queue = createQueue(business);
        UUID actor = UUID.randomUUID();
        businessAdminAssignmentRepository.saveAndFlush(createBusinessAdminAssignment(business, actor));
        authenticate("ROLE_BUSINESS_ADMIN", actor);
        queueService.deleteQueue(queue.getId(), actor, authorities("ROLE_BUSINESS_ADMIN"));
        assertThat(queueRepository.existsById(queue.getId())).isFalse();

        Business cleanBusiness = createBusiness();
        authenticate("ROLE_ADMIN");
        businessService.deleteBusiness(cleanBusiness.getId(), actorId(), authorities("ROLE_ADMIN"));
        assertThat(businessRepository.existsById(cleanBusiness.getId())).isFalse();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void businessDeleteTranslatesRealForeignKeyViolationAndRollsBack() {
        Business business = createBusiness();
        UUID assignmentId = UUID.randomUUID();
        UUID targetUserId = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        cleanupBusinessId = business.getId();
        cleanupAssignmentId = assignmentId;
        doAnswer(invocation -> {
            boolean found = Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM business_admin_assignments WHERE business_id = ?)",
                    Boolean.class, business.getId()));
            assertThat(found).isFalse();
            insertCommitted("""
                    INSERT INTO business_admin_assignments
                    (id, business_id, admin_user_id, created_by_user_id)
                    VALUES (?, ?, ?, ?)
                    """, assignmentId, business.getId(), targetUserId, actor);
            return found;
        }).when(businessAdminAssignmentRepositorySpy).existsByBusinessId(business.getId());
        authenticate("ROLE_ADMIN", actor);

        assertThatThrownBy(() -> businessService.deleteBusiness(
                business.getId(), actor, authorities("ROLE_ADMIN")))
                .isInstanceOf(BusinessInUseException.class);
        assertThat(businessRepository.existsById(business.getId())).isTrue();
        assertThat(businessAdminAssignmentRepository.existsById(assignmentId)).isTrue();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void queueDeleteTranslatesRealForeignKeyViolationAndRollsBack() {
        Business business = createBusiness();
        Queue queue = createQueue(business);
        UUID actor = UUID.randomUUID();
        businessAdminAssignmentRepository.saveAndFlush(createBusinessAdminAssignment(business, actor));
        QueueAdminBusinessAssignment parent = createParentAssignment(business);
        UUID childId = UUID.randomUUID();
        UUID childActor = UUID.randomUUID();
        cleanupBusinessId = business.getId();
        cleanupQueueId = queue.getId();
        cleanupAssignmentId = childId;
        cleanupParentId = parent.getId();
        doAnswer(invocation -> {
            boolean found = Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM queue_admin_assignments WHERE queue_id = ?)",
                    Boolean.class, queue.getId()));
            assertThat(found).isFalse();
            insertCommitted("""
                    INSERT INTO queue_admin_assignments
                    (id, queue_admin_business_assignment_id, business_id, queue_id, created_by_user_id)
                    VALUES (?, ?, ?, ?, ?)
                    """, childId, parent.getId(), business.getId(), queue.getId(), childActor);
            return found;
        }).when(queueAdminAssignmentRepositorySpy).existsByQueueId(queue.getId());
        authenticate("ROLE_BUSINESS_ADMIN", actor);

        assertThatThrownBy(() -> queueService.deleteQueue(
                queue.getId(), actor, authorities("ROLE_BUSINESS_ADMIN")))
                .isInstanceOf(QueueInUseException.class);
        assertThat(queueRepository.existsById(queue.getId())).isTrue();
        assertThat(queueAdminAssignmentRepository.existsById(childId)).isTrue();
    }

    private Business createBusiness() {
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setCreatedByUserId(UUID.randomUUID());
        business.setName("Deletion test " + UUID.randomUUID());
        business.setTimezone("Asia/Colombo");
        business.setPublic(true);
        return businessRepository.saveAndFlush(business);
    }

    private Queue createQueue(Business business) {
        Queue queue = BeanUtils.instantiateClass(Queue.class);
        queue.setBusiness(business);
        queue.setName("Queue " + UUID.randomUUID());
        queue.setMaxCapacity(10);
        queue.setAverageServiceTimeMinutes(5);
        queue.setActive(true);
        return queueRepository.saveAndFlush(queue);
    }

    private BusinessAdminAssignment createBusinessAdminAssignment(Business business) {
        return createBusinessAdminAssignment(business, UUID.randomUUID());
    }

    private BusinessAdminAssignment createBusinessAdminAssignment(Business business, UUID admin) {
        BusinessAdminAssignment assignment = BeanUtils.instantiateClass(BusinessAdminAssignment.class);
        assignment.setBusiness(business);
        assignment.setAdminUserId(admin);
        assignment.setCreatedByUserId(UUID.randomUUID());
        return businessAdminAssignmentRepository.saveAndFlush(assignment);
    }

    private QueueAdminBusinessAssignment createParentAssignment(Business business) {
        QueueAdminBusinessAssignment assignment = BeanUtils.instantiateClass(
                QueueAdminBusinessAssignment.class);
        assignment.setBusinessId(business.getId());
        assignment.setAdminUserId(UUID.randomUUID());
        assignment.setCreatedByUserId(UUID.randomUUID());
        return queueAdminBusinessAssignmentRepository.saveAndFlush(assignment);
    }

    private QueueAdminAssignment createChildAssignment(
            Business business, Queue queue, QueueAdminBusinessAssignment parent
    ) {
        QueueAdminAssignment assignment = BeanUtils.instantiateClass(QueueAdminAssignment.class);
        assignment.setQueueAdminBusinessAssignmentId(parent.getId());
        assignment.setBusinessId(business.getId());
        assignment.setQueueId(queue.getId());
        assignment.setCreatedByUserId(UUID.randomUUID());
        return queueAdminAssignmentRepository.saveAndFlush(assignment);
    }

    private void revoke(BusinessAdminAssignment assignment) {
        assignment.setRevokedByUserId(UUID.randomUUID());
        assignment.setRevokedAt(Instant.now());
        businessAdminAssignmentRepository.saveAndFlush(assignment);
    }

    private void revoke(QueueAdminBusinessAssignment assignment) {
        assignment.setRevokedByUserId(UUID.randomUUID());
        assignment.setRevokedAt(Instant.now());
        queueAdminBusinessAssignmentRepository.saveAndFlush(assignment);
    }

    private void revoke(QueueAdminAssignment assignment) {
        assignment.setRevokedByUserId(UUID.randomUUID());
        assignment.setRevokedAt(Instant.now());
        queueAdminAssignmentRepository.saveAndFlush(assignment);
    }

    private void insertCommitted(String sql, Object... parameters) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < parameters.length; index++) {
                statement.setObject(index + 1, parameters[index]);
            }
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw new AssertionError("Could not create concurrent assignment reference", exception);
        }
    }

    private void authenticate(String role) {
        authenticate(role, UUID.randomUUID());
    }

    private void authenticate(String role, UUID subject) {
        Jwt token = Jwt.withTokenValue("test")
                .header("alg", "none")
                .subject(subject.toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60))
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
                token, authorities(role)));
    }

    private UUID actorId() {
        return ((JwtAuthenticationToken) SecurityContextHolder.getContext().getAuthentication())
                .getToken().getSubject() == null ? null : UUID.fromString(
                        ((JwtAuthenticationToken) SecurityContextHolder.getContext().getAuthentication())
                                .getToken().getSubject());
    }

    private java.util.List<SimpleGrantedAuthority> authorities(String... roles) {
        return java.util.Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList();
    }

    @TestConfiguration
    static class TestClock {
        @Bean
        java.time.Clock clock() { return java.time.Clock.systemUTC(); }
    }
}
