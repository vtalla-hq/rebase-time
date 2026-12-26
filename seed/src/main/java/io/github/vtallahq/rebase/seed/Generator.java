package io.github.vtallahq.rebase.seed;

import io.github.vtallahq.rebase.rules.TzRelease;
import io.github.vtallahq.rebase.seed.Fleet.Rollout;
import io.github.vtallahq.rebase.seed.Fleet.Writer;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.time.zone.ZoneOffsetTransition;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Invents payments the way a bank with several applications and a long history might have stored
 * them. Every share below is an assumption, listed in seed/README.md. None comes from a real
 * company.
 */
public final class Generator {
  /** Shortly before 9:00 in Vancouver, so payments come due while a run is in progress. */
  public static final Instant DEFAULT_AS_OF = Instant.parse("2027-01-04T15:59:30Z");

  private static final Instant EPOCH = Instant.parse("2025-12-20T00:00:00Z");

  /** Region, share of customers, then zones with their share inside the region. */
  private record Region(String code, int weight, Map<String, Integer> zones) {}

  private static final List<Region> REGIONS =
      List.of(
          new Region(
              "BC",
              30,
              ordered(
                  "America/Vancouver", 90,
                  "America/Edmonton", 4,
                  "America/Dawson_Creek", 4,
                  "America/Creston", 1,
                  "America/Fort_Nelson", 1)),
          new Region("AB", 21, ordered("America/Edmonton", 100)),
          new Region("MB", 11, ordered("America/Winnipeg", 100)),
          new Region(
              "ON",
              14,
              ordered("America/Toronto", 93, "America/Winnipeg", 5, "America/Atikokan", 2)),
          new Region("QC", 6, ordered("America/Toronto", 98, "America/Halifax", 2)),
          new Region("SK", 4, ordered("America/Regina", 94, "America/Edmonton", 6)),
          new Region("NT", 3, ordered("America/Edmonton", 75, "America/Inuvik", 25)),
          new Region("NS", 2, ordered("America/Halifax", 100)),
          new Region("NL", 1, ordered("America/St_Johns", 95, "America/Goose_Bay", 5)),
          new Region("MA", 5, ordered("Africa/Casablanca", 100)),
          // Not in region_zone, as an unmapped legacy region would be.
          new Region("CU", 3, ordered("America/Havana", 100)));

  /** Older names that legacy rows still carry. */
  private static final Map<String, List<String>> ALIASES =
      Map.of(
          "America/Vancouver", List.of("Canada/Pacific"),
          "America/Edmonton", List.of("Canada/Mountain", "America/Yellowknife"),
          "America/Winnipeg", List.of("Canada/Central"),
          "America/Havana", List.of("Cuba"));

  private static final Map<LocalTime, Integer> POPULAR_TIMES =
      ordered(
          LocalTime.of(9, 0), 24,
          LocalTime.of(8, 0), 14,
          LocalTime.of(10, 0), 12,
          LocalTime.of(12, 0), 11,
          LocalTime.of(0, 0), 9,
          LocalTime.of(17, 0), 9,
          LocalTime.of(7, 30), 6,
          LocalTime.of(13, 0), 5,
          LocalTime.of(18, 30), 5,
          LocalTime.of(23, 0), 5);

  /** A customer plus the private facts that shape their bookings. */
  private record Person(Customer row, String homeZone, List<LocalTime> usual, double loyalty) {}

  private enum App {
    WEB,
    MOBILE,
    BATCH,
    PARTNER
  }

  private final Random random;
  private final Instant asOf;
  private final String target;
  private final Map<App, Fleet> fleets;

  private Generator(long seed, Instant asOf, String target) {
    this.random = new Random(seed);
    this.asOf = asOf;
    this.target = target;
    this.fleets = fleets();
  }

  /**
   * @param asOf the clock at the start of the run; every stored time is later
   * @param target the release that defines the right answers
   */
  public static Dataset generate(long seed, int rows, Instant asOf, String target) {
    return new Generator(seed, asOf, target).run(rows);
  }

