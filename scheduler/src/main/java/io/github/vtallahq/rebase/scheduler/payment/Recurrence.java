package io.github.vtallahq.rebase.scheduler.payment;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;

/**
 * A repeating local time. Occurrences are always counted from the start date, so a monthly payment
 * on the 31st returns to the 31st after a short month.
 */
public record Recurrence(
    Frequency frequency,
    int interval,
    LocalDate startDate,
    LocalDate endDate,
    LocalTime localTime,
    String zoneId) {

  public enum Frequency {
    DAILY,
    WEEKLY,
    MONTHLY
  }

  /** Local date of the occurrence (0 is the start date), or empty when it is past the end date. */
  public Optional<LocalDate> dateOf(int occurrenceNo) {
    long steps = Math.multiplyExact((long) occurrenceNo, interval);
    LocalDate date =
        switch (frequency) {
          case DAILY -> startDate.plusDays(steps);
          case WEEKLY -> startDate.plusWeeks(steps);
          case MONTHLY -> startDate.plusMonths(steps);
        };
    return endDate != null && date.isAfter(endDate) ? Optional.empty() : Optional.of(date);
  }

  /**
   * Instant of the occurrence under the rules this JVM has loaded. Throws DateTimeException for an
   * unknown zone, which legacy rows can contain.
   */
  public Optional<Instant> dueAt(int occurrenceNo) {
    return dateOf(occurrenceNo)
        .map(d -> ZonedDateTime.of(d, localTime, ZoneId.of(zoneId)).toInstant());
  }
}
