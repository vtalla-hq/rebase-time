package io.github.vtallahq.rebase.scheduler.ledger;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import io.github.vtallahq.rebase.scheduler.outbox.OutboxWriter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Moves the fake money. Kafka delivers at least once; consumed_event makes the effect happen once.
 */
@Component
@ConditionalOnProperty("rebase.ledger.enabled")
public class LedgerConsumer {
  static final String GROUP = "ledger";

  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final Clock clock;
  private final Counter posted;
  private final Counter duplicates;

  LedgerConsumer(JdbcClient jdbc, JsonMapper json, Clock clock, MeterRegistry metrics) {
    this.jdbc = jdbc;
    this.json = json;
    this.clock = clock;
    this.posted = metrics.counter("rebase.ledger.posted");
    this.duplicates = metrics.counter("rebase.ledger.duplicates");
  }

  @Transactional
  @KafkaListener(topics = OutboxWriter.PAYMENT_EVENTS, groupId = GROUP)
  public void on(String message) {
    JsonNode event = json.readTree(message);
    if (!"PaymentRun".equals(event.required("eventType").asString())) {
      return;
    }
    int isNew =
        jdbc.sql(
                """
                INSERT INTO consumed_event (consumer, event_id, consumed_at)
                VALUES (:consumer, :event, :now) ON CONFLICT DO NOTHING
                """)
            .param("consumer", GROUP)
            .param("event", UUID.fromString(event.required("eventId").asString()))
            .param("now", utc(clock.instant()))
            .update();
    if (isNew == 0) {
      duplicates.increment();
      return;
    }
    JsonNode data = event.required("data");
    // No ON CONFLICT here: two different events for one run key is a bug and must reach the DLT.
    jdbc.sql(
            """
            INSERT INTO ledger_entry (run_key, payment_id, amount_cents, currency, posted_at)
            VALUES (:key, :payment, :amount, :currency, :now)
            """)
        .param("key", data.required("runKey").asString())
        .param("payment", UUID.fromString(event.required("paymentId").asString()))
        .param("amount", data.required("amountCents").asLong())
        .param("currency", data.required("currency").asString())
        .param("now", utc(clock.instant()))
        .update();
    posted.increment();
  }
}
