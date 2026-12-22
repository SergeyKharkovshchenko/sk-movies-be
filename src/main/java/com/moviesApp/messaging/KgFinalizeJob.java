package com.moviesApp.messaging;

/** All chunks of a build are done or failed: embed, reconcile, publish the ontology. */
public record KgFinalizeJob(String buildId) {}
