package com.careerpilot.candidate;

import com.careerpilot.common.error.ApiException;
import com.careerpilot.common.error.ErrorCode;
import com.careerpilot.identity.CurrentUser;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The candidate's profile and eligibility (v1.0 blueprint, section 8.3). Each one sees and changes only their own. */
@RestController
@RequestMapping("/api/v1/candidate")
class ProfileController {

    private static final String PROFILE = "/api/v1/candidate/profile";

    private final ProfileService profiles;

    ProfileController(ProfileService profiles) {
        this.profiles = profiles;
    }

    /** {@code PROFILE_NOT_FOUND} (404) until the candidate creates one. */
    @GetMapping("/profile")
    Profile profile(@AuthenticationPrincipal CurrentUser user) {
        return profiles.find(user).orElseThrow(() -> new ApiException(ErrorCode.PROFILE_NOT_FOUND));
    }

    /** 201 with the new profile, or {@code PROFILE_EXISTS} (409). */
    @PostMapping("/profile")
    ResponseEntity<Profile> create(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody ProfileDetails details) {
        return ResponseEntity.created(URI.create(PROFILE)).body(profiles.create(user, details));
    }

    /** Replaces the details. {@code PROFILE_NOT_FOUND} (404) before the profile is created. */
    @PutMapping("/profile")
    Profile update(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody ProfileDetails details) {
        return profiles.update(user, details);
    }

    /** Replaces the eligibility answers and answers the whole profile. {@code PROFILE_NOT_FOUND} (404) before it exists. */
    @PutMapping("/eligibility")
    Profile eligibility(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody EligibilityAnswers answers) {
        return profiles.saveEligibility(user, answers);
    }
}
