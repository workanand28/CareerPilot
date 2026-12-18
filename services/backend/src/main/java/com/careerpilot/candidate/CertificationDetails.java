package com.careerpilot.candidate;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

/** What the candidate types for one certification (v1.0 blueprint, section 2.4). Only the name is needed. */
record CertificationDetails(
        @NotBlank @Size(max = 200) String name,
        @Size(max = 200) String issuer,
        @PastOrPresent LocalDate issuedOn) {

    CertificationDetails {
        name = Text.clean(name);
        issuer = Text.clean(issuer);
    }
}
