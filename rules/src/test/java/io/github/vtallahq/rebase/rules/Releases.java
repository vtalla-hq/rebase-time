package io.github.vtallahq.rebase.rules;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Bundled releases, compiled once per test run. */
final class Releases {
  private static final Map<String, TzRelease> LOADED = new LinkedHashMap<>();

  static {
    TzRelease.bundledVersions().forEach(v -> LOADED.put(v, TzRelease.bundled(v)));
  }

  private Releases() {}

  static TzRelease get(String version) {
    return LOADED.get(version);
  }

  static List<TzRelease> all() {
    return List.copyOf(LOADED.values());
  }

  static TzHistory history() {
    return TzHistory.of(all());
  }
}
