package com.lineless.queue_service.repository;

import com.lineless.queue_service.config.AbstractRepositoryTest;
import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.BusinessAdminAssignment;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.entity.QueueAdminAssignment;
import com.lineless.queue_service.entity.QueueAdminBusinessAssignment;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AdministratorAssignmentRepositoryTest extends AbstractRepositoryTest {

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

    @Test
    void shouldFindOnlyActiveBusinessAdminAssignmentsForUserAndBusiness() {
        UUID adminUserId = UUID.randomUUID();
        Business business = createBusiness();
        BusinessAdminAssignment revoked = createBusinessAdminAssignment(business, adminUserId);
        revoke(revoked);
        assertThat(businessAdminAssignmentRepository.existsActiveAssignment(
                adminUserId, business.getId()
        )).isFalse();
        BusinessAdminAssignment active = createBusinessAdminAssignment(business, adminUserId);

        assertThat(businessAdminAssignmentRepository.existsActiveAssignment(
                adminUserId, business.getId()
        )).isTrue();
        assertThat(businessAdminAssignmentRepository.findByAdminUserIdAndRevokedAtIsNull(
                adminUserId
        )).extracting(BusinessAdminAssignment::getId).containsExactly(active.getId());
    }

    @Test
    void shouldListBusinessAdminAssignmentsByBusinessAndScopeAssignmentLookup() {
        Business business = createBusiness();
        Business otherBusiness = createBusiness();
        BusinessAdminAssignment active = createBusinessAdminAssignment(
                business, UUID.randomUUID()
        );
        BusinessAdminAssignment revoked = createBusinessAdminAssignment(
                business, UUID.randomUUID()
        );
        revoke(revoked);
        createBusinessAdminAssignment(otherBusiness, UUID.randomUUID());

        assertThat(businessAdminAssignmentRepository.findByBusinessIdAndRevokedAtIsNull(
                business.getId()
        )).extracting(BusinessAdminAssignment::getId).containsExactly(active.getId());
        assertThat(businessAdminAssignmentRepository.findByBusinessIdOrderByCreatedAtDesc(
                business.getId()
        )).extracting(BusinessAdminAssignment::getId)
                .containsExactlyInAnyOrder(active.getId(), revoked.getId());
        assertThat(businessAdminAssignmentRepository.findByIdAndBusinessId(
                active.getId(), otherBusiness.getId()
        )).isEmpty();
    }

    @Test
    void shouldFindOnlyActiveQueueAdminBusinessAssignmentsForUserAndBusiness() {
        UUID adminUserId = UUID.randomUUID();
        Business business = createBusiness();
        QueueAdminBusinessAssignment revoked = createQueueAdminBusinessAssignment(
                business, adminUserId
        );
        revoke(revoked);
        assertThat(queueAdminBusinessAssignmentRepository.existsActiveAssignment(
                adminUserId, business.getId()
        )).isFalse();
        QueueAdminBusinessAssignment active = createQueueAdminBusinessAssignment(
                business, adminUserId
        );

        assertThat(queueAdminBusinessAssignmentRepository.existsActiveAssignment(
                adminUserId, business.getId()
        )).isTrue();
        assertThat(queueAdminBusinessAssignmentRepository.findByAdminUserIdAndRevokedAtIsNull(
                adminUserId
        )).extracting(QueueAdminBusinessAssignment::getId)
                .containsExactly(active.getId());
    }

    @Test
    void shouldListQueueAdminParentAssignmentsByBusinessAndTarget() {
        UUID userId = UUID.randomUUID();
        Business business = createBusiness();
        Business otherBusiness = createBusiness();
        QueueAdminBusinessAssignment active = createQueueAdminBusinessAssignment(
                business, userId
        );
        QueueAdminBusinessAssignment revoked = createQueueAdminBusinessAssignment(
                business, UUID.randomUUID()
        );
        revoke(revoked);
        createQueueAdminBusinessAssignment(otherBusiness, UUID.randomUUID());

        assertThat(queueAdminBusinessAssignmentRepository
                .findByAdminUserIdAndBusinessIdAndRevokedAtIsNull(userId, business.getId()))
                .get().extracting(QueueAdminBusinessAssignment::getId).isEqualTo(active.getId());
        assertThat(queueAdminBusinessAssignmentRepository.findByBusinessIdAndRevokedAtIsNull(
                business.getId()
        )).extracting(QueueAdminBusinessAssignment::getId).containsExactly(active.getId());
        assertThat(queueAdminBusinessAssignmentRepository.findByBusinessIdOrderByCreatedAtDesc(
                business.getId()
        )).extracting(QueueAdminBusinessAssignment::getId)
                .containsExactlyInAnyOrder(active.getId(), revoked.getId());
    }

    @Test
    void shouldScopeQueueAdminAuthorizationToAssignedBusinessAndQueues() {
        UUID adminUserId = UUID.randomUUID();
        Business business = createBusiness();
        Business otherBusiness = createBusiness();
        Queue firstQueue = createQueue(business);
        Queue secondQueue = createQueue(business);
        Queue unassignedQueue = createQueue(business);
        Queue otherBusinessQueue = createQueue(otherBusiness);
        QueueAdminBusinessAssignment parent = createQueueAdminBusinessAssignment(
                business, adminUserId
        );
        createQueueAdminAssignment(parent, business, firstQueue);
        createQueueAdminAssignment(parent, business, secondQueue);

        assertThat(queueAdminAssignmentRepository.existsActiveAssignment(
                adminUserId, business.getId(), firstQueue.getId()
        )).isTrue();
        assertThat(queueAdminAssignmentRepository.existsActiveAssignment(
                adminUserId, business.getId(), otherBusinessQueue.getId()
        )).isFalse();
        assertThat(queueAdminAssignmentRepository.existsActiveAssignment(
                adminUserId, business.getId(), unassignedQueue.getId()
        )).isFalse();
        assertThat(queueAdminAssignmentRepository.existsActiveAssignment(
                adminUserId, otherBusiness.getId(), firstQueue.getId()
        )).isFalse();
        assertThat(queueAdminAssignmentRepository.findActiveAssignmentsForUser(adminUserId))
                .hasSize(2)
                .extracting(QueueAdminAssignment::getQueueId)
                .containsExactlyInAnyOrder(firstQueue.getId(), secondQueue.getId());
    }

    @Test
    void shouldNotAuthorizeQueueWhenParentBusinessAssignmentIsRevoked() {
        UUID adminUserId = UUID.randomUUID();
        Business business = createBusiness();
        Queue queue = createQueue(business);
        QueueAdminBusinessAssignment parent = createQueueAdminBusinessAssignment(
                business, adminUserId
        );
        QueueAdminAssignment child = createQueueAdminAssignment(parent, business, queue);

        revoke(parent);

        assertThat(child.getRevokedAt()).isNull();
        assertThat(queueAdminAssignmentRepository.existsActiveAssignment(
                adminUserId, business.getId(), queue.getId()
        )).isFalse();
        assertThat(queueAdminAssignmentRepository.findActiveAssignmentsForUser(adminUserId))
                .isEmpty();
    }

    @Test
    void shouldNotTreatRevokedQueueAssignmentAsActiveWhenParentRemainsActive() {
        UUID adminUserId = UUID.randomUUID();
        Business business = createBusiness();
        Queue queue = createQueue(business);
        QueueAdminBusinessAssignment parent = createQueueAdminBusinessAssignment(
                business, adminUserId
        );
        QueueAdminAssignment child = createQueueAdminAssignment(parent, business, queue);

        revoke(child);

        assertThat(queueAdminBusinessAssignmentRepository.existsActiveAssignment(
                adminUserId, business.getId()
        )).isTrue();
        assertThat(parent.getRevokedAt()).isNull();
        assertThat(queueAdminAssignmentRepository.existsActiveAssignment(
                adminUserId, business.getId(), queue.getId()
        )).isFalse();
        assertThat(queueAdminAssignmentRepository.findActiveAssignmentsForUser(adminUserId))
                .extracting(QueueAdminAssignment::getId)
                .doesNotContain(child.getId());
    }

    @Test
    void shouldFindOnlyActiveAssignedQueueIdsScopedToBusinessAndActiveParent() {
        UUID adminUserId = UUID.randomUUID();
        Business business = createBusiness();
        Business otherBusiness = createBusiness();
        Queue activeQueue = createQueue(business);
        Queue revokedChildQueue = createQueue(business);
        Queue revokedParentQueue = createQueue(business);
        createQueue(business);
        Queue otherAdminQueue = createQueue(business);
        Queue otherBusinessQueue = createQueue(otherBusiness);

        QueueAdminBusinessAssignment revokedParent = createQueueAdminBusinessAssignment(
                business, adminUserId
        );
        createQueueAdminAssignment(revokedParent, business, revokedParentQueue);
        revoke(revokedParent);

        QueueAdminBusinessAssignment activeParent = createQueueAdminBusinessAssignment(
                business, adminUserId
        );
        createQueueAdminAssignment(activeParent, business, activeQueue);
        QueueAdminAssignment revokedChild = createQueueAdminAssignment(
                activeParent, business, revokedChildQueue
        );
        revoke(revokedChild);

        QueueAdminBusinessAssignment otherBusinessParent = createQueueAdminBusinessAssignment(
                otherBusiness, UUID.randomUUID()
        );
        createQueueAdminAssignment(otherBusinessParent, otherBusiness, otherBusinessQueue);
        QueueAdminBusinessAssignment otherAdminParent = createQueueAdminBusinessAssignment(
                business, UUID.randomUUID()
        );
        createQueueAdminAssignment(otherAdminParent, business, otherAdminQueue);

        assertThat(queueAdminAssignmentRepository.findActiveQueueIdsForUserAndBusiness(
                adminUserId, business.getId()
        )).containsExactly(activeQueue.getId());
    }

    @Test
    void shouldListQueueAssignmentsByBusinessAndParentWithCorrectActiveSemantics() {
        Business business = createBusiness();
        Queue queueOne = createQueue(business);
        Queue queueTwo = createQueue(business);
        UUID adminUserId = UUID.randomUUID();
        QueueAdminBusinessAssignment activeParent = createQueueAdminBusinessAssignment(
                business, adminUserId
        );
        QueueAdminAssignment activeChild = createQueueAdminAssignment(
                activeParent, business, queueOne
        );
        QueueAdminAssignment revokedChild = createQueueAdminAssignment(
                activeParent, business, queueTwo
        );
        revoke(revokedChild);
        QueueAdminBusinessAssignment revokedParent = createQueueAdminBusinessAssignment(
                business, UUID.randomUUID()
        );
        QueueAdminAssignment childUnderRevokedParent = createQueueAdminAssignment(
                revokedParent, business, createQueue(business)
        );
        revoke(revokedParent);

        assertThat(queueAdminAssignmentRepository.findActiveAssignmentsByBusinessId(
                business.getId()
        )).extracting(QueueAdminAssignment::getId).containsExactly(activeChild.getId());
        assertThat(queueAdminAssignmentRepository.findAllAssignmentsByBusinessId(
                business.getId()
        )).extracting(QueueAdminAssignment::getId)
                .containsExactlyInAnyOrder(
                        activeChild.getId(), revokedChild.getId(), childUnderRevokedParent.getId()
                );
        assertThat(queueAdminAssignmentRepository.findActiveAssignmentsByParentAssignmentId(
                activeParent.getId()
        )).extracting(QueueAdminAssignment::getId).containsExactly(activeChild.getId());
        assertThat(queueAdminAssignmentRepository.findAllAssignmentsByParentAssignmentId(
                revokedParent.getId()
        )).extracting(QueueAdminAssignment::getId)
                .containsExactly(childUnderRevokedParent.getId());
        assertThat(queueAdminAssignmentRepository.findByIdAndBusinessIdAndQueueId(
                activeChild.getId(), business.getId(), queueTwo.getId()
        )).isEmpty();
    }

    @Test
    void shouldFindOnlyActiveQueuesForBusinessAmongAssignedQueueIds() {
        Business business = createBusiness();
        Business otherBusiness = createBusiness();
        Queue activeQueue = createQueue(business);
        Queue inactiveQueue = createQueue(business);
        inactiveQueue.setActive(false);
        queueRepository.saveAndFlush(inactiveQueue);
        Queue otherBusinessQueue = createQueue(otherBusiness);

        assertThat(queueRepository.findByBusinessIdAndIdInAndIsActiveTrue(
                business.getId(),
                List.of(activeQueue.getId(), inactiveQueue.getId(), otherBusinessQueue.getId())
        )).extracting(Queue::getId).containsExactly(activeQueue.getId());
    }

    private Business createBusiness() {
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setCreatedByUserId(UUID.randomUUID());
        business.setName("Test Business " + UUID.randomUUID());
        business.setTimezone("Asia/Colombo");
        return businessRepository.saveAndFlush(business);
    }

    private Queue createQueue(Business business) {
        Queue queue = BeanUtils.instantiateClass(Queue.class);
        queue.setBusiness(business);
        queue.setName("Queue " + UUID.randomUUID());
        queue.setMaxCapacity(20);
        queue.setAverageServiceTimeMinutes(5);
        return queueRepository.saveAndFlush(queue);
    }

    private BusinessAdminAssignment createBusinessAdminAssignment(
            Business business,
            UUID adminUserId
    ) {
        BusinessAdminAssignment assignment = BeanUtils.instantiateClass(
                BusinessAdminAssignment.class
        );
        assignment.setBusiness(business);
        assignment.setAdminUserId(adminUserId);
        assignment.setCreatedByUserId(UUID.randomUUID());
        return businessAdminAssignmentRepository.saveAndFlush(assignment);
    }

    private QueueAdminBusinessAssignment createQueueAdminBusinessAssignment(
            Business business,
            UUID adminUserId
    ) {
        QueueAdminBusinessAssignment assignment = BeanUtils.instantiateClass(
                QueueAdminBusinessAssignment.class
        );
        assignment.setBusinessId(business.getId());
        assignment.setBusiness(business);
        assignment.setAdminUserId(adminUserId);
        assignment.setCreatedByUserId(UUID.randomUUID());
        return queueAdminBusinessAssignmentRepository.saveAndFlush(assignment);
    }

    private QueueAdminAssignment createQueueAdminAssignment(
            QueueAdminBusinessAssignment parent,
            Business business,
            Queue queue
    ) {
        QueueAdminAssignment assignment = BeanUtils.instantiateClass(QueueAdminAssignment.class);
        assignment.setQueueAdminBusinessAssignmentId(parent.getId());
        assignment.setBusinessId(business.getId());
        assignment.setQueueId(queue.getId());
        assignment.setQueueAdminBusinessAssignment(parent);
        assignment.setQueue(queue);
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
}