  private Map<App, Fleet> fleets() {
    Fleet web =
        Fleet.bundled(
            random,
            4,
            new Rollout("web-8.0", "2025-12-15", "2025c"),
            new Rollout("web-8.1", "2026-05-11", "2026b"),
            new Rollout("web-8.2", "2026-08-17", "2026c"),
            new Rollout("web-8.3", "2026-10-19", "2026e"),
            new Rollout("web-8.4", "2026-11-16", "2026f"));
    web.patchByHand(3, "2026-07-20", "2026c");
    Fleet mobile =
        Fleet.hostPatched(
            random,
            5,
            TzRelease.bundledVersions().stream().sorted().toList(),
            asOf,
            new Rollout("mobile-3.4", "2025-12-15", null),
            new Rollout("mobile-3.5", "2026-09-07", null));
    Fleet batch =
        Fleet.bundled(
            random,
            1,
            new Rollout("batch-1.9", "2025-12-15", "2025c"),
            new Rollout("batch-1.9", "2026-12-14", "2026e"));
    Fleet partner =
        Fleet.bundled(
            random,
            2,
            new Rollout("partner-2.2", "2025-12-15", "2025c"),
            new Rollout("partner-2.3", "2026-10-05", "2026d"));
    return Map.of(App.WEB, web, App.MOBILE, mobile, App.BATCH, batch, App.PARTNER, partner);
  }

  /** What the team could look up: lock files for web, host logs for the current mobile version. */
  private List<AppRelease> knownReleases() {
    return Stream.of(
            new AppRelease("web-8.0", "2025c", Instant.parse("2025-12-15T00:00:00Z")),
            new AppRelease("web-8.1", "2026b", Instant.parse("2026-05-11T00:00:00Z")),
            new AppRelease("web-8.2", "2026c", Instant.parse("2026-08-17T00:00:00Z")),
            new AppRelease("web-8.3", "2026e", Instant.parse("2026-10-19T00:00:00Z")),
            new AppRelease("web-8.4", "2026f", Instant.parse("2026-11-16T00:00:00Z")),
            new AppRelease("partner-2.3", "2026d", Instant.parse("2026-10-05T00:00:00Z")))
        .collect(
            () -> new ArrayList<>(fleets.get(App.MOBILE).observed("mobile-3.5", asOf)),
            List::add,
            List::addAll);
  }

  private Dataset run(int rows) {
    List<Person> people = new ArrayList<>();
    List<Person> tickets = new ArrayList<>(); // busier customers hold more tickets
    for (int i = 1; i <= Math.max(1, rows / 5); i++) {
      Person p = person(i);
      people.add(p);
      int activity = 1 + (int) Math.min(19, -4 * Math.log(1 - random.nextDouble()));
      for (int t = 0; t < activity; t++) {
        tickets.add(p);
      }
    }
    List<PaymentRow> payments = new ArrayList<>(rows);
    List<AnswerKey.Answer> answers = new ArrayList<>(rows);
    while (payments.size() < rows) {
      Situation situation = situation();
      // Most tries at a rare situation don't fit the customer drawn, so keep drawing.
      while (!tryPayment(
          tickets.get(random.nextInt(tickets.size())), situation, payments, answers)) {
        continue;
      }
    }
    return new Dataset(
        people.stream().map(Person::row).toList(), payments, knownReleases(), answers);
  }

  private Person person(int n) {
    Region region =
        pick(
            REGIONS.stream()
                .collect(
                    LinkedHashMap::new, (m, r) -> m.put(r, r.weight()), LinkedHashMap::putAll));
    String home = pick(region.zones());
    List<LocalTime> usual;
    double loyalty;
    int habit = random.nextInt(100);
    if (habit < 45) { // one usual time, rarely anything else
      usual = List.of(pick(POPULAR_TIMES));
      loyalty = 0.9;
    } else if (habit < 70) { // two usual times
      usual = List.of(pick(POPULAR_TIMES), pick(POPULAR_TIMES));
      loyalty = 0.85;
    } else { // no habit
      usual = List.of(pick(POPULAR_TIMES));
      loyalty = 0;
    }
    Instant created = EPOCH.minus(Duration.ofHours(random.nextInt(3 * 365 * 24)));
    return new Person(
        new Customer(uuid(), "Synthetic customer " + n, region.code(), created),
        home,
        usual,
        loyalty);
  }

  private enum Situation {
    ORDINARY,
    /** The right time is already behind us, the stored one is not. */
    ALREADY_PASSED,
    /** Due within minutes of the start, so the worker and a repair want it at once. */
    ABOUT_TO_RUN,
    /** Inside an hour that some release skips or repeats. */
    CLOCK_CHANGE
  }

  private Situation situation() {
    int s = random.nextInt(1000);
    return s < 30
        ? Situation.ALREADY_PASSED
        : s < 90 ? Situation.ABOUT_TO_RUN : s < 110 ? Situation.CLOCK_CHANGE : Situation.ORDINARY;
  }

