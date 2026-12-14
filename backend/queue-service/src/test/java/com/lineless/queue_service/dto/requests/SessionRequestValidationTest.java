package com.lineless.queue_service.dto.requests;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SessionRequestValidationTest {

    private ValidatorFactory validatorFactory;
    private Validator validator;

    @BeforeEach
    void setUp() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        validator = validatorFactory.getValidator();
    }

    @AfterEach
    void tearDown() {
        validatorFactory.close();
    }

    @Test
    void shouldAcceptValidOpenSessionRequest() {
        OpenSessionRequest request = new OpenSessionRequest(
                LocalDate.of(2026, 12, 1),
                Instant.parse("2026-12-01T10:00:00Z")
        );

        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    void shouldRequireSessionDateAndScheduledStart() {
        OpenSessionRequest request = new OpenSessionRequest(null, null);

        assertViolationProperties(validator.validate(request), "sessionDate", "scheduledStartAt");
    }

    @Test
    void shouldAcceptValidCancellationReason() {
        CancelSessionRequest request = new CancelSessionRequest("Unexpected closure");

        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    void shouldRejectBlankCancellationReason() {
        CancelSessionRequest request = new CancelSessionRequest("  ");

        assertViolationProperties(validator.validate(request), "cancellationReason");
    }

    @Test
    void shouldRejectCancellationReasonOverApplicationLimit() {
        CancelSessionRequest request = new CancelSessionRequest("r".repeat(1001));

        assertViolationProperties(validator.validate(request), "cancellationReason");
    }

    private void assertViolationProperties(
            Set<? extends ConstraintViolation<?>> violations,
            String... properties
    ) {
        assertThat(violations)
                .extracting(violation -> violation.getPropertyPath().toString())
                .containsExactlyInAnyOrder(properties);
    }
}
