package io.github.vtallahq.rebase.migrator.migration;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import io.github.vtallahq.rebase.scheduler.audit.AuditLog;
import io.github.vtallahq.rebase.scheduler.claim.MoveCandidate;
import io.github.vtallahq.rebase.scheduler.claim.MoveOutcome;
import io.github.vtallahq.rebase.scheduler.claim.PaymentClaim;
import io.github.vtallahq.rebase.scheduler.outbox.OutboxWriter;
import io.github.vtallahq.rebase.scheduler.payment.Payment;
import io.github.vtallahq.rebase.scheduler.payment.PaymentRepository;
import io.github.vtallahq.rebase.scheduler.payment.PaymentStatus;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.zone.ZoneRules;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Leases planned rows (tx 1) and moves their payments (tx 2). */
@Component
class RowMover {
  static final String ACTOR = "system:migrator";

  /** An absurd legacy interval can reach years that PostgreSQL cannot store. */
  private static final Instant END_OF_TIME = Instant.parse("9999-12-31T00:00:00Z");

  private static final Logger log = LoggerFactory.getLogger(RowMover.class);

  private final MigrationStore store;
  private final PaymentClaim claim;
  private final PaymentRepository payments;
  private final AuditLog audit;
  private final OutboxWriter outbox;
  private final JdbcClient jdbc;
  private final Clock clock;
  private final TransactionTemplate tx;
  private final CrashPoint.Hook crash;
  private final Duration lease;

  /** New on every start, so a restarted process never mistakes a dead one's lease for its own. */
  private final String owner =
      ProcessHandle.current().pid() + ":" + UUID.randomUUID().toString().substring(0, 8);

  RowMover(
      MigrationStore store,
      PaymentClaim claim,
      PaymentRepository payments,
      AuditLog audit,
      OutboxWriter outbox,
      JdbcClient jdbc,
      Clock clock,
      PlatformTransactionManager txManager,
      CrashPoint.Hook crash,
      @Value("${rebase.migrator.lease}") Duration lease) {
    this.store = store;
    this.claim = claim;
    this.payments = payments;
    this.audit = audit;
    this.outbox = outbox;
    this.jdbc = jdbc;
    this.clock = clock;
    this.tx = new TransactionTemplate(txManager);
    this.crash = crash;
    this.lease = lease;
  }

  /** Tx 1. Takes planned rows, and rows whose previous holder let its lease run out. */
  List<UUID> lease(UUID migrationId) {
    List<UUID> leased =
        tx.execute(
            s -> {
              Migration m = store.lockShared(migrationId).orElseThrow();
              if (m.status() != Migration.Status.RUNNING) {
                return List.<UUID>of();
              }
              Instant now = clock.instant();
              // ARRAY makes the subquery run once. As IN (SELECT ...), PostgreSQL may run it again
              // for every row of a small table, and each run takes another batch.
              List<UUID> ids =
                  jdbc.sql(
                          """
                          UPDATE migration_row SET state = 'CLAIMED', claimed_by = :owner,
                              claim_expires_at = :expires
                          WHERE migration_id = :migration AND payment_id = ANY (ARRAY(
                              SELECT payment_id FROM migration_row
                              WHERE migration_id = :migration AND bucket < :percent
                                AND (state = 'PLANNED'
                                     OR (state = 'CLAIMED' AND claim_expires_at <= :now))
                              ORDER BY payment_id LIMIT :limit FOR UPDATE SKIP LOCKED))
                          RETURNING payment_id
                          """)
                      .param("owner", owner)
                      .param("expires", utc(now.plus(lease)))
                      .param("migration", migrationId)
                      .param("percent", m.rolloutPercent())
                      .param("now", utc(now))
                      .param("limit", m.batchSize())
                      .query(UUID.class)
                      .list();
              if (!ids.isEmpty()) {
                crash.reached(CrashPoint.LEASE_WRITTEN);
              }
              return ids;
            });
    if (!leased.isEmpty()) {
      crash.reached(CrashPoint.LEASE_COMMITTED);
    }
    return leased;
  }

  /** Tx 2 for a leased batch. Returns how many rows are settled, that is, no longer planned. */
  int move(UUID migrationId, List<UUID> leased) {
    try {
      int settled = moveTogether(migrationId, leased);
      crash.reached(CrashPoint.MOVE_COMMITTED);
      return settled;
    } catch (TransientDataAccessException e) {
      release(migrationId, leased, null); // nothing wrong with the rows, so they are tried again
      throw e;
    } catch (RuntimeException e) {
      return moveOneByOne(migrationId, leased);
    }
  }

