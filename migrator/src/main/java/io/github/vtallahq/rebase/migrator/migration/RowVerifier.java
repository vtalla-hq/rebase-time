package io.github.vtallahq.rebase.migrator.migration;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import io.github.vtallahq.rebase.scheduler.audit.AuditLog;
import io.github.vtallahq.rebase.scheduler.payment.PaymentStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Tx 3: reads moved payments again and checks they hold, or ran at, the time we meant. */
@Component
class RowVerifier {
  /** What is stored now, next to what the move promised. */
  record Check(
      UUID paymentId,
      Instant proposed,
      long movedVersion,
      LateAction late,
      int oldOccurrence,
      boolean recurring,
      Instant due,
      long version,
      PaymentStatus status,
      int occurrence,
      Instant ranAtDue) {

    /** Null if everything is as intended. */
    String problem() {
      if (version != movedVersion) {
        if (ranAtDue != null && late == LateAction.SKIP_NOTIFY) {
          return "It ran although it was skipped";
        }
        return ranAtDue == null || ranAtDue.equals(proposed)
            ? null
            : "It ran at " + ranAtDue + " instead of " + proposed;
      }
      if (late == LateAction.SKIP_NOTIFY) {
        boolean skipped =
            recurring
                ? occurrence == oldOccurrence + 1 || status == PaymentStatus.COMPLETED
                : status == PaymentStatus.SKIPPED;
        return skipped ? null : "It should have been skipped but is " + status;
      }
      if (!due.equals(proposed)) {
        return "It is stored as " + due + " instead of " + proposed;
      }
      PaymentStatus expected =
          late == LateAction.ASK ? PaymentStatus.HELD : PaymentStatus.SCHEDULED;
      return status == expected ? null : "It should be " + expected + " but is " + status;
    }
  }

  private final MigrationStore store;
  private final RowMover mover;
  private final AuditLog audit;
  private final JdbcClient jdbc;
  private final Clock clock;
  private final TransactionTemplate tx;
  private final CrashPoint.Hook crash;

  RowVerifier(
      MigrationStore store,
      RowMover mover,
      AuditLog audit,
      JdbcClient jdbc,
      Clock clock,
      PlatformTransactionManager txManager,
      CrashPoint.Hook crash) {
    this.store = store;
    this.mover = mover;
    this.audit = audit;
    this.jdbc = jdbc;
    this.clock = clock;
    this.tx = new TransactionTemplate(txManager);
    this.crash = crash;
  }

  /** Returns true if there was anything to verify. */
  boolean verify(UUID migrationId) {
    List<UUID> failed = new ArrayList<>();
    int checked =
        tx.execute(
            s -> {
              Migration m = store.lockShared(migrationId).orElseThrow();
              if (m.status() != Migration.Status.RUNNING) {
                return 0;
              }
              List<UUID> good = new ArrayList<>();
              for (Check c : moved(migrationId, m.batchSize())) {
                (c.problem() == null ? good : failed).add(c.paymentId());
              }
              if (!good.isEmpty()) {
                jdbc.sql(
                        """
                        UPDATE migration_row SET state = 'VERIFIED', verified_at = :now,
                            last_error = NULL
                        WHERE migration_id = :migration AND payment_id IN (:good)
                        """)
                    .param("now", utc(clock.instant()))
                    .param("migration", migrationId)
                    .param("good", good)
                    .update();
                crash.reached(CrashPoint.VERIFY_WRITTEN);
              }
              return good.size() + failed.size();
            });
    if (!failed.isEmpty()) {
      reportFailures(migrationId);
    }
    if (checked > 0) {
      crash.reached(CrashPoint.VERIFY_COMMITTED);
    }
    return checked > 0;
  }

  /**
   * Records the failures and pauses in one transaction, so that a crash cannot lose the pause. It
   * needs the migration row exclusively, hence the second look.
   */
  private void reportFailures(UUID migrationId) {
    tx.executeWithoutResult(
        s -> {
          Migration m = store.lock(migrationId).orElseThrow();
          int failures = 0;
          for (Check c : moved(migrationId, m.batchSize())) {
            String problem = c.problem();
            if (problem == null) {
              continue;
            }
            failures++;
            jdbc.sql(
                    """
                    UPDATE migration_row SET last_error = :problem
                    WHERE migration_id = :migration AND payment_id = :payment
                    """)
                .param("problem", problem)
                .param("migration", migrationId)
                .param("payment", c.paymentId())
                .update();
            audit.append(
                new AuditLog.Entry(
                    RowMover.ACTOR,
                    "VERIFY_FAILED",
                    migrationId,
                    c.paymentId(),
                    Map.of("dueAt", c.proposed().toString()),
                    Map.of("dueAt", c.due().toString(), "status", c.status().name()),
                    problem,
                    null));
          }
          if (failures > 0) {
            mover.pause(
                m,
                failures
                    + " moved payments did not pass verification. Correct, undo or accept each one,"
                    + " then resume");
            crash.reached(CrashPoint.VERIFY_FAILURE_WRITTEN);
          }
        });
  }

  /** Rows that failed before are checked again, until they pass or an operator accepts them. */
  private List<Check> moved(UUID migrationId, int limit) {
    return jdbc.sql(
            """
            SELECT r.payment_id, r.proposed_due_at, r.moved_row_version, r.late_action,
                r.old_occurrence_no, p.storage_case, p.due_at, p.row_version, p.status,
                p.occurrence_no, run.due_at AS ran_at_due
            FROM migration_row r
            JOIN payment p ON p.id = r.payment_id
            LEFT JOIN payment_run run
                ON run.payment_id = r.payment_id AND run.occurrence_no = r.old_occurrence_no
            WHERE r.migration_id = :migration AND r.state = 'MOVED'
              AND r.failure_accepted_by IS NULL
            ORDER BY r.payment_id LIMIT :limit FOR UPDATE OF r SKIP LOCKED
            """)
        .param("migration", migrationId)
        .param("limit", limit)
        .query(
            (rs, n) -> {
              String late = rs.getString("late_action");
              return new Check(
                  rs.getObject("payment_id", UUID.class),
                  MigrationStore.instant(rs, "proposed_due_at"),
                  rs.getLong("moved_row_version"),
                  late == null ? null : LateAction.valueOf(late),
                  rs.getInt("old_occurrence_no"),
                  rs.getString("storage_case").equals("RECURRING"),
                  MigrationStore.instant(rs, "due_at"),
                  rs.getLong("row_version"),
                  PaymentStatus.valueOf(rs.getString("status")),
                  rs.getInt("occurrence_no"),
                  MigrationStore.instant(rs, "ran_at_due"));
            })
        .list();
  }
}
