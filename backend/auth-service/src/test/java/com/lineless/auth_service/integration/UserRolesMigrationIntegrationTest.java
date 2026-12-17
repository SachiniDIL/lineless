package com.lineless.auth_service.integration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class UserRolesMigrationIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("lineless_migration_test")
                    .withUsername("test")
                    .withPassword("test");

    @Test
    void shouldBackfillUserRolesPreserveAdminAndDropLegacyColumn() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(),
                postgres.getUsername(),
                postgres.getPassword()
        );
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);

        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .target("6")
                .load()
                .migrate();

        UUID regularUserId = UUID.randomUUID();
        UUID adminUserId = UUID.randomUUID();

        jdbcTemplate.update(
                "INSERT INTO users (id, name, email, password_hash, status, role) VALUES (?, ?, ?, ?, ?, ?)",
                regularUserId,
                "Regular User",
                "user@example.com",
                "hash-1",
                "ACTIVE",
                "USER"
        );
        jdbcTemplate.update(
                "INSERT INTO users (id, name, email, password_hash, status, role) VALUES (?, ?, ?, ?, ?, ?)",
                adminUserId,
                "Platform Admin",
                "admin@example.com",
                "hash-2",
                "ACTIVE",
                "ADMIN"
        );

        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();

        Integer legacyRoleColumnCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_name = 'users' AND column_name = 'role'
                """,
                Integer.class
        );
        assertThat(legacyRoleColumnCount).isZero();

        List<String> regularUserRoles = jdbcTemplate.queryForList(
                "SELECT role FROM user_roles WHERE user_id = ? ORDER BY role ASC",
                String.class,
                regularUserId
        );
        assertThat(regularUserRoles).containsExactly("USER");

        List<String> adminUserRoles = jdbcTemplate.queryForList(
                "SELECT role FROM user_roles WHERE user_id = ? ORDER BY role ASC",
                String.class,
                adminUserId
        );
        assertThat(adminUserRoles).containsExactly("ADMIN", "USER");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO user_roles (user_id, role) VALUES (?, ?)",
                regularUserId,
                "INVALID_ROLE"
        )).isInstanceOf(Exception.class);
    }
}
