package io.github.vtallahq.rebase.migrator.migration;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Carries the active migration forward from whatever the database says. Keeps no state of its own,
 * so starting after a crash is the same as starting.
 */
@Component
public class MigrationEngine {
  private final MigrationStore store;
  private final MigrationScanner scanner;
  private final RowMover mover;
  private final RowVerifier verifier;
  private final RowReverter reverter;
  private final JdbcClient jdbc;
  private final Clock clock;
  private final TransactionTemplate tx;
  private final CrashPoint.Hook crash;
  private final Duration busyPause;

  MigrationEngine(
      MigrationStore store,
      MigrationScanner scanner,
      RowMover mover,
      RowVerifier verifier,
      RowReverter reverter,
      JdbcClient jdbc,
      Clock clock,
      PlatformTransactionManager txManager,
      CrashPoint.Hook crash,
      @Value("${rebase.migrator.busy-pause}") Duration busyPause) {
    this.store = store;
    this.scanner = scanner;
    this.mover = mover;
    this.verifier = verifier;
    this.reverter = reverter;
    this.jdbc = jdbc;
    this.clock = clock;
    this.tx = new TransactionTemplate(txManager);
    this.crash = crash;
    this.busyPause = busyPause;
  }

  /** Works until the active migration needs an operator, another process, or nothing. */
  public void runOnce() {
    store
        .active()
        .ifPresent(
            m -> {
              switch (m.status()) {
                case SCANNING -> scanner.scan(m);
                case RUNNING -> moveRows(m.id());
                default -> undoRows(m.id());
              }
            });
  }

  private void moveRows(UUID id) {
    boolean more = true;
    while (more) {
      List<UUID> leased = mover.lease(id);
      if (!leased.isEmpty() && mover.move(id, leased) == 0) {
        pause(); // the worker holds all of them
      }
      boolean verified = verifier.verify(id);
      more = !leased.isEmpty() || verified;
    }
    finish(id);
  }

  /** Below 100 % the migration waits for an operator to widen it. */
  private void finish(UUID id) {
    boolean finished =
        tx.execute(
            s -> {
              Migration m = store.lock(id).orElseThrow();
              if (m.status() != Migration.Status.RUNNING || workLeft(m)) {
                return false;
              }
              markOvertakenReviews(id);
              if (m.rolloutPercent() == 100) {
                store.setStatus(id, Migration.Status.COMPLETED, null, clock.instant());
              } else {
                mover.pause(m, "Rollout to " + m.rolloutPercent() + "% is done");
              }
              crash.reached(CrashPoint.FINISH_WRITTEN);
              return true;
            });
    if (finished) {
      crash.reached(CrashPoint.FINISH_COMMITTED);
    }
  }

  /** Another process may still hold leases, or an operator may just have approved a row. */
  private boolean workLeft(Migration m) {
    return jdbc.sql(
            """
            SELECT EXISTS (SELECT 1 FROM migration_row WHERE migration_id = :id
                AND (state IN ('PLANNED', 'CLAIMED') AND bucket < :percent
                     OR state = 'MOVED' AND last_error IS NULL))
            """)
        .param("id", m.id())
        .param("percent", m.rolloutPercent())
        .query(Boolean.class)
        .single();
  }

  /** Payments that ran or were cancelled while they waited for an answer need none any more. */
  private void markOvertakenReviews(UUID id) {
    jdbc.sql(
            """
            UPDATE migration_row r SET state = 'OVERTAKEN' FROM payment p
            WHERE r.migration_id = :id AND r.state = 'NEEDS_REVIEW' AND p.id = r.payment_id
              AND p.row_version <> r.expected_row_version
            """)
        .param("id", id)
        .update();
  }

  private void undoRows(UUID id) {
    RowReverter.Progress progress;
    do {
      progress = reverter.undoBatch(id);
      if (progress == RowReverter.Progress.ALL_BUSY) {
        pause();
      }
    } while (progress != RowReverter.Progress.NOTHING_LEFT);
    tx.executeWithoutResult(
        s -> {
          if (store.lock(id).orElseThrow().status() == Migration.Status.REVERTING) {
            store.setStatus(id, Migration.Status.REVERTED, null, clock.instant());
            crash.reached(CrashPoint.UNDO_END_WRITTEN);
          }
        });
    crash.reached(CrashPoint.UNDO_END_COMMITTED);
  }

  private void pause() {
    try {
      Thread.sleep(busyPause);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while waiting for the worker", e);
    }
  }
}
