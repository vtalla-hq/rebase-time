package io.github.vtallahq.rebase.rules;

import java.time.Instant;
import java.time.LocalDateTime;

/**
 * A row that is due in the future, in one of the four shapes real systems store. Zone and region
 * are the raw column values and may be null or wrong; the classifier reports that instead of
 * failing.
 *
 * <p>{@code writtenAt} is when the stored UTC value was last written, and {@code writerVersion} the
 * application version that wrote it. Either may be null when unknown.
 */
public sealed interface StoredPayment {
  String id();

  String customerId();

  Instant writtenAt();

  String writerVersion();

  /** The due time the worker acts on. Null only where the local time is stored as well. */
  Instant storedUtc();

  /** Case (a): the local time and zone were saved. */
  record LocalWithZone(
      String id,
      String customerId,
      Instant writtenAt,
      String writerVersion,
      LocalDateTime local,
      String zoneId,
      Instant storedUtc)
      implements StoredPayment {}

  /** Case (b): UTC and zone, with the rules that produced the UTC value unrecorded. */
  record UtcWithZone(
      String id,
      String customerId,
      Instant writtenAt,
      String writerVersion,
      Instant storedUtc,
      String zoneId)
      implements StoredPayment {}

  /** Case (c): UTC and the customer's province, state or other region code. */
  record UtcWithRegion(
      String id,
      String customerId,
      Instant writtenAt,
      String writerVersion,
      Instant storedUtc,
      String region)
      implements StoredPayment {}

  /** Case (d): a recurring rule in local time, plus the next run it was expanded to. */
  record Recurring(
      String id,
      String customerId,
      Instant writtenAt,
      String writerVersion,
      RecurrenceRule rule,
      String zoneId,
      Instant storedUtc)
      implements StoredPayment {}
}
