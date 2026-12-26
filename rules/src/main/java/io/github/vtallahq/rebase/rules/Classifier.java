package io.github.vtallahq.rebase.rules;

import io.github.vtallahq.rebase.rules.Classification.Candidate;
import io.github.vtallahq.rebase.rules.Classification.Evidence;
import io.github.vtallahq.rebase.rules.Classification.Evidence.Kind;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.zone.ZoneRules;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Decides what a stored future payment meant and when it should run under the target rules.
 * Immutable and thread-safe once built.
 */
public final class Classifier {
  private final TzHistory history;
  private final RegionZones regions;
  private final WriterHistory writers;
  private final CustomerPatterns patterns;
  private final ScoringRules scoring;

  public Classifier(
      TzHistory history,
      RegionZones regions,
      WriterHistory writers,
      CustomerPatterns patterns,
      ScoringRules scoring) {
    this.history = Objects.requireNonNull(history);
    this.regions = Objects.requireNonNull(regions);
    this.writers = Objects.requireNonNull(writers);
    this.patterns = Objects.requireNonNull(patterns);
    this.scoring = Objects.requireNonNull(scoring);
  }

  public Classification classify(StoredPayment payment, Instant now) {
    if (payment.storedUtc() != null && !payment.storedUtc().isAfter(now)) {
      return undecided(Reason.ALREADY_DUE, null).build(payment, now);
    }
    Decision decision =
        switch (payment) {
          case StoredPayment.LocalWithZone p ->
              p.local() == null
                  ? undecided(Reason.MISSING_DATA, p.zoneId())
                  : knownLocal(p.local(), p.zoneId(), p.storedUtc());
          case StoredPayment.UtcWithZone p ->
              p.storedUtc() == null
                  ? undecided(Reason.MISSING_DATA, p.zoneId())
                  : inferLocal(p, p.zoneId());
          case StoredPayment.UtcWithRegion p ->
              p.storedUtc() == null ? undecided(Reason.MISSING_DATA, null) : inferZone(p);
          case StoredPayment.Recurring p ->
              p.rule() == null
                  ? undecided(Reason.MISSING_DATA, p.zoneId())
                  : recurring(p.rule(), p.zoneId(), p.storedUtc());
        };
    return decision.build(payment, now);
  }

  // Cases (a) and (d): the local time is on record, so nothing has to be inferred.

  private Decision knownLocal(LocalDateTime local, String zoneId, Instant stored) {
    ZoneRules target = history.target().rules(zoneId).orElse(null);
    if (target == null) {
      return undecided(Reason.ZONE_UNKNOWN, zoneId);
    }
    List<ZoneOffset> valid = target.getValidOffsets(local);
    if (stored == null) {
      return valid.size() == 1
          ? new Decision(Reason.NOTHING_STORED, zoneId, local, local.toInstant(valid.get(0)))
          : undecided(unresolved(valid), zoneId);
    }
    Set<String> matching = new TreeSet<>();
    boolean newlySkipped = false;
    for (TzRelease release : history.releases()) {
      ZoneRules rules = release.rules(zoneId).orElse(null);
      if (rules != null && couldStore(local, rules, stored)) {
        matching.add(release.version());
        newlySkipped |= valid.isEmpty() && !rules.getValidOffsets(local).isEmpty();
      }
    }
    Evidence match =
        new Evidence(Kind.MATCHING_RELEASE, local, 0, "stored value fits " + orNone(matching));
    Decision decision;
    if (matching.isEmpty()) {
      decision = undecided(Reason.STORED_MATCHES_NO_RELEASE, zoneId);
    } else if (!newlySkipped && matching.contains(history.target().version())) {
      decision = new Decision(Reason.STORED_MATCHES_TARGET, zoneId, local, stored);
    } else if (valid.size() == 1) {
      decision =
          new Decision(Reason.LOCAL_TIME_KNOWN, zoneId, local, local.toInstant(valid.get(0)));
    } else {
      decision = undecided(unresolved(valid), zoneId);
    }
    return decision.with(match);
  }

