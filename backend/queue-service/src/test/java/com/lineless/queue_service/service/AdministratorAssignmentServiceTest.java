package com.lineless.queue_service.service;

import com.lineless.queue_service.config.AbstractRepositoryTest;
import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.BusinessAdminAssignment;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.entity.QueueAdminAssignment;
import com.lineless.queue_service.entity.QueueAdminBusinessAssignment;
import com.lineless.queue_service.exception.BusinessAccessDeniedException;
import com.lineless.queue_service.exception.QueueAccessDeniedException;
import com.lineless.queue_service.exception.QueueNotFoundException;
import com.lineless.queue_service.exception.QueueValidationCategory;
import com.lineless.queue_service.exception.QueueValidationException;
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
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({
        AdministratorAssignmentService.class,
        AdministratorAuthorizationService.class,
        AuthenticatedUser.class,
        AdministratorAssignmentServiceTest.TestClockConfiguration.class
})
class AdministratorAssignmentServiceTest extends AbstractRepositoryTest {

    private static final String ROLE_ADMIN = "ROLE_ADMIN";
    private static final String ROLE_BUSINESS_ADMIN = "ROLE_BUSINESS_ADMIN";
    private static final String ROLE_QUEUE_ADMIN = "ROLE_QUEUE_ADMIN";

    @Autowired
    private AdministratorAssignmentService assignmentService;

    @Autowired
    private AdministratorAuthorizationService authorizationService;

    @Autowired
    private BusinessRepository businessRepository;

    @Autowired
    private QueueRepository queueRepository;

    @Autowired
    private BusinessAdminAssignmentRepository businessAdminAssignmentRepository;

    @Autowired
    private QueueAdminBusinessAssignmentRepository queueAdminBusinessAssignmentRepository;

    @Autowired
    private QueueAdminAssignmentRepository queueAdminAssignmentRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void platformAdminCanGrantRevokeRepeatAndRegrantBusinessAdmin() {
        UUID platformAdminId = UUID.randomUUID();
        UUID targetUserId = UUID.randomUUID();
        Business business = createBusiness();
        authenticate(platformAdminId, ROLE_ADMIN);

        BusinessAdminAssignment first = assignmentService.grantBusinessAdmin(
                business.getId(), targetUserId
        );
        assertThat(first.getCreatedByUserId()).isEqualTo(platformAdminId);
        assertThat(businessAdminAssignmentRepository.existsActiveAssignment(
                targetUserId, business.getId()
        )).isTrue();
        assertThat(assignmentService.listBusinessAdmins(business.getId(), false))
                .extracting(BusinessAdminAssignment::getId).containsExactly(first.getId());

        BusinessAdminAssignment revoked = assignmentService.revokeBusinessAdmin(
                business.getId(), first.getId()
        );
        UUID originalRevoker = revoked.getRevokedByUserId();
        Instant originalRevokedAt = revoked.getRevokedAt();
        assertThat(originalRevoker).isEqualTo(platformAdminId);
        assertThat(originalRevokedAt).isNotNull();
        assertThat(businessAdminAssignmentRepository.existsActiveAssignment(
                targetUserId, business.getId()
        )).isFalse();
        assertThat(assignmentService.listBusinessAdmins(business.getId(), true))
                .extracting(BusinessAdminAssignment::getId).containsExactly(first.getId());

        authenticate(UUID.randomUUID(), ROLE_ADMIN);
        BusinessAdminAssignment repeatedRevoke = assignmentService.revokeBusinessAdmin(
                business.getId(), first.getId()
        );
        assertThat(repeatedRevoke.getRevokedByUserId()).isEqualTo(originalRevoker);
        assertThat(repeatedRevoke.getRevokedAt()).isEqualTo(originalRevokedAt);

        BusinessAdminAssignment second = assignmentService.grantBusinessAdmin(
                business.getId(), targetUserId
        );
        assertThat(second.getId()).isNotEqualTo(first.getId());
        assertThat(assignmentService.listBusinessAdmins(business.getId(), true))
                .extracting(BusinessAdminAssignment::getId)
                .containsExactlyInAnyOrder(first.getId(), second.getId());
    }

