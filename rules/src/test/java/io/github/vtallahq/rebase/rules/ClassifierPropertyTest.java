package io.github.vtallahq.rebase.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.vtallahq.rebase.rules.StoredPayment.LocalWithZone;
import io.github.vtallahq.rebase.rules.StoredPayment.Recurring;
import io.github.vtallahq.rebase.rules.StoredPayment.UtcWithRegion;
import io.github.vtallahq.rebase.rules.StoredPayment.UtcWithZone;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.time.zone.ZoneRules;
import java.util.List;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Assume;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * Plays the customer and the writer: pick a local time, store it the way some release would, then
 * check the classifier either recovers the intent or hands the row over. It must never be wrong.
 */
class ClassifierPropertyTest {
  private static final Instant NOW = Instant.parse("2026-10-28T12:00:00Z");
  private static final TzHistory HISTORY = Releases.history();

  /** What a customer asked for and how the row was written. */
  record Booking(String zone, LocalDateTime local, TzRelease writer, Instant writtenAt) {
    /** Skipped times go forward and repeated times take the first pass, as java.time does. */
    Instant stored() {
      return resolve(local, writer.rules(zone).orElseThrow());
    }

    boolean clearUnderTarget() {
      return HISTORY.target().rules(zone).orElseThrow().getValidOffsets(local).size() == 1;
    }

    Instant truth() {
      return resolve(local, HISTORY.target().rules(zone).orElseThrow());
    }
  }

  private static Instant resolve(LocalDateTime local, ZoneRules rules) {
    var offsets = rules.getValidOffsets(local);
    return local.toInstant(
        offsets.isEmpty() ? rules.getTransition(local).getOffsetBefore() : offsets.get(0));
  }

  private static Classifier classifier(WriterHistory writers, List<StoredPayment> others) {
    RegionZones regions = RegionZones.canada();
    return new Classifier(
        HISTORY,
        regions,
        writers,
        CustomerPatterns.from(others, HISTORY, regions),
        ScoringRules.DEFAULT);
  }

  private static void assertNeverWrong(Booking b, Classification c) {
    if (c.outcome() != Outcome.NEEDS_HUMAN) {
      assertEquals(b.truth(), c.correctedUtc(), () -> b + " -> " + c);
    }
  }

  @Property(tries = 3000)
  void aSavedLocalTimeIsAlwaysRecovered(@ForAll("bookings") Booking b) {
    Classification c =
        classifier(WriterHistory.unknown(), List.of())
            .classify(
                new LocalWithZone("a", "c", b.writtenAt, null, b.local, b.zone, b.stored()), NOW);
    assertNeverWrong(b, c);
    if (b.clearUnderTarget()) {
      assertTrue(c.outcome() != Outcome.NEEDS_HUMAN, c::toString);
      assertEquals(b.local, c.intendedLocal());
      assertEquals(
          b.stored().equals(b.truth()) ? Outcome.UNAFFECTED : Outcome.REPAIRABLE, c.outcome());
    }
  }

  @Property(tries = 3000)
  void aRecurringRuleIsAlwaysRecovered(@ForAll("bookings") Booking b) {
    RecurrenceRule rule =
        new RecurrenceRule(LocalDate.of(2026, 1, 1), b.local.toLocalTime(), ChronoUnit.DAYS, 1);
    Classification c =
        classifier(WriterHistory.unknown(), List.of())
            .classify(new Recurring("d", "c", b.writtenAt, null, rule, b.zone, b.stored()), NOW);
    assertNeverWrong(b, c);
    if (b.clearUnderTarget()) {
      assertTrue(c.outcome() != Outcome.NEEDS_HUMAN, c::toString);
    }
  }

  @Property(tries = 3000)
  void aBareUtcRowWithoutEvidenceIsNeverWrong(@ForAll("bookings") Booking b) {
    Classification c =
        classifier(WriterHistory.unknown(), List.of())
            .classify(new UtcWithZone("b", "c", b.writtenAt, null, b.stored(), b.zone), NOW);
    assertNeverWrong(b, c);
  }

