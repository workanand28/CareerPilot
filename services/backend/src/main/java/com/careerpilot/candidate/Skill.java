package com.careerpilot.candidate;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One skill, as the API answers it.
 *
 * @param origin {@code USER} when the candidate typed it, {@code RESUME} when it was read from a resume
 * @param factStatus {@code CONFIRMED} once the candidate has typed or changed it, {@code EXTRACTED} until then
 */
record Skill(
        UUID id,
        String name,
        String proficiency,
        BigDecimal yearsOfExperience,
        String evidence,
        String origin,
        String factStatus) {
}
