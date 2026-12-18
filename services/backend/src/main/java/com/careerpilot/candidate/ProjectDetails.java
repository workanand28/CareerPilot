package com.careerpilot.candidate;

import com.careerpilot.common.validation.DatesInOrder;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;

/**
 * What the candidate types for one project (v1.0 blueprint, section 2.4). A project is never a job: it adds no
 * months of experience (amendment, section 9.2). Only the name is needed.
 */
@DatesInOrder
record ProjectDetails(
        @NotBlank @Size(max = 200) String name,
        @Size(max = 4000) String description,
        @Size(max = 4000) String personalContribution,
        @Size(max = 30) List<@NotBlank @Size(max = 50) String> technologies,
        @Size(max = 500) @Pattern(regexp = "https?://\\S+", message = "must be a web address that starts with https://")
        String url,
        LocalDate startDate,
        LocalDate endDate) implements DatesInOrder.Dated {

    ProjectDetails {
        name = Text.clean(name);
        description = Text.clean(description);
        personalContribution = Text.clean(personalContribution);
        technologies = Text.list(technologies, Text::clean);
        url = Text.clean(url);
    }
}
