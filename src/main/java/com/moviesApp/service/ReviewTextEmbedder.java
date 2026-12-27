package com.moviesApp.service;

import java.util.List;

/** Turns short texts into vectors. A separate type so the similarity code can be tested without Jina. */
public interface ReviewTextEmbedder {

    /** One vector per text, in the same order. */
    List<float[]> embed(List<String> texts) throws Exception;
}
