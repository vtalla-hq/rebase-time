package io.github.vtallahq.rebase.scheduler.outbox;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Stores an event in the same transaction as the change it describes. */
@Component
public class OutboxWriter {
  public static final String PAYMENT_EVENTS = "rebase.payment-events.v1";

  private final JdbcClient jdbc;
  private final Clock clock;
  private final JsonMapper json;
  private final ObjectProvider<Tracer> tracer;

  public OutboxWriter(
      JdbcClient jdbc, Clock clock, JsonMapper json, ObjectProvider<Tracer> tracer) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.json = json;
    this.tracer = tracer;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void append(String eventType, UUID paymentId, Map<String, ?> data) {
    UUID eventId = UUID.randomUUID();
    Instant now = clock.instant();
    Map<String, Object> envelope = new LinkedHashMap<>();
    envelope.put("eventId", eventId);
    envelope.put("eventType", eventType);
    envelope.put("occurredAt", now.toString());
    envelope.put("paymentId", paymentId);
    envelope.put("data", data);
    jdbc.sql(
            """
            INSERT INTO outbox_event
                (event_id, topic, message_key, event_type, payload, traceparent, created_at)
            VALUES (:id, :topic, :key, :type, :payload::jsonb, :trace, :now)
            """)
        .param("id", eventId)
        .param("topic", PAYMENT_EVENTS)
        .param("key", paymentId.toString())
        .param("type", eventType)
        .param("payload", json.writeValueAsString(envelope))
        .param("trace", traceparent())
        .param("now", utc(now))
        .update();
  }

  /** The publisher runs later on another thread, so the trace has to travel in the row. */
  private String traceparent() {
    Tracer t = tracer.getIfAvailable();
    if (t == null || t.currentSpan() == null) {
      return null;
    }
    TraceContext c = t.currentSpan().context();
    return "00-%s-%s-%s"
        .formatted(c.traceId(), c.spanId(), Boolean.TRUE.equals(c.sampled()) ? "01" : "00");
  }
}
