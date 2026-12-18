package com.careerpilot.candidate;

import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;

/** Tidies what a user typed before it is checked and saved. */
final class Text {

    private Text() {
    }

    /** Without spaces at the start and the end. An empty text becomes {@code null}, so it is saved as "not given". */
    static String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** As {@link #clean}, in capital letters: for codes such as {@code in}. */
    static String code(String value) {
        String clean = clean(value);
        return clean == null ? null : clean.toUpperCase(Locale.ROOT);
    }

    /**
     * Each value tidied with {@code tidy}, without repeats. A missing list becomes an empty one. A missing value
     * stays in the list, so that the check can name it.
     */
    static List<String> list(List<String> values, UnaryOperator<String> tidy) {
        return values == null ? List.of() : values.stream().map(tidy).distinct().toList();
    }
}
