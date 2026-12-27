package io.github.vtallahq.rebase.migrator.dbscan;

import io.github.vtallahq.rebase.migrator.dbscan.ColumnFinder.Found;
import io.github.vtallahq.rebase.migrator.dbscan.ColumnFinder.Kind;
import io.github.vtallahq.rebase.migrator.dbscan.ColumnFinder.TimeColumn;
import io.github.vtallahq.rebase.migrator.dbscan.ColumnFinder.ZoneColumn;
import io.github.vtallahq.rebase.migrator.dbscan.ImpactScanner.Impact;
import io.github.vtallahq.rebase.migrator.dbscan.ImpactScanner.Link;
import io.github.vtallahq.rebase.migrator.dbscan.ImpactScanner.Place;
import io.github.vtallahq.rebase.migrator.migration.TzReleases;
import io.github.vtallahq.rebase.rules.Classification;
import io.github.vtallahq.rebase.rules.Outcome;
import io.github.vtallahq.rebase.rules.TzHistory;
import java.io.PrintStream;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** {@code scan}: reports what a timezone rule change does to any PostgreSQL database. */
public final class ScanCommand {
  private final PrintStream out;

  private ScanCommand(PrintStream out) {
    this.out = out;
  }

  /** Returns the exit code: 0 for a report, 1 if the database failed, 2 for a wrong command. */
  public static int run(String[] args, Map<String, String> env, PrintStream out, PrintStream err) {
    return run(args, env, out, err, Clock.systemUTC());
  }

  static int run(
      String[] args, Map<String, String> env, PrintStream out, PrintStream err, Clock clock) {
    if (args.length == 0 || Arrays.asList(args).contains("--help")) {
      out.print(Options.USAGE);
      return args.length == 0 ? 2 : 0;
    }
    try {
      Options options = Options.parse(args, env);
      try (ReadOnlyDatabase db =
          new ReadOnlyDatabase(
              options.url(), options.user(), options.password(), options.timeout())) {
        new ScanCommand(out).report(db, options, clock.instant().truncatedTo(ChronoUnit.SECONDS));
      }
      return 0;
    } catch (IllegalArgumentException e) {
      err.println(e.getMessage());
      err.println("Run with --help for the options.");
      return 2;
    } catch (SQLException e) {
      err.println("Database error: " + oneLine(e));
      return 1;
    }
  }

  static String oneLine(SQLException e) {
    return e.getMessage().lines().findFirst().orElse("") + " (" + e.getSQLState() + ")";
  }

  private void report(ReadOnlyDatabase db, Options options, Instant now) throws SQLException {
    TzHistory history = TzReleases.history(options.from(), options.to());
    Schema schema = db.read(c -> Schema.load(c, options.schemas()));
    Found found =
        new ColumnFinder(db, history.target().zoneIds(), options.mappings(), now).find(schema);
    checkMappings(schema, options);
    ImpactScanner scanner = new ImpactScanner(db, schema, found.zones(), history, options, now);

    out.printf(
        "Timezone rules %s compared with %s, for times after %s%n",
        options.from(), options.to(), now);
    out.printf(
        "%d tables, %d time columns, %d zone columns. Read-only: nothing was changed.%n",
        schema.tables().size(), found.times().size(), found.zones().size());

    heading("Zone columns");
    found.zones().forEach(this::zone);
    if (found.zones().isEmpty()) {
      out.println("  None found.");
    }

    heading("Columns with future times");
    long affected = 0;
    int checked = 0;
    int unlinked = 0;
    long unchecked = 0;
    for (TimeColumn time : found.times()) {
      if (time.future() == 0) {
        continue;
      }
      out.printf(
          "%n  %s%n    %s; %s%n",
          time.label(),
          time.kind().description,
          time.future() < 0 ? "too slow to count" : time.future() + " in the future");
      if (time.kind() == Kind.LOCAL_TIMESTAMP) {
        out.println("    Nothing to go stale here, if it is converted each time it is used.");
        continue;
      }
      Link link = scanner.link(time);
      if (link.source() == null) {
        unlinked++;
        unchecked += Math.max(0, time.future());
        suggest(time, link.guesses());
        continue;
      }
      out.println("    Zone: " + link.source().label());
      try {
        Impact impact = scanner.measure(time, link.source());
        checked++;
        affected += impact.affected();
        impact(impact, options);
      } catch (SQLException e) {
        found.problems().add(time.label() + ": " + oneLine(e));
        out.println("    Not checked: " + oneLine(e));
      }
    }

    heading("Not examined");
    out.printf(
        "  %d time columns hold nothing in the future.%n",
        found.times().stream().filter(t -> t.future() == 0).count());
    if (!found.notExamined().isEmpty()) {
      out.println("  These types can also hold times, and this tool does not read them:");
      found.notExamined().forEach(c -> out.println("    " + c));
    }
    found.problems().forEach(p -> out.println("  Problem: " + p));

    heading("Summary");
    out.printf(
        "  %d future times in %d checked columns need a change or a decision.%n",
        affected, checked);
    if (unlinked > 0) {
      out.printf(
          "  NOT CHECKED: %d future times in %d columns, because their zone is unclear. Use --map.%n",
          unchecked, unlinked);
    }
  }

