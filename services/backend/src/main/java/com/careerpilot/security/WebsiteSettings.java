package com.careerpilot.security;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Our own websites. Only they may call the API from a browser, and only tokens made for them are accepted.
 *
 * @param origins such as "https://careerpilot.example", exactly as a browser sends it: no "/" at the end
 */
@ConfigurationProperties("careerpilot.website")
@Validated
record WebsiteSettings(
        @NotEmpty List<@Pattern(regexp = "https?://[^/*\\s]+",
                message = "must look like https://example.com, without a path, a final / or a *") String> origins) {
}
