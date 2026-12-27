package io.github.vtallahq.rebase.chaos;

import java.util.LinkedHashMap;
import java.util.Map;

/** Command-line settings. Unknown names are an error, so a typo cannot quietly run the default. */
final class Options {
  private final Map<String, String> values = new LinkedHashMap<>();

  Options(String[] args, int from) {
    values.put("label", "run");
    values.put("kills", "10");
    values.put("kills-per-chunk", "10");
    values.put("chunks", "1");
    values.put("rows", "3000");
    values.put("seed", "1000");
    values.put("claim", "coarse");
    values.put("migrator", "on");
    values.put("broken", "none");
    values.put("batch", "2");
    values.put("load", "20");
    values.put("window-ms", "1500");
    values.put("kafka-session-ms", "6000");
    values.put("from", "2025c");
    values.put("target", "2026f");
    values.put("jars", ".");
    values.put("data", "data/chaos");
    values.put("results", "docs/RESULTS.md");
    for (int i = from; i < args.length; i += 2) {
      String name = args[i].replaceFirst("^--", "");
      if (!values.containsKey(name) || i + 1 == args.length) {
        throw new IllegalArgumentException("Bad option " + args[i] + ". Known: " + values.keySet());
      }
      values.put(name, args[i + 1]);
    }
  }

  String text(String name) {
    return values.get(name);
  }

  int number(String name) {
    return Integer.parseInt(values.get(name));
  }

  boolean migrator() {
    return text("migrator").equals("on");
  }

  /** What must stay the same for chunks to be added together. */
  String experiment() {
    StringBuilder s = new StringBuilder();
    for (String name :
        new String[] {
          "rows",
          "seed",
          "claim",
          "migrator",
          "broken",
          "batch",
          "load",
          "window-ms",
          "kafka-session-ms",
          "kills-per-chunk",
          "from",
          "target"
        }) {
      s.append(name).append('=').append(values.get(name)).append(' ');
    }
    return s.toString().trim();
  }
}
