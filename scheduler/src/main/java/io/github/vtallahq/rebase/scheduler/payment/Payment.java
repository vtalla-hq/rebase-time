package io.github.vtallahq.rebase.scheduler.payment;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One row of the payment table. {@code recurrence} is set only for {@link StorageCase#RECURRING}.
 */
public record Payment(
    UUID id,
    UUID customerId,
    String paymentType,
    String payee,
    long amountCents,
    String currency,
    StorageCase storageCase,
    Instant dueAt,
    LocalDateTime localDateTime,
    String zoneId,
    Recurrence recurrence,
    int occurrenceNo,
    PaymentStatus status,
    String heldReason,
    Instant writtenAt,
    String writerAppVersion,
    String tzdbVersion,
    long rowVersion) {

  /** Identity of one occurrence. It must never depend on due_at, which a migration changes. */
  public String runKey() {
    return id + ":" + occurrenceNo;
  }
}
