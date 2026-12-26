package io.github.vtallahq.rebase.rules;

import java.time.Instant;
import java.time.zone.ZoneRules;
import java.util.List;

/**
 * The two common fixes, kept for comparison. Both assume every row was written with the old rules
 * and move it by the difference in offset, which is what this does:
 *
 * <pre>
 * UPDATE payments SET due_at = due_at - interval '1 hour'
 *  WHERE zone = 'America/Vancouver' AND due_at &gt;= '2026-11-01 09:00Z'
 *    AND created_at &lt; :cutoff   -- second baseline only
 * </pre>
 *
 * For any pair of releases, the interval and date range come from the data. Rows with just a region
 * use its most populous zone, as a one-line fix would.
 */
public final class Baselines {
  private final TzRelease oldRelease;
  private final TzRelease target;
  private final RegionZones regions;

  public Baselines(TzRelease oldRelease, TzRelease target, RegionZones regions) {
    this.oldRelease = oldRelease;
    this.target = target;
    this.regions = regions;
  }

  /** Shifts every row in an affected period. Returns the due time after the fix, null if none. */
  public Instant shift(StoredPayment payment) {
    Instant stored = payment.storedUtc();
    String zone = zoneOf(payment);
    ZoneRules before = oldRelease.rules(zone).orElse(null);
    ZoneRules after = target.rules(zone).orElse(null);
    if (stored == null || before == null || after == null) {
      return stored;
    }
    return stored.plusSeconds(
        before.getOffset(stored).getTotalSeconds() - after.getOffset(stored).getTotalSeconds());
  }

  /** The same shift, but only for rows written before the cutoff. Unknown write times stay put. */
  public Instant shiftCreatedBefore(StoredPayment payment, Instant cutoff) {
    boolean old = payment.writtenAt() != null && payment.writtenAt().isBefore(cutoff);
    return old ? shift(payment) : payment.storedUtc();
  }

  private String zoneOf(StoredPayment payment) {
    return switch (payment) {
      case StoredPayment.LocalWithZone p -> p.zoneId();
      case StoredPayment.UtcWithZone p -> p.zoneId();
      case StoredPayment.Recurring p -> p.zoneId();
      case StoredPayment.UtcWithRegion p -> {
        List<String> zones = regions.zonesOf(p.region());
        yield zones.isEmpty() ? null : zones.get(0);
      }
    };
  }
}
