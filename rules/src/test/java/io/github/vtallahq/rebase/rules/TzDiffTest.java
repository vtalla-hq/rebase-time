package io.github.vtallahq.rebase.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.zone.ZoneRules;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.LongRange;
import org.junit.jupiter.api.Test;

class TzDiffTest {
  private static final Instant NOW = Instant.parse("2026-12-26T00:00:00Z");
  private static final Map<String, TzDiff.Result> DIFFS = new TreeMap<>();

  private static TzDiff.Result diff(String a, String b) {
    return DIFFS.computeIfAbsent(a + b, k -> TzDiff.compare(Releases.get(a), Releases.get(b)));
  }

  private static Set<String> zonesChangedAfterNow(String a, String b) {
    return TzDiff.compare(Releases.get(a), Releases.get(b), NOW, TzDiff.DEFAULT_TO)
        .periods()
        .stream()
        .map(TzDiff.Period::zoneId)
        .collect(Collectors.toSet());
  }

  @Test
  void findsTheZonesEachReleaseChanged() {
    assertEquals(
        Set.of("Europe/Chisinau", "Europe/Tiraspol"), zonesChangedAfterNow("2025c", "2026a"));
    assertEquals(
        Set.of("America/Vancouver", "Canada/Pacific"), zonesChangedAfterNow("2026a", "2026b"));
    assertEquals(Set.of("America/Inuvik"), zonesChangedAfterNow("2026c", "2026d"));
    assertEquals(
        Set.of("America/Winnipeg", "America/Rainy_River", "Canada/Central"),
        zonesChangedAfterNow("2026d", "2026e"));
    assertEquals(Set.of("America/Havana", "Cuba"), zonesChangedAfterNow("2026e", "2026f"));
    Set<String> july = zonesChangedAfterNow("2026b", "2026c");
    assertTrue(
        july.containsAll(Set.of("America/Edmonton", "America/Yellowknife", "Africa/Casablanca")),
        july.toString());
  }

  @Test
  void reportsATemporaryChangeWithBothEnds() {
    assertEquals(
        List.of(
            new TzDiff.Period(
                "America/Havana",
                Instant.parse("2026-11-01T05:00:00Z"),
                Instant.parse("2027-03-14T05:00:00Z"),
                ZoneOffset.ofHours(-5),
                ZoneOffset.ofHours(-4),
                false)),
        diff("2026e", "2026f").periods().stream()
            .filter(p -> p.zoneId().equals("America/Havana"))
            .toList());
  }

  @Test
  void marksAPeriodThatRunsIntoTheWindowEnd() {
    Instant to = Instant.parse("2027-01-01T00:00:00Z");
    List<TzDiff.Period> periods =
        TzDiff.compare(Releases.get("2026a"), Releases.get("2026b"), NOW, to).periods();
    assertEquals(2, periods.size());
    for (TzDiff.Period p : periods) {
      assertEquals(NOW, p.start());
      assertEquals(to, p.end());
      assertTrue(p.reachesWindowEnd());
    }
  }

  @Test
  void splitsAPeriodWhenTheSizeOfTheDisagreementChanges() {
    // Fixed offsets on one side, a one-hour step on the other: 1 h apart, then 2 h apart.
    TzRelease a = synthetic("Zone T 1:00 - X\nZone Gone 1:00 - X\n");
    TzRelease b = synthetic("Zone T 2:00 - X 2030\n 3:00 - X\nZone Fresh 1:00 - X\n");
    TzDiff.Result result = TzDiff.compare(a, b);
    assertEquals(Set.of("Gone"), result.removedZones());
    assertEquals(Set.of("Fresh"), result.addedZones());
    assertEquals("2030a", result.oldVersion());
    assertEquals(2, result.periods().size());
    assertEquals(result.periods().get(0).end(), result.periods().get(1).start());
    assertEquals(ZoneOffset.ofHours(3), result.periods().get(1).newOffset());
  }

  @Test
  void joinsAPeriodAcrossSharedTransitions() {
    // Both sides step at the same moment by different routes but keep a constant pair of offsets.
    TzRelease a = synthetic("Zone T 1:00 - X 2030\n 1:00 - Y\n");
    TzRelease b = synthetic("Zone T 1:00 1:00 X 2030\n 2:00 - Y\n");
    assertEquals(1, TzDiff.compare(a, b).periods().size());
  }

  @Test
  void refusesAnEmptyWindow() {
    TzRelease r = Releases.get("2026a");
    assertThrows(IllegalArgumentException.class, () -> TzDiff.compare(r, r, NOW, NOW));
  }

  /** The definition of a diff: offsets differ exactly when some period covers the instant. */
  @Property(tries = 5000)
  void periodsCoverExactlyTheDisagreements(
      @ForAll("pairs") List<String> pair,
      @ForAll("changedZones") String zone,
      @ForAll @LongRange(min = -5_000_000_000L, max = 4_102_444_799L) long epoch) {
    Instant at = Instant.ofEpochSecond(epoch);
    ZoneRules a = Releases.get(pair.get(0)).rules(zone).orElseThrow();
    ZoneRules b = Releases.get(pair.get(1)).rules(zone).orElseThrow();
    List<TzDiff.Period> covering =
        diff(pair.get(0), pair.get(1)).periods().stream()
            .filter(p -> p.zoneId().equals(zone) && !at.isBefore(p.start()) && at.isBefore(p.end()))
            .toList();
    if (a.getOffset(at).equals(b.getOffset(at))) {
      assertEquals(List.of(), covering);
    } else {
      assertEquals(1, covering.size());
      assertEquals(a.getOffset(at), covering.get(0).oldOffset());
      assertEquals(b.getOffset(at), covering.get(0).newOffset());
    }
  }

  @Provide
  Arbitrary<List<String>> pairs() {
    return Arbitraries.of(
        List.of("2025c", "2026f"), List.of("2026b", "2026c"), List.of("2026f", "2026a"));
  }

  @Provide
  Arbitrary<String> changedZones() {
    return Arbitraries.of(
        diff("2025c", "2026f").periods().stream().map(TzDiff.Period::zoneId).distinct().toList());
  }

  static TzRelease synthetic(String zones) {
    return TzReleaseFixtures.release("2030a", "2030-01-01 00:00:00 +0000", zones);
  }
}
