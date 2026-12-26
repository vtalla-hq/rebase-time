package io.github.vtallahq.rebase.scheduler.config;

import io.github.vtallahq.rebase.scheduler.outbox.OutboxWriter;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.core.JacksonException;

@Configuration
class KafkaConfiguration {
  @Bean
  NewTopic paymentEvents() {
    return TopicBuilder.name(OutboxWriter.PAYMENT_EVENTS).partitions(3).replicas(1).build();
  }

  @Bean
  NewTopic paymentEventsDeadLetter() {
    return TopicBuilder.name(OutboxWriter.PAYMENT_EVENTS + "-dlt")
        .partitions(3)
        .replicas(1)
        .build();
  }

  /** Broken messages go to the dead letter topic at once; an outage is retried until it ends. */
  @Bean
  DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafka) {
    ExponentialBackOff untilItWorks = new ExponentialBackOff(500, 2);
    untilItWorks.setMaxInterval(30_000);
    DefaultErrorHandler handler =
        new DefaultErrorHandler(new DeadLetterPublishingRecoverer(kafka), untilItWorks);
    handler.addNotRetryableExceptions(
        JacksonException.class,
        IllegalArgumentException.class,
        DataIntegrityViolationException.class);
    return handler;
  }
}
