package com.careerpilot.common.validation;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.LocalDate;

/**
 * The end is not before the start. Either date may be missing. Put it on a record that implements {@link Dated}:
 * the error names the field {@code endDate}.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = DatesInOrder.Check.class)
public @interface DatesInOrder {

    String message() default "must not be before startDate";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    /** Something that starts and ends, such as a job. */
    interface Dated {

        LocalDate startDate();

        LocalDate endDate();
    }

    class Check implements ConstraintValidator<DatesInOrder, Dated> {

        @Override
        public boolean isValid(Dated value, ConstraintValidatorContext context) {
            if (value == null || value.startDate() == null || value.endDate() == null
                    || !value.endDate().isBefore(value.startDate())) {
                return true;
            }
            context.disableDefaultConstraintViolation();
            context.buildConstraintViolationWithTemplate(context.getDefaultConstraintMessageTemplate())
                    .addPropertyNode("endDate")
                    .addConstraintViolation();
            return false;
        }
    }
}
