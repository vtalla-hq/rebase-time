package io.github.vtallahq.rebase.migrator.migration;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Carries the active migration forward from whatever the database says. Keeps nothing that matters
 * in memory, so starting after a crash is the same as starting.
 */
@Component
public class MigrationEngine {
  /** How often to look for late bookings while the migration only waits for answers. */
  private static final Duration LATE_LOOK = Duration.ofMinutes(1);

  private enum Step {
    GO_ON,
    WAIT,
    DONE
  }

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
  private volatile Instant nextLateLook = Instant.MIN;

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
    moveWhatIsPlanned(id);
    while (finish(id)) {
      scanner.prepare(store.find(id).orElseThrow());
      moveWhatIsPlanned(id);
    }
  }

  private void moveWhatIsPlanned(UUID id) {
    boolean more = true;
    while (more) {
      List<UUID> leased = mover.lease(id);
      if (!leased.isEmpty() && mover.move(id, leased) == 0) {
        pause(); // the worker holds all of them
      }
      boolean verified = verifier.verify(id);
      more = !leased.isEmpty() || verified;
    }
  }

  /**
   * Ends the run if everything is settled. Below 100% that means waiting for an operator to widen
   * it. At 100% it first looks for payments the scan did not see, and stays open while any row
   * waits for an answer. Returns true if it found late payments, so there is more to do now.
   */
  private boolean finish(UUID id) {
    Step step =
        tx.execute(
            s -> {
              Migration m = store.lock(id).orElseThrow();
              if (m.status() != Migration.Status.RUNNING || workLeft(m)) {
                return Step.WAIT;
              }
              markOvertakenReviews(id);
              if (m.rolloutPercent() < 100) {
                mover.pause(m, "Rollout to " + m.rolloutPercent() + "% is done");
              } else {
                if (!reviewsLeft(id) || !clock.instant().isBefore(nextLateLook)) {
                  if (scanner.addLatePayments(m) || workLeft(m)) {
                    return Step.GO_ON;
                  }
                  nextLateLook = clock.instant().plus(LATE_LOOK);
                }
                if (reviewsLeft(id)) {
                  return Step.WAIT;
                }
                store.setStatus(id, Migration.Status.COMPLETED, null, clock.instant());
              }
              crash.reached(CrashPoint.FINISH_WRITTEN);
              return Step.DONE;
            });
    if (step == Step.DONE) {
      crash.reached(CrashPoint.FINISH_COMMITTED);
    }
    return step == Step.GO_ON;
  }

  private boolean reviewsLeft(UUID id) {
    return jdbc.sql(
            """
            SELECT EXISTS (SELECT 1 FROM migration_row
                WHERE migration_id = :id AND state = 'NEEDS_REVIEW')
            """)
        .param("id", id)
        .query(Boolean.class)
        .single();
  }

  /** Another process may still hold leases, or an operator may just have approved a row. */
  private boolean workLeft(Migration m) {
    return jdbc.sql(
            """
            SELECT EXISTS (SELECT 1 FROM migration_row WHERE migration_id = :id
                AND (state IN ('PLANNED', 'CLAIMED') AND bucket < :percent
                     OR state = 'MOVED' AND failure_accepted_by IS NULL))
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
