package com.lineless.queue_service.dto.requests;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class QueueRequestValidationTest {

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
    void shouldAcceptValidCreateRequestAndDefaultToActive() {
        CreateQueueRequest request = validCreateRequest();

        assertThat(validator.validate(request)).isEmpty();
        assertThat(request.getIsActive()).isTrue();
    }

    @Test
    void shouldValidateCreateQueueRequiredFieldsAndLengths() {
        CreateQueueRequest request = new CreateQueueRequest();
        request.setName(" ");
        request.setTicketPrefix("p".repeat(11));

        assertViolationProperties(validator.validate(request),
                "name", "ticketPrefix", "maxCapacity", "averageServiceTimeMinutes");

        request.setName("n".repeat(256));
        request.setTicketPrefix(null);
        request.setMaxCapacity(1);
        request.setAverageServiceTimeMinutes(1);
        assertViolationProperties(validator.validate(request), "name");
    }

    @Test
    void shouldRejectNonPositiveCapacityAndServiceTime() {
        CreateQueueRequest request = validCreateRequest();
        request.setMaxCapacity(0);
        request.setAverageServiceTimeMinutes(-1);

        assertViolationProperties(validator.validate(request),
                "maxCapacity", "averageServiceTimeMinutes");
    }

    @Test
    void shouldApplySameRulesAndDefaultToActiveForUpdateRequest() {
        UpdateQueueRequest request = new UpdateQueueRequest();

        assertViolationProperties(validator.validate(request),
                "name", "maxCapacity", "averageServiceTimeMinutes");
        assertThat(request.getIsActive()).isTrue();

        request.setName("Main Queue");
        request.setMaxCapacity(1);
        request.setAverageServiceTimeMinutes(1);
        request.setTicketPrefix("p".repeat(11));
        assertViolationProperties(validator.validate(request), "ticketPrefix");
    }

    private CreateQueueRequest validCreateRequest() {
        CreateQueueRequest request = new CreateQueueRequest();
        request.setName("Main Queue");
        request.setMaxCapacity(10);
        request.setAverageServiceTimeMinutes(5);
        return request;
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
