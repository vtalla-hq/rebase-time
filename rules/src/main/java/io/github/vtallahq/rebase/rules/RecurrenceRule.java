package io.github.vtallahq.rebase.rules;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;

/**
 * "Every {@code interval} days, weeks or months from {@code firstDate} at {@code time}". A monthly
 * rule starting on the 31st uses the last day of shorter months.
 */
public record RecurrenceRule(LocalDate firstDate, LocalTime time, ChronoUnit unit, int interval) {
  public RecurrenceRule {
    if (unit != ChronoUnit.DAYS && unit != ChronoUnit.WEEKS && unit != ChronoUnit.MONTHS) {
      throw new IllegalArgumentException("Unsupported recurrence unit " + unit);
    }
    if (interval < 1) {
      throw new IllegalArgumentException("Interval must be positive: " + interval);
    }
  }

  public boolean occursOn(LocalDate date) {
    if (date.isBefore(firstDate)) {
      return false;
    }
    long steps = unit.between(firstDate, date);
    if (!firstDate.plus(steps, unit).equals(date)) {
      steps++; // Jan 31 to Feb 28 counts as zero whole months, yet is the clamped occurrence.
    }
    return steps % interval == 0 && firstDate.plus(steps, unit).equals(date);
  }
}
