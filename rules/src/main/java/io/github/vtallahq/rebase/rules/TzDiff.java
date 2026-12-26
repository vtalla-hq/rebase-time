package io.github.vtallahq.rebase.rules;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/** Finds every period in which two tzdata releases give different UTC offsets. */
public final class TzDiff {
  /** Default window. tzdata has no transitions before 1800, and rules repeat yearly by 2100. */
  public static final Instant DEFAULT_FROM = Instant.parse("1800-01-01T00:00:00Z");

  public static final Instant DEFAULT_TO = Instant.parse("2100-01-01T00:00:00Z");

  /**
   * Offsets disagree throughout [start, end). When {@code reachesWindowEnd} is true the search
   * stopped at {@code end}; the disagreement itself may go on.
   */
  public record Period(
      String zoneId,
      Instant start,
      Instant end,
      ZoneOffset oldOffset,
      ZoneOffset newOffset,
      boolean reachesWindowEnd) {}

  /** Periods sorted by zone then start, plus zone names known to just one of the releases. */
  public record Result(
      String oldVersion,
      String newVersion,
      List<Period> periods,
      Set<String> removedZones,
      Set<String> addedZones) {}

  private TzDiff() {}

  public static Result compare(TzRelease oldRelease, TzRelease newRelease) {
    return compare(oldRelease, newRelease, DEFAULT_FROM, DEFAULT_TO);
  }

  public static Result compare(
      TzRelease oldRelease, TzRelease newRelease, Instant from, Instant to) {
    if (!from.isBefore(to)) {
      throw new IllegalArgumentException("Empty window " + from + " to " + to);
    }
    List<Period> periods = new ArrayList<>();
    Set<String> removed = new TreeSet<>();
    for (String zone : oldRelease.zoneIds()) {
      Optional<ZoneRules> newRules = newRelease.rules(zone);
      if (newRules.isEmpty()) {
        removed.add(zone);
      } else {
        compare(zone, oldRelease.rules(zone).orElseThrow(), newRules.get(), from, to, periods);
      }
    }
    Set<String> added = new TreeSet<>(newRelease.zoneIds());
    added.removeAll(oldRelease.zoneIds());
    return new Result(
        oldRelease.version(), newRelease.version(), List.copyOf(periods), removed, added);
  }

  private static void compare(
      String zone, ZoneRules a, ZoneRules b, Instant from, Instant to, List<Period> out) {
    if (a.equals(b)) {
      return;
    }
    Instant at = from;
    Period open = null;
    while (at.isBefore(to)) {
      Instant next = earliest(a.nextTransition(at), b.nextTransition(at), to);
      ZoneOffset offsetA = a.getOffset(at);
      ZoneOffset offsetB = b.getOffset(at);
      if (open != null && !(open.oldOffset.equals(offsetA) && open.newOffset.equals(offsetB))) {
        out.add(open);
        open = null;
      }
      if (!offsetA.equals(offsetB)) {
        Instant start = open == null ? at : open.start;
        open = new Period(zone, start, next, offsetA, offsetB, next.equals(to));
      }
      at = next;
    }
    if (open != null) {
      out.add(open);
    }
  }

  private static Instant earliest(ZoneOffsetTransition a, ZoneOffsetTransition b, Instant limit) {
    Instant result = limit;
    for (ZoneOffsetTransition t : new ZoneOffsetTransition[] {a, b}) {
      if (t != null && t.getInstant().isBefore(result)) {
        result = t.getInstant();
      }
    }
    return result;
  }
}
