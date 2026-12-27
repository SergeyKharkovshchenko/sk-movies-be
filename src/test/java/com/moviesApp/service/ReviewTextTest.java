package com.moviesApp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class ReviewTextTest {

    @Test
    void opinionWordsFollowTheRating() {
        assertEquals("hated it", ReviewText.opinion(1));
        assertEquals("hated it", ReviewText.opinion(3));
        assertEquals("disappointing", ReviewText.opinion(4));
        assertEquals("mediocre", ReviewText.opinion(5));
        assertEquals("okay", ReviewText.opinion(6));
        assertEquals("good", ReviewText.opinion(7));
        assertEquals("very good", ReviewText.opinion(8));
        assertEquals("loved it", ReviewText.opinion(9));
        assertEquals("a masterpiece", ReviewText.opinion(10));
    }

    @Test
    void textHasTitleSummaryAndOpinionButNoUserOrDigit() {
        String text = ReviewText.forReview("Fight Club", "  Mind  blowing ", "long text", 9);
        assertEquals("Fight Club: Mind blowing (loved it)", text);
        assertFalse(text.contains("9"));
    }

    @Test
    void aMissingSummaryFallsBackToTheStartOfTheText() {
        String longText = "x".repeat(400);
        String text = ReviewText.forReview("Alpha", "", longText, 5);
        assertEquals("Alpha: " + "x".repeat(ReviewText.FALLBACK_TEXT_CHARS) + " (mediocre)", text);
    }

    @Test
    void withNothingToSayOnlyTheOpinionRemains() {
        assertEquals("Alpha: (good)", ReviewText.forReview("Alpha", null, null, 7));
    }

    @Test
    void theMovieTextIsJustTheTitle() {
        assertEquals("Fight Club", ReviewText.forMovie("  Fight   Club "));
    }
}
