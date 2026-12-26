package io.github.vtallahq.rebase.seed;

import io.github.vtallahq.rebase.rules.TzRelease;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Local time to instant and back under a named tzdata release, the way java.time does it. */
public final class Tz {
  private static final Map<String, TzRelease> RELEASES = new ConcurrentHashMap<>();

  private Tz() {}

  static TzRelease release(String version) {
    return RELEASES.computeIfAbsent(version, TzRelease::bundled);
  }

  static ZoneRules rules(String version, String zone) {
    return release(version)
        .rules(zone)
        .orElseThrow(() -> new IllegalArgumentException(zone + " is not in " + version));
  }

  /** A skipped time moves later by the gap; a repeated one takes the earlier offset. */
  public static Instant toInstant(LocalDateTime local, String zone, String version) {
    ZoneRules rules = rules(version, zone);
    ZoneOffsetTransition t = rules.getTransition(local);
    ZoneOffset offset = t == null ? rules.getOffset(local) : t.getOffsetBefore();
    return local.toInstant(offset);
  }

  static LocalDateTime toLocal(Instant instant, String zone, String version) {
    return LocalDateTime.ofInstant(instant, rules(version, zone).getOffset(instant));
  }
}
