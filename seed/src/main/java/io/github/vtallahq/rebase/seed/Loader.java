package io.github.vtallahq.rebase.seed;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/** Writes a dataset, without its answers, into a database that already has the schema. */
public final class Loader {
  private Loader() {}

  public static void load(Connection db, Dataset data) throws SQLException {
    db.setAutoCommit(false);
    try (PreparedStatement s =
        db.prepareStatement(
            "INSERT INTO customer (id, display_name, region, created_at) VALUES (?, ?, ?, ?)")) {
      for (Customer c : data.customers()) {
        set(s, c.id(), c.displayName(), c.region(), utc(c.createdAt()));
        s.addBatch();
      }
      s.executeBatch();
    }
    try (PreparedStatement s =
        db.prepareStatement(
            "INSERT INTO app_release (app_version, tzdb_version, first_seen_at) VALUES (?, ?, ?)")) {
      for (AppRelease r : data.appReleases()) {
        set(s, r.appVersion(), r.tzdbVersion(), utc(r.firstSeenAt()));
        s.addBatch();
      }
      s.executeBatch();
    }
    // tzdb_version stays NULL: legacy systems did not record it.
    try (PreparedStatement s =
        db.prepareStatement(
            """
            INSERT INTO payment (id, customer_id, payment_type, payee, amount_cents, storage_case,
                due_at, local_date_time, zone_id, recur_frequency, recur_interval, recur_start_date,
                recur_end_date, recur_local_time, occurrence_no, written_at, writer_app_version,
                row_version)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """)) {
      int n = 0;
      for (PaymentRow p : data.payments()) {
        PaymentRow.Repeat r = p.repeat();
        set(
            s,
            p.id(),
            p.customerId(),
            p.paymentType(),
            p.payee(),
            p.amountCents(),
            p.storageCase(),
            utc(p.dueAt()),
            p.localDateTime(),
            p.zoneId(),
            r == null ? null : r.frequency(),
            r == null ? null : r.interval(),
            r == null ? null : r.start(),
            r == null ? null : r.end(),
            r == null ? null : r.time(),
            p.occurrenceNo(),
            utc(p.writtenAt()),
            p.writerAppVersion(),
            p.rowVersion());
        s.addBatch();
        if (++n % 1000 == 0) {
          s.executeBatch();
        }
      }
      s.executeBatch();
    }
    db.commit();
    db.setAutoCommit(true);
  }

  private static void set(PreparedStatement s, Object... values) throws SQLException {
    for (int i = 0; i < values.length; i++) {
      s.setObject(i + 1, values[i]);
    }
  }

  private static OffsetDateTime utc(Instant i) {
    return i.atOffset(ZoneOffset.UTC);
  }
}
