package com.moviesApp.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.moviesApp.rag.JinaUsage;

/**
 * Jina text embeddings for review texts: the {@code text-matching} task is meant for comparing two texts
 * with each other, and 1024 dimensions keep the vectors small. Texts go out in batches.
 */
@Component
public class JinaReviewTextEmbedder implements ReviewTextEmbedder {

    static final String MODEL = "jina-embeddings-v5-text-small";
    static final int DIMENSIONS = 1024;
    private static final int BATCH = 50;
    private static final String URL = "https://api.jina.ai/v1/embeddings";

    @Value("${JINA_API_KEY}")
    private String apiKey;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Override
    public List<float[]> embed(List<String> texts) throws Exception {
        List<float[]> vectors = new ArrayList<>();
        for (int from = 0; from < texts.size(); from += BATCH) {
            List<String> batch = texts.subList(from, Math.min(from + BATCH, texts.size()));
            String body = objectMapper.writeValueAsString(Map.of(
                    "model", MODEL, "task", "text-matching", "dimensions", DIMENSIONS, "input", batch));
            HttpResponse<String> response = httpClient.send(HttpRequest.newBuilder()
                    .uri(URI.create(URL))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Jina failed " + response.statusCode() + ": " + response.body());
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> parsed = objectMapper.readValue(response.body(), Map.class);
            JinaUsage.record("review-summary", MODEL, batch.size(), parsed);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> data = (List<Map<String, Object>>) parsed.get("data");
            for (Map<String, Object> item : data) {
                @SuppressWarnings("unchecked")
                List<Number> embedding = (List<Number>) item.get("embedding");
                float[] vector = new float[embedding.size()];
                for (int i = 0; i < vector.length; i++) {
                    vector[i] = embedding.get(i).floatValue();
                }
                vectors.add(vector);
            }
        }
        return vectors;
    }
}
