package com.lineless.auth_service;

import com.lineless.auth_service.config.AbstractRedisIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
		"spring.profiles.active=dev",
		"JWT_PRIVATE_KEY_PATH=classpath:jwt/test-private.pem",
		"JWT_PUBLIC_KEY_PATH=classpath:jwt/test-public.pem",
		"GOOGLE_CLIENT_ID=test-google-client",
		"app.jwt.issuer=https://auth-service-test.invalid",
		"app.jwt.audience=auth-service-test",
		"app.jwt.access-token-expiration=900",
		"app.oauth.google.client-id=test-google-client",
		"app.oauth.google.issuer=https://accounts.google.com",
		"app.oauth.google.jwk-set-uri=https://www.googleapis.com/oauth2/v3/certs",
		"management.endpoint.health.show-details=always",
		"management.endpoint.health.show-components=always"
})
@Testcontainers
class AuthServiceApplicationTests extends AbstractRedisIntegrationTest {

	@LocalServerPort
	private int port;
	private final HttpClient httpClient = HttpClient.newHttpClient();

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

	@Test
	void contextLoads() {
	}

	@Test
	void readinessEndpointIsAvailableAndIncludesRequiredDependencies() throws Exception {
		HttpResponse<String> healthResponse = get("/actuator/health");
		HttpResponse<String> response = get("/actuator/health/readiness");

		org.assertj.core.api.Assertions.assertThat(healthResponse.statusCode()).isEqualTo(200);
		org.assertj.core.api.Assertions.assertThat(response.statusCode())
				.as("Readiness response body: %s", response.body())
				.isEqualTo(200);
		org.assertj.core.api.Assertions.assertThat(response.body())
				.contains("\"status\":\"UP\"")
				.contains("\"db\"")
				.contains("\"redis\"");
	}

	@Test
	void livenessEndpointIsAvailableAndIndependentOfExternalDependencies() throws Exception {
		HttpResponse<String> response = get("/actuator/health/liveness");

		org.assertj.core.api.Assertions.assertThat(response.statusCode()).isEqualTo(200);
		org.assertj.core.api.Assertions.assertThat(response.body())
				.contains("\"status\":\"UP\"")
				.contains("\"livenessState\"")
				.doesNotContain("\"db\"")
				.doesNotContain("\"redis\"");
	}

	private HttpResponse<String> get(String path) throws Exception {
		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + path))
				.GET()
				.build();
		return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
	}

}
