package io.github.vtallahq.rebase.migrator.migration;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import io.github.vtallahq.rebase.scheduler.audit.AuditLog;
import io.github.vtallahq.rebase.scheduler.claim.MoveCandidate;
import io.github.vtallahq.rebase.scheduler.claim.MoveOutcome;
import io.github.vtallahq.rebase.scheduler.claim.PaymentClaim;
import io.github.vtallahq.rebase.scheduler.outbox.OutboxWriter;
import io.github.vtallahq.rebase.scheduler.payment.Payment;
import io.github.vtallahq.rebase.scheduler.payment.PaymentRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Puts moved payments back exactly as the scan found them, unless they changed since. */
@Component
class RowReverter {
  enum Progress {
    UNDID_SOME,
    ALL_BUSY,
    NOTHING_LEFT
  }

  private record Request(String actor, String reason) {}

  private record Writer(String writtenAt, String appVersion) {}

  private final MigrationStore store;
  private final PaymentClaim claim;
  private final PaymentRepository payments;
  private final AuditLog audit;
  private final OutboxWriter outbox;
  private final JdbcClient jdbc;
  private final Clock clock;
  private final TransactionTemplate tx;
  private final CrashPoint.Hook crash;

  RowReverter(
      MigrationStore store,
      PaymentClaim claim,
      PaymentRepository payments,
      AuditLog audit,
      OutboxWriter outbox,
      JdbcClient jdbc,
      Clock clock,
      PlatformTransactionManager txManager,
      CrashPoint.Hook crash) {
    this.store = store;
    this.claim = claim;
    this.payments = payments;
    this.audit = audit;
    this.outbox = outbox;
    this.jdbc = jdbc;
    this.clock = clock;
    this.tx = new TransactionTemplate(txManager);
    this.crash = crash;
  }

  /** One batch of a full undo. */
  Progress undoBatch(UUID migrationId) {
    Progress progress =
        tx.execute(
            s -> {
              Migration m = store.lockShared(migrationId).orElseThrow();
              if (m.status() != Migration.Status.REVERTING) {
                return Progress.NOTHING_LEFT;
              }
              List<MigrationRow> rows = store.lockReversible(migrationId, m.batchSize());
              if (rows.isEmpty()) {
                return Progress.NOTHING_LEFT;
              }
              Request request = request(migrationId);
              Map<UUID, MoveOutcome> outcomes = claimed(rows);
              int busy = 0;
              for (MigrationRow row : rows) {
                switch (outcomes.get(row.paymentId())) {
                  case CLAIMED -> undo(row, RowMover.ACTOR, request.reason(), request.actor());
                  case BUSY -> busy++;
                  case CHANGED -> {} // No longer reversible, so the next batch won't select it.
                }
              }
              crash.reached(CrashPoint.UNDO_WRITTEN);
              return busy == rows.size() ? Progress.ALL_BUSY : Progress.UNDID_SOME;
            });
    crash.reached(CrashPoint.UNDO_COMMITTED);
    return progress;
  }

  /** Undoes one row for an operator. Anything but CLAIMED means nothing was changed. */
  MoveOutcome undoOne(UUID migrationId, UUID paymentId, String actor, String reason) {
    return tx.execute(
        s -> {
          MigrationRow row = store.lockRow(migrationId, paymentId).orElseThrow();
          if (!row.reversible()) {
            return MoveOutcome.CHANGED;
          }
          MoveOutcome outcome = claimed(List.of(row)).get(paymentId);
          return outcome == MoveOutcome.CLAIMED && !undo(row, actor, reason, actor)
              ? MoveOutcome.CHANGED
              : outcome;
        });
  }

  /** Who asked for the full undo, and why. */
  private Request request(UUID migrationId) {
    return jdbc.sql(
            """
            SELECT actor, reason FROM audit_log
            WHERE migration_id = :migration AND action = 'MIGRATION_REVERTED'
            ORDER BY id DESC LIMIT 1
            """)
        .param("migration", migrationId)
        .query(Request.class)
        .single();
  }

  private Map<UUID, MoveOutcome> claimed(List<MigrationRow> rows) {
    return claim.claimForMove(
        rows.stream().map(r -> new MoveCandidate(r.paymentId(), r.movedRowVersion())).toList());
  }

  private boolean undo(MigrationRow row, String actor, String reason, String approvedBy) {
    Payment moved = payments.find(row.paymentId()).orElseThrow();
    Writer writer = writerBefore(row, moved);
    int restored =
        jdbc.sql(
                """
                UPDATE payment SET due_at = :due, status = :status, held_reason = NULL,
                    occurrence_no = :occurrence, tzdb_version = :tzdb,
                    written_at = :written::timestamptz, writer_app_version = :writer
                WHERE id = :id AND row_version = :version
                """)
            .param("due", utc(row.oldDueAt()))
            .param("status", row.oldStatus())
            .param("occurrence", row.oldOccurrenceNo())
            .param("tzdb", row.oldTzdbVersion())
            .param("written", writer.writtenAt())
            .param("writer", writer.appVersion())
            .param("id", row.paymentId())
            .param("version", row.movedRowVersion())
            .update();
    if (restored == 0) {
      return false; // cancelled through the API after the claim looked
    }
    crash.reached(CrashPoint.UNDO_PAYMENT_UPDATED);
    Instant now = clock.instant();
    jdbc.sql(
            """
            UPDATE migration_row SET state = 'REVERTED', reverted_at = :now
            WHERE migration_id = :migration AND payment_id = :payment
            """)
        .param("now", utc(now))
        .param("migration", row.migrationId())
        .param("payment", row.paymentId())
        .update();
    Payment after = payments.find(row.paymentId()).orElseThrow();
    audit.append(
        new AuditLog.Entry(
            actor,
            "ROW_REVERTED",
            row.migrationId(),
            row.paymentId(),
            RowMover.snapshot(moved),
            RowMover.snapshot(after),
            reason,
            approvedBy));
    outbox.append(
        "PaymentMoveReverted",
        row.paymentId(),
        Map.of(
            "migrationId", row.migrationId(),
            "runKey", after.runKey(),
            "oldDueAt", row.proposedDueAt().toString(),
            "newDueAt", row.oldDueAt().toString()));
    return true;
  }

  /**
   * Skipping an occurrence of a recurring payment also rewrites who computed due_at and when.
   * migration_row has no columns for those two, but the move's audit entry does, and it cannot
   * change.
   */
  private Writer writerBefore(MigrationRow row, Payment moved) {
    if (row.lateAction() != LateAction.SKIP_NOTIFY) {
      return new Writer(moved.writtenAt().toString(), moved.writerAppVersion());
    }
    return jdbc.sql(
            """
            SELECT old_value ->> 'writtenAt' AS written_at,
                old_value ->> 'writerAppVersion' AS app_version
            FROM audit_log
            WHERE payment_id = :payment AND migration_id = :migration AND action = 'ROW_MOVED'
            ORDER BY id DESC LIMIT 1
            """)
        .param("payment", row.paymentId())
        .param("migration", row.migrationId())
        .query((rs, n) -> new Writer(rs.getString("written_at"), rs.getString("app_version")))
        .single();
  }
}
