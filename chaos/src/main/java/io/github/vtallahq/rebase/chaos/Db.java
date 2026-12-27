package io.github.vtallahq.rebase.chaos;

import io.github.vtallahq.rebase.rules.TzDiff;
import io.github.vtallahq.rebase.rules.TzRelease;
import io.github.vtallahq.rebase.seed.PaymentRow;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Everything the harness asks PostgreSQL. */
final class Db implements AutoCloseable {
  /**
   * The usual advice: shift every affected zone. Bare UTC rows take the most populous zone of the
   * customer's region.
   */
  static final String ONE_LINE_SHIFT =
      """
      UPDATE payment p SET due_at = p.due_at + r.shift
      FROM rule_change r, customer c
      WHERE p.status = 'SCHEDULED' AND c.id = p.customer_id
        AND r.zone_id = coalesce(p.zone_id,
            (SELECT z.zone_id FROM region_zone z WHERE z.region = c.region AND z.position = 1))
        AND p.due_at >= r.starts AND p.due_at < r.ends
      """;

  /**
   * The same, for rows written before the new rules went live. The date is when any registered
   * application first ran them, which is what a team could look up.
   */
  static final String SHIFT_WITH_CUTOFF =
      ONE_LINE_SHIFT
          + """
            AND p.written_at < (
                SELECT min(first_seen_at) FROM app_release a WHERE a.tzdb_version >= r.release)
          """;

  /**
   * For rows that kept the local time: work the instant out again, under PostgreSQL's own rules.
   */
  static final String RECOMPUTE_LOCAL =
      """
      UPDATE payment SET due_at = local_date_time AT TIME ZONE zone_id
      WHERE status = 'SCHEDULED' AND local_date_time IS NOT NULL
      """;

  private final Connection c;

  Db(String url, String user, String password) throws SQLException {
    c = DriverManager.getConnection(url, user, password);
  }

  Connection connection() {
    return c;
  }

  void execute(String sql) throws SQLException {
    try (Statement s = c.createStatement()) {
      s.execute(sql);
    }
  }

  long number(String sql, Object... params) throws SQLException {
    try (PreparedStatement s = c.prepareStatement(sql)) {
      for (int i = 0; i < params.length; i++) {
        s.setObject(i + 1, params[i] instanceof Instant t ? t.atOffset(ZoneOffset.UTC) : params[i]);
      }
      try (ResultSet rs = s.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    }
  }

  String text(String sql) throws SQLException {
    try (Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      return rs.next() ? rs.getString(1) : null;
    }
  }

  List<String> texts(String sql) throws SQLException {
    List<String> all = new ArrayList<>();
    query(sql, rs -> all.add(rs.getString(1)));
    return all;
  }

  /** Runs a baseline, reads every resulting time, and takes it back. */
  Map<UUID, Instant> tryBaseline(String update, List<TzRelease> releases) throws SQLException {
    c.setAutoCommit(false);
    try {
      execute(
          """
          CREATE TEMP TABLE rule_change (zone_id text, starts timestamptz, ends timestamptz,
              shift interval, release text) ON COMMIT DROP
          """);
      try (PreparedStatement s =
          c.prepareStatement(
              "INSERT INTO rule_change VALUES (?, ?, ?, make_interval(secs => ?), ?)")) {
        for (int i = 1; i < releases.size(); i++) {
          for (TzDiff.Period p :
              TzDiff.compare(
                      releases.get(i - 1),
                      releases.get(i),
                      Instant.parse("2026-01-01T00:00:00Z"),
                      Instant.parse("2029-01-01T00:00:00Z"))
                  .periods()) {
            s.setString(1, p.zoneId());
            s.setObject(2, p.start().atOffset(ZoneOffset.UTC));
            s.setObject(3, p.end().atOffset(ZoneOffset.UTC));
            s.setDouble(4, p.oldOffset().getTotalSeconds() - p.newOffset().getTotalSeconds());
            s.setString(5, releases.get(i).version());
            s.addBatch();
          }
        }
        s.executeBatch();
      }
      execute(update);
      Map<UUID, Instant> due = new HashMap<>();
      query(
          "SELECT id, due_at FROM payment",
          rs -> due.put(rs.getObject(1, UUID.class), instant(rs, 2)));
      return due;
    } finally {
      c.rollback();
      c.setAutoCommit(true);
    }
  }

  Observed observe() throws SQLException {
    Map<UUID, Observed.Payment> payments = new HashMap<>();
    query(
        """
        SELECT id, status, held_reason, occurrence_no, zone_id, recur_frequency, recur_interval,
            recur_start_date, recur_end_date, recur_local_time FROM payment
        """,
        rs -> {
          UUID id = rs.getObject("id", UUID.class);
          String frequency = rs.getString("recur_frequency");
          payments.put(
              id,
              new Observed.Payment(
                  id,
                  rs.getString("status"),
                  rs.getString("held_reason"),
                  rs.getInt("occurrence_no"),
                  frequency == null
                      ? null
                      : new Observed.Repeat(
                          new PaymentRow.Repeat(
                              frequency,
                              rs.getInt("recur_interval"),
                              rs.getObject("recur_start_date", LocalDate.class),
                              rs.getObject("recur_end_date", LocalDate.class),
                              rs.getObject("recur_local_time", LocalTime.class)),
                          rs.getString("zone_id"))));
        });
    List<Observed.Run> runs = new ArrayList<>();
    query(
        "SELECT payment_id, occurrence_no, due_at FROM payment_run",
        rs ->
            runs.add(new Observed.Run(rs.getObject(1, UUID.class), rs.getInt(2), instant(rs, 3))));
    List<String> events = new ArrayList<>();
    query(
        """
        SELECT payload -> 'data' ->> 'runKey' FROM outbox_event WHERE event_type = 'PaymentRun'
        """,
        rs -> events.add(rs.getString(1)));
    List<String> ledger = new ArrayList<>();
    query("SELECT run_key FROM ledger_entry", rs -> ledger.add(rs.getString(1)));
    Map<UUID, Observed.Move> moves = new HashMap<>();
    query(
        """
        SELECT payment_id, old_occurrence_no, state, proposed_due_at, late_action FROM migration_row
        """,
        rs ->
            moves.put(
                rs.getObject(1, UUID.class),
                new Observed.Move(rs.getInt(2), rs.getString(3), instant(rs, 4), rs.getString(5))));
    return new Observed(payments, runs, events, ledger, moves);
  }

  /** Run lateness in milliseconds for the given payments. */
  List<Long> lateness(java.util.Set<UUID> ids) throws SQLException {
    List<Long> late = new ArrayList<>();
    query(
        "SELECT payment_id, extract(epoch FROM ran_at - due_at) * 1000 FROM payment_run",
        rs -> {
          if (ids.contains(rs.getObject(1, UUID.class))) {
            late.add(rs.getLong(2));
          }
        });
    return late;
  }

  private interface RowReader {
    void read(ResultSet rs) throws SQLException;
  }

  private void query(String sql, RowReader reader) throws SQLException {
    try (Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      while (rs.next()) {
        reader.read(rs);
      }
    }
  }

  private static Instant instant(ResultSet rs, int column) throws SQLException {
    OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
    return t == null ? null : t.toInstant();
  }

  @Override
  public void close() throws SQLException {
    c.close();
  }
}
