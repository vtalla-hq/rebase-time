package io.github.vtallahq.rebase.migrator.migration;

import static io.github.vtallahq.rebase.migrator.migration.Rig.BEFORE_THE_CHANGE;
import static io.github.vtallahq.rebase.migrator.migration.Rig.OLD_NINE;
import static io.github.vtallahq.rebase.migrator.migration.Rig.OPERATOR;
import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import io.github.vtallahq.rebase.migrator.migration.Migration.Status;
import io.github.vtallahq.rebase.scheduler.api.ApiException;
import io.github.vtallahq.rebase.scheduler.support.RebaseContainers;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.ShrinkingMode;
import net.jqwik.api.constraints.Size;

/**
 * Any order of operator calls, kills, worker runs and passing time. The triggers in the schema are
 * the state machine, so an illegal step would surface here as an unexpected exception.
 */
class RandomOperationsTest {
  enum Step {
    ENGINE,
    KILL,
    WORKER,
    TIME_PASSES,
    TRIAL,
    HALF,
    EVERYTHING,
    PAUSE,
    UNDO,
    UNDO_ONE_ROW,
    APPROVE,
    REJECT,
    CANCEL_A_PAYMENT,
    CANCEL_MIGRATION,
    NEW_MIGRATION
  }

  private static final String[] TYPES = {"BILL", "TRANSFER", "PAYROLL"};

  @Property(tries = 40, shrinking = ShrinkingMode.OFF) // every try needs its own database
  void noOrderOfEventsBreaksThePromises(
      @ForAll @Size(min = 8, max = 40) List<Step> steps, @ForAll long seed) {
    Random random = new Random(seed);
    MutableClock clock = new MutableClock(OLD_NINE.minus(Duration.ofHours(4)));
    try (HikariDataSource db = RebaseContainers.newMigratedDatabase()) {
      Rig rig = new Rig(db, clock);
      List<UUID> payments = seed(rig, random);
      rig.scanned();
      List<Step> done = new ArrayList<>();
      for (Step step : steps) {
        done.add(step);
        clock.advance(Duration.ofMillis(1)); // no two migrations are created at the same instant
        rig = perform(step, rig, db, clock, payments, random);
        Invariants.check(rig, "seed " + seed + " after " + done);
      }

      // Whatever happened, the system must still be able to finish and pay everyone once.
      clock.advance(Duration.ofMinutes(1)); // dead leases
      rig.engine.runOnce();
      Migration last = rig.store.list(1).getFirst();
      if (last.status() == Status.READY || last.status() == Status.PAUSED) {
        assertThat(rig.start(last.id(), 100).status()).isEqualTo(Status.COMPLETED);
      }
      clock.advance(Duration.ofDays(1));
      rig.runWorker();
      Invariants.check(rig, "at the end, seed " + seed + " after " + done);
      assertThat(
              rig.count(
                  """
                  SELECT count(*) FROM payment p
                  WHERE p.storage_case <> 'RECURRING' AND (p.status = 'COMPLETED')
                      <> EXISTS (SELECT 1 FROM payment_run r WHERE r.payment_id = p.id)
                  """))
          .isZero();
      assertThat(
              rig.count(
                  "SELECT count(*) FROM payment WHERE status = 'SCHEDULED' AND due_at <= ?",
                  clock.instant().atOffset(java.time.ZoneOffset.UTC)))
          .as("nobody is left unpaid")
          .isZero();
      rig.close();
    }
  }

  private static List<UUID> seed(Rig rig, Random random) {
    List<UUID> payments = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      String type = TYPES[random.nextInt(TYPES.length)];
      Instant due = OLD_NINE.plusSeconds(1200L * random.nextInt(6));
      payments.add(
          switch (random.nextInt(4)) {
            case 0 -> rig.weekly(type, "America/Vancouver", null);
            case 1 -> rig.utcZone(type, due, Instant.parse("2026-12-01T00:00:00Z")); // unclear
            default -> rig.utcZone(type, due, BEFORE_THE_CHANGE);
          });
    }
    return payments;
  }

  private static Rig perform(
      Step step, Rig rig, HikariDataSource db, MutableClock clock, List<UUID> payments, Random r) {
    UUID id = rig.store.list(1).getFirst().id();
    UUID payment = payments.get(r.nextInt(payments.size()));
    try {
      switch (step) {
        case ENGINE -> rig.engine.runOnce();
        case KILL -> {
          CrashPoint[] points = CrashPoint.values();
          rig.killAt(points[r.nextInt(points.length)]);
          rig.engine.runOnce();
          rig.hook = point -> {};
        }
        case WORKER -> rig.runWorker();
        case TIME_PASSES -> clock.advance(Duration.ofMinutes(r.nextInt(60)));
        case TRIAL -> rig.service.start(id, 1, OPERATOR);
        case HALF -> rig.service.start(id, 50, OPERATOR);
        case EVERYTHING -> rig.service.start(id, 100, OPERATOR);
        case PAUSE -> rig.service.pause(id, "random", OPERATOR);
        case UNDO -> rig.service.revert(id, "random", OPERATOR);
        case UNDO_ONE_ROW -> rig.service.revertRow(id, payment, "random", OPERATOR);
        case APPROVE ->
            rig.service.decide(
                id, payment, OLD_NINE.minusSeconds(60L * r.nextInt(90)), "random", OPERATOR);
        case REJECT -> rig.service.decide(id, payment, null, "random", OPERATOR);
        case CANCEL_A_PAYMENT ->
            rig.jdbc
                .sql(
                    "UPDATE payment SET status = 'CANCELLED', held_reason = NULL"
                        + " WHERE id = ? AND status IN ('SCHEDULED', 'HELD')")
                .param(payment)
                .update();
        case CANCEL_MIGRATION -> rig.service.cancel(id, "random", OPERATOR);
        case NEW_MIGRATION -> rig.scanned();
      }
    } catch (ApiException refused) {
      // A wrong moment for this call. Refusing is the right answer.
    } catch (Rig.Killed killed) {
      rig.close();
      return new Rig(db, clock);
    }
    return rig;
  }
}
