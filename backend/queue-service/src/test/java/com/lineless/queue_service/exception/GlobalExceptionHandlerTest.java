package com.lineless.queue_service.exception;

import com.lineless.queue_service.dto.requests.CreateBusinessRequest;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.validation.Valid;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    private LocalValidatorFactoryBean validator;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders.standaloneSetup(new ExceptionTestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @AfterEach
    void tearDown() {
        validator.destroy();
    }

    @Test
    void shouldMapResourceNotFoundTo404WithConsistentErrorBody() throws Exception {
        mockMvc.perform(get("/test-errors/business-not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.timestamp").exists())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("Not Found"))
                .andExpect(jsonPath("$.message").value("Business not found: " + UUID.fromString(
                        "00000000-0000-0000-0000-000000000001")))
                .andExpect(jsonPath("$.fieldErrors").isArray());

        mockMvc.perform(get("/test-errors/queue-not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void shouldMapQueueSessionNotFoundValidationTo404() throws Exception {
        mockMvc.perform(get("/test-errors/session-not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void shouldMapInvalidBusinessRulesTo400AndStateConflictsTo409() throws Exception {
        mockMvc.perform(get("/test-errors/invalid-rule"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
        mockMvc.perform(get("/test-errors/state-conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
        mockMvc.perform(get("/test-errors/category-bad-request"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Cannot continue for this request"));
        mockMvc.perform(get("/test-errors/duplicate-name"))
                .andExpect(status().isConflict());
    }

    @Test
    void shouldMapAuthorizationFailuresTo403() throws Exception {
        mockMvc.perform(get("/test-errors/access-denied"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
        mockMvc.perform(get("/test-errors/category-forbidden"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Ownership check failed"));
    }

    @Test
    void shouldReturnFieldLevelValidationErrors() throws Exception {
        mockMvc.perform(post("/test-errors/validation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Request validation failed"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("name"))
                .andExpect(jsonPath("$.fieldErrors[0].message").exists());
    }

    @Test
    void shouldMapMalformedRequestBodyAndInvalidPathParameterTo400() throws Exception {
        mockMvc.perform(post("/test-errors/malformed")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Malformed or unreadable request body"));

        mockMvc.perform(get("/test-errors/business/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Invalid value for parameter 'businessId'"));
    }

    @Test
    void shouldKeepUnexpectedErrorsAt500WithSafeMessage() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            mockMvc.perform(get("/test-errors/unexpected"))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.status").value(500))
                    .andExpect(jsonPath("$.message").value("An unexpected error occurred"))
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(
                            org.hamcrest.Matchers.containsString("internal failure")
                    )));

            ILoggingEvent logEvent = appender.list.getFirst();
            org.assertj.core.api.Assertions.assertThat(logEvent.getFormattedMessage())
                    .contains("GET /test-errors/unexpected")
                    .contains("requestId=");
            org.assertj.core.api.Assertions.assertThat(logEvent.getThrowableProxy())
                    .isNotNull();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        mockMvc.perform(get("/test-errors/invalid-business-timezone"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.message").value("An unexpected error occurred"));
    }

    @RestController
    static class ExceptionTestController {

        @GetMapping("/test-errors/business-not-found")
        void businessNotFound() {
            throw new BusinessNotFoundException(
                    UUID.fromString("00000000-0000-0000-0000-000000000001")
            );
        }

        @GetMapping("/test-errors/queue-not-found")
        void queueNotFound() {
            throw new QueueNotFoundException(UUID.randomUUID());
        }

        @GetMapping("/test-errors/session-not-found")
        void sessionNotFound() {
            throw new QueueValidationException(
                    "Missing session resource",
                    QueueValidationCategory.NOT_FOUND
            );
        }

        @GetMapping("/test-errors/invalid-rule")
        void invalidRule() {
            throw new BusinessValidationException("Business name is required");
        }

        @GetMapping("/test-errors/state-conflict")
        void stateConflict() {
            throw new QueueValidationException(
                    "A state conflict occurred",
                    QueueValidationCategory.CONFLICT
            );
        }

        @GetMapping("/test-errors/category-bad-request")
        void categoryBadRequest() {
            throw new QueueValidationException("Cannot continue for this request");
        }

        @GetMapping("/test-errors/category-forbidden")
        void categoryForbidden() {
            throw new QueueValidationException(
                    "Ownership check failed",
                    QueueValidationCategory.FORBIDDEN
            );
        }

        @GetMapping("/test-errors/duplicate-name")
        void duplicateName() {
            throw new DuplicateQueueNameException("Cafe");
        }

        @GetMapping("/test-errors/access-denied")
        void accessDenied() {
            throw new BusinessAccessDeniedException(UUID.randomUUID());
        }

        @PostMapping("/test-errors/validation")
        String validation(@Valid @RequestBody CreateBusinessRequest request) {
            return request.getName();
        }

        @PostMapping("/test-errors/malformed")
        String malformed(@RequestBody CreateBusinessRequest request) {
            return request.getName();
        }

        @GetMapping("/test-errors/business/{businessId}")
        String invalidBusinessId(@PathVariable UUID businessId) {
            return businessId.toString();
        }

        @GetMapping("/test-errors/unexpected")
        void unexpected() {
            throw new IllegalStateException("internal failure");
        }

        @GetMapping("/test-errors/invalid-business-timezone")
        void invalidBusinessTimezone() {
            throw new IllegalStateException("Business timezone is invalid");
        }
    }
}
