package com.moviesApp.rag;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JinaUsageTest {

    @BeforeEach
    void reset() {
        JinaUsage.resetForTests();
    }

    @Test
    void readsTotalTokensFromResponse() {
        long tokens = JinaUsage.record("poster", "jina-clip-v2", 1, Map.of("usage", Map.of("total_tokens", 4012)));
        assertEquals(4012, tokens);
    }

    @Test
    void missingUsageCountsAsZero() {
        assertEquals(0, JinaUsage.record("user-profile", "m", 1, Map.of("data", "x")));
        assertEquals(0, JinaUsage.record("user-profile", "m", 1, null));
    }

    @Test
    void totalsAddUpPerFeature() {
        JinaUsage.record("poster", "m", 1, Map.of("usage", Map.of("total_tokens", 100)));
        JinaUsage.record("poster", "m", 1, Map.of("usage", Map.of("total_tokens", 50)));
        JinaUsage.record("knowledge", "m", 3, Map.of("usage", Map.of("total_tokens", 7)));
        assertEquals(Map.of("poster", 150L, "knowledge", 7L), JinaUsage.totals());
    }
}
