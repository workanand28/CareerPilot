package com.careerpilot.candidate;

import java.time.LocalDate;
import java.util.UUID;

/** One certification, as the API answers it. {@code origin} and {@code factStatus} are as in {@link Skill}. */
record Certification(
        UUID id,
        String name,
        String issuer,
        LocalDate issuedOn,
        String origin,
        String factStatus) {
}
