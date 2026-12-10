package com.example.notification.config;

import com.example.ledger.events.EventTopics;
import com.example.notification.messaging.PoisonMessageException;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

@Configuration
public class KafkaConsumerConfig {

    /**
     * What happens when processing a message fails:
     *  1. retry up to 3 more times, waiting 1s, 2s, 4s between attempts
     *  2. if it still fails, copy the message to the dead-letter topic and move on,
     *     so one bad message cannot block all the messages behind it.
     * Unreadable messages (PoisonMessageException) skip the retries.
     *
     * Spring Boot picks up this bean and uses it for every @KafkaListener.
     */
    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafkaTemplate) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                // partition -1 = let Kafka choose the partition
                (record, exception) -> new TopicPartition(EventTopics.TRANSFER_COMPLETED_DLT, -1));

        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(3);
        backOff.setInitialInterval(1_000L);
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(10_000L);

        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff);
        handler.addNotRetryableExceptions(PoisonMessageException.class);
        return handler;
    }
}
