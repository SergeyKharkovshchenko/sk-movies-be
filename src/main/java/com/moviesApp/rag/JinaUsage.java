package com.moviesApp.rag;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Logs how many Jina tokens each call spent, so a sudden drain of the balance can be traced to a feature.
 * Jina returns {@code usage.total_tokens} in every embeddings response. Totals are kept per feature
 * since the backend started and are available through {@link #totals()}.
 */
public final class JinaUsage {

    private static final Logger log = LoggerFactory.getLogger(JinaUsage.class);
    private static final Map<String, AtomicLong> TOTALS = new ConcurrentHashMap<>();

    private JinaUsage() {
    }

    /** Reads the token count from a parsed Jina response and logs it; returns the count (0 if absent). */
    public static long record(String feature, String model, int inputs, Map<String, Object> response) {
        long tokens = tokensOf(response);
        long total = TOTALS.computeIfAbsent(feature, k -> new AtomicLong()).addAndGet(tokens);
        log.info("Jina usage feature={} model={} inputs={} tokens={} featureTotalSinceStart={}",
                feature, model, inputs, tokens, total);
        return tokens;
    }

    static long tokensOf(Map<String, Object> response) {
        if (response == null || !(response.get("usage") instanceof Map<?, ?> usage)) {
            return 0;
        }
        Object tokens = usage.get("total_tokens");
        return tokens instanceof Number n ? n.longValue() : 0;
    }

    /** Tokens spent per feature since the backend started. */
    public static Map<String, Long> totals() {
        Map<String, Long> copy = new ConcurrentHashMap<>();
        TOTALS.forEach((k, v) -> copy.put(k, v.get()));
        return copy;
    }

    static void resetForTests() {
        TOTALS.clear();
    }
}
