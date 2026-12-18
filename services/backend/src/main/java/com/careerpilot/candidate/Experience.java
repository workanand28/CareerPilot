package com.careerpilot.candidate;

import java.time.LocalDate;
import java.util.UUID;

/** One job, as the API answers it. {@code origin} and {@code factStatus} are as in {@link Skill}. */
record Experience(
        UUID id,
        String employer,
        String title,
        String employmentType,
        LocalDate startDate,
        LocalDate endDate,
        String responsibilities,
        String origin,
        String factStatus) {
}
