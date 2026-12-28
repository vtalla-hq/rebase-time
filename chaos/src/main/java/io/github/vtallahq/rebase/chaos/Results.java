package io.github.vtallahq.rebase.chaos;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Appends measured results to docs/RESULTS.md, with what is needed to repeat them. */
final class Results {
  private Results() {}

  /**
   * Money moved once, and nothing was left half done. Wrong repairs are reported, not hidden here.
   */
  static boolean safe(Map<String, Long> m) {
    return List.of(
            "live.double_runs",
            "live.missed_runs",
            "live.lost_bookings",
            "rebase.unfinished",
            "migration_not_completed")
        .stream()
        .allMatch(k -> get(m, k) == 0);
  }

  static String kills(Options o, Map<String, Long> m) {
    boolean migrated = o.migrator();
    StringBuilder s = new StringBuilder();
    String what =
        !o.text("broken").equals("none")
            ? "Harness check: deliberately broken worker " + o.text("broken")
            : migrated ? "Kills during a live migration" : "Kills of the scheduler alone";
    s.append("\n## ").append(what).append(" (").append(o.text("label")).append(")\n\n");
    provenance(s, o);
    s.append(
        ("%nVerdict: **%s**. %d kills in %d chunk(s) (%s), %d of them while a migration was active or"
                + " payments were due.%n%n")
            .formatted(
                safe(m) ? "no double, missed or unfinished payments" : "FAILED",
                get(m, "kills"),
                get(m, "chunks"),
                victims(m),
                get(m, "kills_with_work_pending")));
    s.append("| Payments | |\n|---|---|\n");
    line(s, "Seeded", get(m, "none.rows"));
    line(s, "Booked during the run", get(m, "booked"));
    line(s, "Double runs", get(m, "live.double_runs"));
    line(s, "Missed runs", get(m, "live.missed_runs"));
    line(s, "Bookings confirmed, then lost", get(m, "live.lost_bookings"));
    line(s, "Ran at the right time", get(m, "live.ran_right"));
    line(s, "Ran at the wrong time", get(m, "live.wrong_time_runs"));
    line(s, "Held or skipped by late policy", get(m, "live.held_or_skipped_by_policy"));
    s.append("\nRepair choices on the same rows");
    s.append(migrated ? ":" : " (no migrator in this run):").append("\n\n");
    s.append(migrated ? "| | Rebase " : "| ")
        .append("| One-line shift | Shift with cutoff | Recompute saved local times | No fix |\n");
    s.append(migrated ? "|---|---" : "|---").append("|---|---|---|---|\n");
    choice(s, m, migrated, "Stale rows", "stale");
    choice(s, m, migrated, "Correct repairs", "correct_repairs");
    choice(s, m, migrated, "Wrong repairs", "wrong_repairs");
    choice(s, m, migrated, "of those, rows that were right before", "wrong_repairs_of_good_rows");
    choice(s, m, migrated, "Sent to review", "sent_to_review");
    choice(s, m, migrated, "of those, stale", "stale_sent_to_review");
    choice(s, m, migrated, "Stale, left alone", "stale_left_alone");
    choice(s, m, migrated, "Wrong time if nobody acts further", "wrong_time_if_run");
    if (migrated) {
      s.append(
          "%nOvertaken by a run before the move: %d. Ran before the scan: %d.%n"
              .formatted(get(m, "rebase.overtaken"), get(m, "rebase.not_scanned")));
    }
    s.append(
        "\nBaselines ran as real SQL on the seeded rows and were rolled back, so they have no kill"
            + " or double-run figures. All data is synthetic, with an invented mix: see"
            + " seed/README.md.\n");
    return s.toString();
  }

