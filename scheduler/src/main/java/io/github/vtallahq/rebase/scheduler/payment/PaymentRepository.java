package io.github.vtallahq.rebase.scheduler.payment;

import io.github.vtallahq.rebase.scheduler.config.TzdbVersion;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentRepository {
  private final JdbcClient jdbc;
  private final Clock clock;
  private final String appVersion;

  public PaymentRepository(
      JdbcClient jdbc, Clock clock, @Value("${rebase.app-version}") String appVersion) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.appVersion = appVersion;
  }

  /** Returns false when the idempotency key is already taken. */
  public boolean insert(Payment p, String idempotencyKey, String requestHash) {
    Recurrence r = p.recurrence();
    return jdbc.sql(
                """
                INSERT INTO payment (id, customer_id, payment_type, payee, amount_cents, currency,
                    storage_case, due_at, local_date_time, zone_id, recur_frequency, recur_interval,
                    recur_start_date, recur_end_date, recur_local_time, occurrence_no, status,
                    written_at, writer_app_version, tzdb_version, idempotency_key, request_hash)
                VALUES (:id, :customer, :type, :payee, :amount, :currency, :case, :due, :local, :zone,
                    :freq, :interval, :start, :end, :time, :occurrence, :status, :written, :app, :tzdb,
                    :key, :hash)
                ON CONFLICT (idempotency_key) DO NOTHING
                """)
            .param("id", p.id())
            .param("customer", p.customerId())
            .param("type", p.paymentType())
            .param("payee", p.payee())
            .param("amount", p.amountCents())
            .param("currency", p.currency())
            .param("case", p.storageCase().name())
            .param("due", utc(p.dueAt()))
            .param("local", p.localDateTime())
            .param("zone", p.zoneId())
            .param("freq", r == null ? null : r.frequency().name())
            .param("interval", r == null ? null : r.interval())
            .param("start", r == null ? null : r.startDate())
            .param("end", r == null ? null : r.endDate())
            .param("time", r == null ? null : r.localTime())
            .param("occurrence", p.occurrenceNo())
            .param("status", p.status().name())
            .param("written", utc(p.writtenAt()))
            .param("app", p.writerAppVersion())
            .param("tzdb", p.tzdbVersion())
            .param("key", idempotencyKey)
            .param("hash", requestHash)
            .update()
        == 1;
  }

  public Optional<Payment> find(UUID id) {
    return jdbc.sql("SELECT * FROM payment WHERE id = :id")
        .param("id", id)
        .query(PaymentRepository::map)
        .optional();
  }

  /** Locks the row until the surrounding transaction ends. NO KEY: a scan must not hold it up. */
  public Optional<Payment> findForUpdate(UUID id) {
    return jdbc.sql("SELECT * FROM payment WHERE id = :id FOR NO KEY UPDATE")
        .param("id", id)
        .query(PaymentRepository::map)
        .optional();
  }

  public List<Payment> findAll(List<UUID> ids) {
    return ids.isEmpty()
        ? List.of()
        : jdbc.sql("SELECT * FROM payment WHERE id IN (:ids) ORDER BY due_at, id")
            .param("ids", ids)
            .query(PaymentRepository::map)
            .list();
  }

  public List<Payment> page(UUID customerId, PaymentStatus status, UUID after, int limit) {
    return jdbc.sql(
            """
            SELECT * FROM payment
            WHERE (:customer::uuid IS NULL OR customer_id = :customer::uuid)
              AND (:status::text IS NULL OR status = :status::text)
              AND (:after::uuid IS NULL OR id > :after::uuid)
            ORDER BY id LIMIT :limit
            """)
        .param("customer", customerId)
        .param("status", status == null ? null : status.name())
        .param("after", after)
        .param("limit", limit)
        .query(PaymentRepository::map)
        .list();
  }

  /**
   * Ends the current occurrence: a recurring payment moves to its next one, anything else gets the
   * final status. The caller must hold the row.
   */
  public void finishOccurrence(Payment p, PaymentStatus oneTimeFinalStatus) {
    int next = p.occurrenceNo() + 1;
    Optional<Instant> nextDue =
        p.recurrence() == null ? Optional.empty() : p.recurrence().dueAt(next);
    if (nextDue.isPresent()) {
      jdbc.sql(
              """
              UPDATE payment SET occurrence_no = :next, due_at = :due, status = 'SCHEDULED',
                  held_reason = NULL, written_at = :now, writer_app_version = :app,
                  tzdb_version = :tzdb
              WHERE id = :id
              """)
          .param("next", next)
          .param("due", utc(nextDue.get()))
          .param("now", OffsetDateTime.now(clock))
          .param("app", appVersion)
          .param("tzdb", TzdbVersion.current())
          .param("id", p.id())
          .update();
    } else {
      setStatus(p.id(), p.recurrence() == null ? oneTimeFinalStatus : PaymentStatus.COMPLETED);
    }
  }

  public void setStatus(UUID id, PaymentStatus status) {
    jdbc.sql("UPDATE payment SET status = :status, held_reason = NULL WHERE id = :id")
        .param("status", status.name())
        .param("id", id)
        .update();
  }

  public void hold(UUID id, String reason) {
    jdbc.sql("UPDATE payment SET status = 'HELD', held_reason = :reason WHERE id = :id")
        .param("reason", reason)
        .param("id", id)
        .update();
  }

  /** The PostgreSQL driver takes OffsetDateTime for timestamptz, not Instant. */
  public static OffsetDateTime utc(Instant instant) {
    return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
  }

  private static Payment map(ResultSet rs, int row) throws SQLException {
    StorageCase storageCase = StorageCase.valueOf(rs.getString("storage_case"));
    String zone = rs.getString("zone_id");
    Recurrence recurrence =
        storageCase != StorageCase.RECURRING
            ? null
            : new Recurrence(
                Recurrence.Frequency.valueOf(rs.getString("recur_frequency")),
                rs.getInt("recur_interval"),
                rs.getObject("recur_start_date", LocalDate.class),
                rs.getObject("recur_end_date", LocalDate.class),
                rs.getObject("recur_local_time", LocalTime.class),
                zone);
    return new Payment(
        rs.getObject("id", UUID.class),
        rs.getObject("customer_id", UUID.class),
        rs.getString("payment_type"),
        rs.getString("payee"),
        rs.getLong("amount_cents"),
        rs.getString("currency"),
        storageCase,
        rs.getObject("due_at", OffsetDateTime.class).toInstant(),
        rs.getObject("local_date_time", LocalDateTime.class),
        zone,
        recurrence,
        rs.getInt("occurrence_no"),
        PaymentStatus.valueOf(rs.getString("status")),
        rs.getString("held_reason"),
        rs.getObject("written_at", OffsetDateTime.class).toInstant(),
        rs.getString("writer_app_version"),
        rs.getString("tzdb_version"),
        rs.getLong("row_version"));
  }
}
