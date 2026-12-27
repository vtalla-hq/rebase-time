package io.github.vtallahq.rebase.migrator.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

/** What must hold between any two transactions, crash or no crash. */
final class Invariants {
  private Invariants() {}

  /** Each query finds violations, so each must come back empty. */
  static void check(Rig rig, String when) {
    none(
        rig,
        when + ": a planned payment still has its old time",
        """
        SELECT r.payment_id::text FROM migration_row r JOIN payment p ON p.id = r.payment_id
        WHERE r.state IN ('UNAFFECTED', 'NEEDS_REVIEW', 'PLANNED', 'CLAIMED', 'REJECTED')
          AND p.row_version = r.expected_row_version AND p.due_at <> r.old_due_at
        """);
    none(
        rig,
        when + ": a moved payment that nobody touched has its new time",
        """
        SELECT r.payment_id::text FROM migration_row r JOIN payment p ON p.id = r.payment_id
        WHERE r.state IN ('MOVED', 'VERIFIED') AND p.row_version = r.moved_row_version
          AND r.late_action IS DISTINCT FROM 'SKIP_NOTIFY' AND p.due_at <> r.proposed_due_at
        """);
    none(
        rig,
        when + ": every move has one audit entry and one event, and nothing else has any",
        """
        SELECT r.payment_id || ' ' || r.state FROM migration_row r
        WHERE (SELECT count(*) FROM audit_log a WHERE a.migration_id = r.migration_id
                 AND a.payment_id = r.payment_id AND a.action = 'ROW_MOVED')
              <> (r.state IN ('MOVED', 'VERIFIED', 'REVERTED'))::int
           OR (SELECT count(*) FROM outbox_event e WHERE e.message_key = r.payment_id::text
                 AND e.event_type = 'PaymentMoved'
                 AND e.payload -> 'data' ->> 'migrationId' = r.migration_id::text)
              <> (r.state IN ('MOVED', 'VERIFIED', 'REVERTED'))::int
           OR (SELECT count(*) FROM audit_log a WHERE a.migration_id = r.migration_id
                 AND a.payment_id = r.payment_id AND a.action = 'ROW_REVERTED')
              <> (r.state = 'REVERTED')::int
        """);
    none(
        rig,
        when + ": a payment ran at the time its row promises",
        """
        SELECT r.payment_id || ' ' || r.state FROM migration_row r
        JOIN payment_run run ON run.payment_id = r.payment_id
            AND run.occurrence_no = r.old_occurrence_no
        WHERE NOT EXISTS (SELECT 1 FROM migration_row n JOIN migration m ON m.id = n.migration_id
                          JOIN migration mine ON mine.id = r.migration_id
                          WHERE n.payment_id = r.payment_id AND m.created_at > mine.created_at)
          AND run.due_at <> CASE WHEN r.state IN ('MOVED', 'VERIFIED') THEN r.proposed_due_at
                                 ELSE r.old_due_at END
        """);
  }

  private static void none(Rig rig, String rule, String violations) {
    List<String> found = rig.jdbc.sql(violations).query(String.class).list();
    assertThat(found).as(rule).isEmpty();
  }
}
