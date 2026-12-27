package io.github.vtallahq.rebase.chaos;

import io.github.vtallahq.rebase.seed.AnswerKey.Answer;
import io.github.vtallahq.rebase.seed.Tz;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Compares what happened with the answer key. Pure, so every kind of failure can be tested. */
final class Scorer {
  private Scorer() {}

  /**
   * How well a repair chose. {@code repaired} gives the new time of a row the repair changed, or
   * null if it left the row alone.
   */
  static Map<String, Long> repairs(
      List<Answer> answers, Function<Answer, Instant> repaired, Function<Answer, Boolean> review) {
    Map<String, Long> m =
        zeros(
            "rows",
            "stale",
            "correct_repairs",
            "wrong_repairs",
            "wrong_repairs_of_good_rows",
            "sent_to_review",
            "stale_sent_to_review",
            "stale_left_alone",
            "wrong_time_if_run");
    for (Answer a : answers) {
      Instant now = repaired.apply(a);
      add(m, "rows", true);
      add(m, "stale", a.stale());
      Instant end = now == null ? a.storedDueAt() : now;
      add(m, "wrong_time_if_run", !end.equals(a.correctDueAt()));
      if (now != null) {
        boolean right = now.equals(a.correctDueAt());
        add(m, "correct_repairs", right);
        add(m, "wrong_repairs", !right);
        add(m, "wrong_repairs_of_good_rows", !right && !a.stale());
      } else {
        boolean asked = review.apply(a);
        add(m, "sent_to_review", asked);
        add(m, "stale_sent_to_review", asked && a.stale());
        add(m, "stale_left_alone", !asked && a.stale());
      }
    }
    return m;
  }

  static Map<String, Long> migratorRepairs(List<Answer> answers, Observed o) {
    Map<String, Long> m =
        repairs(
            answers,
            a -> {
              Observed.Move move = move(a, o);
              return move != null && move.moved() ? move.proposedDueAt() : null;
            },
            a -> {
              Observed.Move move = move(a, o);
              return move != null
                  && (move.state().equals("NEEDS_REVIEW") || move.state().equals("REJECTED"));
            });
    for (Answer a : answers) {
      Observed.Move move = move(a, o);
      add(m, "overtaken", move != null && move.state().equals("OVERTAKEN"));
      add(m, "not_scanned", move == null);
      add(
          m,
          "unfinished",
          move != null && (move.state().equals("PLANNED") || move.state().equals("CLAIMED")));
    }
    return m;
  }

  /**
   * Whether money moved once, and when.
   *
   * @param seeded rows from the answer key
   * @param booked payments booked during the run, with the time they should have run at
   * @param target the release that defines the right time of later occurrences
   */
  static Map<String, Long> runs(
      List<Answer> seeded, Map<UUID, Instant> booked, Observed o, String target) {
    Map<String, Long> m =
        zeros(
            "double_runs",
            "missed_runs",
            "wrong_time_runs",
            "ran_right",
            "held_or_skipped_by_policy",
            "lost_bookings");
    Map<String, List<Observed.Run>> runs =
        o.runs().stream().collect(Collectors.groupingBy(Observed.Run::key));
    Map<String, Long> events = counts(o.paidEvents());
    Map<String, Long> ledger = counts(o.ledger());

    // Two runs, two charge events or two ledger entries for one key are each a double charge.
    for (String key : union(runs.keySet(), events.keySet(), ledger.keySet())) {
      long most =
          Math.max(
              runs.getOrDefault(key, List.of()).size(),
              Math.max(events.getOrDefault(key, 0L), ledger.getOrDefault(key, 0L)));
      m.merge("double_runs", most > 1 ? most - 1 : 0, Long::sum);
      // A run without its ledger entry took nobody's money, and the reverse has no run behind it.
      add(m, "missed_runs", !runs.containsKey(key) || !ledger.containsKey(key));
    }

    Map<UUID, Integer> firstOccurrence = new HashMap<>();
    for (Answer a : seeded) {
      firstOccurrence.put(a.paymentId(), a.occurrenceNo());
      Observed.Move move = move(a, o);
      boolean policy =
          move != null
              && move.moved()
              && ("ASK".equals(move.lateAction()) || "SKIP_NOTIFY".equals(move.lateAction()));
      expect(m, a.paymentId(), a.occurrenceNo(), a.correctDueAt(), policy, runs);
    }
    booked.forEach(
        (id, due) -> {
          firstOccurrence.put(id, 0);
          add(m, "lost_bookings", !o.payments().containsKey(id));
          expect(m, id, 0, due, false, runs);
        });

    // A payment moved after it ran is charged again under the next occurrence's key. That run key
    // is
    // new, so only its time gives it away.
    for (Observed.Run run : o.runs()) {
      Observed.Payment p = o.payments().get(run.paymentId());
      Integer first = firstOccurrence.get(run.paymentId());
      if (p == null || first == null || run.occurrenceNo() == first) {
        continue;
      }
      boolean legitimate =
          p.repeat() != null
              && run.occurrenceNo() > first
              && Tz.toInstant(
                      p.repeat().rule().dateOf(run.occurrenceNo()).atTime(p.repeat().rule().time()),
                      p.repeat().zone(),
                      target)
                  .equals(run.dueAt());
      add(m, "double_runs", !legitimate);
    }
    return m;
  }

  /** A recurring payment that ran before the scan was scanned as its next occurrence: not ours. */
  private static Observed.Move move(Answer a, Observed o) {
    Observed.Move move = o.moves().get(a.paymentId());
    return move == null || move.occurrenceNo() != a.occurrenceNo() ? null : move;
  }

  private static void expect(
      Map<String, Long> m,
      UUID id,
      int occurrence,
      Instant due,
      boolean policy,
      Map<String, List<Observed.Run>> runs) {
    List<Observed.Run> mine = runs.getOrDefault(id + ":" + occurrence, List.of());
    if (mine.isEmpty()) {
      add(m, policy ? "held_or_skipped_by_policy" : "missed_runs", true);
    } else {
      boolean right = mine.stream().allMatch(r -> r.dueAt().equals(due));
      add(m, right ? "ran_right" : "wrong_time_runs", true);
    }
  }

  private static Map<String, Long> counts(List<String> keys) {
    return keys.stream().collect(Collectors.groupingBy(k -> k, Collectors.counting()));
  }

  @SafeVarargs
  private static java.util.Set<String> union(java.util.Set<String>... sets) {
    java.util.Set<String> all = new java.util.HashSet<>();
    for (java.util.Set<String> s : sets) {
      all.addAll(s);
    }
    return all;
  }

  private static Map<String, Long> zeros(String... names) {
    Map<String, Long> m = new TreeMap<>();
    for (String n : names) {
      m.put(n, 0L);
    }
    return m;
  }

  private static void add(Map<String, Long> m, String name, boolean yes) {
    m.merge(name, yes ? 1L : 0L, Long::sum);
  }
}
