package com.lineless.auth_service.integration;

import com.lineless.auth_service.config.AbstractRedisIntegrationTest;
import com.lineless.auth_service.service.EmailSenderService;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class EmailSenderIntegrationTest extends AbstractRedisIntegrationTest {

    private static final int MAILPIT_SMTP_PORT = 1025;
    private static final int MAILPIT_HTTP_PORT = 8025;

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("lineless_test")
            .withUsername("test")
            .withPassword("test");

    @Container
    static GenericContainer<?> mailpit = new GenericContainer<>(
            DockerImageName.parse("axllent/mailpit:v1.27.4")
    )
            .withExposedPorts(MAILPIT_SMTP_PORT, MAILPIT_HTTP_PORT)
            .waitingFor(Wait.forHttp("/api/v1/messages")
                    .forPort(MAILPIT_HTTP_PORT)
                    .forStatusCode(200));

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.mail.host", mailpit::getHost);
        registry.add("spring.mail.port", () -> mailpit.getMappedPort(MAILPIT_SMTP_PORT));
    }

    @Autowired
    private EmailSenderService emailSenderService;

    @Test
    void shouldSendVerificationEmail() throws Exception {
        emailSenderService.sendVerificationEmail(
                "test@example.com",
                "Test Customer",
                "sample-verification-token-123"
        );

        String apiUrl = "http://" + mailpit.getHost() + ":"
                + mailpit.getMappedPort(MAILPIT_HTTP_PORT) + "/api/v1/messages";
        HttpRequest request = HttpRequest.newBuilder(URI.create(apiUrl)).GET().build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                request,
                HttpResponse.BodyHandlers.ofString()
        );

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body())
                .contains("test@example.com")
                .contains("Verify your LineLess account");
    }
}
