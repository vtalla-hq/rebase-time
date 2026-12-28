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
import io.github.vtallahq.rebase.rules.Outcome;
import io.github.vtallahq.rebase.scheduler.api.ApiException;
import io.github.vtallahq.rebase.scheduler.claim.MoveOutcome;
import io.github.vtallahq.rebase.scheduler.payment.PaymentRepository;
import io.github.vtallahq.rebase.scheduler.support.RebaseContainers;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class MigrationFlowTest {
  /** Between the corrected time and the stored one: too late to simply move the payment. */
  private static final Instant TOO_LATE = NEW_NINE.plusSeconds(1800);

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

  @Test
  void theScanDecidesEveryShapeAndSaysWhyWithoutTouchingAPayment() {
    UUID local = rig.localZone("America/Vancouver", OLD_NINE);
    UUID right = rig.localZone("America/Vancouver", NEW_NINE);
    UUID utc = rig.utcZone();
    UUID manitoba = rig.utcOnly("MB", Instant.parse("2027-01-04T15:00:00Z"));
    UUID manyZones = rig.utcOnly("BC", OLD_NINE);
    UUID nowhere = rig.utcOnly("ZZ", OLD_NINE);
    UUID weekly = rig.weekly("BILL", "America/Vancouver", null);
    UUID ended = rig.weekly("BILL", "America/Vancouver", "2026-12-30");
    UUID wrongOccurrence = rig.weekly("BILL", "America/Vancouver", null);
    rig.jdbc
        .sql("UPDATE payment SET occurrence_no = 2 WHERE id = ?")
        .param(wrongOccurrence)
        .update();
    UUID absurd = rig.weekly("BILL", "America/Vancouver", null);
    rig.jdbc
        .sql(
            "UPDATE payment SET occurrence_no = 2147483647, recur_interval = 2147483647 WHERE id = ?")
        .param(absurd)
        .update();
    UUID unclear = rig.utcZone("BILL", OLD_NINE, Instant.parse("2026-12-01T00:00:00Z"));
    UUID due = rig.utcZone("BILL", NOW.minusSeconds(1), BEFORE_THE_CHANGE);
    Map<UUID, String> before = everyPayment();

    UUID id = rig.scanned();

    assertThat(rig.status(id)).isEqualTo(Status.READY);
    assertRow(id, local, RowState.PLANNED, "LOCAL_TIME_KNOWN", NEW_NINE);
    assertRow(id, right, RowState.UNAFFECTED, "STORED_MATCHES_TARGET", NEW_NINE);
    assertRow(id, utc, RowState.PLANNED, "WRITTEN_BEFORE_CHANGE", NEW_NINE);
    assertRow(
        id,
        manitoba,
        RowState.PLANNED,
        "WRITTEN_BEFORE_CHANGE",
        Instant.parse("2027-01-04T14:00:00Z"));
    assertRow(id, manyZones, RowState.NEEDS_REVIEW, "REGION_SPANS_ZONES", null);
    assertRow(id, nowhere, RowState.NEEDS_REVIEW, "REGION_UNKNOWN", null);
    assertRow(id, weekly, RowState.PLANNED, "LOCAL_TIME_KNOWN", NEW_NINE);
    assertRow(id, ended, RowState.NEEDS_REVIEW, "MISSING_DATA", null);
    // The library alone would accept 4 January, although the row says it is about the 11th.
    assertRow(id, wrongOccurrence, RowState.NEEDS_REVIEW, "STORED_MATCHES_NO_RELEASE", null);
    assertRow(id, absurd, RowState.NEEDS_REVIEW, "MISSING_DATA", null);
    assertRow(id, unclear, RowState.NEEDS_REVIEW, "INSUFFICIENT_EVIDENCE", null);
    assertThat(rig.store.row(id, due)).as("already due, so the worker's").isEmpty();
    assertThat(rig.service.row(id, unclear).candidates()).contains("T09:00", "T10:00");
    assertThat(rig.service.row(id, utc).reason()).contains("2027-01-04T09:00");
    assertThat(everyPayment()).isEqualTo(before);
    assertThat(
            rig.store.rows(id, RowState.PLANNED, Outcome.REPAIRABLE, "LOCAL_TIME_KNOWN", null, 9))
        .extracting(MigrationRow::paymentId)
        .containsExactlyInAnyOrder(local, weekly);
  }

  @Test
  void evidenceFromTheWriterAndTheCustomerSettlesUnclearRows() {
    Instant afterTheChange = Instant.parse("2026-12-01T00:00:00Z");
    UUID known = rig.utcZone("BILL", OLD_NINE, afterTheChange);
    rig.jdbc.sql("INSERT INTO app_release VALUES ('legacy-1', '2026a', now())").update();
    UUID recorded = rig.utcZone("BILL", OLD_NINE, afterTheChange);
    rig.jdbc
        .sql("UPDATE payment SET writer_app_version = 'x', tzdb_version = '2026f' WHERE id = ?")
        .param(recorded)
        .update();

    UUID id = rig.scanned();

    assertRow(id, known, RowState.PLANNED, "INFERRED_OUTDATED", NEW_NINE);
    assertRow(id, recorded, RowState.UNAFFECTED, "INFERRED_CURRENT", OLD_NINE);
  }

  /** The stored write time is older than the release that produced the value after a repair. */
  @Test
  void aSecondMigrationLeavesRepairedRowsAlone() {
    UUID utc = rig.utcZone();
    UUID weekly = rig.weekly("BILL", "America/Vancouver", null);
    UUID region = rig.utcOnly("MB", Instant.parse("2027-01-04T15:00:00Z"));
    assertThat(rig.start(rig.scanned(), 100).status()).isEqualTo(Status.COMPLETED);

    UUID second = rig.scanned();

    for (UUID payment : List.of(utc, weekly, region)) {
      assertThat(rig.state(second, payment)).isEqualTo(RowState.UNAFFECTED);
    }
  }

  @Test
  void theTrialMovesItsOnePercentThenWaitsAndTheRestFollows() {
    UUID inTrial = paymentInBucket(0, 0);
    UUID last = paymentInBucket(99, 99);
    UUID id = rig.scanned();

    Migration trial = rig.start(id, 1);

    assertThat(trial.status()).isEqualTo(Status.PAUSED);
    assertThat(trial.pauseReason()).contains("1%");
    assertThat(rig.state(id, inTrial)).isEqualTo(RowState.VERIFIED);
    assertThat(rig.dueAt(inTrial)).isEqualTo(NEW_NINE);
    assertThat(rig.state(id, last)).isEqualTo(RowState.PLANNED);
    assertThat(rig.dueAt(last)).isEqualTo(OLD_NINE);

    rig.start(id, 50);
    assertRefused(HttpStatus.UNPROCESSABLE_CONTENT, () -> rig.service.start(id, 49, OPERATOR));
    Migration done = rig.start(id, 100);

    assertThat(done.status()).isEqualTo(Status.COMPLETED);
    assertThat(done.finishedAt()).isEqualTo(NOW);
    assertThat(rig.state(id, last)).isEqualTo(RowState.VERIFIED);
  }

  @Test
  void aMoveIsAuditedWithItsApproverAndAnnounced() {
    UUID payment = rig.utcZone();
    UUID id = rig.scanned();
    rig.start(id, 100);

    assertThat(audited(payment, "ROW_MOVED"))
        .contains(
            "system:migrator", "olive-operator", "2027-01-04T17:00:00Z", "2027-01-04T16:00:00Z");
    assertThat(events(payment)).containsExactly("PaymentMoved");
    assertThat(
            rig.count(
                """
                SELECT count(*) FROM payment WHERE id = ? AND tzdb_version = '2026f'
                    AND written_at = '2026-01-15Z' AND writer_app_version = 'legacy-1'
                """,
                payment))
        .isEqualTo(1);
  }

  @Test
  void aLateBillIsRunByTheWorkerOnceAtTheCorrectedTime() {
    UUID payment = rig.utcZone();
    UUID id = rig.scanned();
    clock.now = TOO_LATE;
    rig.start(id, 100);

    assertThat(rig.service.row(id, payment).lateAction()).isEqualTo(LateAction.RUN_NOW);
    rig.runWorker();
    clock.now = OLD_NINE.plusSeconds(60);
    rig.runWorker();

    assertThat(runs()).isEqualTo(Map.of(payment + ":0", NEW_NINE));
  }

  @Test
  void aLateTransferIsSkippedAndALatePayrollWaitsForAPerson() {
    UUID transfer = rig.utcZone("TRANSFER", OLD_NINE, BEFORE_THE_CHANGE);
    UUID weekly = rig.weekly("TRANSFER", "America/Vancouver", null);
    UUID last = rig.weekly("TRANSFER", "America/Vancouver", "2027-01-05");
    UUID payroll = rig.utcZone("PAYROLL", OLD_NINE, BEFORE_THE_CHANGE);
    UUID id = rig.scanned();
    clock.now = TOO_LATE;

    assertThat(rig.start(id, 100).status()).isEqualTo(Status.COMPLETED);
    rig.runWorker();

    assertThat(rig.payment(transfer)).contains("\"status\": \"SKIPPED\"");
    assertThat(events(transfer)).containsExactlyInAnyOrder("PaymentSkipped", "PaymentMoved");
    assertThat(rig.payment(last)).contains("\"status\": \"COMPLETED\"");
    // 09:00 a week later under the target rules, whatever tzdata this JVM happens to have.
    assertThat(rig.dueAt(weekly)).isEqualTo(NEW_NINE.plus(Duration.ofDays(7)));
    assertThat(rig.payment(weekly))
        .contains("\"occurrence_no\": 2", "\"tzdb_version\": \"2026f\"", "SCHEDULED");
    assertThat(rig.payment(payroll)).contains("\"status\": \"HELD\"", "LATE_ASK");
    assertThat(events(payroll)).containsExactlyInAnyOrder("PaymentHeld", "PaymentMoved");
    assertThat(runs()).isEmpty();
    assertThat(rig.store.counts(List.of(id)).get(id)).isEqualTo(Map.of(RowState.VERIFIED, 4));
  }

  @Test
  void aLateTransferWhoseNextDateCannotBeComputedIsHeldInstead() {
    UUID payment = rig.weekly("TRANSFER", "Mars/Base", null);
    UUID farFuture = rig.weekly("TRANSFER", "America/Vancouver", null);
    rig.jdbc
        .sql("UPDATE payment SET recur_interval = 2147483647 WHERE id = ?")
        .param(farFuture)
        .update();
    UUID id = rig.scanned();
    rig.service.decide(id, payment, NEW_NINE, "phoned them", OPERATOR);
    rig.service.decide(id, farFuture, NEW_NINE, "phoned them", OPERATOR);
    clock.now = TOO_LATE;

    assertThat(rig.start(id, 100).status()).isEqualTo(Status.COMPLETED);

    assertThat(rig.service.row(id, payment).lateAction()).isEqualTo(LateAction.ASK);
    assertThat(rig.payment(payment)).contains("LATE_ASK");
    assertThat(rig.payment(farFuture)).contains("LATE_ASK");
  }

  @ParameterizedTest
  @EnumSource(LateAction.class)
  void undoRestoresEveryValue(LateAction policy) {
    rig.jdbc.sql("UPDATE late_policy SET policy = ?").param(policy.name()).update();
    rig.localZone("America/Vancouver", OLD_NINE);
    rig.utcOnly("MB", Instant.parse("2027-01-04T15:00:00Z"));
    rig.weekly("BILL", "America/Vancouver", null);
    rig.weekly("BILL", "America/Vancouver", "2027-01-05");
    UUID recorded = rig.utcZone();
    rig.jdbc.sql("UPDATE payment SET tzdb_version = '2025c' WHERE id = ?").param(recorded).update();
    rig.insert( // microseconds must survive the trip through the audit log
        rig.customer("BC"),
        "BILL",
        "RECURRING",
        OLD_NINE,
        Instant.parse("2026-01-15T01:02:03.456789Z"),
        "zone_id, recur_frequency, recur_interval, recur_start_date, recur_local_time",
        "'America/Vancouver', 'DAILY', 1, '2027-01-04', '09:00'");
    Map<UUID, String> before = everyPayment();
    UUID id = rig.scanned();
    clock.now = TOO_LATE;
    rig.start(id, 100);
    assertThat(everyPayment().entrySet()).doesNotContainAnyElementsOf(before.entrySet());

    rig.service.revert(id, "wrong release", OPERATOR);
    rig.engine.runOnce();

    assertThat(rig.status(id)).isEqualTo(Status.REVERTED);
    assertThat(everyPayment()).isEqualTo(before);
    assertThat(rig.store.counts(List.of(id)).get(id)).isEqualTo(Map.of(RowState.REVERTED, 6));
    assertThat(audited(recorded, "ROW_REVERTED")).contains("wrong release", OPERATOR);
    assertThat(events(recorded)).contains("PaymentMoveReverted");
  }

  @Test
  void undoLeavesAPaymentThatRanSinceTheMove() {
    UUID ran = rig.utcZone();
    UUID waiting = rig.utcZone("BILL", OLD_NINE.plus(Duration.ofDays(1)), BEFORE_THE_CHANGE);
    UUID id = rig.scanned();
    rig.start(id, 100);
    clock.now = NEW_NINE;
    rig.runWorker();

    assertThat(rig.service.row(id, ran).reversible()).isFalse();
    assertThat(rig.service.row(id, waiting).reversible()).isTrue();
    assertRefused(HttpStatus.CONFLICT, () -> rig.service.revertRow(id, ran, "no", OPERATOR));
    rig.service.revert(id, "undo", OPERATOR);
    rig.engine.runOnce();

    assertThat(rig.state(id, ran)).isEqualTo(RowState.VERIFIED);
    assertThat(rig.state(id, waiting)).isEqualTo(RowState.REVERTED);
    assertThat(runs()).isEqualTo(Map.of(ran + ":0", NEW_NINE));
  }

  @Test
  void oneRowCanBeUndone() {
    UUID payment = rig.utcZone();
    String before = rig.payment(payment);
    UUID id = rig.scanned();
    assertRefused(HttpStatus.CONFLICT, () -> rig.service.revertRow(id, payment, "x", OPERATOR));
    rig.start(id, 100);

    rig.afterClaim = outcomes -> all(outcomes, MoveOutcome.BUSY);
    assertRefused(HttpStatus.CONFLICT, () -> rig.service.revertRow(id, payment, "x", OPERATOR));
    rig.afterClaim = outcomes -> outcomes;

    assertThat(rig.service.revertRow(id, payment, "customer objects", OPERATOR).state())
        .isEqualTo(RowState.REVERTED);
    assertThat(rig.payment(payment)).isEqualTo(before);
  }

  @Test
  void anOperatorAnswersReviews() {
    Instant recently = Instant.parse("2026-12-01T00:00:00Z");
    UUID approved = rig.utcZone("BILL", OLD_NINE, recently);
    UUID rejected = rig.utcZone("BILL", OLD_NINE, recently);
    UUID cancelled = rig.utcZone("BILL", OLD_NINE, recently);
    UUID unanswered = rig.utcZone("BILL", OLD_NINE, recently);
    UUID edited = rig.utcZone("BILL", OLD_NINE, recently);
    UUID id = rig.scanned();

    assertRefused(
        HttpStatus.UNPROCESSABLE_CONTENT,
        () -> rig.service.decide(id, approved, NOW, "past", OPERATOR));
    // Finer than PostgreSQL stores: verification must not trip over it.
    rig.service.decide(id, approved, NEW_NINE.plusNanos(1), "asked them", OPERATOR);
    rig.service.decide(id, rejected, null, "it is fine", OPERATOR);
    for (UUID changed : List.of(cancelled, edited)) {
      rig.jdbc.sql("UPDATE payment SET status = 'CANCELLED' WHERE id = ?").param(changed).update();
    }
    assertRefused(
        HttpStatus.CONFLICT, () -> rig.service.decide(id, cancelled, null, "late", OPERATOR));
    assertThat(rig.state(id, cancelled)).isEqualTo(RowState.OVERTAKEN);
    assertRefused(
        HttpStatus.CONFLICT, () -> rig.service.decide(id, rejected, null, "again", OPERATOR));

    Migration open = rig.start(id, 100);
    assertThat(open.status()).as("one answer is missing").isEqualTo(Status.RUNNING);
    assertThat(open.finishedAt()).isNull();

    assertThat(rig.dueAt(approved)).isEqualTo(NEW_NINE);
    assertThat(audited(approved, "ROW_MOVED")).contains(OPERATOR);
    assertThat(rig.dueAt(rejected)).isEqualTo(OLD_NINE);
    assertThat(rig.state(id, rejected)).isEqualTo(RowState.REJECTED);
    assertThat(rig.state(id, edited)).isEqualTo(RowState.OVERTAKEN);
    assertThat(rig.state(id, unanswered)).isEqualTo(RowState.NEEDS_REVIEW);

    rig.service.decide(id, unanswered, NEW_NINE, "reached them at last", OPERATOR);
    rig.engine.runOnce();

    assertThat(rig.dueAt(unanswered)).isEqualTo(NEW_NINE);
    assertThat(rig.state(id, unanswered)).isEqualTo(RowState.VERIFIED);
    assertThat(rig.status(id)).isEqualTo(Status.COMPLETED);
  }

  @Test
  void paymentsBookedDuringOrAfterTheScanAreStillRepaired() {
    for (int i = 0; i < 5; i++) {
      rig.utcZone();
    }
    UUID behind = new UUID(0, 1); // the scan goes by ID and is past this one
    rig.hook =
        point -> {
          if (point == CrashPoint.SCAN_PAGE_COMMITTED) {
            rig.hook = p -> {};
            rig.jdbc
                .sql("UPDATE payment SET id = ? WHERE id = ?")
                .params(behind, rig.utcZone())
                .update();
          }
        };
    UUID id = rig.scanned();
    assertThat(rig.store.row(id, behind)).isEmpty();
    UUID afterTheScan = rig.utcZone();

    assertThat(rig.start(id, 100).status()).isEqualTo(Status.COMPLETED);

    for (UUID payment : List.of(behind, afterTheScan)) {
      assertThat(rig.dueAt(payment)).isEqualTo(NEW_NINE);
      assertThat(rig.state(id, payment)).isEqualTo(RowState.VERIFIED);
    }
  }

  /** A process that did not do the scan has to learn the customers' habits again first. */
  @Test
  void anUnclearLateBookingKeepsTheMigrationOpenAfterARestart() {
    UUID id = rig.scanned();
    UUID late = rig.utcZone("BILL", OLD_NINE, Instant.parse("2026-12-01T00:00:00Z"));
    rig.close();
    rig = new Rig(db, clock);

    assertThat(rig.start(id, 100).status()).isEqualTo(Status.RUNNING);
    assertRow(id, late, RowState.NEEDS_REVIEW, "INSUFFICIENT_EVIDENCE", null);

    // While it only waits for answers, it looks for more bookings once a minute.
    UUID later = rig.utcZone();
    rig.engine.runOnce();
    assertThat(rig.store.row(id, later)).isEmpty();
    clock.advance(Duration.ofMinutes(1));
    rig.engine.runOnce();
    assertThat(rig.state(id, later)).isEqualTo(RowState.VERIFIED);

    rig.jdbc.sql("UPDATE payment SET status = 'CANCELLED' WHERE id = ?").param(late).update();
    rig.engine.runOnce();
    assertThat(rig.state(id, late)).isEqualTo(RowState.OVERTAKEN);
    assertThat(rig.status(id)).as("nothing left to answer").isEqualTo(Status.COMPLETED);
  }

  @Test
  void aPaymentThatChangedSinceTheScanIsNeverMoved() {
    UUID ran = rig.weekly("BILL", "America/Vancouver", null);
    UUID completed = rig.utcZone();
    UUID id = rig.scanned();
    clock.now = OLD_NINE;
    rig.runWorker();
    Instant next = rig.dueAt(ran);

    assertThat(rig.start(id, 100).status()).isEqualTo(Status.COMPLETED);

    assertThat(rig.state(id, ran)).isEqualTo(RowState.OVERTAKEN);
    assertThat(rig.state(id, completed)).isEqualTo(RowState.OVERTAKEN);
    assertThat(rig.dueAt(ran)).isEqualTo(next);
  }

  /** The coarse claim stops the worker, not the API, so a cancellation can still slip in. */
  @Test
  void aCancellationBetweenTheClaimAndTheWriteWins() {
    rig.close();
    rig = new Rig(db, clock, "coarse");
    UUID payment = rig.utcZone();
    UUID undone = rig.utcZone();
    UUID id = rig.scanned();
    cancelAfterClaim(payment);

    assertThat(rig.start(id, 100).status()).isEqualTo(Status.COMPLETED);

    assertThat(rig.state(id, payment)).isEqualTo(RowState.OVERTAKEN);
    assertThat(rig.dueAt(payment)).isEqualTo(OLD_NINE);
    assertThat(rig.payment(payment)).contains("CANCELLED");

    cancelAfterClaim(undone);
    assertRefused(HttpStatus.CONFLICT, () -> rig.service.revertRow(id, undone, "x", OPERATOR));
    assertThat(rig.payment(undone)).contains("CANCELLED");
  }

  @Test
  void theRowLevelClaimMakesACancellationWaitForTheMoveOrTheUndo() throws Exception {
    UUID moved = rig.utcZone();
    UUID undone = rig.utcZone();
    UUID id = rig.scanned();
    var cancelMoved = cancelWhileClaimed(moved);
    assertThat(rig.start(id, 100).status()).isEqualTo(Status.COMPLETED);
    assertThat(cancelMoved.get(10, TimeUnit.SECONDS)).isEqualTo(1);
    assertThat(rig.dueAt(moved)).isEqualTo(NEW_NINE);
    assertThat(rig.payment(moved)).contains("CANCELLED");

    var cancelUndone = cancelWhileClaimed(undone);
    rig.service.revertRow(id, undone, "x", OPERATOR);
    assertThat(cancelUndone.get(10, TimeUnit.SECONDS)).isEqualTo(1);
    assertThat(rig.dueAt(undone)).isEqualTo(OLD_NINE);
    assertThat(rig.payment(undone)).contains("CANCELLED");
  }

  @Test
  void aRowCannotBeUndoneBehindTheBackOfAnotherMigration() {
    UUID payment = rig.utcZone();
    UUID first = rig.scanned();
    assertThat(rig.start(first, 100).status()).isEqualTo(Status.COMPLETED);
    clock.advance(Duration.ofSeconds(1));
    UUID second = rig.scanned();

    assertRefused(HttpStatus.CONFLICT, () -> rig.service.revertRow(first, payment, "x", OPERATOR));

    assertThat(rig.start(second, 100).status()).isEqualTo(Status.COMPLETED);
    assertThat(rig.dueAt(payment)).isEqualTo(NEW_NINE);
    rig.service.revertRow(first, payment, "x", OPERATOR);
    assertThat(rig.dueAt(payment)).isEqualTo(OLD_NINE);
  }

  @Test
  void aNewMigrationWaitsForAnUndoAndSeesIt() throws Exception {
    UUID payment = rig.utcZone();
    UUID first = rig.scanned();
    assertThat(rig.start(first, 100).status()).isEqualTo(Status.COMPLETED);
    clock.advance(Duration.ofSeconds(1));
    List<CompletableFuture<UUID>> second = new ArrayList<>();
    rig.hook =
        point -> {
          if (point == CrashPoint.UNDO_PAYMENT_UPDATED) {
            var scan = CompletableFuture.supplyAsync(rig::scanned);
            assertThatThrownBy(() -> scan.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            second.add(scan);
          }
        };
    rig.service.revertRow(first, payment, "x", OPERATOR);

    UUID id = second.getFirst().get(10, TimeUnit.SECONDS);
    assertThat(rig.start(id, 100).status()).isEqualTo(Status.COMPLETED);
    assertThat(rig.dueAt(payment)).isEqualTo(NEW_NINE);
  }

  @Test
  void aCancellationDoesNotWaitForAScan() {
    UUID payment = rig.utcZone();
    var payments = new PaymentRepository(rig.jdbc, clock, "test");
    var tx = new TransactionTemplate(new JdbcTransactionManager(db));
    List<Boolean> locked = new ArrayList<>();
    rig.hook =
        point -> {
          if (point == CrashPoint.SCAN_PAGE_WRITTEN && locked.isEmpty()) {
            locked.add(
                CompletableFuture.supplyAsync(
                        () -> tx.execute(s -> payments.findForUpdate(payment).isPresent()))
                    .orTimeout(5, TimeUnit.SECONDS)
                    .join());
          }
        };
    rig.scanned();

    assertThat(locked).containsExactly(true);
  }

  /** The worker can change the order of due_at between two processes' reads of one page. */
  @Test
  void aScanWritesItsRowsInPaymentOrder() {
    // PostgreSQL puts this first and Java puts it last: it compares the halves as signed numbers.
    UUID first = UUID.fromString("00000000-0000-4000-8000-000000000001");
    UUID last = UUID.fromString("ffffffff-0000-4000-8000-000000000001");
    String renumber = "UPDATE payment SET id = ?, due_at = due_at + ?::interval WHERE id = ?";
    rig.jdbc.sql(renumber).params(first, "1 hour", rig.utcZone()).update();
    rig.jdbc.sql(renumber).params(last, "0", rig.utcZone()).update();
    rig.scanned();

    assertThat(
            rig.jdbc
                .sql("SELECT payment_id FROM migration_row ORDER BY ctid")
                .query(UUID.class)
                .list())
        .containsExactly(first, last);
  }

  @Test
  void aLeaseTakesOneBatchEvenFromASmallTable() {
    for (int i = 0; i < 12; i++) {
      rig.utcZone();
    }
    UUID id = rig.scanned();
    rig.service.start(id, 100, OPERATOR);
    rig.killAt(CrashPoint.LEASE_COMMITTED);

    assertThatThrownBy(rig.engine::runOnce).isInstanceOf(Rig.Killed.class);

    assertThat(rig.store.counts(List.of(id)).get(id))
        .isEqualTo(Map.of(RowState.CLAIMED, 4, RowState.PLANNED, 8));
  }

  @Test
  void busyPaymentsAreTriedAgain() {
    UUID payment = rig.utcZone();
    UUID id = rig.scanned();
    AtomicInteger attempts = new AtomicInteger();
    rig.afterClaim =
        outcomes ->
            attempts.incrementAndGet() % 3 != 0 ? all(outcomes, MoveOutcome.BUSY) : outcomes;

    assertThat(rig.start(id, 100).status()).isEqualTo(Status.COMPLETED);
    assertThat(attempts).hasValue(3);
    assertThat(rig.dueAt(payment)).isEqualTo(NEW_NINE);

    rig.service.revert(id, "undo", OPERATOR);
    rig.engine.runOnce();
    assertThat(attempts).hasValue(6);
    assertThat(rig.dueAt(payment)).isEqualTo(OLD_NINE);
  }

  @Test
  void aPaymentThatCannotBeMovedPausesTheMigrationButNotItsNeighbours() {
    UUID bad = rig.utcZone();
    UUID good = rig.utcZone();
    UUID id = rig.scanned();
    rig.jdbc
        .sql(
            """
            CREATE FUNCTION refuse() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN RAISE EXCEPTION 'refused by a test'; END $$
            """)
        .update();
    rig.jdbc
        .sql(
            """
            CREATE TRIGGER refuse BEFORE UPDATE ON payment FOR EACH ROW
            WHEN (OLD.id = '%s') EXECUTE FUNCTION refuse()
            """
                .formatted(bad))
        .update();

    Migration paused = rig.start(id, 100);

    assertThat(paused.status()).isEqualTo(Status.PAUSED);
    assertThat(paused.pauseReason()).contains(bad.toString());
    assertThat(rig.state(id, good)).isIn(RowState.MOVED, RowState.VERIFIED);
    assertThat(rig.dueAt(good)).isEqualTo(NEW_NINE);
    assertThat(rig.service.row(id, bad).lastError()).contains("refused by a test");

    rig.jdbc.sql("DROP TRIGGER refuse ON payment").update();
    assertThat(rig.start(id, 100).status()).isEqualTo(Status.COMPLETED);
    assertThat(rig.service.row(id, bad).lastError()).isNull();
  }

  @Test
  void aTransientErrorGivesTheRowsBackForTheNextTry() {
    UUID payment = rig.utcZone();
    UUID id = rig.scanned();
    rig.service.start(id, 100, OPERATOR);
    rig.afterClaim =
        outcomes -> {
          throw new CannotAcquireLockException("deadlock, says a test");
        };

    assertThatThrownBy(rig.engine::runOnce).isInstanceOf(CannotAcquireLockException.class);
    assertThat(rig.state(id, payment)).isEqualTo(RowState.PLANNED);

    rig.afterClaim = outcomes -> outcomes;
    rig.engine.runOnce();
    assertThat(rig.status(id)).isEqualTo(Status.COMPLETED);
  }

  @Test
  void aRowThatFailedVerificationIsCheckedAgainOnEveryResume() {
    UUID wrongTime = rig.utcZone();
    UUID fine = rig.utcZone();
    UUID id = rig.scanned();
    rig.service.start(id, 100, OPERATOR);
    rig.hook =
        point -> {
          if (point == CrashPoint.MOVE_COMMITTED) {
            rig.tamper("UPDATE payment SET due_at = '2027-01-04T18:00Z' WHERE id = ?", wrongTime);
          }
        };
    rig.engine.runOnce();
    rig.hook = point -> {};

    assertThat(rig.status(id)).isEqualTo(Status.PAUSED);
    assertThat(rig.service.get(id).pauseReason()).contains("1 moved payment");
    MigrationRow row = rig.service.row(id, wrongTime);
    assertThat(row.state()).isEqualTo(RowState.MOVED);
    assertThat(row.lastError()).contains("2027-01-04T18:00:00Z");
    assertThat(audited(wrongTime, "VERIFY_FAILED")).contains("2027-01-04T18:00:00Z");
    assertThat(rig.state(id, fine)).isEqualTo(RowState.VERIFIED);

    Migration resumed = rig.start(id, 100);
    assertThat(resumed.status()).as("still wrong, so not done").isEqualTo(Status.PAUSED);
    assertThat(rig.state(id, wrongTime)).isEqualTo(RowState.MOVED);

    rig.tamper("UPDATE payment SET due_at = '2027-01-04T16:00Z' WHERE id = ?", wrongTime);
    assertThat(rig.start(id, 100).status()).isEqualTo(Status.COMPLETED);
    assertThat(rig.state(id, wrongTime)).isEqualTo(RowState.VERIFIED);
    assertThat(rig.service.row(id, wrongTime).lastError()).isNull();
  }

  @Test
  void aFailedRowCanBeUndoneOrAcceptedByAPerson() {
    UUID undone = rig.utcZone();
    UUID accepted = rig.utcZone();
    UUID fine = rig.utcZone();
    UUID id = rig.scanned();
    rig.service.start(id, 100, OPERATOR);
    rig.hook =
        point -> {
          if (point == CrashPoint.MOVE_COMMITTED) {
            for (UUID payment : List.of(undone, accepted)) {
              rig.tamper("UPDATE payment SET due_at = '2027-01-04T18:00Z' WHERE id = ?", payment);
            }
          }
        };
    rig.engine.runOnce();
    rig.hook = point -> {};
    assertThat(rig.service.get(id).pauseReason()).contains("2 moved payment");

    assertThat(rig.service.revertRow(id, undone, "back to the old time", OPERATOR).state())
        .isEqualTo(RowState.REVERTED);
    assertRefused(HttpStatus.CONFLICT, () -> rig.service.acceptFailure(id, fine, "x", OPERATOR));
    assertRefused(HttpStatus.CONFLICT, () -> rig.service.acceptFailure(id, undone, "x", OPERATOR));
    assertThat(rig.start(id, 100).status()).as("one is still open").isEqualTo(Status.PAUSED);

    MigrationRow row = rig.service.acceptFailure(id, accepted, "customer asked for 10", OPERATOR);
    assertThat(row.failureAcceptedBy()).isEqualTo(OPERATOR);
    assertThat(row.state()).as("never called verified").isEqualTo(RowState.MOVED);
    assertThat(row.lastError()).isNotNull();
    assertThat(audited(accepted, "ROW_FAILURE_ACCEPTED")).contains("asked for 10", OPERATOR);
    assertRefused(
        HttpStatus.CONFLICT, () -> rig.service.acceptFailure(id, accepted, "again", OPERATOR));

    assertThat(rig.start(id, 100).status()).isEqualTo(Status.COMPLETED);
    assertThat(rig.dueAt(undone)).isEqualTo(OLD_NINE);
    assertRefused(
        HttpStatus.CONFLICT, () -> rig.service.acceptFailure(id, accepted, "late", OPERATOR));
  }

  @Test
  void aPaymentThatRunsBeforeItIsVerifiedStillPassesIfItRanAtTheRightTime() {
    UUID payment = rig.utcZone();
    UUID id = rig.scanned();
    clock.now = TOO_LATE;
    rig.service.start(id, 100, OPERATOR);
    rig.hook =
        point -> {
          if (point == CrashPoint.MOVE_COMMITTED) {
            rig.runWorker();
          }
        };
    rig.engine.runOnce();

    assertThat(rig.state(id, payment)).isEqualTo(RowState.VERIFIED);
    assertThat(runs()).isEqualTo(Map.of(payment + ":0", NEW_NINE));
  }

  @Test
  void pauseGivesLeasesBackAndCancelOnlyWorksBeforeAnythingMoved() {
    UUID payment = rig.utcZone();
    UUID id = rig.service.create("m", "2025c", "2026f", 4, OPERATOR).id();
    assertRefused(HttpStatus.CONFLICT, () -> rig.service.pause(id, "x", OPERATOR));
    assertRefused(
        HttpStatus.CONFLICT, () -> rig.service.create("n", "2025c", "2026f", 4, OPERATOR));
    rig.engine.runOnce();
    rig.service.start(id, 100, OPERATOR);
    rig.killAt(CrashPoint.LEASE_COMMITTED);
    assertThatThrownBy(rig.engine::runOnce).isInstanceOf(Rig.Killed.class);
    assertThat(rig.state(id, payment)).isEqualTo(RowState.CLAIMED);

    rig.service.pause(id, "lunch", OPERATOR);

    assertThat(rig.state(id, payment)).isEqualTo(RowState.PLANNED);
    assertThat(rig.service.get(id).pauseReason()).isEqualTo("lunch");
    rig.hook = point -> {};
    rig.engine.runOnce();
    assertThat(rig.dueAt(payment)).as("paused").isEqualTo(OLD_NINE);
    assertRefused(HttpStatus.CONFLICT, () -> rig.service.cancel(id, "x", OPERATOR));

    assertThat(rig.start(id, 100).status()).isEqualTo(Status.COMPLETED);
    rig.service.create("n", "2025c", "2026f", 4, OPERATOR);
    assertRefused(HttpStatus.CONFLICT, () -> rig.service.revert(id, "x", OPERATOR));
  }

  /** The pause lands between a batch's lease and its move, or while the scan is half done. */
  @Test
  void aBatchLeasedBeforeAPauseMovesNothingAfterIt() {
    UUID payment = rig.utcZone();
    UUID id = rig.scanned();
    rig.service.start(id, 100, OPERATOR);
    rig.hook =
        point -> {
          if (point == CrashPoint.LEASE_COMMITTED) {
            rig.service.pause(id, "stop", OPERATOR);
          }
        };
    rig.engine.runOnce();

    assertThat(rig.status(id)).isEqualTo(Status.PAUSED);
    assertThat(rig.dueAt(payment)).isEqualTo(OLD_NINE);
  }

  @Test
  void aCancelledScanStops() {
    for (int i = 0; i < 5; i++) {
      rig.utcZone();
    }
    UUID id = rig.service.create("m", "2025c", "2026f", 4, OPERATOR).id();
    rig.hook =
        point -> {
          if (point == CrashPoint.SCAN_PAGE_COMMITTED) {
            rig.service.cancel(id, "typo", OPERATOR);
          }
        };
    rig.engine.runOnce();

    assertThat(rig.status(id)).isEqualTo(Status.CANCELLED);
    assertThat(rig.count("SELECT count(*) FROM migration_row")).isEqualTo(3);
  }

  @Test
  void impossibleRequestsAreRefused() {
    assertRefused(
        HttpStatus.UNPROCESSABLE_CONTENT,
        () -> rig.service.create("m", "2026f", "2025c", 4, OPERATOR));
    assertRefused(
        HttpStatus.UNPROCESSABLE_CONTENT,
        () -> rig.service.create("m", "1999a", "2026f", 4, OPERATOR));
    UUID missing = UUID.randomUUID();
    assertRefused(HttpStatus.NOT_FOUND, () -> rig.service.start(missing, 1, OPERATOR));
    assertRefused(
        HttpStatus.NOT_FOUND, () -> rig.service.decide(missing, missing, null, "x", OPERATOR));
    assertRefused(
        HttpStatus.NOT_FOUND, () -> rig.service.setPolicy("GIFT", LateAction.ASK, OPERATOR));
    UUID id = rig.scanned();
    assertRefused(HttpStatus.NOT_FOUND, () -> rig.service.decide(id, missing, null, "x", OPERATOR));
    assertThat(rig.start(id, 100).status()).as("nothing to do").isEqualTo(Status.COMPLETED);
  }

  @Test
  void changingALatePolicyIsAudited() {
    assertThat(rig.service.setPolicy("BILL", LateAction.ASK, OPERATOR).policy())
        .isEqualTo(LateAction.ASK);
    assertThat(rig.service.policies())
        .contains(new MigrationService.Policy("BILL", LateAction.ASK))
        .hasSize(4);
    assertThat(
            rig.count(
                "SELECT count(*) FROM audit_log WHERE action = 'LATE_POLICY_CHANGED'"
                    + " AND old_value ->> 'policy' = 'RUN_NOW' AND new_value ->> 'policy' = 'ASK'"))
        .isEqualTo(1);
  }

  /** Two migrators and a worker at once, while half of the payments fall due. */
  @Test
  void twoMigratorsAndAWorkerRunEveryPaymentOnceAtTheRightTime() throws Exception {
    Map<String, Instant> expected = new HashMap<>();
    for (int i = 0; i < 60; i++) {
      Instant stored = OLD_NINE.plusSeconds(60L * i);
      expected.put(
          rig.utcZone("BILL", stored, BEFORE_THE_CHANGE) + ":0", stored.minusSeconds(3600));
    }
    UUID id = rig.scanned();
    clock.now = NEW_NINE.plusSeconds(60 * 30);
    rig.service.start(id, 100, OPERATOR);

    try (Rig second = new Rig(db, clock)) {
      List<CompletableFuture<Void>> all = new ArrayList<>();
      all.add(CompletableFuture.runAsync(rig.engine::runOnce));
      all.add(CompletableFuture.runAsync(second.engine::runOnce));
      all.add(
          CompletableFuture.runAsync(
              () -> {
                for (int i = 0; i < 40; i++) {
                  rig.runWorker();
                }
              }));
      for (var f : all) {
        f.get(60, TimeUnit.SECONDS);
      }
    }
    rig.engine.runOnce();
    clock.now = OLD_NINE.plus(Duration.ofDays(1));
    rig.runWorker();

    assertThat(rig.status(id)).isEqualTo(Status.COMPLETED);
    assertThat(runs()).isEqualTo(expected);
  }

  private void assertRow(UUID id, UUID payment, RowState state, String reason, Instant proposed) {
    MigrationRow row = rig.service.row(id, payment);
    assertThat(row.reasonCode()).isEqualTo(reason);
    assertThat(row.state()).as(reason).isEqualTo(state);
    assertThat(row.proposedDueAt()).as(reason).isEqualTo(proposed);
  }

  private static void assertRefused(HttpStatus status, ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.getStatusCode()).isEqualTo(status));
  }

  private static Map<UUID, MoveOutcome> all(Map<UUID, MoveOutcome> outcomes, MoveOutcome value) {
    Map<UUID, MoveOutcome> changed = new HashMap<>(outcomes);
    changed.replaceAll((id, o) -> value);
    return changed;
  }

  /** On another connection, as the scheduler's API would do it. */
  private void cancelAfterClaim(UUID payment) {
    rig.afterClaim =
        outcomes -> {
          rig.afterClaim = o -> o;
          CompletableFuture.runAsync(() -> cancel(payment)).join();
          return outcomes;
        };
  }

  /** Tries to cancel between the next claim and its write, and checks that it has to wait. */
  private CompletableFuture<Integer> cancelWhileClaimed(UUID payment) {
    var answer = new CompletableFuture<Integer>();
    rig.afterClaim =
        outcomes -> {
          rig.afterClaim = o -> o;
          var cancel = CompletableFuture.supplyAsync(() -> cancel(payment));
          assertThatThrownBy(() -> cancel.get(300, TimeUnit.MILLISECONDS))
              .isInstanceOf(TimeoutException.class);
          cancel.thenAccept(answer::complete);
          return outcomes;
        };
    return answer;
  }

  private int cancel(UUID payment) {
    return rig.jdbc
        .sql("UPDATE payment SET status = 'CANCELLED' WHERE id = ?")
        .param(payment)
        .update();
  }

  private UUID paymentInBucket(int from, int to) {
    while (true) {
      UUID id = rig.utcZone();
      int bucket = MigrationScanner.bucket(id);
      if (bucket >= from && bucket <= to) {
        return id;
      }
      rig.jdbc.sql("DELETE FROM payment WHERE id = ?").param(id).update();
    }
  }

  private Map<UUID, String> everyPayment() {
    Map<UUID, String> all = new HashMap<>();
    rig.jdbc
        .sql("SELECT id FROM payment")
        .query(UUID.class)
        .list()
        .forEach(id -> all.put(id, rig.payment(id)));
    return all;
  }

  private Map<String, Instant> runs() {
    Map<String, Instant> runs = new HashMap<>();
    rig.jdbc
        .sql("SELECT run_key, due_at FROM payment_run")
        .query(
            rs -> {
              runs.put(rs.getString(1), MigrationStore.instant(rs, "due_at"));
            });
    return runs;
  }

  private String audited(UUID payment, String action) {
    return rig.jdbc
        .sql("SELECT to_jsonb(a)::text FROM audit_log a WHERE payment_id = ? AND action = ?")
        .params(payment, action)
        .query(String.class)
        .single();
  }

  private List<String> events(UUID payment) {
    return rig.jdbc
        .sql("SELECT event_type FROM outbox_event WHERE message_key = ? ORDER BY id")
        .param(payment.toString())
        .query(String.class)
        .list();
  }
}
