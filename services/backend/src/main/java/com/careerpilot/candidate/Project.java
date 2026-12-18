package com.careerpilot.candidate;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** One project, as the API answers it. {@code origin} and {@code factStatus} are as in {@link Skill}. */
record Project(
        UUID id,
        String name,
        String description,
        String personalContribution,
        List<String> technologies,
        String url,
        LocalDate startDate,
        LocalDate endDate,
        String origin,
        String factStatus) {
}