  /** Whether a writer using these rules could have stored this UTC value for this local time. */
  private static boolean couldStore(LocalDateTime local, ZoneRules rules, Instant stored) {
    List<ZoneOffset> offsets = rules.getValidOffsets(local);
    if (offsets.isEmpty()) {
      // Libraries differ on which side of a skipped hour they pick.
      var gap = rules.getTransition(local);
      offsets = List.of(gap.getOffsetBefore(), gap.getOffsetAfter());
    }
    return offsets.stream().anyMatch(offset -> local.toInstant(offset).equals(stored));
  }

  private static Reason unresolved(List<ZoneOffset> valid) {
    return valid.isEmpty() ? Reason.LOCAL_TIME_SKIPPED : Reason.LOCAL_TIME_REPEATED;
  }

  private Decision recurring(RecurrenceRule rule, String zoneId, Instant stored) {
    if (history.target().rules(zoneId).isEmpty()) {
      return undecided(Reason.ZONE_UNKNOWN, zoneId);
    }
    if (stored == null) {
      return new Decision(Reason.NOTHING_STORED, zoneId, null, null);
    }
    LocalDate utcDate = LocalDate.ofInstant(stored, ZoneOffset.UTC);
    Decision result = undecided(Reason.STORED_MATCHES_NO_RELEASE, zoneId);
    // The local date is at most one day from the UTC date.
    for (int shift = -1; shift <= 1; shift++) {
      LocalDate date = utcDate.plusDays(shift);
      if (rule.occursOn(date)) {
        Decision d = knownLocal(date.atTime(rule.time()), zoneId, stored);
        if (d.reason.outcome() == Outcome.UNAFFECTED) {
          return d;
        }
        if (d.reason != Reason.STORED_MATCHES_NO_RELEASE) {
          result = d;
        }
      }
    }
    return result;
  }

  // Case (b): only the UTC value is on record. List every meaning it could have, then score them.

  private static final class Meaning {
    final LocalDateTime local;
    final Set<String> versions = new TreeSet<>();
    Instant corrected;
    double score;

    Meaning(LocalDateTime local, Instant corrected) {
      this.local = local;
      this.corrected = corrected;
    }
  }

  private Decision inferLocal(StoredPayment payment, String zoneId) {
    ZoneRules target = history.target().rules(zoneId).orElse(null);
    if (target == null) {
      return undecided(Reason.ZONE_UNKNOWN, zoneId);
    }
    Instant stored = payment.storedUtc();
    List<Evidence> evidence = new ArrayList<>();
    Set<String> available = new TreeSet<>();
    Map<LocalDateTime, Meaning> byLocal = new LinkedHashMap<>();
    for (TzRelease release : history.availableAt(payment.writtenAt())) {
      ZoneRules rules = release.rules(zoneId).orElse(null);
      if (rules == null) {
        continue;
      }
      available.add(release.version());
      for (LocalReading reading : LocalReading.of(stored, rules)) {
        Instant corrected = correct(reading, rules, target, stored);
        Meaning meaning =
            byLocal.computeIfAbsent(reading.local(), local -> new Meaning(local, corrected));
        meaning.versions.add(release.version());
        if (!Objects.equals(corrected, meaning.corrected)) {
          meaning.corrected = null;
        }
        if (reading.skipped()) {
          evidence.add(
              new Evidence(
                  Kind.SKIPPED_HOUR,
                  reading.local(),
                  0,
                  release.version() + " skips this local time and stores it as this UTC value"));
        }
      }
    }
    if (byLocal.isEmpty()) {
      return undecided(Reason.ZONE_UNKNOWN, zoneId);
    }
    evidence.add(
        0,
        new Evidence(
            Kind.WRITE_TIME,
            byLocal.size() == 1 ? byLocal.keySet().iterator().next() : null,
            0,
            (payment.writtenAt() == null
                    ? "write time unknown, so possible releases are "
                    : "releases published by " + payment.writtenAt() + ": ")
                + String.join(" ", available)));

    List<Meaning> meanings = new ArrayList<>(byLocal.values());
    Decision decision;
    if (meanings.stream().allMatch(m -> stored.equals(m.corrected))) {
      decision = new Decision(Reason.RULES_AGREE, zoneId, meanings.get(0).local, stored);
    } else if (meanings.size() == 1) {
      decision = decide(meanings.get(0), Reason.WRITTEN_BEFORE_CHANGE, zoneId, target);
    } else {
      decision = score(payment, zoneId, target, available, meanings, evidence);
    }
    for (Meaning m : meanings) {
      decision.candidates.add(
          new Candidate(
              zoneId, m.local, m.corrected, Collections.unmodifiableSet(m.versions), m.score));
    }
    decision.evidence.addAll(evidence);
    return decision;
  }

