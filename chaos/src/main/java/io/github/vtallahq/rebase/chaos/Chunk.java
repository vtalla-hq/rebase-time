package io.github.vtallahq.rebase.chaos;

import io.github.vtallahq.rebase.rules.TzRelease;
import io.github.vtallahq.rebase.seed.AnswerKey;
import io.github.vtallahq.rebase.seed.AnswerKey.Answer;
import io.github.vtallahq.rebase.seed.Dataset;
import io.github.vtallahq.rebase.seed.Generator;
import io.github.vtallahq.rebase.seed.Loader;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/** One fresh stack, one seed, some kills, one comparison with the answer key. */
final class Chunk {
  private static final Instant AS_OF = Generator.DEFAULT_AS_OF;

  private final Options o;
  private final int number;
  private final Path dir;
  private final Map<String, Long> metrics = new TreeMap<>();
  private final long seed;
  private final Random random;
  private final String target;
  private List<Answer> answers;

  Chunk(Options o, int number, Path dir) {
    this.o = o;
    this.number = number;
    this.dir = dir;
    this.seed = o.number("seed") + number;
    this.random = new Random(seed);
    this.target = o.text("target");
  }

  /** Kills until the chunk's share is used up or no work is left. */
  Map<String, Long> withKills(int kills) throws Exception {
    long began = System.nanoTime();
    try (Stack stack =
        new Stack(Path.of(o.text("jars")), o.text("claim"), o.number("kafka-session-ms"))) {
      prepare(stack);
      Observed seen;
      Map<UUID, Instant> booked;
      try (Db db = stack.connect()) {
        booked =
            o.migrator() ? killsDuringMigration(stack, db, kills) : killsOfWorker(stack, db, kills);
        seen = db.observe();
      }
      Scorer.runs(answers, booked, seen, target).forEach((k, v) -> metrics.put("live." + k, v));
      if (o.migrator()) {
        Scorer.migratorRepairs(answers, seen).forEach((k, v) -> metrics.put("rebase." + k, v));
      }
      metrics.put("booked", (long) booked.size());
      metrics.put("runs", (long) seen.runs().size());
    }
    metrics.put("seconds", (System.nanoTime() - began) / 1_000_000_000);
    return metrics;
  }

  /** No kills: how fast rows move, and what that costs normal traffic. */
  Map<String, Long> bench() throws Exception {
    try (Stack stack =
        new Stack(Path.of(o.text("jars")), o.text("claim"), o.number("kafka-session-ms"))) {
      Api api = prepare(stack);
      Duration offset = offsetTo(AS_OF);
      stack.startScheduler(offset);
      stack.startMigrator(offset);
      stack.awaitHealthy(Stack.SCHEDULER);
      stack.awaitHealthy(Stack.MIGRATOR);
      try (Db db = stack.connect();
          Load load = new Load(stack.http, api.token, api.createCustomer(), offset, target)) {
        load.start(o.number("load"));
        Thread.sleep(15_000); // warm-up, not measured
        long quiet = System.nanoTime();
        Instant quietClock = Instant.now().plus(offset);
        Thread.sleep(20_000);
        long scan = System.nanoTime();
        Instant scanClock = Instant.now().plus(offset);
        api.createMigration(o.text("from"), target, o.number("batch"));
        Stack.waitFor("scan", 300, () -> status(db).equals("READY"));
        long move = System.nanoTime();
        api.startMigration(db.text("SELECT id FROM migration"));
        Stack.waitFor("migration", 600, () -> settled(db));
        long end = System.nanoTime();
        Instant endClock = Instant.now().plus(offset);
        long moved =
            db.number("SELECT count(*) FROM migration_row WHERE state IN ('MOVED', 'VERIFIED')");
        Thread.sleep(12_000); // let the last bookings of the window come due
        metrics.put("bench.rows_scanned", (long) answers.size());
        metrics.put("bench.scan_ms", (move - scan) / 1_000_000);
        metrics.put("bench.rows_moved", moved);
        metrics.put("bench.move_ms", (end - move) / 1_000_000);
        metrics.put("bench.completed", status(db).equals("PAUSED") ? 0L : 1L);
        latency("quiet", load, db, quiet, scan, quietClock, scanClock);
        latency("migrating", load, db, scan, end, scanClock, endClock);
      }
    }
    return metrics;
  }

