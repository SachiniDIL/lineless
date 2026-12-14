package com.lineless.auth_service.config;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Base for Spring integration tests that need the shared test Redis instance. */
public abstract class AbstractRedisIntegrationTest {

    @DynamicPropertySource
    static void configureSharedRedis(DynamicPropertyRegistry registry) {
        RedisTestContainer.registerProperties(registry);
    }
}
