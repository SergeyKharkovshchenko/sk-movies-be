package com.moviesApp.messaging;

import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;

import static com.moviesApp.messaging.KgBuildMessagingConfig.*;

@Service
public class KgBuildPublisher {

    private final RabbitTemplate rabbit;

    public KgBuildPublisher(RabbitTemplate rabbit) {
        this.rabbit = rabbit;
    }

    public void extract(KgChunkJob job) {
        rabbit.convertAndSend(EXCHANGE, EXTRACT_QUEUE, job);
    }

    /** Waits in the retry queue for its TTL, then comes back to the extract queue. */
    public void extractLater(KgChunkJob job) {
        rabbit.convertAndSend(EXCHANGE, EXTRACT_RETRY_QUEUE, job);
    }

    /** Parks a job that used up its attempts. Nothing consumes this queue. */
    public void park(KgChunkJob job) {
        rabbit.convertAndSend(EXCHANGE, EXTRACT_DLQ, job);
    }

    public void finalizeBuild(String buildId) {
        rabbit.convertAndSend(EXCHANGE, FINALIZE_QUEUE, new KgFinalizeJob(buildId));
    }
}
