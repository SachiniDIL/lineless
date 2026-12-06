package com.lineless.auth_service.repository;

import com.lineless.auth_service.entity.User;
import com.lineless.auth_service.entity.UserStatus;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Testcontainers
@AutoConfigureTestDatabase(
        replace = AutoConfigureTestDatabase.Replace.NONE
)
class UserRepositoryTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("lineless_test")
            .withUsername("test")
            .withPassword("test");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private UserRepository userRepository;

    @Test
    void shouldSaveAndFindUserByEmail() {

        // Create a user
        User user = new User();
        user.setName("John Smith");
        user.setEmail("john@example.com");
        user.setPasswordHash("hashed-password");
        user.setStatus(UserStatus.ACTIVE);

        // Save user
        userRepository.save(user);

        // Find user by email
        Optional<User> foundUser =
                userRepository.findByEmail("john@example.com");

        // Verify result
        assertThat(foundUser).isPresent();
        assertThat(foundUser.get().getName()).isEqualTo("John Smith");
    }

    @Test
    void shouldReturnTrueWhenEmailAlreadyExists() {

        User user = new User();
        user.setName("Jane Smith");
        user.setEmail("jane@example.com");
        user.setPasswordHash("hashed-password");

        userRepository.save(user);

        boolean exists = userRepository.existsByEmail("jane@example.com");

        assertThat(exists).isTrue();
    }
}
