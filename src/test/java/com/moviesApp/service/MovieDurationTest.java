package com.moviesApp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MovieDurationTest {

    @Test
    void recognisesRuntimes() {
        assertTrue(MovieDuration.looksLikeDuration("154 min"));
        assertTrue(MovieDuration.looksLikeDuration(" 98 min "));
        assertTrue(MovieDuration.looksLikeDuration("142min"));
    }

    @Test
    void plotFragmentsAndBlanksAreNotDurations() {
        assertFalse(MovieDuration.looksLikeDuration(" mob boss Marsellus Wallace (Ving Rhames). Wallace has also asked"));
        assertFalse(MovieDuration.looksLikeDuration(" Batman"));
        assertFalse(MovieDuration.looksLikeDuration("2 brothers fight for 154 min"));
        assertFalse(MovieDuration.looksLikeDuration(""));
        assertFalse(MovieDuration.looksLikeDuration(null));
    }

    @Test
    void readsOmdbRuntime() {
        assertEquals("154 min", MovieDuration.fromOmdbRuntime("154 min"));
        assertEquals("98 min", MovieDuration.fromOmdbRuntime(" 98   min "));
        assertNull(MovieDuration.fromOmdbRuntime("N/A"));
        assertNull(MovieDuration.fromOmdbRuntime(null));
        assertNull(MovieDuration.fromOmdbRuntime(""));
    }
}
