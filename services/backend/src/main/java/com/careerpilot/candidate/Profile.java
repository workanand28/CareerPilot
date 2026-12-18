package com.careerpilot.candidate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The candidate's profile, as the API answers it. Only the candidate's own facts: one profile per workspace.
 *
 * @param experienceMonths months of employment, never of personal projects (amendment, section 9.2). The
 *     confirmed jobs set it (see {@link ProfileHistory}). It cannot be typed.
 * @param eligibility {@code null} until the candidate answers {@code PUT /candidate/eligibility}
 * @param version the number in {@code profile_version}. A new profile has 1, and each change adds one
 * @param confirmedAt when the candidate confirmed the facts read from a resume, or {@code null}
 */
record Profile(
        UUID id,
        String fullName,
        String contactEmail,
        String phone,
        String headline,
        String summary,
        int experienceMonths,
        String countryCode,
        String city,
        Eligibility eligibility,
        int version,
        Instant confirmedAt,
        Instant createdAt,
        Instant updatedAt) {

    /**
     * Saved as it is in {@code candidate_profiles.work_authorization}, in the shape of section 5.3 of the
     * amendment. {@code confirmedAt} is when the candidate last saved these answers.
     */
    record Eligibility(
            List<String> authorizedCountries,
            boolean needsSponsorship,
            Relocation relocation,
            List<String> timeZones,
            Instant confirmedAt) {
    }

    record Relocation(boolean willing, List<String> cities) {
    }
}
