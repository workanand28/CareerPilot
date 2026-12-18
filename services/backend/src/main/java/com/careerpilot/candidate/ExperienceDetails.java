package com.careerpilot.candidate;

import com.careerpilot.common.validation.DatesInOrder;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

/**
 * What the candidate types for one job (v1.0 blueprint, section 2.4). A job with no end date is the one the
 * candidate still has. Its months count towards the profile's {@code experienceMonths}, when it has a start date.
 */
@DatesInOrder
record ExperienceDetails(
        @NotBlank @Size(max = 200) String employer,
        @NotBlank @Size(max = 200) String title,
        @NotNull
        @Pattern(regexp = "FULL_TIME|PART_TIME|INTERNSHIP|CONTRACT|FREELANCE",
                message = "must be FULL_TIME, PART_TIME, INTERNSHIP, CONTRACT or FREELANCE")
        String employmentType,
        LocalDate startDate,
        LocalDate endDate,
        @Size(max = 4000) String responsibilities) implements DatesInOrder.Dated {

    ExperienceDetails {
        employer = Text.clean(employer);
        title = Text.clean(title);
        employmentType = Text.code(employmentType);
        responsibilities = Text.clean(responsibilities);
    }
}