  private boolean tryPayment(
      Person person,
      Situation situation,
      List<PaymentRow> payments,
      List<AnswerKey.Answer> answers) {
    App app = pick(ordered(App.WEB, 45, App.MOBILE, 30, App.BATCH, 10, App.PARTNER, 15));
    String storage =
        switch (app) {
          case WEB -> percent(68) ? "LOCAL_ZONE" : "RECURRING";
          case MOBILE -> percent(88) ? "UTC_ZONE" : "RECURRING";
          case BATCH -> "UTC_ONLY";
          case PARTNER -> percent(70) ? "UTC_ZONE" : "UTC_ONLY";
        };
    String zone = person.homeZone();
    if (!storage.equals("UTC_ONLY")) {
      if (percent(4)) { // booking for somewhere else
        zone = pick(REGIONS.get(random.nextInt(REGIONS.size())).zones());
      }
      if (ALIASES.containsKey(zone) && percent(app == App.WEB ? 3 : 12)) {
        List<String> names = ALIASES.get(zone);
        zone = names.get(random.nextInt(names.size()));
      }
    }

    LocalDateTime meant = meant(person, zone, situation);
    if (meant == null) {
      return false;
    }
    PaymentRow.Repeat repeat = null;
    int occurrence = 0;
    if (storage.equals("RECURRING")) {
      Rule rule = rule(meant);
      repeat = rule.repeat();
      occurrence = rule.occurrence();
      if (!repeat.dateOf(occurrence).equals(meant.toLocalDate())) {
        return false; // the 31st of a short month
      }
    }

    Instant written;
    Writer writer;
    long rowVersion = 1;
    if (occurrence > 0) {
      // Written when the previous occurrence ran, by the old batch system.
      Instant previous =
          Tz.toInstant(repeat.dateOf(occurrence - 1).atTime(meant.toLocalTime()), zone, target);
      written = previous.plusSeconds(random.nextInt(90));
      if (!written.isBefore(asOf) || written.isBefore(EPOCH)) {
        return false;
      }
      writer = fleets.get(App.BATCH).at(written, random);
      rowVersion += occurrence;
    } else {
      written = bookedAt();
      writer = fleets.get(app).at(written, random);
    }
    Instant stored = Tz.toInstant(meant, zone, writer.tzdb());

    if (occurrence == 0) {
      int edit = random.nextInt(100);
      Instant editedAt = between(written, asOf.minusSeconds(60));
      if (edit < 12) {
        // Rebooked for a new time: only the last save survives.
        rowVersion++;
        written = editedAt;
        App editor = storage.equals("UTC_ONLY") || percent(40) ? app : App.WEB;
        writer = fleets.get(editor).at(written, random);
        stored = Tz.toInstant(meant, zone, writer.tzdb());
      } else if (edit < 17) {
        rowVersion++; // payee or amount changed; nobody recomputed the time
      } else if (edit < 20 && storage.startsWith("UTC")) {
        // The form showed the stored instant under newer rules and saved it back untouched. The
        // customer never chose the new local time, but the row now looks freshly written.
        rowVersion++;
        written = editedAt;
        writer = fleets.get(app).at(written, random);
        stored = Tz.toInstant(Tz.toLocal(stored, zone, writer.tzdb()), zone, writer.tzdb());
      }
    }
    Instant correct = Tz.toInstant(meant, zone, target);
    if (!stored.isAfter(asOf)
        || (situation == Situation.ALREADY_PASSED) != !correct.isAfter(asOf)) {
      return false;
    }

    UUID id = uuid();
    payments.add(
        new PaymentRow(
            id,
            person.row().id(),
            pick(ordered("BILL", 45, "RENT", 15, "TRANSFER", 25, "PAYROLL", 15)),
            "Synthetic payee " + (1 + random.nextInt(200)),
            500 + random.nextInt(250_000),
            storage,
            stored,
            storage.equals("LOCAL_ZONE") ? meant : null,
            storage.equals("UTC_ONLY") ? null : zone,
            repeat,
            occurrence,
            written,
            writer.version(),
            rowVersion));
    answers.add(
        new AnswerKey.Answer(id, storage, occurrence, meant, zone, correct, stored, writer.tzdb()));
    return true;
  }

