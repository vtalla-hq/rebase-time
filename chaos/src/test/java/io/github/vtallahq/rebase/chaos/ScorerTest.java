package io.github.vtallahq.rebase.chaos;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vtallahq.rebase.seed.AnswerKey.Answer;
import io.github.vtallahq.rebase.seed.PaymentRow;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ScorerTest {
  private static final Instant RIGHT = Instant.parse("2027-01-04T17:00:00Z");
  private static final Instant STALE = Instant.parse("2027-01-04T18:00:00Z");
  private static final Instant NEXT_DAY = Instant.parse("2027-01-05T17:00:00Z");

  private final UUID id = UUID.randomUUID();
  private final Map<UUID, Observed.Payment> payments = new HashMap<>();
  private final List<Observed.Run> runs = new ArrayList<>();
  private final List<String> events = new ArrayList<>();
  private final List<String> ledger = new ArrayList<>();
  private final Map<UUID, Observed.Move> moves = new HashMap<>();
  private final List<Answer> key =
      List.of(
          new Answer(
              id,
              "RECURRING",
              0,
              LocalDateTime.parse("2027-01-04T10:00:00"),
              "America/Vancouver",
              RIGHT,
              STALE,
              "2026a"));

  ScorerTest() {
    PaymentRow.Repeat daily =
        new PaymentRow.Repeat("DAILY", 1, LocalDate.parse("2027-01-04"), null, LocalTime.of(10, 0));
    payments.put(
        id,
        new Observed.Payment(
            id, "SCHEDULED", null, 1, new Observed.Repeat(daily, "America/Vancouver")));
  }

  private void ran(int occurrence, Instant due) {
    Observed.Run run = new Observed.Run(id, occurrence, due);
    runs.add(run);
    events.add(run.key());
    if (!ledger.contains(run.key())) {
      ledger.add(run.key());
    }
  }

  private Map<String, Long> score() {
    return Scorer.runs(key, Map.of(), new Observed(payments, runs, events, ledger, moves), "2026f");
  }

  @Test
  void aCleanRunAndItsNextOccurrence() {
    ran(0, RIGHT);
    ran(1, NEXT_DAY);
    assertThat(score())
        .containsEntry("ran_right", 1L)
        .containsEntry("double_runs", 0L)
        .containsEntry("missed_runs", 0L)
        .containsEntry("wrong_time_runs", 0L);
  }

  @Test
  void theSameKeyTwiceIsADoubleRun() {
    ran(0, RIGHT);
    ran(0, RIGHT);
    assertThat(score()).containsEntry("double_runs", 1L);
  }

  @Test
  void aSecondChargeEventAloneIsADoubleRun() {
    ran(0, RIGHT);
    events.add(id + ":0");
    assertThat(score()).containsEntry("double_runs", 1L);
  }

  @Test
  void aMoveAfterTheRunChargesTheNextOccurrenceEarly() {
    ran(0, STALE);
    ran(1, RIGHT); // the correction meant for occurrence 0 landed on occurrence 1
    assertThat(score()).containsEntry("double_runs", 1L).containsEntry("wrong_time_runs", 1L);
  }

  @Test
  void noRunIsMissedUnlessTheLatePolicyExplainsIt() {
    assertThat(score()).containsEntry("missed_runs", 1L);
    moves.put(id, new Observed.Move(0, "VERIFIED", RIGHT, "SKIP_NOTIFY"));
    assertThat(score())
        .containsEntry("missed_runs", 0L)
        .containsEntry("held_or_skipped_by_policy", 1L);
    moves.put(id, new Observed.Move(0, "VERIFIED", RIGHT, "RUN_NOW"));
    assertThat(score()).containsEntry("missed_runs", 1L);
  }

  @Test
  void aRunWithoutItsLedgerEntryIsMissed() {
    ran(0, RIGHT);
    ledger.clear();
    assertThat(score()).containsEntry("missed_runs", 1L);
  }

  @Test
  void aConfirmedBookingThatVanishedIsLostAndMissed() {
    ran(0, RIGHT);
    Map<String, Long> m =
        Scorer.runs(
            key,
            Map.of(UUID.randomUUID(), RIGHT),
            new Observed(payments, runs, events, ledger, moves),
            "2026f");
    assertThat(m).containsEntry("lost_bookings", 1L).containsEntry("missed_runs", 1L);
  }

  private Map<String, Long> repairs(Observed.Move move) {
    moves.clear();
    if (move != null) {
      moves.put(id, move);
    }
    return Scorer.migratorRepairs(key, new Observed(payments, runs, events, ledger, moves));
  }

  @Test
  void repairsAreJudgedByTheAnswerKey() {
    assertThat(repairs(new Observed.Move(0, "VERIFIED", RIGHT, null)))
        .containsEntry("correct_repairs", 1L)
        .containsEntry("wrong_repairs", 0L);
    assertThat(repairs(new Observed.Move(0, "MOVED", STALE.plusSeconds(3600), null)))
        .containsEntry("correct_repairs", 0L)
        .containsEntry("wrong_repairs", 1L);
    assertThat(repairs(new Observed.Move(0, "NEEDS_REVIEW", null, null)))
        .containsEntry("stale_sent_to_review", 1L)
        .containsEntry("stale_left_alone", 0L);
    assertThat(repairs(new Observed.Move(0, "REJECTED", null, null)))
        .containsEntry("stale_sent_to_review", 1L);
    assertThat(repairs(new Observed.Move(0, "UNAFFECTED", null, null)))
        .containsEntry("stale_left_alone", 1L);
    assertThat(repairs(new Observed.Move(0, "PLANNED", RIGHT, null)))
        .containsEntry("unfinished", 1L);
    assertThat(repairs(new Observed.Move(1, "VERIFIED", NEXT_DAY, null)))
        .as("a move of a later occurrence says nothing about ours")
        .containsEntry("not_scanned", 1L)
        .containsEntry("wrong_repairs", 0L);
  }
}
