package io.github.vtallahq.rebase.rules;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.List;

/**
 * A local time that would have been stored as a given UTC value under some rules.
 *
 * @param skipped true if the rules skip this local time and the writer pushed it later
 */
record LocalReading(LocalDateTime local, boolean skipped) {

  /**
   * The plain reading, plus the skipped one when the value falls just after clocks went forward.
   * java.time, PostgreSQL and most libraries store a skipped 02:30 as 03:30, so both are possible.
   */
  static List<LocalReading> of(Instant utc, ZoneRules rules) {
    LocalDateTime local = LocalDateTime.ofInstant(utc, rules.getOffset(utc));
    LocalReading plain = new LocalReading(local, false);
    ZoneOffsetTransition last = rules.previousTransition(utc.plusNanos(1));
    if (last != null && last.isGap() && utc.isBefore(last.getInstant().plus(last.getDuration()))) {
      return List.of(plain, new LocalReading(local.minus(last.getDuration()), true));
    }
    return List.of(plain);
  }
}
