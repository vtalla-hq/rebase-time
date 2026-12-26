package io.github.vtallahq.rebase.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.vtallahq.rebase.rules.StoredPayment.LocalWithZone;
import io.github.vtallahq.rebase.rules.StoredPayment.Recurring;
import io.github.vtallahq.rebase.rules.StoredPayment.UtcWithRegion;
import io.github.vtallahq.rebase.rules.StoredPayment.UtcWithZone;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SupportingTypesTest {
  private static final Instant JAN_17Z = Instant.parse("2027-01-15T17:00:00Z");
  private static final Instant JAN_16Z = Instant.parse("2027-01-15T16:00:00Z");
  private static final Instant EARLY = Instant.parse("2026-02-01T00:00:00Z");
  private static final String VANCOUVER = "America/Vancouver";

  @Nested
  class BaselineFixes {
    private final Baselines baselines =
        new Baselines(Releases.get("2026a"), Releases.get("2026f"), RegionZones.canada());

    @Test
    void shiftsEveryShapeOfRowInAnAffectedPeriod() {
      RecurrenceRule rule =
          new RecurrenceRule(LocalDate.of(2027, 1, 15), LocalTime.of(9, 0), ChronoUnit.WEEKS, 1);
      List<StoredPayment> rows =
          List.of(
              new LocalWithZone(
                  "a", "c", EARLY, "v", LocalDateTime.of(2027, 1, 15, 9, 0), VANCOUVER, JAN_17Z),
              new UtcWithZone("b", "c", EARLY, "v", JAN_17Z, VANCOUVER),
              new UtcWithRegion("c", "c", EARLY, "v", JAN_17Z, "BC"),
              new Recurring("d", "c", EARLY, "v", rule, VANCOUVER, JAN_17Z));
      for (StoredPayment row : rows) {
        assertEquals(JAN_16Z, baselines.shift(row), row::toString);
      }
    }

    @Test
    void leavesRowsOutsideThePeriodAndRowsItCannotPlace() {
      Instant july = Instant.parse("2027-07-15T17:00:00Z");
      assertEquals(july, baselines.shift(utc(july, VANCOUVER, EARLY)));
      assertEquals(JAN_17Z, baselines.shift(utc(JAN_17Z, "Nowhere", EARLY)));
      assertEquals(JAN_17Z, baselines.shift(utc(JAN_17Z, "Fresh", EARLY)));
      assertEquals(
          JAN_17Z, baselines.shift(new UtcWithRegion("c", "c", EARLY, "v", JAN_17Z, "ZZ")));
      assertNull(baselines.shift(utc(null, VANCOUVER, EARLY)));
    }

    @Test
    void leavesAZoneTheOldReleaseHasButTheNewOneLacks() {
      Baselines dropped =
          new Baselines(
              TzDiffTest.synthetic("Zone Gone 1:00 - X\n"),
              TzDiffTest.synthetic("Zone Kept 1:00 - X\n"),
              RegionZones.canada());
      assertEquals(JAN_17Z, dropped.shift(utc(JAN_17Z, "Gone", EARLY)));
    }

    @Test
    void theCutoffSkipsNewerAndUndatedRows() {
      Instant cutoff = Releases.get("2026b").publishedAt();
      assertEquals(
          JAN_16Z,
          baselines.shiftCreatedBefore(utc(JAN_17Z, VANCOUVER, cutoff.minusSeconds(1)), cutoff));
      assertEquals(JAN_17Z, baselines.shiftCreatedBefore(utc(JAN_17Z, VANCOUVER, cutoff), cutoff));
      assertEquals(JAN_17Z, baselines.shiftCreatedBefore(utc(JAN_17Z, VANCOUVER, null), cutoff));
    }

    @Test
    void thePlainShiftBreaksRowsWrittenUnderNewRules() {
      // The point of the comparison: this 10:00 row was right, and the one-liner moves it.
      UtcWithZone alreadyRight = utc(JAN_17Z, VANCOUVER, Instant.parse("2026-12-01T00:00:00Z"));
      assertEquals(JAN_16Z, baselines.shift(alreadyRight));
    }

    private UtcWithZone utc(Instant stored, String zone, Instant writtenAt) {
      return new UtcWithZone("b", "c", writtenAt, "v", stored, zone);
    }
  }

  @Nested
  class Patterns {
    private final TzHistory history = Releases.history();
    private final RegionZones regions = RegionZones.canada();

    @Test
    void countsOnlyRowsWithACertainMeaning() {
      Instant late = Instant.parse("2026-12-01T00:00:00Z");
      LocalTime nine = LocalTime.of(9, 0);
      RecurrenceRule rule =
          new RecurrenceRule(LocalDate.of(2027, 1, 15), nine, ChronoUnit.WEEKS, 1);
      CustomerPatterns patterns =
          CustomerPatterns.from(
              List.of(
                  // Certain: local time saved, rule saved, written before 2026b, summer.
                  new LocalWithZone(
                      "1", "c", null, null, LocalDateTime.of(2027, 1, 15, 9, 0), VANCOUVER, null),
                  new Recurring("2", "c", null, null, rule, VANCOUVER, null),
                  new UtcWithZone("3", "c", EARLY, null, JAN_17Z, VANCOUVER),
                  new UtcWithZone(
                      "4", "c", late, null, Instant.parse("2027-07-15T16:00:00Z"), VANCOUVER),
                  // Not certain, or not usable.
                  new UtcWithZone("5", "c", late, null, JAN_17Z, VANCOUVER),
                  new UtcWithZone("6", "c", late, null, null, VANCOUVER),
                  new UtcWithZone("7", "c", late, null, JAN_17Z, "Nowhere"),
                  new UtcWithZone("8", null, EARLY, null, JAN_17Z, VANCOUVER),
                  new LocalWithZone("9", "c", null, null, null, VANCOUVER, null),
                  new Recurring("10", "c", null, null, null, VANCOUVER, null),
                  // A region counts for time only when it has one zone, and never names a zone.
                  new UtcWithRegion(
                      "11", "c", EARLY, null, Instant.parse("2027-01-15T16:00:00Z"), "AB"),
                  new UtcWithRegion("12", "c", EARLY, null, JAN_17Z, "BC")),
              history,
              regions);
      assertEquals(4, patterns.bookingsAt("c", VANCOUVER, nine));
      assertEquals(0, patterns.bookingsAt("c", VANCOUVER, LocalTime.of(10, 0)));
      assertEquals(1, patterns.bookingsAt("c", "America/Edmonton", nine));
      assertEquals(Map.of(VANCOUVER, 6), patterns.zonesOf("c"));
      assertEquals(Map.of(), patterns.zonesOf("nobody"));
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = ChronoUnit.class,
      names = {"DAYS", "WEEKS", "MONTHS"})
  void recurrenceMatchesAPlainEnumeration(ChronoUnit unit) {
    for (int interval : List.of(1, 2, 3)) {
      LocalDate first = LocalDate.of(2027, 8, 31);
      RecurrenceRule rule = new RecurrenceRule(first, LocalTime.NOON, unit, interval);
      var expected = new java.util.TreeSet<LocalDate>();
      for (int k = 0; k < 1200; k += interval) {
        expected.add(first.plus(k, unit));
      }
      for (LocalDate d = first.minusDays(400);
          d.isBefore(first.plusDays(1100));
          d = d.plusDays(1)) {
        LocalDate date = d;
        assertEquals(expected.contains(d), rule.occursOn(d), () -> rule + " on " + date);
      }
    }
  }

  @Test
  void recurrenceRefusesBadInput() {
    LocalDate day = LocalDate.of(2027, 1, 1);
    assertThrows(
        IllegalArgumentException.class,
        () -> new RecurrenceRule(day, LocalTime.NOON, ChronoUnit.HOURS, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RecurrenceRule(day, LocalTime.NOON, ChronoUnit.DAYS, 0));
  }

  @Test
  void everyCanadianZoneIsInTheTableAndInTheData() {
    var listed = new java.util.HashSet<String>();
    for (String region : "BC AB SK MB ON QC NB NS PE NL YT NT NU".split(" ")) {
      List<String> zones = RegionZones.canada().zonesOf(region);
      assertFalse(zones.isEmpty(), region);
      listed.addAll(zones);
    }
    for (String zone : listed) {
      assertTrue(Releases.get("2026f").rules(zone).isPresent(), zone);
    }
    // The 23 Canadian rows of zone.tab in 2026f.
    assertEquals(23, listed.size());
  }

  @Test
  void historyOrdersReleasesAndNeedsItsTarget() {
    TzRelease a = Releases.get("2026a");
    TzRelease f = Releases.get("2026f");
    TzHistory history = TzHistory.of(List.of(f, a));
    assertEquals(List.of(a, f), history.releases());
    assertEquals(f, history.target());
    assertThrows(IllegalArgumentException.class, () -> new TzHistory(List.of(a), f));
  }

  @Test
  void thresholdsMustBePositive() {
    assertThrows(IllegalArgumentException.class, () -> new ScoringRules(5, 4, 0, 3));
    assertThrows(IllegalArgumentException.class, () -> new ScoringRules(5, 4, 3, 0));
  }

  @Property
  void moreMatchingBookingsNeverLowerTheScore(@ForAll @IntRange(max = 500) int matches) {
    ScoringRules rules = ScoringRules.DEFAULT;
    assertEquals(0, rules.patternPoints(0));
    assertTrue(rules.patternPoints(matches + 1) >= rules.patternPoints(matches));
    assertTrue(rules.patternPoints(matches) <= rules.maxPatternPoints());
  }
}