  private void latency(
      String phase, Load load, Db db, long from, long to, Instant dueFrom, Instant dueTo)
      throws Exception {
    List<Long> requests =
        load.samples.stream()
            .filter(s -> s.startedNanos() >= from && s.startedNanos() < to)
            .map(Load.Sample::millis)
            .toList();
    List<Long> late =
        db.lateness(
            load.booked.entrySet().stream()
                .filter(e -> !e.getValue().isBefore(dueFrom) && e.getValue().isBefore(dueTo))
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet()));
    metrics.put("bench." + phase + "_requests", (long) requests.size());
    metrics.put("bench." + phase + "_booking_p50_ms", Load.percentile(requests, 0.5));
    metrics.put("bench." + phase + "_booking_p95_ms", Load.percentile(requests, 0.95));
    metrics.put("bench." + phase + "_payments", (long) late.size());
    metrics.put("bench." + phase + "_run_delay_p95_ms", Load.percentile(late, 0.95));
  }

  /** Schema, seed, answer key and baselines, before anything can run. */
  private Api prepare(Stack stack) throws Exception {
    stack.startInfrastructure();
    stack.startScheduler(Duration.ZERO, "REBASE_WORKER_ENABLED=false");
    stack.awaitHealthy(Stack.SCHEDULER);
    Api api = new Api(stack.http);
    Dataset data = Generator.generate(seed, o.number("rows"), AS_OF, target);
    answers = data.answers();
    // Kept for looking into a failure. The score uses the copy in memory.
    AnswerKey.write(dir.resolve("answer-key-%04d.csv".formatted(number)), answers);
    try (Db db = stack.connect()) {
      String rules = db.text("SELECT tzdb_version FROM app_release");
      if (!target.equals(rules)) {
        throw new IllegalStateException(
            "The scheduler runs tzdata " + rules + ", but the target is " + target);
      }
      stack.remove(Stack.SCHEDULER);
      Loader.load(db.connection(), data);
      List<TzRelease> releases =
          TzRelease.bundledVersions().stream()
              .sorted()
              .filter(v -> v.compareTo(o.text("from")) >= 0 && v.compareTo(target) <= 0)
              .map(TzRelease::bundled)
              .toList();
      baseline("none", Map.of());
      baseline("recompute", db.tryBaseline(Db.RECOMPUTE_LOCAL, releases));
      baseline("shift", db.tryBaseline(Db.ONE_LINE_SHIFT, releases));
      baseline("cutoff", db.tryBaseline(Db.SHIFT_WITH_CUTOFF, releases));
    }
    return api;
  }

  private void baseline(String name, Map<UUID, Instant> due) {
    Scorer.repairs(
            answers,
            a -> {
              Instant now = due.get(a.paymentId());
              return now == null || now.equals(a.storedDueAt()) ? null : now;
            },
            a -> false)
        .forEach((k, v) -> metrics.put(name + "." + k, v));
  }

  private Map<UUID, Instant> killsDuringMigration(Stack stack, Db db, int kills) throws Exception {
    Duration offset = offsetTo(AS_OF);
    stack.startScheduler(offset);
    // A short lease, or most of the chunk would be spent waiting for a dead process's rows.
    stack.startMigrator(offset, "REBASE_MIGRATOR_LEASE=3s");
    stack.awaitHealthy(Stack.SCHEDULER);
    stack.awaitHealthy(Stack.MIGRATOR);
    Api api = new Api(stack.http);
    Load load = new Load(stack.http, api.token, api.createCustomer(), offset, target);
    try {
      load.start(o.number("load"));
      api.createMigration(o.text("from"), target, o.number("batch"));
      Thread approver = Thread.ofPlatform().daemon().start(() -> approveWhenReady(stack, api));
      for (int k = 0; k < kills && !settled(db); k++) {
        String victim = random.nextBoolean() ? Stack.MIGRATOR : Stack.SCHEDULER;
        killAndRestart(stack, db, victim, offset);
      }
      stack.awaitHealthy(Stack.MIGRATOR);
      stack.awaitHealthy(Stack.SCHEDULER);
      try {
        Stack.waitFor("migration", 180, () -> settled(db));
        Stack.waitFor(
            "completion",
            180,
            () -> {
              // Again and again: a payment booked after the scan can open a new review.
              declineReviews(db, api);
              return ended(db);
            });
      } catch (IllegalStateException e) {
        throw new IllegalStateException(
            "Migration stuck in " + status(db) + "\n" + stack.logs(Stack.MIGRATOR), e);
      }
      approver.interrupt();
      boolean completed = status(db).equals("COMPLETED");
      if (!completed) {
        System.out.println(
            "Ended as " + status(db) + ": " + db.text("SELECT pause_reason FROM migration"));
      }
      metrics.put("migration_not_completed", completed ? 0L : 1L);
    } finally {
      load.close();
    }
    noteLoad(load);
    stack.remove(Stack.MIGRATOR);
    stack.remove(Stack.SCHEDULER);
    // Jump past the last payment instead of waiting for it.
    Duration later = offsetTo(horizon());
    stack.startScheduler(later);
    stack.awaitHealthy(Stack.SCHEDULER);
    drain(db, later);
    return load.booked;
  }

  private Map<UUID, Instant> killsOfWorker(Stack stack, Db db, int kills) throws Exception {
    boolean broken = !o.text("broken").equals("none");
    Duration offset = offsetTo(horizon()); // everything is due at once
    String victim = Stack.SCHEDULER;
    if (broken) {
      victim = Stack.BROKEN;
      db.execute("ALTER TABLE payment_run DROP CONSTRAINT payment_run_pkey");
      stack.startScheduler(offset, "REBASE_WORKER_ENABLED=false");
      stack.awaitHealthy(Stack.SCHEDULER);
      stack.startBrokenWorker(BrokenWorker.Mode.valueOf(o.text("broken")), offset);
    } else {
      stack.startScheduler(offset, "REBASE_WORKER_BATCH_SIZE=" + o.number("batch"));
      stack.awaitHealthy(Stack.SCHEDULER);
    }
    Api api = new Api(stack.http);
    Load load = new Load(stack.http, api.token, api.createCustomer(), offset, target);
    try {
      load.start(o.number("load"));
      for (int k = 0; k < kills; k++) {
        killAndRestart(stack, db, victim, offset);
      }
      stack.awaitHealthy(Stack.SCHEDULER);
    } finally {
      load.close();
    }
    noteLoad(load);
    // Otherwise the last bookings, due in a few seconds, would be counted as missed.
    Instant lastDue = load.booked.values().stream().max(Instant::compareTo).orElse(Instant.MIN);
    Stack.waitFor("last booking", 60, () -> Instant.now().plus(offset).isAfter(lastDue));
    drain(db, offset);
    return load.booked;
  }

  private void killAndRestart(Stack stack, Db db, String victim, Duration offset) throws Exception {
    // One time in ten the next kill lands while something is still starting up.
    if (random.nextInt(10) > 0) {
      // The victim alone: waiting for both would let the migration finish between kills.
      stack.awaitHealthy(victim.equals(Stack.BROKEN) ? Stack.SCHEDULER : victim);
    }
    if (victim.equals(Stack.BROKEN)) {
      Thread.sleep(700); // no health check; its JVM needs a moment
    }
    Thread.sleep(random.nextInt(o.number("window-ms")));
    if (o.migrator() && settled(db)) {
      return; // the last row moved first; a kill now would prove nothing about it
    }
    boolean busy = o.migrator() || unfinishedWork(db, offset) > 0;
    stack.kill(victim);
    metrics.merge("kills", 1L, Long::sum);
    metrics.merge("kills_with_work_pending", busy ? 1L : 0L, Long::sum);
    metrics.merge("kills_of_" + victim.replace("rebase-chaos-", ""), 1L, Long::sum);
    stack.restart(victim);
  }

  /** The operator's click, repeated until the migrator is alive to take it. */
  private void approveWhenReady(Stack stack, Api api) {
    try (Db db = stack.connect()) {
      while (!Thread.currentThread().isInterrupted() && !ended(db)) {
        if (status(db).equals("READY")) {
          try {
            api.startMigration(db.text("SELECT id FROM migration"));
          } catch (IOException | IllegalStateException e) {
            // killed before it could answer; ask again
          }
        }
        Thread.sleep(100);
      }
    } catch (InterruptedException e) {
      // the chunk is over
    } catch (Exception e) {
      System.err.println("Approver stopped: " + e);
    }
  }

  private void drain(Db db, Duration offset) throws Exception {
    try {
      Stack.waitFor("drain", 180, () -> unfinishedWork(db, offset) == 0);
      Stack.waitFor(
          "ledger",
          120,
          () ->
              db.number(
                      """
                      SELECT (SELECT count(DISTINCT run_key) FROM payment_run)
                          - (SELECT count(*) FROM ledger_entry)
                      """)
                  == 0);
    } catch (IllegalStateException e) {
      // Not an error here: whatever is still undone is counted as missed.
      System.out.println("Drain gave up: " + e.getMessage());
    }
  }

  private static long unfinishedWork(Db db, Duration offset) throws Exception {
    return db.number(
        """
        SELECT (SELECT count(*) FROM payment WHERE status = 'SCHEDULED' AND due_at <= ?)
            + (SELECT count(*) FROM outbox_event WHERE published_at IS NULL)
        """,
        Instant.now().plus(offset));
  }

  private static String status(Db db) throws Exception {
    return String.valueOf(db.text("SELECT status FROM migration"));
  }

  /** Every move is done. Open reviews keep a migration RUNNING until a person answers them. */
  private static boolean settled(Db db) throws Exception {
    return ended(db)
        || db.number(
                """
                SELECT count(*) FROM migration m
                WHERE status = 'RUNNING' AND rollout_percent = 100 AND NOT EXISTS (
                    SELECT 1 FROM migration_row r WHERE r.migration_id = m.id
                        AND r.state IN ('PLANNED', 'CLAIMED', 'MOVED'))
                """)
            == 1;
  }

  private static void declineReviews(Db db, Api api) throws Exception {
    String migration = db.text("SELECT id FROM migration");
    for (String payment :
        db.texts("SELECT payment_id::text FROM migration_row WHERE state = 'NEEDS_REVIEW'")) {
      try {
        api.declineReview(migration, payment);
      } catch (IllegalStateException e) {
        // It ran in the meantime. The wait for completion shows whether that was all.
      }
    }
  }

  private static boolean ended(Db db) throws Exception {
    return List.of("COMPLETED", "PAUSED", "CANCELLED").contains(status(db));
  }

  private void noteLoad(Load load) {
    metrics.put("booking_retries", load.retries.get());
    metrics.put("bookings_refused", (long) load.refused.size());
    load.refused.stream().distinct().limit(2).forEach(r -> System.out.println("Refused: " + r));
  }

  private Instant horizon() {
    return answers.stream()
        .map(a -> a.storedDueAt().isAfter(a.correctDueAt()) ? a.storedDueAt() : a.correctDueAt())
        .max(Instant::compareTo)
        .orElseThrow()
        .plus(Duration.ofDays(1));
  }

  private static Duration offsetTo(Instant start) {
    return Duration.ofSeconds(Duration.between(Instant.now(), start).toSeconds());
  }
}
