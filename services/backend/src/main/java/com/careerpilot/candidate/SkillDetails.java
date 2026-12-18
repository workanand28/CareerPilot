package com.careerpilot.candidate;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * What the candidate types for one skill (v1.0 blueprint, section 2.4): its name, how well and how long they
 * have used it, and where it shows, such as a project. Only the name is needed.
 */
record SkillDetails(
        @NotBlank @Size(max = 100) String name,
        @Size(max = 50) String proficiency,
        @DecimalMin("0") @DecimalMax("60")
        @Digits(integer = 2, fraction = 1, message = "must be a number of years with at most one decimal, such as 2.5")
        BigDecimal yearsOfExperience,
        @Size(max = 1000) String evidence) {

    SkillDetails {
        name = Text.clean(name);
        proficiency = Text.clean(proficiency);
        evidence = Text.clean(evidence);
    }
}
