package io.github.vtallahq.rebase.migrator.migration;

import io.github.vtallahq.rebase.rules.TzHistory;
import io.github.vtallahq.rebase.rules.TzRelease;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Parsed tzdata releases. Parsing one takes long enough to be worth doing once. */
public final class TzReleases {
  private static final Map<String, TzRelease> LOADED = new ConcurrentHashMap<>();

  private TzReleases() {}

  public static List<String> versions() {
    return TzRelease.bundledVersions();
  }

  public static TzRelease get(String version) {
    return LOADED.computeIfAbsent(version, TzRelease::bundled);
  }

  /** Every release from {@code from} to {@code to}, with {@code to} as the target. */
  public static TzHistory history(String from, String to) {
    List<String> all = versions();
    int first = all.indexOf(from);
    int last = all.indexOf(to);
    if (first < 0 || last < 0 || first >= last) {
      throw new IllegalArgumentException(
          "fromTzdb must be older than toTzdb, and both one of " + String.join(", ", all));
    }
    return new TzHistory(
        all.subList(first, last + 1).stream().map(TzReleases::get).toList(), get(to));
  }
}
