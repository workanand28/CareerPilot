package com.careerpilot.candidate;

import com.careerpilot.common.validation.CountryCode;
import com.careerpilot.common.validation.TimeZoneId;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * The candidate's answers for {@code PUT /candidate/eligibility}: where they may work, whether they need a visa
 * sponsor, and where they would move (v1.0 blueprint, section 2.4). They replace the answers before.
 */
record EligibilityAnswers(
        @NotNull @Size(max = 250) List<@NotNull @CountryCode String> authorizedCountries,
        @NotNull Boolean needsSponsorship,
        @NotNull @Valid Relocation relocation,
        @Size(max = 10) List<@NotNull @TimeZoneId String> timeZones) {

    EligibilityAnswers {
        authorizedCountries = authorizedCountries == null ? null : Text.list(authorizedCountries, Text::code);
        timeZones = Text.list(timeZones, Text::clean);
    }

    /** The cities are where the candidate would move. Empty means any city. */
    record Relocation(@NotNull Boolean willing, @Size(max = 20) List<@NotBlank @Size(max = 100) String> cities) {

        Relocation {
            cities = Text.list(cities, Text::clean);
        }
    }
}
