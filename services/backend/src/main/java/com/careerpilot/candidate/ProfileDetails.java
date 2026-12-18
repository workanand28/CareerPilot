package com.careerpilot.candidate;

import com.careerpilot.common.validation.CountryCode;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * What the candidate types for {@code POST} and {@code PUT /candidate/profile}. {@code PUT} replaces all of it: a
 * field that is left out is saved as "not given". Other fields in the request, such as an id, are ignored.
 */
record ProfileDetails(
        @NotBlank @Size(max = 200) String fullName,
        @Email @Size(max = 254) String contactEmail,
        @Size(max = 30) @Pattern(regexp = "\\+?[0-9][0-9 ().-]*", message = "must be a phone number, such as +91 98765 43210")
        String phone,
        @Size(max = 200) String headline,
        @Size(max = 4000) String summary,
        @CountryCode String countryCode,
        @Size(max = 100) String city) {

    ProfileDetails {
        fullName = Text.clean(fullName);
        contactEmail = Text.clean(contactEmail);
        phone = Text.clean(phone);
        headline = Text.clean(headline);
        summary = Text.clean(summary);
        countryCode = Text.code(countryCode);
        city = Text.clean(city);
    }
}
