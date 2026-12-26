package io.github.vtallahq.rebase.seed;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/** Command line: fills a database with synthetic payments and writes the answer key to a file. */
public final class SeedCli {
  private static final String USAGE =
      """
      Options (all optional):
        --rows 5000   --seed 1   --as-of 2027-01-04T15:59:30Z   --target 2026f
        --key data/answer-key.csv
      Database: REBASE_DB_URL, REBASE_DB_USER, REBASE_DB_PASSWORD. The schema must exist.
      """;

  private SeedCli() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> o =
        new HashMap<>(
            Map.of(
                "rows", "5000",
                "seed", "1",
                "as-of", Generator.DEFAULT_AS_OF.toString(),
                "target", "2026f",
                "key", "data/answer-key.csv"));
    for (int i = 0; i < args.length; i += 2) {
      String name = args[i].replaceFirst("^--", "");
      if (!o.containsKey(name) || i + 1 == args.length) {
        System.err.print(USAGE);
        System.exit(2);
      }
      o.put(name, args[i + 1]);
    }
    Instant asOf = Instant.parse(o.get("as-of"));
    Dataset data =
        Generator.generate(
            Long.parseLong(o.get("seed")), Integer.parseInt(o.get("rows")), asOf, o.get("target"));
    try (Connection db =
        DriverManager.getConnection(
            env("REBASE_DB_URL", "jdbc:postgresql://localhost:5432/rebase"),
            env("REBASE_DB_USER", "rebase"),
            env("REBASE_DB_PASSWORD", ""))) {
      Loader.load(db, data);
    }
    AnswerKey.write(Path.of(o.get("key")), data.answers());

    Map<String, Integer> rows = new TreeMap<>();
    Map<String, Integer> stale = new TreeMap<>();
    for (AnswerKey.Answer a : data.answers()) {
      rows.merge(a.storageCase(), 1, Integer::sum);
      stale.merge(a.storageCase(), a.stale() ? 1 : 0, Integer::sum);
    }
    System.out.printf(
        "%d synthetic payments, %d customers%n", data.payments().size(), data.customers().size());
    rows.forEach((k, n) -> System.out.printf("  %-10s %6d rows, %5d stale%n", k, n, stale.get(k)));
    System.out.printf(
        "Start the services with REBASE_CLOCK_OFFSET=%s to begin at %s%n",
        Duration.ofSeconds(Duration.between(Instant.now(), asOf).toSeconds()), asOf);
  }

  private static String env(String name, String fallback) {
    String v = System.getenv(name);
    return v == null || v.isEmpty() ? fallback : v;
  }
}