  /**
   * The UTC value for this reading under the target rules, or null if there is no single one. A
   * skipped time whose gap is the same as when it was written keeps the value it was given.
   */
  private static Instant correct(
      LocalReading reading, ZoneRules writer, ZoneRules target, Instant stored) {
    List<Instant> possible =
        target.getValidOffsets(reading.local()).stream().map(reading.local()::toInstant).toList();
    boolean sameGap =
        reading.skipped()
            && Objects.equals(
                writer.getTransition(reading.local()), target.getTransition(reading.local()));
    if (sameGap || possible.contains(stored)) {
      return stored;
    }
    return possible.size() == 1 ? possible.get(0) : null;
  }

  private Decision score(
      StoredPayment payment,
      String zoneId,
      ZoneRules target,
      Set<String> available,
      List<Meaning> meanings,
      List<Evidence> evidence) {
    boolean conflict = false;

    Set<String> writer = writers.versionsFor(payment.writerVersion(), payment.writtenAt());
    Set<String> usable = new TreeSet<>(writer);
    usable.retainAll(available);
    Set<Meaning> writerSays = new HashSet<>();
    if (writer.isEmpty()) {
      evidence.add(
          new Evidence(
              Kind.WRITER_VERSION,
              null,
              0,
              "tzdata of writer " + payment.writerVersion() + " is unknown"));
    } else if (!usable.equals(writer)) {
      // Not loaded, or not yet published at the write time. Either way it cannot be trusted.
      conflict = usable.isEmpty() && writer.stream().anyMatch(this::loaded);
      evidence.add(
          new Evidence(
              Kind.WRITER_VERSION,
              null,
              0,
              "writer history says "
                  + String.join(" ", writer)
                  + " but only these fit the write time and loaded data: "
                  + orNone(usable)));
    } else {
      for (Meaning m : meanings) {
        if (m.versions.containsAll(usable)) {
          writerSays.add(m);
          m.score += scoring.writerPoints();
          evidence.add(
              new Evidence(
                  Kind.WRITER_VERSION,
                  m.local,
                  scoring.writerPoints(),
                  "writer " + payment.writerVersion() + " ran " + String.join(" ", usable)));
        }
      }
      if (writerSays.isEmpty()) {
        evidence.add(
            new Evidence(
                Kind.WRITER_VERSION,
                null,
                0,
                "writer may have run any of " + String.join(" ", usable)));
      }
    }

    Map<Meaning, Integer> habit = new LinkedHashMap<>();
    for (Meaning m : meanings) {
      int matches =
          payment.customerId() == null
              ? 0
              : patterns.bookingsAt(payment.customerId(), zoneId, m.local.toLocalTime());
      habit.put(m, matches);
      double points = scoring.patternPoints(matches);
      m.score += points;
      evidence.add(
          new Evidence(
              Kind.CUSTOMER_PATTERN,
              m.local,
              points,
              matches + " other bookings at " + m.local.toLocalTime()));
    }

    meanings.sort(Comparator.comparingDouble((Meaning m) -> m.score).reversed());
    Meaning best = meanings.get(0);
    if (!conflict && best.score - meanings.get(1).score >= scoring.decisionMargin()) {
      Reason reason =
          payment.storedUtc().equals(best.corrected)
              ? Reason.INFERRED_CURRENT
              : Reason.INFERRED_OUTDATED;
      return decide(best, reason, zoneId, target);
    }
    int writerHabit = writerSays.stream().mapToInt(habit::get).max().orElse(0);
    int anyHabit = habit.values().stream().mapToInt(Integer::intValue).max().orElseThrow();
    conflict |= !writerSays.isEmpty() && anyHabit > writerHabit;
    return undecided(conflict ? Reason.CONFLICTING_EVIDENCE : Reason.INSUFFICIENT_EVIDENCE, zoneId);
  }

