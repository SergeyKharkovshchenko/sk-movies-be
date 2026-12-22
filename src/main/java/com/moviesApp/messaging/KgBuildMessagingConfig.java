package com.moviesApp.messaging;

import org.springframework.amqp.core.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Queues for the Build stage of the knowledge-base wizard.
 *
 * <pre>
 *  kg.extract  --(consumer fails, attempts left)--> kg.extract.retry --(TTL, then dead-letter)--> kg.extract
 *  kg.extract  --(attempts used up / rejected)----> kg.extract.dlq     (parked for inspection)
 *  kg.finalize --(rejected)-----------------------> kg.finalize.dlq
 * </pre>
 *
 * The retry queue has no consumer: a message waits there for the TTL and is then dead-lettered
 * back to the work queue, which gives a delay between tries (a rate-limited LLM needs it).
 * Changing a queue argument after the queue exists on the broker makes the broker refuse the
 * declaration, so delete the queue first.
 */
@Configuration
public class KgBuildMessagingConfig {

    public static final String EXCHANGE = "kg.build.exchange";

    public static final String EXTRACT_QUEUE = "kg.extract";
    public static final String EXTRACT_RETRY_QUEUE = "kg.extract.retry";
    public static final String EXTRACT_DLQ = "kg.extract.dlq";
    public static final String FINALIZE_QUEUE = "kg.finalize";
    public static final String FINALIZE_DLQ = "kg.finalize.dlq";

    @Bean
    public DirectExchange kgBuildExchange() {
        return new DirectExchange(EXCHANGE);
    }

    @Bean
    public Queue kgExtractQueue() {
        return QueueBuilder.durable(EXTRACT_QUEUE)
                .deadLetterExchange(EXCHANGE).deadLetterRoutingKey(EXTRACT_DLQ).build();
    }

    @Bean
    public Queue kgExtractRetryQueue(@Value("${kg.build.retry-delay-ms:15000}") long retryDelayMs) {
        return QueueBuilder.durable(EXTRACT_RETRY_QUEUE).ttl((int) retryDelayMs)
                .deadLetterExchange(EXCHANGE).deadLetterRoutingKey(EXTRACT_QUEUE).build();
    }

    @Bean
    public Queue kgExtractDlq() {
        return QueueBuilder.durable(EXTRACT_DLQ).build();
    }

    @Bean
    public Queue kgFinalizeQueue() {
        return QueueBuilder.durable(FINALIZE_QUEUE)
                .deadLetterExchange(EXCHANGE).deadLetterRoutingKey(FINALIZE_DLQ).build();
    }

    @Bean
    public Queue kgFinalizeDlq() {
        return QueueBuilder.durable(FINALIZE_DLQ).build();
    }

    @Bean
    public Declarables kgBuildBindings(DirectExchange kgBuildExchange, Queue kgExtractQueue, Queue kgExtractRetryQueue,
                                       Queue kgExtractDlq, Queue kgFinalizeQueue, Queue kgFinalizeDlq) {
        return new Declarables(
                BindingBuilder.bind(kgExtractQueue).to(kgBuildExchange).with(EXTRACT_QUEUE),
                BindingBuilder.bind(kgExtractRetryQueue).to(kgBuildExchange).with(EXTRACT_RETRY_QUEUE),
                BindingBuilder.bind(kgExtractDlq).to(kgBuildExchange).with(EXTRACT_DLQ),
                BindingBuilder.bind(kgFinalizeQueue).to(kgBuildExchange).with(FINALIZE_QUEUE),
                BindingBuilder.bind(kgFinalizeDlq).to(kgBuildExchange).with(FINALIZE_DLQ));
    }
}
