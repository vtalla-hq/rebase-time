package io.github.vtallahq.rebase.chaos;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Two classic mistakes, on purpose: paying and marking as paid in separate transactions. A harness
 * that does not fail these proves nothing about the real worker.
 */
final class BrokenWorker {
  enum Mode {
    /** A crash in between pays again. */
    PAY_THEN_MARK,
    /** A crash in between never pays. */
    MARK_THEN_PAY
  }

  private record Due(UUID id, int occurrence, Instant dueAt, long amount) {}

  private BrokenWorker() {}

  static void run(Mode mode) throws Exception {
    Duration offset = Duration.parse(System.getenv("REBASE_CLOCK_OFFSET"));
    try (Connection db =
        DriverManager.getConnection(
            System.getenv("REBASE_DB_URL"), "rebase", System.getenv("REBASE_DB_PASSWORD"))) {
      db.setAutoCommit(false);
      while (true) {
        List<Due> batch = due(db, Instant.now().plus(offset));
        if (mode == Mode.PAY_THEN_MARK) {
          pay(db, batch);
          Thread.sleep(20);
          mark(db, batch);
        } else {
          mark(db, batch);
          Thread.sleep(20);
          pay(db, batch);
        }
        Thread.sleep(batch.isEmpty() ? 200 : 20);
      }
    }
  }

  private static List<Due> due(Connection db, Instant now) throws Exception {
    List<Due> batch = new ArrayList<>();
    try (PreparedStatement s =
        db.prepareStatement(
            """
            SELECT id, occurrence_no, due_at, amount_cents FROM payment
            WHERE status = 'SCHEDULED' AND due_at <= ? ORDER BY due_at, id LIMIT 20
            """)) {
      s.setObject(1, now.atOffset(ZoneOffset.UTC));
      try (ResultSet rs = s.executeQuery()) {
        while (rs.next()) {
          batch.add(
              new Due(
                  rs.getObject(1, UUID.class),
                  rs.getInt(2),
                  rs.getObject(3, java.time.OffsetDateTime.class).toInstant(),
                  rs.getLong(4)));
        }
      }
    }
    db.commit();
    return batch;
  }

  private static void pay(Connection db, List<Due> batch) throws Exception {
    try (PreparedStatement run =
            db.prepareStatement(
                "INSERT INTO payment_run VALUES (?, ?, ?, ?, clock_timestamp(), ?)");
        PreparedStatement event =
            db.prepareStatement(
                """
                INSERT INTO outbox_event
                    (event_id, topic, message_key, event_type, payload, created_at)
                VALUES (?, 'rebase.payment-events.v1', ?, 'PaymentRun', ?::jsonb, clock_timestamp())
                """)) {
      for (Due d : batch) {
        String key = d.id() + ":" + d.occurrence();
        run.setString(1, key);
        run.setObject(2, d.id());
        run.setInt(3, d.occurrence());
        run.setObject(4, d.dueAt().atOffset(ZoneOffset.UTC));
        run.setLong(5, d.amount());
        run.addBatch();
        UUID eventId = UUID.randomUUID();
        event.setObject(1, eventId);
        event.setString(2, d.id().toString());
        event.setString(
            3,
            """
            {"eventId": "%s", "eventType": "PaymentRun", "occurredAt": "%s", "paymentId": "%s",
             "data": {"runKey": "%s", "amountCents": %d, "currency": "CAD"}}
            """
                .formatted(eventId, d.dueAt(), d.id(), key, d.amount()));
        event.addBatch();
      }
      run.executeBatch();
      event.executeBatch();
    }
    db.commit();
  }

  private static void mark(Connection db, List<Due> batch) throws Exception {
    try (PreparedStatement s =
        db.prepareStatement("UPDATE payment SET status = 'COMPLETED' WHERE id = ?")) {
      for (Due d : batch) {
        s.setObject(1, d.id());
        s.addBatch();
      }
      s.executeBatch();
    }
    db.commit();
  }
}