  /** A typo in --map must not pass silently as "no problem found". */
  private static void checkMappings(Schema schema, Options options) {
    for (String name : options.mappings().keySet()) {
      boolean known =
          schema.tables().stream()
              .anyMatch(
                  t ->
                      name.startsWith(t.label() + ".")
                          && t.column(name.substring(t.label().length() + 1)).isPresent());
      if (!known) {
        throw new IllegalArgumentException("--map names a column that does not exist: " + name);
      }
    }
  }

  private void heading(String text) {
    out.printf("%n%s%n", text);
  }

  private void zone(ZoneColumn z) {
    String note = z.usable() ? "" : ". Not used: these are not IANA zone IDs";
    if (z.sampled() == 0) {
      note = ". Found by name only";
    }
    out.printf(
        "  %s: %d of %d sampled values are IANA zone IDs%s%n",
        z.label(), z.valid(), z.sampled(), note);
  }

  private void suggest(TimeColumn time, List<Place> guesses) {
    if (guesses.isEmpty()) {
      out.printf(
          "    Zone: none found. If you know it: --map %s=zone-name:America/Vancouver%n",
          time.label());
      return;
    }
    out.println("    Zone: several are possible. Choose one:");
    guesses.forEach(g -> out.printf("      --map %s=zone:%s%n", time.label(), g.mapping()));
  }

  private void impact(Impact i, Options options) {
    out.printf(
        "    Checked %d%s: %d unaffected, %d wrong and repairable, %d unclear%n",
        i.checked(),
        i.truncated() ? " (stopped at --max-rows)" : "",
        i.outcomes().getOrDefault(Outcome.UNAFFECTED, 0L),
        i.outcomes().getOrDefault(Outcome.REPAIRABLE, 0L),
        i.outcomes().getOrDefault(Outcome.NEEDS_HUMAN, 0L));
    i.reasons().forEach((reason, n) -> out.printf("      %s: %d%n", reason, n));
    if (i.affected() > 0) {
      out.println(
          "    Not unaffected, by zone: "
              + i.affectedByZone().entrySet().stream()
                  .map(e -> e.getKey() + " " + e.getValue())
                  .collect(Collectors.joining(", ")));
    }
    for (Classification c : i.examples()) {
      out.printf("      e.g. %s stored %s%s%n", c.paymentId(), c.storedUtc(), meanings(c));
    }
  }

  private static String meanings(Classification c) {
    if (c.correctedUtc() != null) {
      return ", meant " + c.intendedLocal() + ", should be " + c.correctedUtc();
    }
    return c.candidates().isEmpty()
        ? ""
        : ", could mean "
            + c.candidates().stream()
                .map(m -> m.local() + " (" + String.join(" ", m.tzVersions()) + ")")
                .distinct()
                .collect(Collectors.joining(" or "));
  }
}
