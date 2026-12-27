package io.github.vtallahq.rebase.migrator.migration;

import static io.github.vtallahq.rebase.migrator.migration.Rig.BEFORE_THE_CHANGE;
import static io.github.vtallahq.rebase.migrator.migration.Rig.NEW_NINE;
import static io.github.vtallahq.rebase.migrator.migration.Rig.NOW;
import static io.github.vtallahq.rebase.migrator.migration.Rig.OLD_NINE;
import static io.github.vtallahq.rebase.migrator.migration.Rig.OPERATOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import io.github.vtallahq.rebase.migrator.migration.Migration.Status;
import io.github.vtallahq.rebase.scheduler.support.RebaseContainers;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Kills the migrator at every {@link CrashPoint}, starts a new one, and compares the outcome. */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CrashTest {
  private HikariDataSource db;
  private MutableClock clock;
  private Rig rig;

  @BeforeEach
  void newDatabase() {
    db = RebaseContainers.newMigratedDatabase();
    clock = new MutableClock(NOW);
    rig = new Rig(db, clock);
  }

  @AfterEach
  void close() {
    rig.close();
    db.close();
  }

  @ParameterizedTest
  @EnumSource(
      value = CrashPoint.class,
      names = "VERIFY_FAILURE_WRITTEN",
      mode = EnumSource.Mode.EXCLUDE)
  void aKilledMigrationEndsLikeOneThatWasNot(CrashPoint point) {
    Map<UUID, String> before = new HashMap<>();
    for (int i = 0; i < 9; i++) {
      UUID id =
          i % 3 == 0
              ? rig.weekly("BILL", "America/Vancouver", null)
              : rig.utcZone("BILL", OLD_NINE, BEFORE_THE_CHANGE);
      before.put(id, rig.payment(id));
    }
    rig.killAt(point);
    int kills = 0;

    UUID id = rig.service.create("m", "2025c", "2026f", 4, OPERATOR).id();
    kills += runUntilDone();
    assertThat(rig.status(id)).isEqualTo(Status.READY);
    rig.service.start(id, 100, OPERATOR);
    kills += runUntilDone();

    assertThat(rig.status(id)).isEqualTo(Status.COMPLETED);
    assertThat(rig.store.counts(List.of(id)).get(id)).isEqualTo(Map.of(RowState.VERIFIED, 9));
    before.keySet().forEach(p -> assertThat(rig.dueAt(p)).isEqualTo(NEW_NINE));

    rig.service.revert(id, "undo", OPERATOR);
    kills += runUntilDone();

    assertThat(rig.status(id)).isEqualTo(Status.REVERTED);
    before.forEach((p, values) -> assertThat(rig.payment(p)).isEqualTo(values));
    assertThat(kills).as("the engine must really have reached " + point).isEqualTo(1);
  }

  /** Runs the engine; if it is killed, checks what it left and carries on in a new process. */
  private int runUntilDone() {
    try {
      rig.engine.runOnce();
      return 0;
    } catch (Rig.Killed killed) {
      Invariants.check(rig, "after dying at " + killed.getMessage());
      rig.close();
      rig = new Rig(db, clock);
      rig.engine.runOnce(); // may have to wait for the dead process's leases
      clock.advance(Duration.ofSeconds(31));
      rig.engine.runOnce();
      Invariants.check(rig, "after recovering from " + killed.getMessage());
      return 1;
    }
  }

  @Test
  void aCrashWhileReportingAFailedVerificationCannotLoseThePause() {
    UUID payment = rig.utcZone();
    UUID id = rig.scanned();
    rig.service.start(id, 100, OPERATOR);
    rig.hook =
        point -> {
          if (point == CrashPoint.MOVE_COMMITTED) {
            rig.tamper("UPDATE payment SET due_at = '2027-01-04T18:00Z' WHERE id = ?", payment);
          }
          if (point == CrashPoint.VERIFY_FAILURE_WRITTEN) {
            throw new Rig.Killed(point);
          }
        };
    assertThatThrownBy(rig.engine::runOnce).isInstanceOf(Rig.Killed.class);
    assertThat(rig.status(id)).isEqualTo(Status.RUNNING);
    assertThat(rig.service.row(id, payment).lastError()).isNull();

    rig.close();
    rig = new Rig(db, clock);
    rig.engine.runOnce();

    assertThat(rig.status(id)).isEqualTo(Status.PAUSED);
    assertThat(rig.service.row(id, payment).lastError()).isNotNull();
  }

  @Test
  void aCrashWhileAddingLateBookingsCannotCompleteWithoutThem() {
    UUID id = rig.scanned();
    UUID late = rig.utcZone();
    rig.service.start(id, 100, OPERATOR);
    rig.killAt(CrashPoint.SCAN_PAGE_WRITTEN);
    assertThatThrownBy(rig.engine::runOnce).isInstanceOf(Rig.Killed.class);
    assertThat(rig.status(id)).isEqualTo(Status.RUNNING);
    assertThat(rig.store.row(id, late)).isEmpty();

    rig.close();
    rig = new Rig(db, clock);
    rig.engine.runOnce();

    assertThat(rig.status(id)).isEqualTo(Status.COMPLETED);
    assertThat(rig.dueAt(late)).isEqualTo(NEW_NINE);
  }

  /** The reason a lease must not block the worker: a dead migrator may never come back. */
  @Test
  void aDeadMigratorsLeaseDoesNotStopThePayment() {
    UUID payment = rig.utcZone();
    UUID id = rig.scanned();
    rig.service.start(id, 100, OPERATOR);
    rig.killAt(CrashPoint.LEASE_COMMITTED);
    assertThatThrownBy(rig.engine::runOnce).isInstanceOf(Rig.Killed.class);
    assertThat(rig.state(id, payment)).isEqualTo(RowState.CLAIMED);

    clock.now = OLD_NINE;
    rig.runWorker();
    assertThat(rig.count("SELECT count(*) FROM payment_run")).isEqualTo(1);

    rig.close();
    rig = new Rig(db, clock);
    rig.engine.runOnce();
    assertThat(rig.state(id, payment)).isEqualTo(RowState.OVERTAKEN);
    assertThat(rig.status(id)).isEqualTo(Status.COMPLETED);
  }
}