  /** Finds the row that spoiled its batch, so that the others still move, then pauses. */
  private int moveOneByOne(UUID migrationId, List<UUID> leased) {
    int settled = 0;
    String error = null;
    for (UUID id : leased) {
      try {
        settled += moveTogether(migrationId, List.of(id));
      } catch (TransientDataAccessException e) {
        release(migrationId, List.of(id), null);
      } catch (RuntimeException e) {
        log.error("Payment {} cannot be moved", id, e);
        error = "Payment " + id + " could not be moved: " + e.getMessage();
        release(migrationId, List.of(id), error);
      }
    }
    if (error != null) {
      String reason = error;
      tx.executeWithoutResult(s -> pause(store.lock(migrationId).orElseThrow(), reason));
    }
    return settled;
  }

  private int moveTogether(UUID migrationId, List<UUID> leased) {
    return tx.execute(
        s -> {
          Migration m = store.lockShared(migrationId).orElseThrow();
          // Pausing also releases the leases, so a paused migration has no rows here.
          List<MigrationRow> rows = store.lockLeased(migrationId, leased, owner);
          if (rows.isEmpty()) {
            return 0;
          }
          Map<UUID, MoveOutcome> outcomes =
              claim.claimForMove(
                  rows.stream()
                      .map(r -> new MoveCandidate(r.paymentId(), r.expectedRowVersion()))
                      .toList());
          Map<UUID, Payment> current =
              payments
                  .findAll(
                      rows.stream()
                          .map(MigrationRow::paymentId)
                          .filter(id -> outcomes.get(id) == MoveOutcome.CLAIMED)
                          .toList())
                  .stream()
                  .collect(Collectors.toMap(Payment::id, Function.identity()));
          // Read after the claim, which may have waited for the worker.
          Instant now = clock.instant();
          int settled = 0;
          for (MigrationRow row : rows) {
            if (outcomes.get(row.paymentId()) == MoveOutcome.BUSY) {
              release(migrationId, List.of(row.paymentId()), null);
              continue;
            }
            Payment p = current.get(row.paymentId());
            if (p == null || !moveOne(m, row, p, now)) {
              store.overtaken(migrationId, row.paymentId());
            }
            settled++;
          }
          crash.reached(CrashPoint.MOVE_WRITTEN);
          return settled;
        });
  }

  /** False if the payment changed after all: the coarse claim does not stop API cancellations. */
  private boolean moveOne(Migration m, MigrationRow row, Payment p, Instant now) {
    int updated =
        jdbc.sql(
                """
                UPDATE payment SET due_at = :due, tzdb_version = :tzdb
                WHERE id = :id AND row_version = :version
                """)
            .param("due", utc(row.proposedDueAt()))
            .param("tzdb", m.toTzdb())
            .param("id", p.id())
            .param("version", row.expectedRowVersion())
            .update();
    if (updated == 0) {
      return false;
    }
    crash.reached(CrashPoint.PAYMENT_UPDATED);
    LateAction late =
        row.proposedDueAt().isAfter(now)
            ? null
            : apply(store.latePolicy(p.paymentType()), m, row, p);

    Payment after = payments.find(p.id()).orElseThrow();
    jdbc.sql(
            """
            UPDATE migration_row SET state = 'MOVED', moved_at = :now, moved_row_version = :version,
                late_action = :late, claimed_by = NULL, claim_expires_at = NULL, last_error = NULL
            WHERE migration_id = :migration AND payment_id = :payment
            """)
        .param("now", utc(now))
        .param("version", after.rowVersion())
        .param("late", late == null ? null : late.name())
        .param("migration", m.id())
        .param("payment", p.id())
        .update();
    audit.append(
        new AuditLog.Entry(
            ACTOR,
            "ROW_MOVED",
            m.id(),
            p.id(),
            snapshot(p),
            snapshot(after),
            late == null ? row.reason() : row.reason() + " Its time had passed: " + late + ".",
            row.decidedBy() == null ? m.approvedBy() : row.decidedBy()));
    outbox.append(
        "PaymentMoved",
        p.id(),
        Map.of(
            "migrationId", m.id(),
            "runKey", p.runKey(),
            "oldDueAt", p.dueAt().toString(),
            "newDueAt", row.proposedDueAt().toString(),
            "reasonCode", row.reasonCode()));
    return true;
  }

