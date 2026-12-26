package io.github.vtallahq.rebase.scheduler.outbox;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;
import static java.nio.charset.StandardCharsets.UTF_8;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Copies committed outbox rows to Kafka, at least once. A crash between the send and the commit
 * sends the same event again; consumers drop it by event ID.
 */
@Component
@ConditionalOnProperty("rebase.outbox.enabled")
class OutboxPublisher {
  private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
  private static final long LOCK_KEY = 0x4f55_5442_4f58L; // "OUTBOX"

  private record Row(
      long id,
      String eventId,
      String topic,
      String messageKey,
      String eventType,
      String payload,
      String traceparent) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final KafkaTemplate<String, String> kafka;
  private final Clock clock;
  private final int batchSize;
  private final Counter published;

  OutboxPublisher(
      JdbcClient jdbc,
      TransactionTemplate tx,
      KafkaTemplate<String, String> kafka,
      Clock clock,
      MeterRegistry metrics,
      @Value("${rebase.outbox.batch-size}") int batchSize) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.kafka = kafka;
    this.clock = clock;
    this.batchSize = batchSize;
    this.published = metrics.counter("rebase.outbox.published");
    Gauge.builder("rebase.outbox.pending", this, OutboxPublisher::pending).register(metrics);
  }

  @Scheduled(fixedDelayString = "${rebase.outbox.poll}")
  void publishPending() {
    int sent;
    do {
      Integer n = tx.execute(status -> publishBatch());
      sent = n == null ? 0 : n;
    } while (sent == batchSize);
  }

  private int publishBatch() {
    // One publisher at a time across all instances keeps each payment's events in order.
    boolean mine =
        jdbc.sql("SELECT pg_try_advisory_xact_lock(:key)")
            .param("key", LOCK_KEY)
            .query(Boolean.class)
            .single();
    if (!mine) {
      return 0;
    }
    List<Row> rows =
        jdbc.sql(
                """
                SELECT id, event_id::text, topic, message_key, event_type, payload::text, traceparent
                FROM outbox_event WHERE published_at IS NULL ORDER BY id LIMIT :limit
                """)
            .param("limit", batchSize)
            .query(Row.class)
            .list();
    if (rows.isEmpty()) {
      return 0;
    }
    List<CompletableFuture<?>> sends = new ArrayList<>();
    for (Row row : rows) {
      sends.add(kafka.send(record(row)));
    }
    try {
      CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return 0;
    } catch (Exception e) {
      log.warn("Kafka did not accept {} outbox events, will retry: {}", rows.size(), e.toString());
      return 0;
    }
    jdbc.sql("UPDATE outbox_event SET published_at = :now WHERE id IN (:ids)")
        .param("now", utc(clock.instant()))
        .param("ids", rows.stream().map(Row::id).toList())
        .update();
    published.increment(rows.size());
    return rows.size();
  }

  private static ProducerRecord<String, String> record(Row row) {
    ProducerRecord<String, String> r =
        new ProducerRecord<>(row.topic(), row.messageKey(), row.payload());
    r.headers().add("event-id", row.eventId().getBytes(UTF_8));
    r.headers().add("event-type", row.eventType().getBytes(UTF_8));
    if (row.traceparent() != null) {
      r.headers().add("traceparent", row.traceparent().getBytes(UTF_8));
    }
    return r;
  }

  private double pending() {
    return jdbc.sql("SELECT count(*) FROM outbox_event WHERE published_at IS NULL")
        .query(Long.class)
        .single();
  }
}
