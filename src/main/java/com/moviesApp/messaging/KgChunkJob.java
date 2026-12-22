package com.moviesApp.messaging;

/** One chunk to extract. Small on purpose: the chunk text lives in kg_build_chunk. */
public record KgChunkJob(String buildId, int section, int chunk) {}
