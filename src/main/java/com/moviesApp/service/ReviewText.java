package com.moviesApp.service;

/**
 * The text that is embedded for one review. It contains the movie title, the review summary and a word for
 * the opinion the rating expresses, and never a user name. The opinion word is there because summaries
 * alone are mostly topical ("Batman thriller") and the embedding model hardly reacts to a rating digit,
 * while a word such as "loved it" moves the vector clearly.
 */
final class ReviewText {

    /** How much of the full review text stands in for a missing summary. */
    static final int FALLBACK_TEXT_CHARS = 150;

    private ReviewText() {
    }

    /** One word or phrase for a 1-10 rating. */
    static String opinion(int rating) {
        if (rating <= 3) return "hated it";
        return switch (rating) {
            case 4 -> "disappointing";
            case 5 -> "mediocre";
            case 6 -> "okay";
            case 7 -> "good";
            case 8 -> "very good";
            case 9 -> "loved it";
            default -> "a masterpiece";
        };
    }

    /** "Title: summary (opinion)". Without a summary the start of the review text is used instead. */
    static String forReview(String title, String summary, String text, int rating) {
        String content = clean(summary);
        if (content.isEmpty()) {
            String body = clean(text);
            content = body.length() > FALLBACK_TEXT_CHARS ? body.substring(0, FALLBACK_TEXT_CHARS) : body;
        }
        String head = clean(title);
        String opinion = "(" + opinion(rating) + ")";
        return content.isEmpty() ? head + ": " + opinion : head + ": " + content + " " + opinion;
    }

    /** The movie on its own; subtracting its vector from a review vector leaves what the review adds. */
    static String forMovie(String title) {
        return clean(title);
    }

    private static String clean(String value) {
        return value == null ? "" : value.strip().replaceAll("\\s+", " ");
    }
}