  private boolean loaded(String version) {
    return history.releases().stream().anyMatch(r -> r.version().equals(version));
  }

  private static Decision decide(Meaning m, Reason reason, String zoneId, ZoneRules target) {
    return m.corrected == null
        ? undecided(unresolved(target.getValidOffsets(m.local)), zoneId)
        : new Decision(reason, zoneId, m.local, m.corrected);
  }

  // Case (c): not even the zone is on record. Solve the row in each zone the region uses.

  private Decision inferZone(StoredPayment.UtcWithRegion payment) {
    List<String> zones = regions.zonesOf(payment.region());
    if (zones.isEmpty()) {
      return undecided(Reason.REGION_UNKNOWN, null);
    }
    List<Evidence> zoneEvidence = new ArrayList<>();
    if (zones.size() > 1 && payment.customerId() != null) {
      Map<String, Integer> known = patterns.zonesOf(payment.customerId());
      known.forEach(
          (zone, count) ->
              zoneEvidence.add(
                  new Evidence(Kind.CUSTOMER_ZONE, null, 0, count + " other bookings in " + zone)));
      if (known.size() == 1) {
        var only = known.entrySet().iterator().next();
        if (only.getValue() >= scoring.minZoneBookings() && zones.contains(only.getKey())) {
          zones = List.of(only.getKey());
        }
      }
    }
    List<Decision> perZone = zones.stream().map(zone -> inferLocal(payment, zone)).toList();
    Decision first = perZone.get(0);
    Decision result;
    if (perZone.size() == 1) {
      first.evidence.addAll(0, zoneEvidence);
      return first;
    }
    boolean sameMoment =
        first.corrected != null
            && perZone.stream().allMatch(d -> first.corrected.equals(d.corrected));
    boolean sameLocal = perZone.stream().allMatch(d -> Objects.equals(first.local, d.local));
    if (sameMoment && (sameLocal || first.reason.outcome() == Outcome.UNAFFECTED)) {
      result = new Decision(first.reason, null, sameLocal ? first.local : null, first.corrected);
    } else {
      result = undecided(Reason.REGION_SPANS_ZONES, null);
    }
    result.evidence.addAll(zoneEvidence);
    for (Decision d : perZone) {
      result.candidates.addAll(d.candidates);
      result.evidence.addAll(d.evidence);
    }
    return result;
  }

  private static String orNone(Set<String> versions) {
    return versions.isEmpty() ? "none" : String.join(" ", versions);
  }

  private static Decision undecided(Reason reason, String zoneId) {
    return new Decision(reason, zoneId, null, null);
  }

  /** A decision under construction. */
  private static final class Decision {
    final Reason reason;
    final String zoneId;
    final LocalDateTime local;
    final Instant corrected;
    final List<Candidate> candidates = new ArrayList<>();
    final List<Evidence> evidence = new ArrayList<>();

    Decision(Reason reason, String zoneId, LocalDateTime local, Instant corrected) {
      this.reason = reason;
      this.zoneId = zoneId;
      this.local = local;
      this.corrected = corrected;
    }

    Decision with(Evidence item) {
      evidence.add(item);
      return this;
    }

    Classification build(StoredPayment payment, Instant now) {
      return new Classification(
          payment.id(),
          reason,
          payment.storedUtc(),
          corrected,
          local,
          zoneId,
          corrected != null && !corrected.isAfter(now),
          candidates,
          evidence);
    }
  }
}
