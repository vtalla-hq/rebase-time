package io.github.vtallahq.rebase.scheduler.api;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.github.vtallahq.rebase.scheduler.api.PaymentController.HeldDecision;
import io.github.vtallahq.rebase.scheduler.api.PaymentController.NewPayment;
import io.github.vtallahq.rebase.scheduler.api.PaymentController.NewRecurrence;
import io.github.vtallahq.rebase.scheduler.api.PaymentController.RunView;
import io.github.vtallahq.rebase.scheduler.audit.AuditLog;
import io.github.vtallahq.rebase.scheduler.config.TzdbVersion;
import io.github.vtallahq.rebase.scheduler.outbox.OutboxWriter;
import io.github.vtallahq.rebase.scheduler.payment.Payment;
import io.github.vtallahq.rebase.scheduler.payment.PaymentRepository;
import io.github.vtallahq.rebase.scheduler.payment.PaymentStatus;
import io.github.vtallahq.rebase.scheduler.payment.Recurrence;
import io.github.vtallahq.rebase.scheduler.payment.StorageCase;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
class PaymentService {
  record Booking(Payment payment, boolean created) {}

  private final PaymentRepository payments;
  private final OutboxWriter outbox;
  private final AuditLog audit;
  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final Clock clock;
  private final String appVersion;

  PaymentService(
      PaymentRepository payments,
      OutboxWriter outbox,
      AuditLog audit,
      JdbcClient jdbc,
      JsonMapper json,
      Clock clock,
      @Value("${rebase.app-version}") String appVersion) {
    this.payments = payments;
    this.outbox = outbox;
    this.audit = audit;
    this.jdbc = jdbc;
    this.json = json;
    this.clock = clock;
    this.appVersion = appVersion;
  }

  @Transactional
  Booking book(NewPayment b, String idempotencyKey) {
    String hash = sha256(json.writeValueAsString(b));
    if (idempotencyKey != null) {
      // Before any validation against the clock: a retry must succeed even once the time has
      // passed.
      Payment earlier = bookedWith(idempotencyKey, hash);
      if (earlier != null) {
        return new Booking(earlier, false);
      }
    }
    Payment p = toPayment(b);
    if (payments.insert(p, idempotencyKey, hash)) {
      return new Booking(p, true);
    }
    // A concurrent request with the same key committed between the check and the insert.
    return new Booking(bookedWith(idempotencyKey, hash), false);
  }

  private Payment toPayment(NewPayment b) {
    if ((b.localDateTime() == null) == (b.recurrence() == null)) {
      throw invalid("Give exactly one of localDateTime and recurrence");
    }
    if (!ZoneId.getAvailableZoneIds().contains(b.zoneId())) {
      throw invalid("Unknown IANA zone " + b.zoneId());
    }
    if (!exists("SELECT EXISTS (SELECT 1 FROM customer WHERE id = :v)", b.customerId())) {
      throw invalid("No customer " + b.customerId());
    }
    if (!exists(
        "SELECT EXISTS (SELECT 1 FROM late_policy WHERE payment_type = :v)", b.paymentType())) {
      throw invalid("Unknown payment type " + b.paymentType());
    }
    Recurrence recurrence =
        b.recurrence() == null ? null : toRecurrence(b.recurrence(), b.zoneId());
    // PostgreSQL keeps microseconds; the response must match what a later read returns.
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    Instant due;
    try {
      due =
          recurrence == null
              ? b.localDateTime().atZone(ZoneId.of(b.zoneId())).toInstant()
              : recurrence.dueAt(0).orElseThrow(() -> invalid("endDate is before startDate"));
    } catch (DateTimeException e) {
      throw invalid("Cannot place that local time: " + e.getMessage());
    }
    if (due.isBefore(now)) {
      throw invalid("The payment time " + due + " has already passed");
    }
    return new Payment(
        UUID.randomUUID(),
        b.customerId(),
        b.paymentType(),
        b.payee(),
        b.amountCents(),
        b.currency() == null ? "CAD" : b.currency(),
        recurrence == null ? StorageCase.LOCAL_ZONE : StorageCase.RECURRING,
        due,
        b.localDateTime(),
        b.zoneId(),
        recurrence,
        0,
        PaymentStatus.SCHEDULED,
        null,
        now,
        appVersion,
        TzdbVersion.current(),
        1);
  }

