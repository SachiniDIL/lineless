package com.lineless.queue_service.repository;

import com.lineless.queue_service.config.AbstractRepositoryTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.flywaydb.core.Flyway;
import javax.sql.DataSource;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdministratorAssignmentMigrationTest extends AbstractRepositoryTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private DataSource dataSource;

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void shouldMakeExistingBusinessesPublicWhenMigrationRuns() {
        String schema = "business_public_migration_" + UUID.randomUUID().toString().replace("-", "");
        try {
            Flyway.configure()
                    .dataSource(dataSource)
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration")
                    .target("3")
                    .load()
                    .migrate();

            UUID businessId = UUID.randomUUID();
            JdbcTemplate migrationJdbc = new JdbcTemplate(dataSource);
            migrationJdbc.update(
                    "INSERT INTO " + schema + ".businesses "
                            + "(id, created_by_user_id, name, is_public) VALUES (?, ?, ?, FALSE)",
                    businessId, UUID.randomUUID(), "Legacy private business"
            );

            Flyway.configure()
                    .dataSource(dataSource)
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();

            assertThat(migrationJdbc.queryForObject(
                    "SELECT is_public FROM " + schema + ".businesses WHERE id = ?",
                    Boolean.class,
                    businessId
            )).isTrue();
        } finally {
            new JdbcTemplate(dataSource).execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    @Test
    void shouldRenameCreatorColumnAndCreateAssignmentTables() {
        assertThat(columnExists("businesses", "created_by_user_id")).isTrue();
        assertThat(columnExists("businesses", "owner_user_id")).isFalse();
        assertThat(tableExists("business_admin_assignments")).isTrue();
        assertThat(tableExists("queue_admin_business_assignments")).isTrue();
        assertThat(tableExists("queue_admin_assignments")).isTrue();
    }

    @Test
    void shouldAllowBothAdminRolesInTheSameBusinessAndMultipleQueueAssignments() {
        UUID businessId = createBusiness();
        UUID queueId = createQueue(businessId);
        UUID adminUserId = UUID.randomUUID();
        UUID businessAssignmentId = UUID.randomUUID();
        UUID queueBusinessAssignmentId = UUID.randomUUID();

        insertBusinessAdminAssignment(businessAssignmentId, businessId, adminUserId);
        insertQueueAdminBusinessAssignment(queueBusinessAssignmentId, businessId, adminUserId);
        insertQueueAdminAssignment(UUID.randomUUID(), queueBusinessAssignmentId, businessId, queueId);
        insertQueueAdminAssignment(UUID.randomUUID(), queueBusinessAssignmentId, businessId,
                createQueue(businessId));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM queue_admin_assignments",
                Integer.class
        )).isEqualTo(2);
    }

    @Test
    void shouldRejectActiveAssignmentsAcrossDifferentBusinesses() {
        UUID businessId = createBusiness();
        UUID anotherBusinessId = createBusiness();
        UUID adminUserId = UUID.randomUUID();

        insertBusinessAdminAssignment(UUID.randomUUID(), businessId, adminUserId);

        assertThatThrownBy(() -> insertQueueAdminBusinessAssignment(
                UUID.randomUUID(), anotherBusinessId, adminUserId
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void shouldRejectQueueAssignmentWhoseParentBusinessDiffersFromQueueBusiness() {
        UUID businessId = createBusiness();
        UUID anotherBusinessId = createBusiness();
        UUID queueId = createQueue(anotherBusinessId);
        UUID parentId = UUID.randomUUID();
        insertQueueAdminBusinessAssignment(parentId, businessId, UUID.randomUUID());

        assertThatThrownBy(() -> insertQueueAdminAssignment(
                UUID.randomUUID(), parentId, businessId, queueId
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void shouldRejectChangesToActiveAssignmentScope() {
        UUID businessId = createBusiness();
        UUID anotherBusinessId = createBusiness();
        UUID userId = UUID.randomUUID();
        UUID businessAssignmentId = UUID.randomUUID();
        UUID queueBusinessAssignmentId = UUID.randomUUID();
        insertBusinessAdminAssignment(businessAssignmentId, businessId, userId);
        insertQueueAdminBusinessAssignment(queueBusinessAssignmentId, businessId, userId);

        assertThatThrownBy(() -> jdbcTemplate.update("""
                UPDATE queue_admin_business_assignments
                SET business_id = ?
                WHERE id = ?
                """, anotherBusinessId, queueBusinessAssignmentId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void shouldRejectCrossBusinessAssignmentsWhenBusinessAdminInsertIsFirst() throws Exception {
        assertConcurrentAssignmentOutcome(true, false);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void shouldRejectCrossBusinessAssignmentsWhenQueueAdminInsertIsFirst() throws Exception {
        assertConcurrentAssignmentOutcome(false, false);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void shouldAllowSameBusinessAssignmentsWhenBusinessAdminInsertIsFirst() throws Exception {
        assertConcurrentAssignmentOutcome(true, true);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void shouldAllowSameBusinessAssignmentsWhenQueueAdminInsertIsFirst() throws Exception {
        assertConcurrentAssignmentOutcome(false, true);
    }

    @Test
    void shouldPreventReactivatingRevokedAssignmentHistory() {
        UUID businessId = createBusiness();
        UUID userId = UUID.randomUUID();
        UUID assignmentId = UUID.randomUUID();
        insertQueueAdminBusinessAssignment(assignmentId, businessId, userId);
        jdbcTemplate.update("""
                UPDATE queue_admin_business_assignments
                SET revoked_by_user_id = ?, revoked_at = CURRENT_TIMESTAMP
                WHERE id = ?
                """, UUID.randomUUID(), assignmentId);

        assertThatThrownBy(() -> jdbcTemplate.update("""
                UPDATE queue_admin_business_assignments
                SET revoked_by_user_id = NULL, revoked_at = NULL
                WHERE id = ?
                """, assignmentId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void shouldNotRevokeChildQueueAssignmentWhenParentIsRevoked() {
        UUID businessId = createBusiness();
        UUID queueId = createQueue(businessId);
        UUID parentId = UUID.randomUUID();
        UUID childId = UUID.randomUUID();
        insertQueueAdminBusinessAssignment(parentId, businessId, UUID.randomUUID());
        insertQueueAdminAssignment(childId, parentId, businessId, queueId);

        jdbcTemplate.update("""
                UPDATE queue_admin_business_assignments
                SET revoked_by_user_id = ?, revoked_at = CURRENT_TIMESTAMP
                WHERE id = ?
                """, UUID.randomUUID(), parentId);

        assertThat(jdbcTemplate.queryForObject("""
                SELECT revoked_at IS NULL FROM queue_admin_assignments WHERE id = ?
                """, Boolean.class, childId)).isTrue();
    }

    private UUID createBusiness() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO businesses (id, created_by_user_id, name) VALUES (?, ?, ?)",
                id, UUID.randomUUID(), "Business " + id
        );
        return id;
    }

    private void assertConcurrentAssignmentOutcome(
            boolean businessAdminFirst,
            boolean sameBusiness
    ) throws Exception {
        UUID businessId = createBusiness();
        UUID otherBusinessId = sameBusiness ? businessId : createBusiness();
        UUID adminUserId = UUID.randomUUID();
        CountDownLatch firstInsertHoldingLock = new CountDownLatch(1);
        CountDownLatch releaseFirstTransaction = new CountDownLatch(1);
        CountDownLatch secondInsertStarting = new CountDownLatch(1);
        AtomicInteger secondBackendPid = new AtomicInteger();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        Future<?> first = null;
        Future<?> second = null;

        try {
            first = executor.submit(() -> inTransaction(() -> {
                insertAssignment(businessAdminFirst, businessId, adminUserId);
                firstInsertHoldingLock.countDown();
                await(releaseFirstTransaction);
            }));
            assertThat(firstInsertHoldingLock.await(10, TimeUnit.SECONDS)).isTrue();

            second = executor.submit(() -> inTransaction(() -> {
                secondBackendPid.set(jdbcTemplate.queryForObject(
                        "SELECT pg_backend_pid()", Integer.class
                ));
                secondInsertStarting.countDown();
                insertAssignment(!businessAdminFirst, otherBusinessId, adminUserId);
            }));
            assertThat(secondInsertStarting.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(awaitAdvisoryLockWait(secondBackendPid.get())).isTrue();

            releaseFirstTransaction.countDown();
            first.get(10, TimeUnit.SECONDS);
            if (sameBusiness) {
                second.get(10, TimeUnit.SECONDS);
            } else {
                Future<?> blockedInsert = second;
                assertThatThrownBy(() -> blockedInsert.get(10, TimeUnit.SECONDS))
                        .isInstanceOf(ExecutionException.class)
                        .hasCauseInstanceOf(DataIntegrityViolationException.class);
            }
        } finally {
            releaseFirstTransaction.countDown();
            executor.shutdownNow();
            executor.awaitTermination(10, TimeUnit.SECONDS);
            jdbcTemplate.update(
                    "DELETE FROM business_admin_assignments WHERE admin_user_id = ?",
                    adminUserId
            );
            jdbcTemplate.update(
                    "DELETE FROM queue_admin_business_assignments WHERE admin_user_id = ?",
                    adminUserId
            );
            jdbcTemplate.update("DELETE FROM businesses WHERE id IN (?, ?)",
                    businessId, otherBusinessId);
        }
    }

    private void insertAssignment(boolean businessAdmin, UUID businessId, UUID adminUserId) {
        if (businessAdmin) {
            insertBusinessAdminAssignment(UUID.randomUUID(), businessId, adminUserId);
        } else {
            insertQueueAdminBusinessAssignment(UUID.randomUUID(), businessId, adminUserId);
        }
    }

    private void inTransaction(Runnable action) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.executeWithoutResult(status -> action.run());
    }

    private void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for test transaction release");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while awaiting test coordination", exception);
        }
    }

    private boolean awaitAdvisoryLockWait(int backendPid) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            Boolean waiting = jdbcTemplate.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM pg_locks
                        WHERE pid = ? AND locktype = 'advisory' AND NOT granted
                    )
                    """, Boolean.class, backendPid);
            if (Boolean.TRUE.equals(waiting)) {
                return true;
            }
            Thread.onSpinWait();
        }
        return false;
    }

    private UUID createQueue(UUID businessId) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO queues (id, business_id, name, max_capacity,
                                    average_service_time_minutes)
                VALUES (?, ?, ?, 10, 5)
                """, id, businessId, "Queue " + id);
        return id;
    }

    private void insertBusinessAdminAssignment(UUID id, UUID businessId, UUID adminUserId) {
        jdbcTemplate.update("""
                INSERT INTO business_admin_assignments
                    (id, business_id, admin_user_id, created_by_user_id)
                VALUES (?, ?, ?, ?)
                """, id, businessId, adminUserId, UUID.randomUUID());
    }

    private void insertQueueAdminBusinessAssignment(
            UUID id,
            UUID businessId,
            UUID adminUserId
    ) {
        jdbcTemplate.update("""
                INSERT INTO queue_admin_business_assignments
                    (id, business_id, admin_user_id, created_by_user_id)
                VALUES (?, ?, ?, ?)
                """, id, businessId, adminUserId, UUID.randomUUID());
    }

    private void insertQueueAdminAssignment(
            UUID id,
            UUID parentId,
            UUID businessId,
            UUID queueId
    ) {
        jdbcTemplate.update("""
                INSERT INTO queue_admin_assignments
                    (id, queue_admin_business_assignment_id, business_id, queue_id,
                     created_by_user_id)
                VALUES (?, ?, ?, ?, ?)
                """, id, parentId, businessId, queueId, UUID.randomUUID());
    }

    private boolean columnExists(String table, String column) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM information_schema.columns
                    WHERE table_schema = current_schema()
                      AND table_name = ? AND column_name = ?
                )
                """, Boolean.class, table, column));
    }

    private boolean tableExists(String table) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM information_schema.tables
                    WHERE table_schema = current_schema() AND table_name = ?
                )
                """, Boolean.class, table));
    }
}
