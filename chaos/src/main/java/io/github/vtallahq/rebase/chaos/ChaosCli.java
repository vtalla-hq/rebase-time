package io.github.vtallahq.rebase.chaos;

import java.nio.file.Path;
import java.util.Map;

/**
 * {@code run}: kill chunks until the total is reached. {@code bench}: speed without kills. Exit
 * code 3 means the harness found a double, missed or unfinished payment.
 */
public final class ChaosCli {
  private ChaosCli() {}

  public static void main(String[] args) throws Exception {
    String command = args.length == 0 ? "" : args[0];
    switch (command) {
      case "run" -> run(new Options(args, 1));
      case "bench" -> bench(new Options(args, 1));
      case "broken-worker" -> BrokenWorker.run(BrokenWorker.Mode.valueOf(args[1]));
      default -> {
        System.err.println("Usage: run|bench [--option value]...  See chaos/README.md");
        System.exit(2);
      }
    }
  }

  private static void run(Options o) throws Exception {
    ChunkStore store = new ChunkStore(Path.of(o.text("data")), o.text("label"), o.experiment());
    int wanted = o.number("kills");
    Map<String, Long> total = store.total();
    for (int i = 0; i < o.number("chunks") && done(total) < wanted; i++) {
      int n = store.next();
      int kills = (int) Math.min(o.number("kills-per-chunk"), wanted - done(total));
      Map<String, Long> chunk = new Chunk(o, n, store.dir()).withKills(kills);
      store.save(n, chunk);
      total = store.total();
      System.out.printf(
          "Chunk %d: %d kills in %d s, %s. Total %d of %d kills.%n  %s%n",
          n,
          chunk.getOrDefault("kills", 0L),
          chunk.get("seconds"),
          Results.safe(chunk) ? "safe" : "VIOLATIONS FOUND",
          done(total),
          wanted,
          chunk);
    }
    if (done(total) >= wanted) {
      Results.append(Path.of(o.text("results")), Results.kills(o, total));
      System.out.println("Appended the total to " + o.text("results"));
    }
    if (!Results.safe(total)) {
      System.exit(3);
    }
  }

  private static void bench(Options o) throws Exception {
    Path dir = Path.of(o.text("data")).resolve("bench");
    java.nio.file.Files.createDirectories(dir);
    Map<String, Long> m = new Chunk(o, 1, dir).bench();
    System.out.println(m);
    Results.append(Path.of(o.text("results")), Results.bench(o, m));
  }

  private static long done(Map<String, Long> total) {
    return total.getOrDefault("kills", 0L);
  }
}
