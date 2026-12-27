package com.moviesApp.service;

import java.util.regex.Pattern;

/** Pure helpers for the movie {@code duration} property, stored as "154 min" (the format OMDb uses). */
final class MovieDuration {

    private static final Pattern MINUTES = Pattern.compile("\\d{1,4}\\s*min");

    private MovieDuration() {
    }

    /** True for a runtime such as "154 min". Plot fragments, blanks and null are not durations. */
    static boolean looksLikeDuration(String value) {
        return value != null && MINUTES.matcher(value.trim()).matches();
    }

    /** The runtime as stored ("154 min"), or null when OMDb has none (null, blank, "N/A", or any other text). */
    static String fromOmdbRuntime(String runtime) {
        if (runtime == null) {
            return null;
        }
        String trimmed = runtime.trim();
        return looksLikeDuration(trimmed) ? trimmed.replaceAll("\\s+", " ") : null;
    }
}
