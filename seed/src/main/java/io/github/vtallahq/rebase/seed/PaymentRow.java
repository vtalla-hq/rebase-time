package io.github.vtallahq.rebase.seed;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.UUID;

/** What the database is allowed to know about a payment. What was meant is in {@link AnswerKey}. */
public record PaymentRow(
    UUID id,
    UUID customerId,
    String paymentType,
    String payee,
    long amountCents,
    String storageCase,
    Instant dueAt,
    LocalDateTime localDateTime,
    String zoneId,
    Repeat repeat,
    int occurrenceNo,
    Instant writtenAt,
    String writerAppVersion,
    long rowVersion) {

  public record Repeat(
      String frequency, int interval, LocalDate start, LocalDate end, LocalTime time) {

    /** Counted from the start date, so the 31st comes back after a short month. */
    public LocalDate dateOf(int occurrence) {
      long steps = (long) occurrence * interval;
      return switch (frequency) {
        case "DAILY" -> start.plusDays(steps);
        case "WEEKLY" -> start.plusWeeks(steps);
        case "MONTHLY" -> start.plusMonths(steps);
        default -> throw new IllegalArgumentException(frequency);
      };
    }
  }
}
