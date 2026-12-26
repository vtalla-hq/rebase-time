package io.github.vtallahq.rebase.rules;

import java.time.LocalTime;
import java.time.zone.ZoneRules;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Each customer's habitual local times and zones, taken only from rows whose meaning is certain. An
 * ambiguous row never contributes, so no row can act as evidence for itself.
 */
public final class CustomerPatterns {
  private record Slot(String customerId, String zoneId, LocalTime time) {}

  private final Map<Slot, Integer> times = new HashMap<>();
  private final Map<String, Map<String, Integer>> zones = new HashMap<>();

  private CustomerPatterns() {}

  public static CustomerPatterns none() {
    return new CustomerPatterns();
  }

  public static CustomerPatterns from(
      Iterable<? extends StoredPayment> payments, TzHistory history, RegionZones regions) {
    CustomerPatterns patterns = new CustomerPatterns();
    for (StoredPayment payment : payments) {
      if (payment.customerId() == null) {
        continue;
      }
      switch (payment) {
        case StoredPayment.LocalWithZone p -> {
          if (p.local() != null) {
            patterns.add(p, p.zoneId(), p.local().toLocalTime(), history);
          }
        }
        case StoredPayment.Recurring p -> {
          if (p.rule() != null) {
            patterns.add(p, p.zoneId(), p.rule().time(), history);
          }
        }
        case StoredPayment.UtcWithZone p -> {
          Optional<LocalTime> time = certainTime(p, p.zoneId(), history);
          patterns.add(p, p.zoneId(), time.orElse(null), history);
        }
        case StoredPayment.UtcWithRegion p -> {
          List<String> possible = regions.zonesOf(p.region());
          if (possible.size() == 1) {
            String zone = possible.get(0);
            patterns.addTime(p, zone, certainTime(p, zone, history).orElse(null));
          }
        }
      }
    }
    return patterns;
  }

  private void add(StoredPayment payment, String zoneId, LocalTime time, TzHistory history) {
    if (history.target().rules(zoneId).isPresent()) {
      zones
          .computeIfAbsent(payment.customerId(), k -> new HashMap<>())
          .merge(zoneId, 1, Integer::sum);
      addTime(payment, zoneId, time);
    }
  }

  private void addTime(StoredPayment payment, String zoneId, LocalTime time) {
    if (time != null) {
      times.merge(new Slot(payment.customerId(), zoneId, time), 1, Integer::sum);
    }
  }

  private static Optional<LocalTime> certainTime(
      StoredPayment payment, String zoneId, TzHistory history) {
    if (payment.storedUtc() == null) {
      return Optional.empty();
    }
    Set<LocalTime> readings = new HashSet<>();
    for (TzRelease release : history.availableAt(payment.writtenAt())) {
      ZoneRules rules = release.rules(zoneId).orElse(null);
      if (rules != null) {
        LocalReading.of(payment.storedUtc(), rules)
            .forEach(reading -> readings.add(reading.local().toLocalTime()));
      }
    }
    return readings.size() == 1 ? Optional.of(readings.iterator().next()) : Optional.empty();
  }

  int bookingsAt(String customerId, String zoneId, LocalTime time) {
    return times.getOrDefault(new Slot(customerId, zoneId, time), 0);
  }

  /** Bookings per zone, counting just the rows that state a zone. */
  Map<String, Integer> zonesOf(String customerId) {
    return zones.getOrDefault(customerId, Map.of());
  }
}
