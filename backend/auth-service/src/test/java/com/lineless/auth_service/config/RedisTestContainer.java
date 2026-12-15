package com.lineless.auth_service.config;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/** JVM-wide Redis container used only by integration tests. */
public final class RedisTestContainer {

    private static final String REDIS_PASSWORD = "test-password";
    private static final GenericContainer<?> REDIS = createAndStartRedis();

    private RedisTestContainer() {
    }

    public static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
        registry.add("spring.data.redis.password", () -> REDIS_PASSWORD);
    }

    public static GenericContainer<?> container() {
        return REDIS;
    }

    public static String password() {
        return REDIS_PASSWORD;
    }

    private static GenericContainer<?> createAndStartRedis() {
        GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7"))
                .withExposedPorts(6379)
                .withCommand("redis-server", "--requirepass", REDIS_PASSWORD)
                .waitingFor(Wait.forSuccessfulCommand(
                        "redis-cli --no-auth-warning -a " + REDIS_PASSWORD + " ping"));
        redis.start();
        return redis;
    }
}