    @Test
    void nonPlatformAdminCannotManageBusinessAdminAssignments() {
        Business business = createBusiness();
        authenticate(UUID.randomUUID(), ROLE_BUSINESS_ADMIN);

        assertThatThrownBy(() -> assignmentService.grantBusinessAdmin(
                business.getId(), UUID.randomUUID()
        )).isInstanceOf(QueueValidationException.class)
                .extracting(exception -> ((QueueValidationException) exception).getCategory())
                .isEqualTo(QueueValidationCategory.FORBIDDEN);
        assertThatThrownBy(() -> assignmentService.listBusinessAdmins(business.getId(), false))
                .isInstanceOf(QueueValidationException.class);
    }

    @Test
    void assignedBusinessAdminCanGrantQueueAdminToMultipleQueuesAndDualRoleWorksInSameBusiness() {
        Business business = createBusiness();
        UUID businessAdminId = UUID.randomUUID();
        UUID queueAdminId = UUID.randomUUID();
        Queue firstQueue = createQueue(business);
        Queue secondQueue = createQueue(business);
        createBusinessAdminAssignment(business, businessAdminId, UUID.randomUUID());

        authenticate(businessAdminId, ROLE_BUSINESS_ADMIN);
        QueueAdminBusinessAssignment parent = assignmentService.grantQueueAdminBusiness(
                business.getId(), queueAdminId
        );

        authenticate(queueAdminId, ROLE_QUEUE_ADMIN);
        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                queueAdminId, authorities(ROLE_QUEUE_ADMIN), business.getId(), firstQueue.getId()
        )).isInstanceOf(QueueAccessDeniedException.class);

        authenticate(businessAdminId, ROLE_BUSINESS_ADMIN);
        QueueAdminAssignment firstChild = assignmentService.grantQueueAdminQueue(
                business.getId(), firstQueue.getId(), queueAdminId
        );
        QueueAdminAssignment secondChild = assignmentService.grantQueueAdminQueue(
                business.getId(), secondQueue.getId(), queueAdminId
        );
        assertThat(firstChild.getQueueAdminBusinessAssignmentId()).isEqualTo(parent.getId());
        assertThat(secondChild.getQueueAdminBusinessAssignmentId()).isEqualTo(parent.getId());
        assertThat(assignmentService.listQueueAdminQueueAssignments(business.getId(), false))
                .extracting(QueueAdminAssignment::getQueueId)
                .containsExactlyInAnyOrder(firstQueue.getId(), secondQueue.getId());

        authenticate(queueAdminId, ROLE_QUEUE_ADMIN);
        authorizationService.requireQueueManagement(
                queueAdminId, authorities(ROLE_QUEUE_ADMIN), business.getId(), firstQueue.getId()
        );
        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                queueAdminId,
                authorities(ROLE_QUEUE_ADMIN),
                business.getId(),
                createQueue(business).getId()
        )).isInstanceOf(QueueAccessDeniedException.class);

        authenticate(businessAdminId, ROLE_ADMIN);
        assertThatThrownBy(() -> assignmentService.grantQueueAdminBusiness(
                business.getId(), UUID.randomUUID()
        )).isInstanceOf(BusinessAccessDeniedException.class);
    }

    @Test
    void unassignedBusinessAdminCannotManageQueueAdminAssignmentsInAnotherBusiness() {
        Business business = createBusiness();
        UUID actorId = UUID.randomUUID();
        authenticate(actorId, ROLE_BUSINESS_ADMIN);

        assertThatThrownBy(() -> assignmentService.grantQueueAdminBusiness(
                business.getId(), UUID.randomUUID()
        )).isInstanceOf(BusinessAccessDeniedException.class);
        assertThatThrownBy(() -> assignmentService.listQueueAdminBusinessAssignments(
                business.getId(), true
        )).isInstanceOf(BusinessAccessDeniedException.class);
    }

    @Test
    void parentRevocationPreservesChildrenAndRegrantDoesNotReactivateOldChildren() {
        Business business = createBusiness();
        Queue queue = createQueue(business);
        UUID businessAdminId = UUID.randomUUID();
        UUID queueAdminId = UUID.randomUUID();
        createBusinessAdminAssignment(business, businessAdminId, UUID.randomUUID());
        authenticate(businessAdminId, ROLE_BUSINESS_ADMIN);
        QueueAdminBusinessAssignment firstParent = assignmentService.grantQueueAdminBusiness(
                business.getId(), queueAdminId
        );
        QueueAdminAssignment oldChild = assignmentService.grantQueueAdminQueue(
                business.getId(), queue.getId(), queueAdminId
        );

        QueueAdminBusinessAssignment revokedParent = assignmentService.revokeQueueAdminBusiness(
                business.getId(), firstParent.getId()
        );
        assertThat(revokedParent.getRevokedByUserId()).isEqualTo(businessAdminId);
        assertThat(oldChild.getRevokedAt()).isNull();
        assertThat(queueAdminAssignmentRepository.findAllAssignmentsByParentAssignmentId(
                firstParent.getId()
        )).extracting(QueueAdminAssignment::getId).containsExactly(oldChild.getId());

        authenticate(queueAdminId, ROLE_QUEUE_ADMIN);
        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                queueAdminId, authorities(ROLE_QUEUE_ADMIN), business.getId(), queue.getId()
        )).isInstanceOf(QueueAccessDeniedException.class);

        authenticate(businessAdminId, ROLE_BUSINESS_ADMIN);
        QueueAdminBusinessAssignment secondParent = assignmentService.grantQueueAdminBusiness(
                business.getId(), queueAdminId
        );
        assertThat(secondParent.getId()).isNotEqualTo(firstParent.getId());
        authenticate(queueAdminId, ROLE_QUEUE_ADMIN);
        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                queueAdminId, authorities(ROLE_QUEUE_ADMIN), business.getId(), queue.getId()
        )).isInstanceOf(QueueAccessDeniedException.class);

        authenticate(businessAdminId, ROLE_BUSINESS_ADMIN);
        QueueAdminAssignment newChild = assignmentService.grantQueueAdminQueue(
                business.getId(), queue.getId(), queueAdminId
        );
        assertThat(newChild.getId()).isNotEqualTo(oldChild.getId());
        assertThat(newChild.getQueueAdminBusinessAssignmentId()).isEqualTo(secondParent.getId());
    }

    @Test
    void childRevocationIsIdempotentAndRegrantCreatesANewRecord() {
        Business business = createBusiness();
        Queue queue = createQueue(business);
        UUID businessAdminId = UUID.randomUUID();
        UUID queueAdminId = UUID.randomUUID();
        createBusinessAdminAssignment(business, businessAdminId, UUID.randomUUID());
        authenticate(businessAdminId, ROLE_BUSINESS_ADMIN);
        assignmentService.grantQueueAdminBusiness(business.getId(), queueAdminId);
        QueueAdminAssignment child = assignmentService.grantQueueAdminQueue(
                business.getId(), queue.getId(), queueAdminId
        );

        QueueAdminAssignment revoked = assignmentService.revokeQueueAdminQueue(
                business.getId(), queue.getId(), child.getId()
        );
        UUID originalRevoker = revoked.getRevokedByUserId();
        Instant originalRevokedAt = revoked.getRevokedAt();
        UUID secondBusinessAdminId = UUID.randomUUID();
        createBusinessAdminAssignment(business, secondBusinessAdminId, UUID.randomUUID());
        authenticate(secondBusinessAdminId, ROLE_BUSINESS_ADMIN);
        QueueAdminAssignment repeated = assignmentService.revokeQueueAdminQueue(
                business.getId(), queue.getId(), child.getId()
        );
        assertThat(repeated.getRevokedByUserId()).isEqualTo(originalRevoker);
        assertThat(repeated.getRevokedAt()).isEqualTo(originalRevokedAt);

        authenticate(businessAdminId, ROLE_BUSINESS_ADMIN);
        QueueAdminAssignment replacement = assignmentService.grantQueueAdminQueue(
                business.getId(), queue.getId(), queueAdminId
        );
        assertThat(replacement.getId()).isNotEqualTo(child.getId());
        assertThat(assignmentService.listQueueAdminQueueAssignments(business.getId(), true))
                .extracting(QueueAdminAssignment::getId)
                .containsExactlyInAnyOrder(child.getId(), replacement.getId());
    }

    @Test
    void wrongBusinessAndQueueAssignmentIdsCannotBeModified() {
        Business firstBusiness = createBusiness();
        Business secondBusiness = createBusiness();
        Queue firstQueue = createQueue(firstBusiness);
        Queue secondQueue = createQueue(firstBusiness);
        UUID firstBusinessAdmin = UUID.randomUUID();
        UUID secondBusinessAdmin = UUID.randomUUID();
        createBusinessAdminAssignment(firstBusiness, firstBusinessAdmin, UUID.randomUUID());
        createBusinessAdminAssignment(secondBusiness, secondBusinessAdmin, UUID.randomUUID());
        authenticate(firstBusinessAdmin, ROLE_BUSINESS_ADMIN);
        QueueAdminBusinessAssignment firstParent = assignmentService.grantQueueAdminBusiness(
                firstBusiness.getId(), UUID.randomUUID()
        );
        QueueAdminAssignment firstChild = assignmentService.grantQueueAdminQueue(
                firstBusiness.getId(), firstQueue.getId(), firstParent.getAdminUserId()
        );

        assertThatThrownBy(() -> assignmentService.revokeQueueAdminBusiness(
                secondBusiness.getId(), firstParent.getId()
        )).isInstanceOf(BusinessAccessDeniedException.class);
        assertThatThrownBy(() -> assignmentService.revokeQueueAdminQueue(
                firstBusiness.getId(), secondQueue.getId(), firstChild.getId()
        )).isInstanceOf(QueueValidationException.class)
                .extracting(exception -> ((QueueValidationException) exception).getCategory())
                .isEqualTo(QueueValidationCategory.NOT_FOUND);

        authenticate(secondBusinessAdmin, ROLE_BUSINESS_ADMIN);
        assertThatThrownBy(() -> assignmentService.revokeQueueAdminBusiness(
                secondBusiness.getId(), firstParent.getId()
        )).isInstanceOf(QueueValidationException.class)
                .extracting(exception -> ((QueueValidationException) exception).getCategory())
                .isEqualTo(QueueValidationCategory.NOT_FOUND);
        assertThat(firstParent.getRevokedAt()).isNull();
        assertThat(firstChild.getRevokedAt()).isNull();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void databaseRejectsCrossBusinessRoleAssignmentButAllowsDualRoleInSameBusiness() {
        Business firstBusiness = createBusiness();
        Business secondBusiness = createBusiness();
        UUID platformAdminId = UUID.randomUUID();
        UUID targetUserId = UUID.randomUUID();
        UUID secondBusinessAdminId = UUID.randomUUID();
        authenticate(platformAdminId, ROLE_ADMIN);

        try {
            assignmentService.grantBusinessAdmin(firstBusiness.getId(), targetUserId);
            createBusinessAdminAssignment(secondBusiness, secondBusinessAdminId, platformAdminId);
            authenticate(secondBusinessAdminId, ROLE_BUSINESS_ADMIN);
            assertThatThrownBy(() -> assignmentService.grantQueueAdminBusiness(
                    secondBusiness.getId(), targetUserId
            )).isInstanceOf(QueueValidationException.class)
                    .extracting(exception -> ((QueueValidationException) exception).getCategory())
                    .isEqualTo(QueueValidationCategory.CONFLICT);

            UUID businessAdminId = UUID.randomUUID();
            createBusinessAdminAssignment(firstBusiness, businessAdminId, platformAdminId);
            authenticate(businessAdminId, ROLE_BUSINESS_ADMIN);
            QueueAdminBusinessAssignment sameBusinessQueueAdmin =
                    assignmentService.grantQueueAdminBusiness(firstBusiness.getId(), targetUserId);
            assertThat(sameBusinessQueueAdmin.getBusinessId()).isEqualTo(firstBusiness.getId());
        } finally {
            jdbcTemplate.update("DELETE FROM queue_admin_business_assignments WHERE business_id IN (?, ?)",
                    firstBusiness.getId(), secondBusiness.getId());
            jdbcTemplate.update("DELETE FROM business_admin_assignments WHERE business_id IN (?, ?)",
                    firstBusiness.getId(), secondBusiness.getId());
            businessRepository.deleteById(firstBusiness.getId());
            businessRepository.deleteById(secondBusiness.getId());
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentBusinessAdminGrantsLeaveOneActiveRecord() throws Exception {
        Business business = createBusiness();
        UUID platformAdminId = UUID.randomUUID();
        UUID targetUserId = UUID.randomUUID();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> attempts = new ArrayList<>();
            for (int index = 0; index < 2; index++) {
                attempts.add(executor.submit(() -> {
                    authenticate(platformAdminId, ROLE_ADMIN);
                    start.await();
                    try {
                        assignmentService.grantBusinessAdmin(business.getId(), targetUserId);
                        return true;
                    } catch (QueueValidationException exception) {
                        if (exception.getCategory() != QueueValidationCategory.CONFLICT) {
                            throw exception;
                        }
                        return false;
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                }));
            }
            start.countDown();
            assertThat(attempts.stream().map(this::getResult).filter(Boolean::booleanValue).count())
                    .isEqualTo(1);
            assertThat(businessAdminAssignmentRepository.findByBusinessIdAndRevokedAtIsNull(
                    business.getId()
            )).hasSize(1);
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(10, TimeUnit.SECONDS);
            jdbcTemplate.update(
                    "DELETE FROM business_admin_assignments WHERE business_id = ?",
                    business.getId()
            );
            businessRepository.deleteById(business.getId());
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void parentRevocationRacingWithChildGrantCannotGrantUnderInactiveParent() throws Exception {
        Business business = createBusiness();
        Queue queue = createQueue(business);
        UUID actorId = UUID.randomUUID();
        UUID queueAdminId = UUID.randomUUID();
        BusinessAdminAssignment actorAssignment = createBusinessAdminAssignment(
                business, actorId, UUID.randomUUID()
        );
        QueueAdminBusinessAssignment parent = createQueueAdminBusinessAssignment(
                business, queueAdminId, actorId
        );

        ExecutorService executor = Executors.newSingleThreadExecutor();
        AtomicInteger childBackendPid = new AtomicInteger();
        Future<QueueAdminAssignment> childGrant = null;
        try {
            childGrant = executor.submit(() -> {
                authenticate(actorId, ROLE_BUSINESS_ADMIN);
                TransactionTemplate workerTransaction = new TransactionTemplate(transactionManager);
                return workerTransaction.execute(status -> {
                    childBackendPid.set(jdbcTemplate.queryForObject(
                            "SELECT pg_backend_pid()", Integer.class
                    ));
                    return assignmentService.grantQueueAdminQueue(
                            business.getId(), queue.getId(), queueAdminId
                    );
                });
            });

            TransactionTemplate revokeTransaction = new TransactionTemplate(transactionManager);
            revokeTransaction.executeWithoutResult(status -> {
                jdbcTemplate.update("""
                        UPDATE queue_admin_business_assignments
                        SET revoked_by_user_id = ?, revoked_at = CURRENT_TIMESTAMP
                        WHERE id = ?
                        """, actorId, parent.getId());
                assertThat(awaitLockWait(childBackendPid, Duration.ofSeconds(10))).isTrue();
            });

            Future<QueueAdminAssignment> attemptedGrant = childGrant;
            assertThatThrownBy(() -> attemptedGrant.get(10, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(QueueValidationException.class);
            assertThat(queueAdminBusinessAssignmentRepository.findById(parent.getId()))
                    .get().extracting(QueueAdminBusinessAssignment::getRevokedAt).isNotNull();
            assertThat(queueAdminAssignmentRepository.findAllAssignmentsByParentAssignmentId(
                    parent.getId()
            )).isEmpty();
        } finally {
            if (childGrant != null && !childGrant.isDone()) {
                childGrant.cancel(true);
            }
            executor.shutdownNow();
            executor.awaitTermination(10, TimeUnit.SECONDS);
            jdbcTemplate.update(
                    "DELETE FROM queue_admin_assignments WHERE queue_admin_business_assignment_id = ?",
                    parent.getId()
            );
            jdbcTemplate.update(
                    "DELETE FROM queue_admin_business_assignments WHERE id = ?",
                    parent.getId()
            );
            jdbcTemplate.update(
                    "DELETE FROM business_admin_assignments WHERE id = ?",
                    actorAssignment.getId()
            );
            queueRepository.deleteById(queue.getId());
            businessRepository.deleteById(business.getId());
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void queueAdminGrantRequiresActiveParentAndQueueToBelongToBusiness() {
        Business business = createBusiness();
        Business otherBusiness = createBusiness();
        Queue queue = createQueue(business);
        Queue otherBusinessQueue = createQueue(otherBusiness);
        UUID actorId = UUID.randomUUID();
        UUID queueAdminId = UUID.randomUUID();
        createBusinessAdminAssignment(business, actorId, UUID.randomUUID());
        authenticate(actorId, ROLE_BUSINESS_ADMIN);

        assertThatThrownBy(() -> assignmentService.grantQueueAdminQueue(
                business.getId(), queue.getId(), queueAdminId
        )).isInstanceOf(QueueValidationException.class)
                .extracting(exception -> ((QueueValidationException) exception).getCategory())
                .isEqualTo(QueueValidationCategory.CONFLICT);
        assignmentService.grantQueueAdminBusiness(business.getId(), queueAdminId);
        assertThatThrownBy(() -> assignmentService.grantQueueAdminQueue(
                business.getId(), otherBusinessQueue.getId(), queueAdminId
        )).isInstanceOf(QueueNotFoundException.class);
    }

    private Business createBusiness() {
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setCreatedByUserId(UUID.randomUUID());
        business.setName("Assignment Test Business " + UUID.randomUUID());
        business.setTimezone("Asia/Colombo");
        return businessRepository.saveAndFlush(business);
    }

    private Queue createQueue(Business business) {
        Queue queue = BeanUtils.instantiateClass(Queue.class);
        queue.setBusiness(business);
        queue.setName("Assignment Test Queue " + UUID.randomUUID());
        queue.setMaxCapacity(10);
        queue.setAverageServiceTimeMinutes(5);
        return queueRepository.saveAndFlush(queue);
    }

    private BusinessAdminAssignment createBusinessAdminAssignment(
            Business business,
            UUID adminUserId,
            UUID createdByUserId
    ) {
        BusinessAdminAssignment assignment = BeanUtils.instantiateClass(
                BusinessAdminAssignment.class
        );
        assignment.setBusiness(business);
        assignment.setAdminUserId(adminUserId);
        assignment.setCreatedByUserId(createdByUserId);
        return businessAdminAssignmentRepository.saveAndFlush(assignment);
    }

    private QueueAdminBusinessAssignment createQueueAdminBusinessAssignment(
            Business business,
            UUID adminUserId,
            UUID createdByUserId
    ) {
        QueueAdminBusinessAssignment assignment = BeanUtils.instantiateClass(
                QueueAdminBusinessAssignment.class
        );
        assignment.setBusinessId(business.getId());
        assignment.setBusiness(business);
        assignment.setAdminUserId(adminUserId);
        assignment.setCreatedByUserId(createdByUserId);
        return queueAdminBusinessAssignmentRepository.saveAndFlush(assignment);
    }

    private Collection<SimpleGrantedAuthority> authorities(String... roles) {
        return java.util.Arrays.stream(roles)
                .map(SimpleGrantedAuthority::new)
                .toList();
    }

    private void authenticate(UUID userId, String... roles) {
        Instant now = Instant.now();
        Jwt jwt = Jwt.withTokenValue("assignment-test-token")
                .header("alg", "none")
                .subject(userId.toString())
                .issuedAt(now)
                .expiresAt(now.plusSeconds(300))
                .build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, authorities(roles))
        );
    }

    private Boolean getResult(Future<Boolean> future) {
        try {
            return future.get(10, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for concurrent grant", exception);
        } catch (ExecutionException exception) {
            throw new IllegalStateException("Concurrent grant failed unexpectedly", exception.getCause());
        } catch (java.util.concurrent.TimeoutException exception) {
            throw new IllegalStateException("Concurrent grant timed out", exception);
        }
    }

    private boolean awaitLockWait(AtomicInteger backendPid, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            int pid = backendPid.get();
            if (pid > 0) {
                Boolean waiting = jdbcTemplate.queryForObject("""
                        SELECT EXISTS (
                            SELECT 1 FROM pg_stat_activity
                            WHERE pid = ? AND wait_event_type = 'Lock'
                        )
                        """, Boolean.class, pid);
                if (Boolean.TRUE.equals(waiting)) {
                    return true;
                }
            }
            Thread.onSpinWait();
        }
        return false;
    }

    @TestConfiguration
    static class TestClockConfiguration {

        @Bean
        @Primary
        Clock assignmentTestClock() {
            return Clock.systemUTC();
        }
    }
}
