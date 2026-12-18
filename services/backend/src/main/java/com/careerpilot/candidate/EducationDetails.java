package com.careerpilot.candidate;

import com.careerpilot.common.validation.DatesInOrder;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

/** What the candidate types for one school or degree (v1.0 blueprint, section 2.4). Only the institution is needed. */
@DatesInOrder
record EducationDetails(
        @NotBlank @Size(max = 200) String institution,
        @Size(max = 200) String degree,
        @Size(max = 200) String discipline,
        LocalDate startDate,
        LocalDate endDate,
        @Min(1950) @Max(2100) Integer graduationYear) implements DatesInOrder.Dated {

    EducationDetails {
        institution = Text.clean(institution);
        degree = Text.clean(degree);
        discipline = Text.clean(discipline);
    }
}
