package io.github.vtallahq.rebase.scheduler.config;

import java.time.zone.ZoneRulesProvider;

public final class TzdbVersion {
  private TzdbVersion() {}

  /** The tzdata release this JVM computes with, for example 2026a. */
  public static String current() {
    return ZoneRulesProvider.getVersions("America/Vancouver").lastEntry().getKey();
  }
}
