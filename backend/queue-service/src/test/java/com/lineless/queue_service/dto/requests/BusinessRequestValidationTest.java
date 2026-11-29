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

class BusinessRequestValidationTest {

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
    void shouldAcceptValidCreateRequestAndDefaultToPublic() {
        CreateBusinessRequest request = new CreateBusinessRequest();
        request.setName("Coffee Shop");

        assertThat(validator.validate(request)).isEmpty();
        assertThat(request.getIsPublic()).isTrue();
    }

    @Test
    void shouldValidateCreateBusinessRequiredNameAndOptionalFieldLengths() {
        CreateBusinessRequest request = new CreateBusinessRequest();
        request.setName(" ");
        request.setCategory("c".repeat(101));
        request.setPhone("p".repeat(51));
        request.setTimezone("t".repeat(51));

        assertViolationProperties(validator.validate(request),
                "name", "category", "phone", "timezone");

        request.setName("n".repeat(256));
        assertThat(validator.validate(request))
                .extracting(violation -> violation.getPropertyPath().toString())
                .contains("name");
    }

    @Test
    void shouldApplySameRequiredNameAndFieldLengthRulesToUpdateRequest() {
        UpdateBusinessRequest request = new UpdateBusinessRequest();
        request.setName(null);
        request.setCategory("c".repeat(101));
        request.setPhone("p".repeat(51));
        request.setTimezone("t".repeat(51));

        assertViolationProperties(validator.validate(request),
                "name", "category", "phone", "timezone");
        assertThat(request.getIsPublic()).isTrue();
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
