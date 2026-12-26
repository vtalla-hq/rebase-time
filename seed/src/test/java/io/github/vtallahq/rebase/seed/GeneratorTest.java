package io.github.vtallahq.rebase.seed;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GeneratorTest {
  private static final Instant AS_OF = Generator.DEFAULT_AS_OF;
  private static final Dataset DATA = Generator.generate(7, 6000, AS_OF, "2026f");
  private static final Map<UUID, PaymentRow> ROWS = new HashMap<>();

  static {
    DATA.payments().forEach(p -> ROWS.put(p.id(), p));
  }

  private static long count(Predicate<AnswerKey.Answer> p) {
    return DATA.answers().stream().filter(p).count();
  }

  @Test
  void sameSeedGivesTheSameDataAndAnotherSeedDoesNot() {
    assertThat(Generator.generate(7, 500, AS_OF, "2026f"))
        .isEqualTo(Generator.generate(7, 500, AS_OF, "2026f"));
    assertThat(Generator.generate(8, 500, AS_OF, "2026f").answers())
        .isNotEqualTo(Generator.generate(7, 500, AS_OF, "2026f").answers());
  }

  @Test
  void knownVancouverExampleConvertsAsTheReleasesSay() {
    LocalDateTime nine = LocalDateTime.parse("2027-01-15T09:00:00");
    assertThat(Tz.toInstant(nine, "America/Vancouver", "2026a")).isEqualTo("2027-01-15T17:00:00Z");
    assertThat(Tz.toInstant(nine, "America/Vancouver", "2026b")).isEqualTo("2027-01-15T16:00:00Z");
  }

  @Test
  void conversionTreatsGapsAndOverlapsLikeJavaTime() {
    // Toronto's 2027 changes are the same in every release, so the JVM is an independent check.
    for (String local : List.of("2027-03-14T02:30:00", "2027-11-07T01:30:00")) {
      LocalDateTime l = LocalDateTime.parse(local);
      assertThat(Tz.toInstant(l, "America/Toronto", "2026f"))
          .isEqualTo(ZonedDateTime.of(l, ZoneId.of("America/Toronto")).toInstant());
    }
  }

  @Test
  void everyStorageCaseHasStaleAndFreshRows() {
    for (String c : List.of("LOCAL_ZONE", "UTC_ZONE", "UTC_ONLY", "RECURRING")) {
      assertThat(count(a -> a.storageCase().equals(c) && a.stale())).as(c + " stale").isPositive();
      assertThat(count(a -> a.storageCase().equals(c) && !a.stale())).as(c).isPositive();
    }
  }

  @Test
  void hardSituationsArePresent() {
    assertThat(count(a -> !a.correctDueAt().isAfter(AS_OF))).as("already passed").isPositive();
    assertThat(count(a -> a.storedDueAt().isBefore(AS_OF.plusSeconds(1200))))
        .as("about to run")
        .isPositive();
    assertThat(count(a -> a.intendedZone().equals("Africa/Casablanca") && a.stale())).isPositive();
    assertThat(count(a -> a.intendedZone().equals("America/Havana") && a.stale())).isPositive();
    assertThat(
            count(
                a ->
                    Tz.rules("2025c", a.intendedZone())
                        .getValidOffsets(a.intendedLocal())
                        .isEmpty()))
        .as("skipped local time")
        .isPositive();
    assertThat(
            count(
                a ->
                    Tz.rules("2025c", a.intendedZone()).getValidOffsets(a.intendedLocal()).size()
                        == 2))
        .as("repeated local time")
        .isPositive();
    assertThat(DATA.payments()).anyMatch(p -> p.rowVersion() == 2 && p.occurrenceNo() == 0);
  }

  @Test
  void oneAppVersionCanHaveWrittenUnderSeveralReleases() {
    Map<String, java.util.Set<String>> seen = new HashMap<>();
    for (AnswerKey.Answer a : DATA.answers()) {
      seen.computeIfAbsent(
              ROWS.get(a.paymentId()).writerAppVersion(), v -> new java.util.HashSet<>())
          .add(a.writerTzdbVersion());
    }
    assertThat(seen.get("mobile-3.4").size()).isGreaterThan(2);
    assertThat(seen.get("batch-1.9")).containsExactlyInAnyOrder("2025c", "2026e");
  }

  @Test
  void nobodyWritesWithRulesThatWereNotPublishedYet() {
    for (AnswerKey.Answer a : DATA.answers()) {
      PaymentRow row = ROWS.get(a.paymentId());
      assertThat(row.writtenAt()).isBefore(AS_OF);
      assertThat(Tz.release(a.writerTzdbVersion()).publishedAt()).isBefore(row.writtenAt());
    }
  }

  @Test
  void theKeyAgreesWithTheRow() {
    for (AnswerKey.Answer a : DATA.answers()) {
      PaymentRow row = ROWS.get(a.paymentId());
      assertThat(row.dueAt()).isEqualTo(a.storedDueAt()).isAfter(AS_OF);
      if (row.localDateTime() != null) {
        assertThat(row.localDateTime()).isEqualTo(a.intendedLocal());
      }
      if (row.repeat() != null) {
        assertThat(row.repeat().dateOf(row.occurrenceNo()).atTime(row.repeat().time()))
            .isEqualTo(a.intendedLocal());
      }
    }
  }

  @Test
  void theRowTypeCannotCarryTheAnswer() {
    assertThat(Arrays.stream(PaymentRow.class.getRecordComponents()).map(c -> c.getName()))
        .noneMatch(n -> n.toLowerCase().matches(".*(tzdb|intended|correct|meant).*"));
    // Bare UTC rows must not hint at the zone either.
    assertThat(DATA.payments())
        .filteredOn(p -> p.storageCase().equals("UTC_ONLY"))
        .allMatch(p -> p.zoneId() == null && p.localDateTime() == null);
  }

  @Test
  void answerKeySurvivesTheFile(@TempDir Path dir) throws Exception {
    Path file = dir.resolve("nested/answer-key.csv");
    AnswerKey.write(file, DATA.answers());
    assertThat(AnswerKey.read(file)).isEqualTo(DATA.answers());
    assertThat(Files.readAllLines(file).getFirst()).isEqualTo(AnswerKey.HEADER);
  }
}