  static String bench(Options o, Map<String, Long> m) {
    StringBuilder s = new StringBuilder();
    s.append("\n## Speed and cost to normal traffic (").append(o.text("label")).append(")\n\n");
    provenance(s, o);
    s.append(
        "%nOne run, no kills. The moves %s; reviews were left open.%n%n"
            .formatted(get(m, "bench.completed") == 1 ? "finished" : "DID NOT FINISH"));
    s.append("| | |\n|---|---|\n");
    line(s, "Rows scanned per second", rate(m, "bench.rows_scanned", "bench.scan_ms"));
    line(s, "Rows moved per second", rate(m, "bench.rows_moved", "bench.move_ms"));
    line(s, "Rows moved", get(m, "bench.rows_moved"));
    s.append("\n| | Quiet | Migrating | Added |\n|---|---|---|---|\n");
    for (String[] r :
        new String[][] {
          {"Booking request p50, ms", "booking_p50_ms"},
          {"Booking request p95, ms", "booking_p95_ms"},
          {"Delay from due to run p95, ms", "run_delay_p95_ms"}
        }) {
      long a = get(m, "bench.quiet_" + r[1]);
      long b = get(m, "bench.migrating_" + r[1]);
      s.append("| %s | %d | %d | %d |%n".formatted(r[0], a, b, b - a));
    }
    s.append(
        "| Booking requests measured | %d | %d | |%n"
            .formatted(get(m, "bench.quiet_requests"), get(m, "bench.migrating_requests")));
    s.append("\nThe worker polls every 500 ms, which is most of the delay from due to run.\n");
    return s.toString();
  }

  static void append(Path file, String section) throws IOException {
    if (!Files.exists(file)) {
      Files.writeString(
          file,
          "# Results\n\nEvery section was written by the harness in `chaos/`, never by hand."
              + " Newest last.\n");
    }
    Files.writeString(file, section.replace("\r\n", "\n"), StandardOpenOption.APPEND);
  }

  private static void provenance(StringBuilder s, Options o) throws RuntimeException {
    String command = System.getenv().getOrDefault("CHAOS_COMMAND", "not recorded");
    s.append("- Command: `").append(command).append("`\n");
    s.append("- Settings: `").append(o.experiment()).append("`\n");
    s.append("- Date: ")
        .append(ZonedDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z")))
        .append("\n- Code: ")
        .append(System.getenv().getOrDefault("CHAOS_COMMIT", "unknown commit"))
        .append("\n- Machine: ")
        .append(machine())
        .append("\n- Claim strategy: ")
        .append(
            !o.text("broken").equals("none")
                ? "none (broken worker)"
                : o.text("claim").equals("coarse")
                    ? "coarse baseline (one lock for the whole table)"
                    : o.text("claim") + " (locks only the payments being run or moved)")
        .append("\n");
  }

  private static String machine() {
    String cpu = "unknown CPU";
    String memory = "";
    try {
      cpu =
          Files.readAllLines(Path.of("/proc/cpuinfo")).stream()
              .filter(l -> l.startsWith("model name"))
              .map(l -> l.split(":", 2)[1].trim())
              .findFirst()
              .orElse(cpu);
      long kb =
          Long.parseLong(
              Files.readAllLines(Path.of("/proc/meminfo")).getFirst().replaceAll("\\D", ""));
      memory = ", %.1f GB for Linux".formatted(kb / 1024.0 / 1024.0);
    } catch (IOException e) {
      // not Linux
    }
    return cpu
        + ", "
        + Runtime.getRuntime().availableProcessors()
        + " threads"
        + memory
        + ", "
        + System.getProperty("os.name")
        + " "
        + System.getProperty("os.version")
        + ", shared with other work";
  }

  private static String victims(Map<String, Long> m) {
    return m.entrySet().stream()
        .filter(e -> e.getKey().startsWith("kills_of_"))
        .map(e -> e.getKey().substring("kills_of_".length()) + " " + e.getValue())
        .collect(java.util.stream.Collectors.joining(", "));
  }

  private static void choice(
      StringBuilder s, Map<String, Long> m, boolean migrated, String title, String metric) {
    s.append("| ").append(title).append(" |");
    for (String who : List.of("rebase", "shift", "cutoff", "recompute", "none")) {
      if (migrated || !who.equals("rebase")) {
        s.append(' ').append(get(m, who + "." + metric)).append(" |");
      }
    }
    s.append('\n');
  }

  private static void line(StringBuilder s, String title, Object value) {
    s.append("| ").append(title).append(" | ").append(value).append(" |\n");
  }

  private static String rate(Map<String, Long> m, String count, String ms) {
    return String.format(Locale.ROOT, "%.0f", 1000.0 * get(m, count) / Math.max(1, get(m, ms)));
  }

  private static long get(Map<String, Long> m, String key) {
    return m.getOrDefault(key, 0L);
  }
}
