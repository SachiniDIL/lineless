package com.lineless.queue_service;

import com.lineless.queue_service.config.PostgresTestContainer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;

import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class QueueServiceApplicationTests {

	private static final Path TEST_PUBLIC_KEY_PATH = createTestPublicKeyFile();
	@Autowired
	private MockMvc mockMvc;

	@DynamicPropertySource
	static void configureProperties(DynamicPropertyRegistry registry) {
		PostgresTestContainer.configureProperties(registry);
		registry.add("app.jwt.issuer", () -> "https://test-issuer");
		registry.add("app.jwt.audience", () -> "test-audience");
		registry.add("app.jwt.public-key-location", TEST_PUBLIC_KEY_PATH::toString);
	}

	@Test
	void contextLoads() {
	}

	@Test
	void actuatorHealthProbesAreAnonymousAndReadinessIncludesAvailableDatabase() throws Exception {
		mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
		mockMvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
		mockMvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
	}

	@Test
	void otherActuatorPathsAndNonGetHealthRequestsRemainProtected() throws Exception {
		mockMvc.perform(get("/actuator/env")).andExpect(status().isUnauthorized());
		mockMvc.perform(post("/actuator/health")).andExpect(status().isUnauthorized());
		mockMvc.perform(post("/actuator/health/readiness")).andExpect(status().isUnauthorized());
	}

	private static Path createTestPublicKeyFile() {
		try {
			KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
			keyPairGenerator.initialize(2048);
			byte[] encodedKey = keyPairGenerator.generateKeyPair().getPublic().getEncoded();
			String pem = "-----BEGIN PUBLIC KEY-----\n"
					+ Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encodedKey)
					+ "\n-----END PUBLIC KEY-----\n";
			Path publicKeyFile = Files.createTempFile("queue-service-test-jwt-public-", ".pem");
			Files.writeString(publicKeyFile, pem);
			publicKeyFile.toFile().deleteOnExit();
			return publicKeyFile;
		} catch (Exception exception) {
			throw new IllegalStateException("Unable to create test JWT public key", exception);
		}
	}
}
