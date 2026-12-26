package io.github.vtallahq.rebase.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.vtallahq.rebase.rules.Classification.Candidate;
import io.github.vtallahq.rebase.rules.Classification.Evidence;
import io.github.vtallahq.rebase.rules.Classification.Evidence.Kind;
import io.github.vtallahq.rebase.rules.StoredPayment.LocalWithZone;
import io.github.vtallahq.rebase.rules.StoredPayment.Recurring;
import io.github.vtallahq.rebase.rules.StoredPayment.UtcWithRegion;
import io.github.vtallahq.rebase.rules.StoredPayment.UtcWithZone;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class ClassifierTest {
  private static final String VANCOUVER = "America/Vancouver";
  private static final Instant NOW = Instant.parse("2026-12-26T00:00:00Z");
  private static final Instant BEFORE_2026B = Instant.parse("2026-02-01T00:00:00Z");
  private static final Instant AFTER_2026F = Instant.parse("2026-12-01T00:00:00Z");

  /** 09:00 in Vancouver under the old rules, 10:00 under the new ones. */
  private static final Instant JAN_17Z = Instant.parse("2027-01-15T17:00:00Z");

  private static final Instant JAN_16Z = Instant.parse("2027-01-15T16:00:00Z");
  private static final LocalDateTime JAN_9AM = LocalDateTime.parse("2027-01-15T09:00");

  private static Classifier classifier(WriterHistory writers, StoredPayment... others) {
    TzHistory history = Releases.history();
    RegionZones regions = RegionZones.canada();
    return new Classifier(
        history,
        regions,
        writers,
        CustomerPatterns.from(List.of(others), history, regions),
        ScoringRules.DEFAULT);
  }

  private static Classification classify(StoredPayment payment, StoredPayment... others) {
    return classifier(WriterHistory.unknown(), others).classify(payment, NOW);
  }

  private static void assertDecision(
      Classification c, Reason reason, String correctedUtc, String local) {
    assertEquals(reason, c.reason(), c::toString);
    assertEquals(correctedUtc == null ? null : Instant.parse(correctedUtc), c.correctedUtc());
    assertEquals(local == null ? null : LocalDateTime.parse(local), c.intendedLocal());
  }

  private static LocalWithZone local(String local, String zone, String stored) {
    return new LocalWithZone(
        "a1",
        "cust",
        null,
        null,
        LocalDateTime.parse(local),
        zone,
        stored == null ? null : Instant.parse(stored));
  }

  private static UtcWithZone utc(Instant stored, String zone, Instant writtenAt, String version) {
    return new UtcWithZone("b1", "cust", writtenAt, version, stored, zone);
  }

  private static UtcWithRegion region(Instant stored, String region, Instant writtenAt) {
    return new UtcWithRegion("c1", "cust", writtenAt, null, stored, region);
  }

  private static StoredPayment[] habit(int count, String time) {
    StoredPayment[] rows = new StoredPayment[count];
    for (int i = 0; i < count; i++) {
      rows[i] = local("2027-07-0" + (i + 1) + "T" + time, VANCOUVER, null);
    }
    return rows;
  }

  private static StoredPayment[] join(StoredPayment[] a, StoredPayment[] b) {
    List<StoredPayment> all = new ArrayList<>(List.of(a));
    all.addAll(List.of(b));
    return all.toArray(StoredPayment[]::new);
  }

  @Nested
  class SavedLocalTime {
    @Test
    void repairsARowStoredUnderOldRules() {
      Classification c = classify(local("2027-01-15T09:00", VANCOUVER, "2027-01-15T17:00:00Z"));
      assertDecision(c, Reason.LOCAL_TIME_KNOWN, "2027-01-15T16:00:00Z", "2027-01-15T09:00");
      assertEquals(Outcome.REPAIRABLE, c.outcome());
      assertEquals("a1", c.paymentId());
      assertEquals(JAN_17Z, c.storedUtc());
      assertEquals("stored value fits 2025c 2026a", c.evidence().get(0).detail());
    }

    @Test
    void worksOutsideCanada() {
      // Morocco: 09:00 was 08:00Z under permanent UTC+1 and is 09:00Z now.
      assertDecision(
          classify(local("2027-01-15T09:00", "Africa/Casablanca", "2027-01-15T08:00:00Z")),
          Reason.LOCAL_TIME_KNOWN,
          "2027-01-15T09:00:00Z",
          "2027-01-15T09:00");
      // Cuba's change ends in November 2027, so a row after that is fine as it is.
      assertDecision(
          classify(local("2028-01-15T09:00", "America/Havana", "2028-01-15T14:00:00Z")),
          Reason.STORED_MATCHES_TARGET,
          "2028-01-15T14:00:00Z",
          "2028-01-15T09:00");
    }

    @Test
    void leavesCorrectRowsAlone() {
      Classification c = classify(local("2027-01-15T09:00", VANCOUVER, "2027-01-15T16:00:00Z"));
      assertDecision(c, Reason.STORED_MATCHES_TARGET, "2027-01-15T16:00:00Z", "2027-01-15T09:00");
      assertEquals(Outcome.UNAFFECTED, c.outcome());
    }

    @Test
    void sendsAValueThatFitsNoReleaseToAPerson() {
      assertDecision(
          classify(local("2027-01-15T09:00", VANCOUVER, "2027-01-15T17:05:00Z")),
          Reason.STORED_MATCHES_NO_RELEASE,
          null,
          null);
    }

    @Test
    void repairsATimeOnlyTheOldRulesSkipped() {
      // Old rules jump from 02:00 to 03:00 on 2027-03-14, so 02:30 was stored as 10:30Z (03:30).
      assertDecision(
          classify(local("2027-03-14T02:30", VANCOUVER, "2027-03-14T10:30:00Z")),
          Reason.LOCAL_TIME_KNOWN,
          "2027-03-14T09:30:00Z",
          "2027-03-14T02:30");
    }

    @Test
    void repairsTheSecondPassOfATimeOnlyTheOldRulesRepeated() {
      assertDecision(
          classify(local("2027-11-07T01:30", VANCOUVER, "2027-11-07T09:30:00Z")),
          Reason.LOCAL_TIME_KNOWN,
          "2027-11-07T08:30:00Z",
          "2027-11-07T01:30");
    }

    @Test
    void acceptsEitherPassOfATimeTheTargetRepeats() {
      for (String stored : List.of("2027-11-07T05:30:00Z", "2027-11-07T06:30:00Z")) {
        assertDecision(
            classify(local("2027-11-07T01:30", "America/Toronto", stored)),
            Reason.STORED_MATCHES_TARGET,
            stored,
            "2027-11-07T01:30");
      }
    }

    @Test
    void asksWhenTheTargetRepeatsOrSkipsATimeTheOldRulesDidNot() {
      TzRelease old = TzDiffTest.synthetic("Zone T -5:00 - X\n");
      TzRelease back = later("Zone T -5:00 - X 2027 Mar 1 2:00\n -6:00 - Y\n");
      TzRelease forward = later("Zone T -5:00 - X 2027 Mar 1 2:00\n -3:30 - Y\n");
      LocalWithZone repeated = local("2027-03-01T01:30", "T", "2027-03-01T06:30:00Z");
      // The first pass keeps the old offset, so the stored value still fits.
      assertEquals(Reason.STORED_MATCHES_TARGET, classify(old, back, repeated).reason());
      TzRelease shifted = later("Zone T -4:00 - X 2027 Mar 1 2:00\n -4:30 - Y\n");
      assertDecision(
          classify(old, shifted, local("2027-03-01T01:45", "T", "2027-03-01T06:45:00Z")),
          Reason.LOCAL_TIME_REPEATED,
          null,
          null);
      TzRelease skipping = later("Zone T -4:00 - X 2027 Mar 1 2:00\n -3:00 - Y\n");
      assertDecision(
          classify(old, skipping, local("2027-03-01T02:30", "T", "2027-03-01T07:30:00Z")),
          Reason.LOCAL_TIME_SKIPPED,
          null,
          null);
      assertDecision(
          classify(old, forward, local("2027-03-01T02:30", "T", null)),
          Reason.LOCAL_TIME_SKIPPED,
          null,
          null);
      // Same question for a bare UTC value whose meaning is certain.
      assertDecision(
          classify(
              old, skipping, utc(Instant.parse("2027-03-01T07:30:00Z"), "T", BEFORE_2026B, null)),
          Reason.LOCAL_TIME_SKIPPED,
          null,
          null);
    }

    private TzRelease later(String zones) {
      return TzReleaseFixtures.release("2031a", "2031-01-01 00:00:00 +0000", zones);
    }

    private Classification classify(TzRelease old, TzRelease target, StoredPayment payment) {
      return new Classifier(
              TzHistory.of(List.of(old, target)),
              RegionZones.canada(),
              WriterHistory.unknown(),
              CustomerPatterns.none(),
              ScoringRules.DEFAULT)
          .classify(payment, NOW);
    }

    private Classification classify(StoredPayment payment) {
      return ClassifierTest.classify(payment);
    }

    @Test
    void asksWhenTheSkippedHourItselfMoved() {
      // Moldova's spring change moved from 02:00 to 03:00 local in 2026a, so 03:45 on that day
      // existed when the row was written and is skipped now.
      assertDecision(
          classify(local("2027-03-28T03:45", "Europe/Chisinau", "2027-03-28T00:45:00Z")),
          Reason.LOCAL_TIME_SKIPPED,
          null,
          null);
      // A time every release skips is as right as it ever was.
      assertDecision(
          classify(local("2027-03-14T02:30", "America/Toronto", "2027-03-14T07:30:00Z")),
          Reason.STORED_MATCHES_TARGET,
          "2027-03-14T07:30:00Z",
          "2027-03-14T02:30");
    }

    @Test
    void computesATimeThatWasNeverStoredAsUtc() {
      assertDecision(
          classify(local("2027-01-15T09:00", VANCOUVER, null)),
          Reason.NOTHING_STORED,
          "2027-01-15T16:00:00Z",
          "2027-01-15T09:00");
    }

    @Test
    void reportsMissingColumnsAndBadZones() {
      assertEquals(Reason.ZONE_UNKNOWN, classify(local("2027-01-15T09:00", null, null)).reason());
      assertEquals(
          Reason.ZONE_UNKNOWN,
          classify(local("2027-01-15T09:00", "Pacific", "2027-01-15T17:00:00Z")).reason());
      assertEquals(
          Reason.MISSING_DATA,
          classify(new LocalWithZone("x", null, null, null, null, VANCOUVER, JAN_17Z)).reason());
    }
  }

  @Nested
  class UtcAndZone {
    @Test
    void repairsARowWrittenBeforeTheRulesExisted() {
      Classification c = classify(utc(JAN_17Z, VANCOUVER, BEFORE_2026B, null));
      assertDecision(c, Reason.WRITTEN_BEFORE_CHANGE, "2027-01-15T16:00:00Z", "2027-01-15T09:00");
      assertEquals(Kind.WRITE_TIME, c.evidence().get(0).kind());
      assertEquals(JAN_9AM, c.evidence().get(0).supports());
    }

    @Test
    void aWriteTimeOlderThanEveryReleaseUsesTheOldest() {
      assertEquals(
          Reason.WRITTEN_BEFORE_CHANGE,
          classify(utc(JAN_17Z, VANCOUVER, Instant.parse("2019-01-01T00:00:00Z"), null)).reason());
    }

    @Test
    void theReleaseMomentIsTheBoundary() {
      Instant published = Releases.get("2026b").publishedAt();
      assertEquals(
          Reason.WRITTEN_BEFORE_CHANGE,
          classify(utc(JAN_17Z, VANCOUVER, published.minusSeconds(1), null)).reason());
      assertEquals(
          Reason.INSUFFICIENT_EVIDENCE,
          classify(utc(JAN_17Z, VANCOUVER, published, null)).reason());
    }

    @Test
    void leavesASummerRowAlone() {
      Classification c =
          classify(utc(Instant.parse("2027-07-15T16:00:00Z"), VANCOUVER, null, null));
      assertDecision(c, Reason.RULES_AGREE, "2027-07-15T16:00:00Z", "2027-07-15T09:00");
      assertTrue(c.evidence().get(0).detail().startsWith("write time unknown"));
    }

    @Test
    void neverGuessesWithoutEvidence() {
      Classification c = classify(utc(JAN_17Z, VANCOUVER, AFTER_2026F, "9.9"));
      assertDecision(c, Reason.INSUFFICIENT_EVIDENCE, null, null);
      assertEquals(
          List.of(JAN_9AM, JAN_9AM.plusHours(1)),
          c.candidates().stream().map(Candidate::local).toList());
      assertEquals(
          List.of(JAN_16Z, JAN_17Z), c.candidates().stream().map(Candidate::correctedUtc).toList());
      assertEquals(List.of("2025c", "2026a"), List.copyOf(c.candidates().get(0).tzVersions()));
      assertTrue(c.evidence().stream().allMatch(e -> e.points() == 0), c::toString);
    }

    @Test
    void trustsAWriterWithOneKnownRelease() {
      WriterHistory writers = WriterHistory.unknown().with("4.1", "2026a").with("4.2", "2026b");
      Classification old =
          classifier(writers).classify(utc(JAN_17Z, VANCOUVER, AFTER_2026F, "4.1"), NOW);
      assertDecision(old, Reason.INFERRED_OUTDATED, "2027-01-15T16:00:00Z", "2027-01-15T09:00");
      assertEquals(5, old.candidates().get(0).score());
      Classification current =
          classifier(writers).classify(utc(JAN_17Z, VANCOUVER, AFTER_2026F, "4.2"), NOW);
      assertDecision(current, Reason.INFERRED_CURRENT, "2027-01-15T17:00:00Z", "2027-01-15T10:00");
    }

    @Test
    void aWriterDuringARollingDeployProvesNothing() {
      Instant deploy = Instant.parse("2026-06-01T00:00:00Z");
      WriterHistory writers =
          WriterHistory.unknown()
              .with("4.1", "2026a", Instant.MIN, deploy.plus(1, ChronoUnit.HOURS))
              .with("4.1", "2026b", deploy, Instant.MAX);
      Classifier classifier = classifier(writers);
      assertEquals(
          Reason.INFERRED_OUTDATED,
          classifier
              .classify(utc(JAN_17Z, VANCOUVER, deploy.minusSeconds(1), "4.1"), NOW)
              .reason());
      assertEquals(
          Reason.INSUFFICIENT_EVIDENCE,
          classifier.classify(utc(JAN_17Z, VANCOUVER, deploy, "4.1"), NOW).reason());
      assertEquals(
          Reason.INSUFFICIENT_EVIDENCE,
          classifier.classify(utc(JAN_17Z, VANCOUVER, null, "4.1"), NOW).reason());
      assertEquals(
          Reason.INFERRED_CURRENT,
          classifier
              .classify(utc(JAN_17Z, VANCOUVER, deploy.plus(1, ChronoUnit.HOURS), "4.1"), NOW)
              .reason());
    }

    @Test
    void customerHabitDecidesAtFourBookingsAndNotThree() {
      UtcWithZone row = utc(JAN_17Z, VANCOUVER, AFTER_2026F, null);
      assertEquals(Reason.INSUFFICIENT_EVIDENCE, classify(row, habit(3, "09:00")).reason());
      Classification c = classify(row, habit(4, "09:00"));
      assertDecision(c, Reason.INFERRED_OUTDATED, "2027-01-15T16:00:00Z", "2027-01-15T09:00");
      assertDecision(
          classify(row, habit(4, "10:00")),
          Reason.INFERRED_CURRENT,
          "2027-01-15T17:00:00Z",
          "2027-01-15T10:00");
    }

    @Test
    void aCustomerWhoUsesBothTimesIsNotEvidence() {
      Classification c =
          classify(
              utc(JAN_17Z, VANCOUVER, AFTER_2026F, null),
              join(habit(8, "09:00"), habit(1, "10:00")));
      assertDecision(c, Reason.INSUFFICIENT_EVIDENCE, null, null);
    }

    @Test
    void habitsOfOtherCustomersAndZonesDoNotCount() {
      StoredPayment[] others = new StoredPayment[8];
      for (int i = 0; i < 4; i++) {
        others[i] = local("2027-07-01T09:00", "America/Edmonton", null);
        others[i + 4] =
            new LocalWithZone("o" + i, "someone else", null, null, JAN_9AM, VANCOUVER, null);
      }
      UtcWithZone row = utc(JAN_17Z, VANCOUVER, AFTER_2026F, null);
      assertEquals(Reason.INSUFFICIENT_EVIDENCE, classify(row, others).reason());
      UtcWithZone anonymous = new UtcWithZone("b", null, AFTER_2026F, null, JAN_17Z, VANCOUVER);
      assertEquals(Reason.INSUFFICIENT_EVIDENCE, classify(anonymous, habit(9, "09:00")).reason());
    }

    @Test
    void asksWhenHabitContradictsTheWriter() {
      WriterHistory writers = WriterHistory.unknown().with("4.1", "2026a");
      UtcWithZone row = utc(JAN_17Z, VANCOUVER, AFTER_2026F, "4.1");
      assertEquals(
          Reason.CONFLICTING_EVIDENCE,
          classifier(writers, habit(2, "10:00")).classify(row, NOW).reason());
      assertEquals(
          Reason.INFERRED_OUTDATED,
          classifier(writers, habit(1, "10:00")).classify(row, NOW).reason());
    }

    @Test
    void asksWhenTheWriterHistoryIsImpossible() {
      // 2026f did not exist in June, so the history or the write time is wrong.
      WriterHistory writers = WriterHistory.unknown().with("5.0", "2026f").with("5.1", "2024b");
      Instant june = Instant.parse("2026-06-01T00:00:00Z");
      assertDecision(
          classifier(writers, habit(9, "09:00"))
              .classify(utc(JAN_17Z, VANCOUVER, june, "5.0"), NOW),
          Reason.CONFLICTING_EVIDENCE,
          null,
          null);
      // A release that was never loaded says nothing either way.
      assertEquals(
          Reason.INSUFFICIENT_EVIDENCE,
          classifier(writers).classify(utc(JAN_17Z, VANCOUVER, june, "5.1"), NOW).reason());
    }

    @Test
    void asksAboutValuesJustAfterAnHourOnlyTheOldRulesSkip() {
      // 10:30Z is 03:30 under every release, but may have been typed as the skipped 02:30.
      Instant stored = Instant.parse("2027-03-14T10:30:00Z");
      Classification c = classify(utc(stored, VANCOUVER, AFTER_2026F, null));
      assertDecision(c, Reason.INSUFFICIENT_EVIDENCE, null, null);
      assertTrue(c.evidence().stream().anyMatch(e -> e.kind() == Kind.SKIPPED_HOUR));
      assertEquals(
          Reason.RULES_AGREE,
          classify(utc(stored.plusSeconds(1800), VANCOUVER, AFTER_2026F, null)).reason());
      // Toronto still skips that hour, so nothing changed for it.
      assertEquals(
          Reason.RULES_AGREE,
          classify(utc(Instant.parse("2027-03-14T07:30:00Z"), "America/Toronto", AFTER_2026F, null))
              .reason());
    }

    @Test
    void reportsMissingColumnsAndBadZones() {
      assertEquals(Reason.MISSING_DATA, classify(utc(null, VANCOUVER, null, null)).reason());
      assertEquals(Reason.ZONE_UNKNOWN, classify(utc(JAN_17Z, "PST", null, null)).reason());
    }

    @Test
    void aZoneNoPossibleWriterKnewIsReported() {
      TzRelease old = TzDiffTest.synthetic("Zone Other 1:00 - X\n");
      TzRelease target =
          TzReleaseFixtures.release("2031a", "2031-01-01 00:00:00 +0000", "Zone T 1:00 - X\n");
      Classifier classifier =
          new Classifier(
              TzHistory.of(List.of(old, target)),
              RegionZones.canada(),
              WriterHistory.unknown(),
              CustomerPatterns.none(),
              ScoringRules.DEFAULT);
      assertEquals(
          Reason.ZONE_UNKNOWN,
          classifier.classify(utc(JAN_17Z, "T", BEFORE_2026B, null), NOW).reason());
      assertEquals(
          Reason.RULES_AGREE, classifier.classify(utc(JAN_17Z, "T", null, null), NOW).reason());
    }
  }

  @Nested
  class UtcAndRegion {
    @Test
    void solvesARegionWithOneZone() {
      assertDecision(
          classify(region(Instant.parse("2027-01-15T16:00:00Z"), " ab ", BEFORE_2026B)),
          Reason.WRITTEN_BEFORE_CHANGE,
          "2027-01-15T15:00:00Z",
          "2027-01-15T09:00");
    }

    @Test
    void asksWhenThePeaceRegionWouldReadItDifferently() {
      // Vancouver changed; Dawson Creek was already on UTC-7 all year.
      Classification c = classify(region(JAN_17Z, "BC", BEFORE_2026B));
      assertDecision(c, Reason.REGION_SPANS_ZONES, null, null);
      assertTrue(
          c.candidates().stream()
              .map(Candidate::zoneId)
              .collect(Collectors.toSet())
              .containsAll(List.of(VANCOUVER, "America/Dawson_Creek")));
    }

    @Test
    void asksAboutNorthwesternOntario() {
      assertDecision(
          classify(region(Instant.parse("2027-01-15T14:00:00Z"), "ON", BEFORE_2026B)),
          Reason.REGION_SPANS_ZONES,
          null,
          null);
    }

    @Test
    void leavesARowAloneWhenNoZoneInTheRegionChanged() {
      // July: every Ontario zone keeps its offset, though they read the clock differently.
      Classification summer =
          classify(region(Instant.parse("2027-07-15T14:00:00Z"), "ON", BEFORE_2026B));
      assertDecision(summer, Reason.RULES_AGREE, "2027-07-15T14:00:00Z", null);
      assertNull(summer.zoneId());
      // Both zones in the region read this one the same way.
      assertDecision(
          classify(region(Instant.parse("2027-01-15T13:00:00Z"), "NS", BEFORE_2026B)),
          Reason.RULES_AGREE,
          "2027-01-15T13:00:00Z",
          "2027-01-15T09:00");
    }

    @Test
    void usesTheCustomersOwnZoneOnceItIsWellSupported() {
      UtcWithRegion row = region(JAN_17Z, "BC", BEFORE_2026B);
      assertEquals(Reason.REGION_SPANS_ZONES, classify(row, habit(2, "12:00")).reason());
      Classification c = classify(row, habit(3, "12:00"));
      assertDecision(c, Reason.WRITTEN_BEFORE_CHANGE, "2027-01-15T16:00:00Z", "2027-01-15T09:00");
      assertEquals(VANCOUVER, c.zoneId());
      assertEquals(Kind.CUSTOMER_ZONE, c.evidence().get(0).kind());
    }

    @Test
    void ignoresAMixedOrOutOfRegionCustomerZone() {
      UtcWithRegion bc = region(JAN_17Z, "BC", BEFORE_2026B);
      StoredPayment[] mixed =
          join(
              habit(5, "12:00"),
              new StoredPayment[] {local("2027-07-01T12:00", "America/Creston", null)});
      assertEquals(Reason.REGION_SPANS_ZONES, classify(bc, mixed).reason());
      UtcWithRegion ontario = region(JAN_17Z, "ON", BEFORE_2026B);
      assertEquals(Reason.REGION_SPANS_ZONES, classify(ontario, habit(5, "12:00")).reason());
      UtcWithRegion anonymous = new UtcWithRegion("c", null, BEFORE_2026B, null, JAN_17Z, "BC");
      assertEquals(Reason.REGION_SPANS_ZONES, classify(anonymous, habit(5, "12:00")).reason());
    }

    @Test
    void reportsMissingColumnsAndUnknownRegions() {
      assertEquals(Reason.REGION_UNKNOWN, classify(region(JAN_17Z, "ZZ", null)).reason());
      assertEquals(Reason.REGION_UNKNOWN, classify(region(JAN_17Z, null, null)).reason());
      assertEquals(Reason.MISSING_DATA, classify(region(null, "BC", null)).reason());
    }

    /** Two zones with one shared answer: the zone stays open, the repair does not. */
    @Test
    void repairsWhenEveryZoneGivesTheSameAnswer() {
      TzHistory history = Releases.history();
      RegionZones both =
          new RegionZones(
              java.util.Map.of(
                  "West", List.of("America/Edmonton", "America/Yellowknife"),
                  "Shifted", List.of("America/Edmonton", VANCOUVER)));
      Classifier classifier =
          new Classifier(
              history,
              both,
              WriterHistory.unknown(),
              CustomerPatterns.none(),
              ScoringRules.DEFAULT);
      assertDecision(
          classifier.classify(region(JAN_16Z, "WEST", BEFORE_2026B), NOW),
          Reason.WRITTEN_BEFORE_CHANGE,
          "2027-01-15T15:00:00Z",
          "2027-01-15T09:00");
      // Same corrected moment, but 09:00 in one zone and 08:00 in the other: a person decides.
      assertDecision(
          classifier.classify(region(JAN_16Z, "shifted", BEFORE_2026B), NOW),
          Reason.REGION_SPANS_ZONES,
          null,
          null);
    }
  }

  @Nested
  class RecurringRules {
    private Recurring monthly(String first, String time, String zone, String stored) {
      return new Recurring(
          "d1",
          "cust",
          null,
          null,
          new RecurrenceRule(LocalDate.parse(first), LocalTime.parse(time), ChronoUnit.MONTHS, 1),
          zone,
          stored == null ? null : Instant.parse(stored));
    }

    @Test
    void repairsTheNextRun() {
      assertDecision(
          classify(monthly("2026-01-31", "09:00", VANCOUVER, "2027-02-28T17:00:00Z")),
          Reason.LOCAL_TIME_KNOWN,
          "2027-02-28T16:00:00Z",
          "2027-02-28T09:00");
    }

    @Test
    void findsTheOccurrenceWhenTheUtcDateDiffers() {
      // 20:00 on the 14th in Vancouver is already the 15th in UTC.
      assertDecision(
          classify(monthly("2026-01-14", "20:00", VANCOUVER, "2027-01-15T04:00:00Z")),
          Reason.LOCAL_TIME_KNOWN,
          "2027-01-15T03:00:00Z",
          "2027-01-14T20:00");
      assertEquals(
          Reason.STORED_MATCHES_TARGET,
          classify(monthly("2026-01-15", "08:00", "Pacific/Auckland", "2027-01-14T19:00:00Z"))
              .reason());
    }

    @Test
    void asksWhenTheNextRunIsNotAnOccurrence() {
      assertEquals(
          Reason.STORED_MATCHES_NO_RELEASE,
          classify(monthly("2026-01-31", "09:00", VANCOUVER, "2027-02-27T17:00:00Z")).reason());
      assertEquals(
          Reason.STORED_MATCHES_NO_RELEASE,
          classify(monthly("2026-01-28", "09:00", VANCOUVER, "2027-02-28T12:00:00Z")).reason());
    }

    @Test
    void aRuleWithNothingExpandedCannotBeStale() {
      Classification c = classify(monthly("2026-01-28", "09:00", VANCOUVER, null));
      assertDecision(c, Reason.NOTHING_STORED, null, null);
      assertFalse(c.correctedTimePassed());
    }

    @Test
    void reportsMissingColumnsAndBadZones() {
      assertEquals(
          Reason.ZONE_UNKNOWN,
          classify(monthly("2026-01-28", "09:00", null, "2027-02-28T17:00:00Z")).reason());
      assertEquals(
          Reason.MISSING_DATA,
          classify(new Recurring("d", "cust", null, null, null, VANCOUVER, JAN_17Z)).reason());
    }
  }

  @Test
  void flagsACorrectedTimeThatHasAlreadyPassed() {
    LocalWithZone row = local("2027-01-15T09:00", VANCOUVER, "2027-01-15T17:00:00Z");
    Classifier classifier = classifier(WriterHistory.unknown());
    assertFalse(classifier.classify(row, JAN_16Z.minusSeconds(1)).correctedTimePassed());
    Classification late = classifier.classify(row, JAN_16Z);
    assertTrue(late.correctedTimePassed());
    assertDecision(late, Reason.LOCAL_TIME_KNOWN, "2027-01-15T16:00:00Z", "2027-01-15T09:00");
  }

  @Test
  void leavesRowsThatAreAlreadyDueToTheWorker() {
    LocalWithZone row = local("2027-01-15T09:00", VANCOUVER, "2027-01-15T17:00:00Z");
    Classification c = classifier(WriterHistory.unknown()).classify(row, JAN_17Z);
    assertDecision(c, Reason.ALREADY_DUE, null, null);
    assertFalse(c.correctedTimePassed());
  }

  @Test
  void aClassificationCannotContradictItself() {
    assertThrows(
        IllegalArgumentException.class, () -> decision(Reason.INSUFFICIENT_EVIDENCE, JAN_16Z));
    assertThrows(IllegalArgumentException.class, () -> decision(Reason.LOCAL_TIME_KNOWN, null));
  }

  private static Classification decision(Reason reason, Instant corrected) {
    List<Evidence> none = List.of();
    return new Classification("x", reason, JAN_17Z, corrected, null, null, false, List.of(), none);
  }
}