  /** Returns what was really done, which is ASK when a skip turns out to be impossible. */
  private LateAction apply(LateAction policy, Migration m, MigrationRow row, Payment p) {
    if (policy == LateAction.RUN_NOW) {
      return policy; // due_at is right, and the worker takes it from here
    }
    String passed = "the corrected time " + row.proposedDueAt() + " had already passed";
    if (policy == LateAction.SKIP_NOTIFY && skip(m, p)) {
      outbox.append(
          "PaymentSkipped", p.id(), Map.of("runKey", p.runKey(), "reason", "LATE_SKIP: " + passed));
      return policy;
    }
    String reason = "LATE_ASK: " + passed;
    payments.hold(p.id(), reason);
    outbox.append("PaymentHeld", p.id(), Map.of("runKey", p.runKey(), "reason", reason));
    return LateAction.ASK;
  }

  /** False if the next occurrence cannot be computed, so that a person has to look. */
  private boolean skip(Migration m, Payment p) {
    Optional<Instant> next = Optional.empty();
    if (p.recurrence() != null) {
      ZoneRules rules = TzReleases.get(m.toTzdb()).rules(p.zoneId()).orElse(null);
      if (rules == null) {
        return false;
      }
      int occurrence = p.occurrenceNo() + 1;
      LocalTime time = p.recurrence().localTime();
      try {
        p.recurrence().dueAt(occurrence); // what finishOccurrence is about to do
        next = p.recurrence().dateOf(occurrence).map(d -> toInstant(d.atTime(time), rules));
      } catch (DateTimeException | ArithmeticException e) {
        return false;
      }
      if (next.isPresent() && next.get().isAfter(END_OF_TIME)) {
        return false;
      }
    }
    payments.finishOccurrence(p, PaymentStatus.SKIPPED);
    if (next.isPresent()) {
      // finishOccurrence used this JVM's rules, which may be older than the ones being repaired to.
      jdbc.sql("UPDATE payment SET due_at = :due, tzdb_version = :tzdb WHERE id = :id")
          .param("due", utc(next.get()))
          .param("tzdb", m.toTzdb())
          .param("id", p.id())
          .update();
    }
    return true;
  }

  /** As java.time does it: a skipped time moves later, a repeated one takes the earlier offset. */
  private static Instant toInstant(LocalDateTime local, ZoneRules rules) {
    var transition = rules.getTransition(local);
    ZoneOffset offset = transition == null ? rules.getOffset(local) : transition.getOffsetBefore();
    return local.toInstant(offset);
  }

  /** Gives rows back, unless another process took them over in the meantime. */
  private void release(UUID migrationId, List<UUID> ids, String error) {
    jdbc.sql(
            """
            UPDATE migration_row SET state = 'PLANNED', claimed_by = NULL, claim_expires_at = NULL,
                last_error = :error
            WHERE migration_id = :migration AND payment_id IN (:ids) AND state = 'CLAIMED'
              AND claimed_by = :owner
            """)
        .param("error", error)
        .param("migration", migrationId)
        .param("ids", ids)
        .param("owner", owner)
        .update();
  }

  /** The caller holds the migration row exclusively. */
  void pause(Migration m, String reason) {
    if (m.status() != Migration.Status.RUNNING) {
      return;
    }
    store.setStatus(m.id(), Migration.Status.PAUSED, reason, null);
    store.releaseLeases(m.id());
    audit.append(
        new AuditLog.Entry(ACTOR, "MIGRATION_PAUSED", m.id(), null, null, null, reason, null));
  }

  /** Everything about a payment that a move can change. Undo reads two of these back. */
  static Map<String, Object> snapshot(Payment p) {
    Map<String, Object> values = new LinkedHashMap<>();
    values.put("dueAt", p.dueAt().toString());
    values.put("status", p.status().name());
    values.put("occurrenceNo", p.occurrenceNo());
    values.put("tzdbVersion", p.tzdbVersion());
    values.put("writtenAt", p.writtenAt().toString());
    values.put("writerAppVersion", p.writerAppVersion());
    values.put("rowVersion", p.rowVersion());
    return values;
  }
}