  @Property(tries = 3000)
  void aTrueWriterHistoryRecoversTheRow(@ForAll("bookings") Booking b) {
    WriterHistory writers = WriterHistory.unknown().with("v", b.writer.version());
    Classification c =
        classifier(writers, List.of())
            .classify(new UtcWithZone("b", "c", b.writtenAt, "v", b.stored(), b.zone), NOW);
    assertNeverWrong(b, c);
    boolean nearSkippedHour =
        c.evidence().stream().anyMatch(e -> e.kind() == Classification.Evidence.Kind.SKIPPED_HOUR);
    if (b.clearUnderTarget() && !nearSkippedHour) {
      assertTrue(c.outcome() != Outcome.NEEDS_HUMAN, c::toString);
    }
  }

  @Property(tries = 3000)
  void aRegionRowIsNeverWrongWhicheverZoneTheCustomerIsIn(
      @ForAll("canadianBookings") Booking b, @ForAll("regions") String region) {
    Assume.that(RegionZones.canada().zonesOf(region).contains(b.zone));
    WriterHistory writers = WriterHistory.unknown().with("v", b.writer.version());
    Classification c =
        classifier(writers, List.of())
            .classify(new UtcWithRegion("c", "c", b.writtenAt, "v", b.stored(), region), NOW);
    assertNeverWrong(b, c);
  }

  @Property(tries = 1000)
  void aRowNeverSupportsItself(@ForAll("bookings") Booking b) {
    UtcWithZone row = new UtcWithZone("b", "c", b.writtenAt, null, b.stored(), b.zone);
    Classification alone = classifier(WriterHistory.unknown(), List.of()).classify(row, NOW);
    Classification withCopies =
        classifier(WriterHistory.unknown(), List.of(row, row, row, row, row)).classify(row, NOW);
    assertEquals(alone.outcome(), withCopies.outcome());
    assertEquals(alone.correctedUtc(), withCopies.correctedUtc());
  }

  @Provide
  Arbitrary<Booking> bookings() {
    List<String> changed =
        TzDiff.compare(Releases.get("2025c"), HISTORY.target(), NOW, TzDiff.DEFAULT_TO)
            .periods()
            .stream()
            .map(TzDiff.Period::zoneId)
            .distinct()
            .toList();
    List<String> all = List.copyOf(HISTORY.target().zoneIds());
    return bookings(
        Arbitraries.frequencyOf(
            net.jqwik.api.Tuple.of(4, Arbitraries.of(changed)),
            net.jqwik.api.Tuple.of(1, Arbitraries.of(all))));
  }

  @Provide
  Arbitrary<Booking> canadianBookings() {
    return bookings(
        Arbitraries.of(
            regions()
                .allValues()
                .orElseThrow()
                .flatMap(r -> RegionZones.canada().zonesOf(r).stream())
                .distinct()
                .toList()));
  }

  @Provide
  Arbitrary<String> regions() {
    return Arbitraries.of(
        "BC", "AB", "SK", "MB", "ON", "QC", "NB", "NS", "PE", "NL", "YT", "NT", "NU");
  }

  private static Arbitrary<Booking> bookings(Arbitrary<String> zones) {
    // A third of the dates sit where clocks change, or random dates would almost never hit one.
    Arbitrary<LocalDate> dates =
        Arbitraries.oneOf(
            Arbitraries.integers().between(0, 700).map(d -> LocalDate.of(2026, 10, 30).plusDays(d)),
            Arbitraries.of(
                LocalDate.of(2026, 11, 1), LocalDate.of(2027, 3, 14), LocalDate.of(2027, 11, 7)));
    Arbitrary<LocalTime> times =
        Arbitraries.oneOf(
            Arbitraries.integers().between(0, 95).map(q -> LocalTime.MIN.plusMinutes(q * 15L)),
            Arbitraries.integers().between(0, 15).map(q -> LocalTime.MIN.plusMinutes(q * 15L)));
    return Combinators.combine(
            zones,
            dates,
            times,
            Arbitraries.of(Releases.all()),
            Arbitraries.integers().between(0, 300))
        .as(
            (zone, date, time, writer, days) -> {
              // Nobody can write with a release before it is published.
              Instant written = writer.publishedAt().plus(Duration.ofDays(days));
              return new Booking(
                  zone, date.atTime(time), writer, written.isAfter(NOW) ? NOW : written);
            });
  }
}
