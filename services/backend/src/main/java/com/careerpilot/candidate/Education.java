package com.careerpilot.candidate;

import java.time.LocalDate;
import java.util.UUID;

/** One school or degree, as the API answers it. {@code origin} and {@code factStatus} are as in {@link Skill}. */
record Education(
        UUID id,
        String institution,
        String degree,
        String discipline,
        LocalDate startDate,
        LocalDate endDate,
        Integer graduationYear,
        String origin,
        String factStatus) {
}