  private static Recurrence toRecurrence(NewRecurrence r, String zoneId) {
    return new Recurrence(
        r.frequency(), r.interval(), r.startDate(), r.endDate(), r.localTime(), zoneId);
  }

  private Payment bookedWith(String key, String hash) {
    record Earlier(UUID id, String requestHash) {}
    Earlier earlier =
        jdbc.sql("SELECT id, request_hash FROM payment WHERE idempotency_key = :key")
            .param("key", key)
            .query(Earlier.class)
            .optional()
            .orElse(null);
    if (earlier == null) {
      return null;
    }
    if (!earlier.requestHash().equals(hash)) {
      throw new ApiException(
          HttpStatus.CONFLICT, "That Idempotency-Key was used for a different payment");
    }
    return get(earlier.id());
  }

  Payment get(UUID id) {
    return payments.find(id).orElseThrow(() -> notFound(id));
  }

  List<Payment> page(UUID customerId, PaymentStatus status, UUID after, int limit) {
    return payments.page(customerId, status, after, limit);
  }

  List<RunView> runs(UUID id) {
    get(id);
    return jdbc.sql("SELECT * FROM payment_run WHERE payment_id = :id ORDER BY occurrence_no")
        .param("id", id)
        .query(
            (rs, n) ->
                new RunView(
                    rs.getString("run_key"),
                    rs.getInt("occurrence_no"),
                    rs.getObject("due_at", OffsetDateTime.class).toInstant(),
                    rs.getObject("ran_at", OffsetDateTime.class).toInstant(),
                    rs.getLong("amount_cents")))
        .list();
  }

  @Transactional
  Payment cancel(UUID id, String reason, String actor) {
    Payment p = payments.findForUpdate(id).orElseThrow(() -> notFound(id));
    if (p.status() != PaymentStatus.SCHEDULED && p.status() != PaymentStatus.HELD) {
      throw new ApiException(HttpStatus.CONFLICT, "Payment is already " + p.status());
    }
    payments.setStatus(id, PaymentStatus.CANCELLED);
    outbox.append("PaymentCancelled", id, Map.of("runKey", p.runKey(), "reason", reason));
    return audited("PAYMENT_CANCELLED", p, reason, actor);
  }

  @Transactional
  Payment decide(UUID id, HeldDecision decision, String reason, String actor) {
    Payment p = payments.findForUpdate(id).orElseThrow(() -> notFound(id));
    if (p.status() != PaymentStatus.HELD) {
      throw new ApiException(HttpStatus.CONFLICT, "Payment is " + p.status() + ", not HELD");
    }
    switch (decision) {
      case RUN_NOW -> payments.setStatus(id, PaymentStatus.SCHEDULED);
      case SKIP -> {
        payments.finishOccurrence(p, PaymentStatus.SKIPPED);
        outbox.append("PaymentSkipped", id, Map.of("runKey", p.runKey(), "reason", reason));
      }
    }
    return audited("HELD_" + decision, p, reason, actor);
  }

  private Payment audited(String action, Payment before, String reason, String actor) {
    Payment after = get(before.id());
    audit.append(
        new AuditLog.Entry(
            actor, action, null, before.id(), snapshot(before), snapshot(after), reason, null));
    return after;
  }

  private static Map<String, Object> snapshot(Payment p) {
    return Map.of(
        "status", p.status().name(),
        "dueAt", p.dueAt().toString(),
        "occurrenceNo", p.occurrenceNo(),
        "rowVersion", p.rowVersion());
  }

  private boolean exists(String sql, Object value) {
    return jdbc.sql(sql).param("v", value).query(Boolean.class).single();
  }

  private static ApiException invalid(String detail) {
    return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, detail);
  }

  private static ApiException notFound(UUID id) {
    return new ApiException(HttpStatus.NOT_FOUND, "No payment " + id);
  }

  private static String sha256(String text) {
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
