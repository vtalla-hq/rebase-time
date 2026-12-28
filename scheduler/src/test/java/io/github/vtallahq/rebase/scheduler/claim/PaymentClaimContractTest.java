package io.github.vtallahq.rebase.scheduler.claim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.zaxxer.hikari.HikariDataSource;
import io.github.vtallahq.rebase.scheduler.support.RebaseContainers;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What every {@link PaymentClaim} must guarantee, against a real PostgreSQL. Extend it and return
 * your implementation from {@link #newClaim}. See docs/OWNER_TASK.md.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public abstract class PaymentClaimContractTest {
  private static HikariDataSource db;
  protected static JdbcClient jdbc;
  private static TransactionTemplate tx;

  private final Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
  private ExecutorService threads;
  private PaymentClaim claim;

  protected abstract PaymentClaim newClaim(JdbcClient jdbc);

  /** False for a claim that stops unrelated payments too; skips the tests that forbid that. */
  protected abstract boolean locksOnlyItsOwnRows();

  @BeforeAll
  static void startDatabase() {
    db = RebaseContainers.newMigratedDatabase();
    jdbc = JdbcClient.create(db);
    tx = new TransactionTemplate(new JdbcTransactionManager(db));
  }

  @AfterAll
  static void stopDatabase() {
    db.close();
  }

  @BeforeEach
  void reset() {
    jdbc.sql("TRUNCATE payment, customer CASCADE").update();
    threads = Executors.newCachedThreadPool();
    claim = newClaim(jdbc);
  }

  @AfterEach
  void stopThreads() {
    threads.shutdownNow();
  }

  @Test
  void claimsOnlyDueScheduledPaymentsEarliestFirst() {
    UUID later = payment(now.minusSeconds(10));
    UUID earlier = payment(now.minusSeconds(20));
    payment(now.plusSeconds(60));
    UUID cancelled = payment(now.minusSeconds(30));
    jdbc.sql("UPDATE payment SET status = 'CANCELLED' WHERE id = ?").param(cancelled).update();

    assertThat(inTx(() -> claim.claimDue(now, 10))).containsExactly(earlier, later);
    assertThat(inTx(() -> claim.claimDue(now, 1))).containsExactly(earlier);
  }

  @Test
  void twoWorkersNeverHoldTheSamePayment() throws Exception {
    for (int i = 0; i < 4; i++) {
      payment(now.minusSeconds(i));
    }
    try (Held<List<UUID>> first = hold(() -> claim.claimDue(now, 2))) {
      List<UUID> second = async(() -> inTx(() -> claim.claimDue(now, 4))).get(10, TimeUnit.SECONDS);

      assertThat(first.result()).hasSize(2);
      assertThat(second).hasSize(2).doesNotContainAnyElementsOf(first.result());
    }
  }

  @Test
  void aMoveIsRefusedWhenThePaymentChangedSinceThePlan() {
    UUID same = payment(now);
    UUID edited = payment(now);
    UUID gone = UUID.randomUUID();
    jdbc.sql("UPDATE payment SET payee = 'other' WHERE id = ?").param(edited).update();

    Map<UUID, MoveOutcome> outcomes =
        inTx(() -> claim.claimForMove(List.of(plan(same), plan(edited), plan(gone))));

    assertThat(outcomes)
        .containsOnly(
            Map.entry(same, MoveOutcome.CLAIMED),
            Map.entry(edited, MoveOutcome.CHANGED),
            Map.entry(gone, MoveOutcome.CHANGED));
  }

  @Test
  void aHeldPaymentCanStillBeClaimedForUndo() {
    UUID id = payment(now);
    jdbc.sql("UPDATE payment SET status = 'HELD', held_reason = 'x' WHERE id = ?")
        .param(id)
        .update();

    assertThat(inTx(() -> claim.claimForMove(List.of(new MoveCandidate(id, 2)))))
        .containsEntry(id, MoveOutcome.CLAIMED);
  }

  @Test
  void aPaymentBeingRunCannotBeClaimedForMoving() throws Exception {
    UUID id = payment(now);
    Held<List<UUID>> worker = hold(() -> claim.claimDue(now, 10));
    assertThat(worker.result()).containsExactly(id);

    Future<Map<UUID, MoveOutcome>> move =
        async(() -> inTx(() -> claim.claimForMove(List.of(plan(id)))));

    // Either answer is fine while the worker runs: BUSY now, or no answer until it has finished.
    Map<UUID, MoveOutcome> early = resultWithin(move, 500);
    if (early != null) {
      assertThat(early).containsEntry(id, MoveOutcome.BUSY);
    }
    worker.finish(
        () -> jdbc.sql("UPDATE payment SET status = 'COMPLETED' WHERE id = ?").param(id).update());
    if (early == null) { // it waited, or a slow machine delivers BUSY late
      assertThat(move.get(10, TimeUnit.SECONDS).get(id))
          .isIn(MoveOutcome.CHANGED, MoveOutcome.BUSY);
    }
    assertThat(inTx(() -> claim.claimForMove(List.of(plan(id)))))
        .containsEntry(id, MoveOutcome.CHANGED);
  }

  @Test
  void aPaymentBeingMovedCannotBeRunAtItsOldTime() throws Exception {
    UUID id = payment(now);
    Held<Map<UUID, MoveOutcome>> mover = hold(() -> claim.claimForMove(List.of(plan(id))));
    assertThat(mover.result()).containsEntry(id, MoveOutcome.CLAIMED);

    Future<List<UUID>> worker = async(() -> inTx(() -> claim.claimDue(now, 10)));

    List<UUID> early = resultWithin(worker, 500);
    if (early != null) {
      assertThat(early).isEmpty();
    }
    mover.finish(() -> setDue(id, now.plusSeconds(3600)));
    if (early == null) {
      assertThat(worker.get(10, TimeUnit.SECONDS)).isEmpty();
    }
    assertThat(inTx(() -> claim.claimDue(now, 10))).isEmpty();
    assertThat(inTx(() -> claim.claimDue(now.plusSeconds(3600), 10))).containsExactly(id);
  }

  @Test
  void twoMoversNeverHoldTheSamePayment() throws Exception {
    UUID id = payment(now);
    Held<Map<UUID, MoveOutcome>> first = hold(() -> claim.claimForMove(List.of(plan(id))));
    assertThat(first.result()).containsEntry(id, MoveOutcome.CLAIMED);

    Future<Map<UUID, MoveOutcome>> second =
        async(() -> inTx(() -> claim.claimForMove(List.of(plan(id)))));

    Map<UUID, MoveOutcome> early = resultWithin(second, 500);
    if (early != null) {
      assertThat(early).containsEntry(id, MoveOutcome.BUSY);
    }
    first.finish(() -> setDue(id, now.plusSeconds(3600)));
    if (early == null) {
      assertThat(second.get(10, TimeUnit.SECONDS).get(id))
          .isIn(MoveOutcome.CHANGED, MoveOutcome.BUSY);
    }
    assertThat(inTx(() -> claim.claimForMove(List.of(plan(id)))))
        .containsEntry(id, MoveOutcome.CHANGED);
  }

  /** What PostgreSQL's foreign key check does to a payment while a scan writes its plan. */
  @Test
  void aReferenceFromAnotherTableDoesNotHoldAPayment() throws Exception {
    assumeTrue(locksOnlyItsOwnRows(), "the baseline's workers skip such a payment");
    UUID id = payment(now);
    try (Held<?> scan =
        hold(
            () ->
                jdbc.sql("SELECT id FROM payment WHERE id = ? FOR KEY SHARE")
                    .param(id)
                    .query(UUID.class)
                    .single())) {
      assertThat(async(() -> inTx(() -> claim.claimDue(now, 1))).get(10, TimeUnit.SECONDS))
          .containsExactly(id);
      assertThat(
              async(() -> inTx(() -> claim.claimForMove(List.of(plan(id)))))
                  .get(10, TimeUnit.SECONDS))
          .containsEntry(id, MoveOutcome.CLAIMED);
    }
  }

  @Test
  void aCrashedHolderReleasesItsClaim() throws Exception {
    UUID id = payment(now);
    hold(() -> claim.claimForMove(List.of(plan(id)))).crash();
    assertThat(inTx(() -> claim.claimDue(now, 10))).containsExactly(id);

    hold(() -> claim.claimDue(now, 10)).crash();
    assertThat(inTx(() -> claim.claimForMove(List.of(plan(id)))))
        .containsEntry(id, MoveOutcome.CLAIMED);
  }

  @Test
  void refusesToRunOutsideATransaction() {
    UUID id = payment(now);

    assertThatThrownBy(() -> claim.claimDue(now, 1)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> claim.claimForMove(List.of(plan(id))))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void anEmptyMoveGetsAnEmptyAnswer() {
    assertThat(inTx(() -> claim.claimForMove(List.of()))).isEmpty();
  }

  @Test
  void movingOnePaymentDoesNotStopAnother() throws Exception {
    assumeTrue(locksOnlyItsOwnRows(), "this claim pauses every worker by design");
    UUID moving = payment(now.minusSeconds(5));
    UUID unrelated = payment(now);

    try (Held<?> mover = hold(() -> claim.claimForMove(List.of(plan(moving))))) {
      assertThat(async(() -> inTx(() -> claim.claimDue(now, 10))).get(2, TimeUnit.SECONDS))
          .containsExactly(unrelated);
    }
  }

  @Test
  void runningOnePaymentDoesNotStopMovingAnother() throws Exception {
    assumeTrue(locksOnlyItsOwnRows(), "this claim pauses every worker by design");
    UUID running = payment(now);
    UUID other = payment(now.plusSeconds(60));

    try (Held<?> worker = hold(() -> claim.claimDue(now, 10))) {
      assertThat(
              async(() -> inTx(() -> claim.claimForMove(List.of(plan(running), plan(other)))))
                  .get(2, TimeUnit.SECONDS))
          .containsEntry(running, MoveOutcome.BUSY)
          .containsEntry(other, MoveOutcome.CLAIMED);
    }
  }

  /**
   * Workers and movers race over the same due rows, every payment repeating a day later. If a move
   * lands on a payment that has already advanced, it drags the next occurrence back to today and
   * the customer is charged twice. Neither side double-checks here, so only the claim can prevent
   * it.
   */
  @Test
  void racingWorkersAndMoversRunEveryPaymentOnce() throws Exception {
    int count = 200;
    List<MoveCandidate> plans = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      plans.add(plan(recurring(now.minusSeconds(1))));
    }
    Instant movedDue = now.minusSeconds(3600);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Integer>> moves = new ArrayList<>();
    List<Future<Integer>> runs = new ArrayList<>();
    for (int m = 0; m < 2; m++) {
      List<MoveCandidate> mine = new ArrayList<>();
      for (int i = m; i < count; i += 2) {
        mine.add(plans.get(i));
      }
      moves.add(
          async(
              () -> {
                start.await();
                return moveAll(mine, movedDue);
              }));
    }
    for (int w = 0; w < 3; w++) {
      runs.add(
          async(
              () -> {
                start.await();
                return runUntilIdle();
              }));
    }
    start.countDown();
    int moved = 0;
    for (Future<Integer> f : moves) {
      moved += f.get(45, TimeUnit.SECONDS);
    }
    for (Future<Integer> f : runs) {
      f.get(45, TimeUnit.SECONDS);
    }
    runUntilIdle();

    assertThat(scalar("SELECT count(*) FROM payment_run WHERE occurrence_no = 0")).isEqualTo(count);
    assertThat(scalar("SELECT count(*) FROM payment_run WHERE occurrence_no > 0"))
        .as("payments charged a second time")
        .isZero();
    assertThat(
            jdbc.sql("SELECT count(*) FROM payment_run WHERE due_at = ?")
                .param(utc(movedDue))
                .query(Integer.class)
                .single())
        .as("every successful move decides when that payment runs")
        .isEqualTo(moved);
  }

  private int moveAll(List<MoveCandidate> plans, Instant due) {
    int moved = 0;
    List<MoveCandidate> left = plans;
    while (!left.isEmpty()) {
      List<MoveCandidate> batch = left.subList(0, Math.min(5, left.size()));
      Map<UUID, MoveOutcome> outcomes =
          inTx(
              () -> {
                Map<UUID, MoveOutcome> o = claim.claimForMove(batch);
                pause(); // widens the window between the claim and the write
                o.forEach(
                    (id, outcome) -> {
                      if (outcome == MoveOutcome.CLAIMED) {
                        setDue(id, due);
                      }
                    });
                return o;
              });
      moved += (int) outcomes.values().stream().filter(MoveOutcome.CLAIMED::equals).count();
      left =
          new ArrayList<>(
              left.stream()
                  .filter(
                      c ->
                          outcomes.getOrDefault(c.paymentId(), MoveOutcome.BUSY)
                              == MoveOutcome.BUSY)
                  .toList());
    }
    return moved;
  }

  private int runUntilIdle() {
    int total = 0;
    int idle = 0;
    while (idle < 20) {
      int ran =
          inTx(
              () -> {
                List<UUID> ids = claim.claimDue(now, 5);
                pause();
                ids.forEach(this::runAndAdvance);
                return ids.size();
              });
      idle = ran == 0 ? idle + 1 : 0;
      total += ran;
    }
    return total;
  }

  private void runAndAdvance(UUID id) {
    jdbc.sql(
            """
            INSERT INTO payment_run (run_key, payment_id, occurrence_no, due_at, ran_at, amount_cents)
            SELECT id || ':' || occurrence_no, id, occurrence_no, due_at, now(), amount_cents
            FROM payment WHERE id = ?
            """)
        .param(id)
        .update();
    jdbc.sql("UPDATE payment SET occurrence_no = occurrence_no + 1, due_at = ? WHERE id = ?")
        .param(utc(now.plus(1, ChronoUnit.DAYS)))
        .param(id)
        .update();
  }

  private static void pause() {
    try {
      Thread.sleep(ThreadLocalRandom.current().nextInt(5));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static MoveCandidate plan(UUID id) {
    return new MoveCandidate(id, 1);
  }

  private static int scalar(String sql) {
    return jdbc.sql(sql).query(Integer.class).single();
  }

  private void setDue(UUID id, Instant due) {
    jdbc.sql("UPDATE payment SET due_at = ? WHERE id = ?").param(utc(due)).param(id).update();
  }

  private UUID payment(Instant due) {
    return insert(due, "'UTC_ZONE'", "NULL, NULL, NULL, NULL");
  }

  private UUID recurring(Instant due) {
    return insert(due, "'RECURRING'", "'DAILY', 1, CURRENT_DATE, '09:00'");
  }

  private UUID insert(Instant due, String storageCase, String recurrence) {
    UUID customer = UUID.randomUUID();
    UUID id = UUID.randomUUID();
    jdbc.sql("INSERT INTO customer VALUES (?, 'Synthetic', 'BC', now())").param(customer).update();
    jdbc.sql(
            """
            INSERT INTO payment (id, customer_id, payment_type, payee, amount_cents, storage_case, due_at,
                zone_id, recur_frequency, recur_interval, recur_start_date, recur_local_time,
                written_at, writer_app_version)
            VALUES (?, ?, 'BILL', 'Synthetic', 100, %s, ?, 'America/Vancouver', %s, now(), 'test')
            """
                .formatted(storageCase, recurrence))
        .param(id)
        .param(customer)
        .param(utc(due))
        .update();
    return id;
  }

  private static OffsetDateTime utc(Instant i) {
    return i.atOffset(ZoneOffset.UTC);
  }

  private static <T> T inTx(java.util.function.Supplier<T> body) {
    return tx.execute(s -> body.get());
  }

  private <T> Future<T> async(java.util.concurrent.Callable<T> body) {
    return threads.submit(body);
  }

  private static <T> T resultWithin(Future<T> future, long millis) throws Exception {
    try {
      return future.get(millis, TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      return null;
    }
  }

  private <T> Held<T> hold(java.util.function.Supplier<T> body) throws Exception {
    return new Held<>(body);
  }

  /** A transaction on its own thread that keeps its claim until told to commit or crash. */
  private final class Held<T> implements AutoCloseable {
    private final CountDownLatch claimed = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final Future<?> done;
    private volatile T result;
    private volatile Runnable lastWork = () -> {};
    private volatile boolean crash;

    Held(java.util.function.Supplier<T> body) throws Exception {
      done =
          threads.submit(
              () ->
                  tx.executeWithoutResult(
                      status -> {
                        try {
                          result = body.get();
                          claimed.countDown();
                          release.await();
                        } catch (InterruptedException e) {
                          status.setRollbackOnly();
                          return;
                        } finally {
                          claimed.countDown();
                        }
                        lastWork.run();
                        if (crash) {
                          status.setRollbackOnly();
                        }
                      }));
      claimed.await();
      if (result == null) {
        done.get(); // surfaces the claim's own exception
      }
    }

    T result() {
      return result;
    }

    void finish(Runnable work) throws Exception {
      lastWork = work;
      release.countDown();
      done.get(10, TimeUnit.SECONDS);
    }

    void crash() throws Exception {
      crash = true;
      finish(() -> {});
    }

    @Override
    public void close() throws Exception {
      finish(() -> {});
    }
  }
}
