package io.github.vtallahq.rebase.migrator.migration;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import io.github.vtallahq.rebase.migrator.migration.Migration.Status;
import io.github.vtallahq.rebase.scheduler.api.ApiException;
import io.github.vtallahq.rebase.scheduler.audit.AuditLog;
import io.github.vtallahq.rebase.scheduler.claim.MoveOutcome;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

/** What operators can do. Each call is one transaction with its audit entry. */
@Service
public class MigrationService {
  public record Policy(String paymentType, LateAction policy) {}

  private static final long UNDO_LOCK_KEY = 0x554e_444fL; // "UNDO"

  private final MigrationStore store;
  private final RowReverter reverter;
  private final AuditLog audit;
  private final JdbcClient jdbc;
  private final Clock clock;
  private final TransactionOperations tx;

  MigrationService(
      MigrationStore store,
      RowReverter reverter,
      AuditLog audit,
      JdbcClient jdbc,
      Clock clock,
      TransactionOperations tx) {
    this.store = store;
    this.reverter = reverter;
    this.audit = audit;
    this.jdbc = jdbc;
    this.clock = clock;
    this.tx = tx;
  }

  @Transactional
  public Migration create(String name, String from, String to, int batchSize, String actor) {
    try {
      TzReleases.history(from, to);
    } catch (IllegalArgumentException e) {
      throw problem(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
    }
    // Waits for undos of single rows, so that the scan sees what they did.
    jdbc.sql("SELECT pg_advisory_xact_lock(:key)").param("key", UNDO_LOCK_KEY).query(rs -> {});
    UUID id = UUID.randomUUID();
    try {
      jdbc.sql(
              """
              INSERT INTO migration (id, name, from_tzdb, to_tzdb, batch_size, created_by, created_at)
              VALUES (:id, :name, :from, :to, :batch, :actor, :now)
              """)
          .param("id", id)
          .param("name", name)
          .param("from", from)
          .param("to", to)
          .param("batch", batchSize)
          .param("actor", actor)
          .param("now", utc(clock.instant()))
          .update();
    } catch (DuplicateKeyException e) {
      throw problem(HttpStatus.CONFLICT, "Another migration is active");
    }
    record(actor, "MIGRATION_CREATED", id, "Scan for " + from + " to " + to, null);
    return get(id);
  }

  /** Approves the plan, or a wider share of it, and lets the engine run. */
  @Transactional
  public Migration start(UUID id, int percent, String actor) {
    Migration m = locked(id, Status.READY, Status.PAUSED);
    if (percent < m.rolloutPercent()) {
      throw problem(
          HttpStatus.UNPROCESSABLE_CONTENT,
          "The rollout is already at " + m.rolloutPercent() + "% and cannot go down");
    }
    jdbc.sql(
            """
            UPDATE migration SET status = 'RUNNING', rollout_percent = :percent,
                pause_reason = NULL, approved_by = :actor, approved_at = :now
            WHERE id = :id
            """)
        .param("percent", percent)
        .param("actor", actor)
        .param("now", utc(clock.instant()))
        .param("id", id)
        .update();
    record(actor, "MIGRATION_STARTED", id, "Approved up to " + percent + "%", actor);
    return get(id);
  }

  /** Waits for the running batch, because that batch holds the migration row. */
  @Transactional
  public Migration pause(UUID id, String reason, String actor) {
    locked(id, Status.RUNNING);
    store.setStatus(id, Status.PAUSED, reason, null);
    store.releaseLeases(id);
    record(actor, "MIGRATION_PAUSED", id, reason, null);
    return get(id);
  }

  @Transactional
  public Migration cancel(UUID id, String reason, String actor) {
    locked(id, Status.SCANNING, Status.READY);
    store.setStatus(id, Status.CANCELLED, null, clock.instant());
    record(actor, "MIGRATION_CANCELLED", id, reason, null);
    return get(id);
  }

  @Transactional
  public Migration revert(UUID id, String reason, String actor) {
    locked(id, Status.PAUSED, Status.COMPLETED);
    try {
      store.setStatus(id, Status.REVERTING, null, null);
    } catch (DuplicateKeyException e) {
      throw problem(HttpStatus.CONFLICT, "Another migration is active");
    }
    record(actor, "MIGRATION_REVERTED", id, reason, actor);
    return get(id);
  }

  /** Answers a row under review. A null {@code dueAt} leaves the payment alone for good. */
  public MigrationRow decide(UUID id, UUID paymentId, Instant dueAt, String reason, String actor) {
    boolean decided =
        Boolean.TRUE.equals(tx.execute(s -> tryDecide(id, paymentId, dueAt, reason, actor)));
    if (!decided) {
      // Thrown outside, because the row's new state must be kept.
      throw problem(
          HttpStatus.CONFLICT, "The payment ran, was cancelled or was edited since the scan");
    }
    return row(id, paymentId);
  }

  private boolean tryDecide(UUID id, UUID paymentId, Instant dueAt, String reason, String actor) {
    Migration m = store.lockShared(id).orElseThrow(() -> notFound("migration", id));
    requireStatus(m, Status.READY, Status.RUNNING, Status.PAUSED);
    MigrationRow row =
        store.lockRow(id, paymentId).orElseThrow(() -> notFound("row for payment", paymentId));
    if (row.state() != RowState.NEEDS_REVIEW) {
      throw problem(HttpStatus.CONFLICT, "The row is " + row.state() + ", not NEEDS_REVIEW");
    }
    long version =
        jdbc.sql("SELECT row_version FROM payment WHERE id = :id")
            .param("id", paymentId)
            .query(Long.class)
            .single();
    if (version != row.expectedRowVersion()) {
      store.overtaken(id, paymentId);
      return false;
    }
    Instant now = clock.instant();
    // PostgreSQL keeps microseconds, and verification compares for equality.
    Instant due = dueAt == null ? null : dueAt.truncatedTo(ChronoUnit.MICROS);
    if (due != null && !due.isAfter(now)) {
      throw problem(HttpStatus.UNPROCESSABLE_CONTENT, "dueAt must be in the future");
    }
    jdbc.sql(
            """
            UPDATE migration_row SET state = :state, proposed_due_at = :due, decided_by = :actor,
                decided_at = :now
            WHERE migration_id = :migration AND payment_id = :payment
            """)
        .param("state", due == null ? RowState.REJECTED.name() : RowState.PLANNED.name())
        .param("due", utc(due))
        .param("actor", actor)
        .param("now", utc(now))
        .param("migration", id)
        .param("payment", paymentId)
        .update();
    audit.append(
        new AuditLog.Entry(
            actor,
            due == null ? "ROW_REJECTED" : "ROW_APPROVED",
            id,
            paymentId,
            Map.of("dueAt", row.oldDueAt().toString()),
            due == null ? null : Map.of("dueAt", due.toString()),
            reason,
            due == null ? null : actor));
    return true;
  }

  /** Lets a failed verification stand, so that the migration can complete without this row. */
  @Transactional
  public MigrationRow acceptFailure(UUID id, UUID paymentId, String reason, String actor) {
    Migration m = store.lockShared(id).orElseThrow(() -> notFound("migration", id));
    requireStatus(m, Status.PAUSED);
    MigrationRow row =
        store.lockRow(id, paymentId).orElseThrow(() -> notFound("row for payment", paymentId));
    if (row.state() != RowState.MOVED
        || row.lastError() == null
        || row.failureAcceptedBy() != null) {
      throw problem(HttpStatus.CONFLICT, "The row has no failed verification to accept");
    }
    jdbc.sql(
            """
            UPDATE migration_row SET failure_accepted_by = :actor
            WHERE migration_id = :migration AND payment_id = :payment
            """)
        .param("actor", actor)
        .param("migration", id)
        .param("payment", paymentId)
        .update();
    audit.append(
        new AuditLog.Entry(
            actor,
            "ROW_FAILURE_ACCEPTED",
            id,
            paymentId,
            Map.of("lastError", row.lastError()),
            null,
            reason,
            actor));
    return row(id, paymentId);
  }

  /**
   * Refused while another migration is active. That one may already have decided this payment, and
   * would then complete without noticing that the old, wrong time is back.
   */
  @Transactional
  public MigrationRow revertRow(UUID id, UUID paymentId, String reason, String actor) {
    row(id, paymentId);
    jdbc.sql("SELECT pg_advisory_xact_lock_shared(:key)")
        .param("key", UNDO_LOCK_KEY)
        .query(rs -> {});
    boolean anotherIsActive =
        jdbc.sql(
                """
                SELECT EXISTS (SELECT 1 FROM migration WHERE id <> :id
                    AND status NOT IN ('COMPLETED', 'CANCELLED', 'REVERTED'))
                """)
            .param("id", id)
            .query(Boolean.class)
            .single();
    if (anotherIsActive) {
      throw problem(
          HttpStatus.CONFLICT, "Another migration is active. Finish or drop it, then undo this");
    }
    return switch (reverter.undoOne(id, paymentId, actor, reason)) {
      case MoveOutcome.CLAIMED -> row(id, paymentId);
      case MoveOutcome.BUSY ->
          throw problem(HttpStatus.CONFLICT, "The payment is being run right now. Try again");
      case MoveOutcome.CHANGED ->
          throw problem(
              HttpStatus.CONFLICT, "The row was never moved, or its payment changed since");
    };
  }

  public List<Policy> policies() {
    return jdbc.sql("SELECT payment_type, policy FROM late_policy ORDER BY payment_type")
        .query(Policy.class)
        .list();
  }

  @Transactional
  public Policy setPolicy(String paymentType, LateAction policy, String actor) {
    String old =
        jdbc.sql("SELECT policy FROM late_policy WHERE payment_type = :type FOR UPDATE")
            .param("type", paymentType)
            .query(String.class)
            .optional()
            .orElseThrow(() -> notFound("payment type", paymentType));
    jdbc.sql("UPDATE late_policy SET policy = :policy WHERE payment_type = :type")
        .param("policy", policy.name())
        .param("type", paymentType)
        .update();
    audit.append(
        new AuditLog.Entry(
            actor,
            "LATE_POLICY_CHANGED",
            null,
            null,
            Map.of("paymentType", paymentType, "policy", old),
            Map.of("paymentType", paymentType, "policy", policy.name()),
            "Late policy for " + paymentType,
            null));
    return new Policy(paymentType, policy);
  }

  public Migration get(UUID id) {
    return store.find(id).orElseThrow(() -> notFound("migration", id));
  }

  public MigrationRow row(UUID id, UUID paymentId) {
    return store.row(id, paymentId).orElseThrow(() -> notFound("row for payment", paymentId));
  }

  private Migration locked(UUID id, Status... allowed) {
    Migration m = store.lock(id).orElseThrow(() -> notFound("migration", id));
    requireStatus(m, allowed);
    return m;
  }

  private static void requireStatus(Migration m, Status... allowed) {
    if (!Arrays.asList(allowed).contains(m.status())) {
      throw problem(
          HttpStatus.CONFLICT,
          "The migration is " + m.status() + "; this needs " + Arrays.toString(allowed));
    }
  }

  private void record(String actor, String action, UUID id, String reason, String approvedBy) {
    audit.append(new AuditLog.Entry(actor, action, id, null, null, null, reason, approvedBy));
  }

  private static ApiException problem(HttpStatus status, String detail) {
    return new ApiException(status, detail);
  }

  private static ApiException notFound(String what, Object id) {
    return problem(HttpStatus.NOT_FOUND, "No " + what + " " + id);
  }
}
