package com.moviesApp.messaging;

import com.moviesApp.service.KgBuildService;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

@Component
public class KgBuildConsumer {

    private final KgBuildService builds;

    public KgBuildConsumer(KgBuildService builds) {
        this.builds = builds;
    }

    /**
     * Concurrency stays small: each job holds a Neo4j session and the Postgres pool is tiny
     * (spring.datasource.hikari.maximum-pool-size). processChunk handles its own failures
     * (retry queue, then park), so nothing is thrown back to the container.
     */
    @RabbitListener(queues = KgBuildMessagingConfig.EXTRACT_QUEUE, concurrency = "${kg.build.extract-concurrency:2}")
    public void extract(KgChunkJob job) {
        builds.processChunk(job);
    }

    @RabbitListener(queues = KgBuildMessagingConfig.FINALIZE_QUEUE)
    public void finalizeBuild(KgFinalizeJob job) {
        builds.finalizeBuild(job.buildId());
    }
}