  /** The local time the customer has in mind, or null if this zone cannot give the situation. */
  private LocalDateTime meant(Person person, String zone, Situation situation) {
    return switch (situation) {
      case ALREADY_PASSED ->
          Tz.toLocal(asOf.minus(Duration.ofMinutes(random.nextInt(55))), zone, target)
              .truncatedTo(ChronoUnit.MINUTES);
      case ABOUT_TO_RUN ->
          Tz.toLocal(asOf.plus(Duration.ofMinutes(1 + random.nextInt(15))), zone, target)
              .truncatedTo(ChronoUnit.MINUTES);
      case CLOCK_CHANGE -> clockChange(zone);
      case ORDINARY -> {
        LocalDate date =
            LocalDate.ofInstant(asOf, java.time.ZoneOffset.UTC)
                .plusDays(percent(75) ? random.nextInt(70) : random.nextInt(330));
        if (percent(35)) {
          date = date.withDayOfMonth(percent(60) ? 1 : 15);
        }
        LocalTime time =
            random.nextDouble() < person.loyalty()
                ? person.usual().get(random.nextInt(person.usual().size()))
                : percent(70)
                    ? pick(POPULAR_TIMES)
                    : LocalTime.of(random.nextInt(24), 5 * random.nextInt(12));
        yield date.atTime(time);
      }
    };
  }

  private LocalDateTime clockChange(String zone) {
    // The oldest or the newest rules: a change may exist in just one of them.
    String version = percent(50) ? "2025c" : target;
    ZoneOffsetTransition t = Tz.rules(version, zone).nextTransition(asOf);
    if (t != null && percent(50)) {
      t = Tz.rules(version, zone).nextTransition(t.getInstant());
    }
    if (t == null || t.getInstant().isAfter(asOf.plus(Duration.ofDays(330)))) {
      return null;
    }
    LocalDateTime from = t.isGap() ? t.getDateTimeBefore() : t.getDateTimeAfter();
    return from.plusMinutes(5L * random.nextInt((int) t.getDuration().abs().toMinutes() / 5));
  }

  private record Rule(PaymentRow.Repeat repeat, int occurrence) {}

  private Rule rule(LocalDateTime meant) {
    String frequency = pick(ordered("MONTHLY", 60, "WEEKLY", 30, "DAILY", 10));
    int interval = frequency.equals("WEEKLY") && percent(40) ? 2 : 1;
    int occurrence = percent(35) ? 0 : 1 + random.nextInt(12);
    ChronoUnit unit =
        switch (frequency) {
          case "MONTHLY" -> ChronoUnit.MONTHS;
          case "WEEKLY" -> ChronoUnit.WEEKS;
          default -> ChronoUnit.DAYS;
        };
    LocalDate date = meant.toLocalDate();
    LocalDate start = date.minus((long) occurrence * interval, unit);
    LocalDate end =
        frequency.equals("DAILY") || percent(65)
            ? date.plus((long) random.nextInt(8) * interval, unit)
            : null;
    return new Rule(
        new PaymentRow.Repeat(frequency, interval, start, end, meant.toLocalTime()), occurrence);
  }

  private Instant bookedAt() {
    if (percent(45)) {
      double days = Math.min(300, -25 * Math.log(1 - random.nextDouble()));
      return asOf.minusSeconds(120 + (long) (days * 86_400));
    }
    return between(EPOCH, asOf.minusSeconds(120));
  }

  private Instant between(Instant from, Instant to) {
    long span = Math.max(1, Duration.between(from, to).toSeconds());
    return from.plusSeconds(random.nextLong(span));
  }

  private boolean percent(int p) {
    return random.nextInt(100) < p;
  }

  private UUID uuid() {
    long high = (random.nextLong() & ~0xF000L) | 0x4000L;
    long low = (random.nextLong() & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
    return new UUID(high, low);
  }

  private <T> T pick(Map<T, Integer> weights) {
    int r = random.nextInt(weights.values().stream().mapToInt(Integer::intValue).sum());
    for (Map.Entry<T, Integer> e : weights.entrySet()) {
      r -= e.getValue();
      if (r < 0) {
        return e.getKey();
      }
    }
    throw new AssertionError();
  }

  /** Map.of has no fixed order, which would make the same seed give different data. */
  @SuppressWarnings("unchecked")
  private static <K> Map<K, Integer> ordered(Object... keysAndWeights) {
    Map<K, Integer> m = new LinkedHashMap<>();
    for (int i = 0; i < keysAndWeights.length; i += 2) {
      m.put((K) keysAndWeights[i], (Integer) keysAndWeights[i + 1]);
    }
    return m;
  }
}
