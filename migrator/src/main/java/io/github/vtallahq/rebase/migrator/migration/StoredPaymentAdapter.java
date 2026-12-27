package io.github.vtallahq.rebase.migrator.migration;

import io.github.vtallahq.rebase.rules.StoredPayment;
import io.github.vtallahq.rebase.rules.TzHistory;
import io.github.vtallahq.rebase.rules.TzRelease;
import io.github.vtallahq.rebase.scheduler.payment.Payment;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Turns a payment row into the shape the rules library reads. The two differ in three places:
 *
 * <ul>
 *   <li>A recurring row says which occurrence is current ({@code occurrence_no}) and may end. The
 *       library's {@code Recurring} knows neither and searches nearby dates, so this passes the
 *       occurrence's own local time as {@code LocalWithZone}. No occurrence becomes "missing data".
 *   <li>{@code tzdb_version} has no field there, so it travels as the writer version (contract
 *       section 5).
 *   <li>A repair changes {@code due_at} but leaves {@code written_at}, while the library wants the
 *       time of the last write. Passing the old one would rule out the very release that produced
 *       the value, and a second migration would move a correct row again.
 * </ul>
 */
final class StoredPaymentAdapter {
  private static final String RECORDED = "tzdb:";

  private StoredPaymentAdapter() {}

  static String recorded(String tzdbVersion) {
    return RECORDED + tzdbVersion;
  }

  static StoredPayment adapt(Payment p, String region, TzHistory history) {
    String id = p.id().toString();
    String customer = p.customerId().toString();
    String writer = p.tzdbVersion() == null ? p.writerAppVersion() : recorded(p.tzdbVersion());
    Instant written = writeTime(p, history);
    return switch (p.storageCase()) {
      case LOCAL_ZONE ->
          new StoredPayment.LocalWithZone(
              id, customer, written, writer, p.localDateTime(), p.zoneId(), p.dueAt());
      case RECURRING ->
          new StoredPayment.LocalWithZone(
              id, customer, written, writer, currentOccurrence(p), p.zoneId(), p.dueAt());
      case UTC_ZONE ->
          new StoredPayment.UtcWithZone(id, customer, written, writer, p.dueAt(), p.zoneId());
      case UTC_ONLY ->
          new StoredPayment.UtcWithRegion(id, customer, written, writer, p.dueAt(), region);
    };
  }

  /** Null (unknown) when due_at was rewritten after written_at. */
  private static Instant writeTime(Payment p, TzHistory history) {
    if (p.tzdbVersion() == null
        || p.tzdbVersion().compareTo(history.releases().getFirst().version()) < 0) {
      return p.writtenAt();
    }
    Optional<TzRelease> recorded =
        history.releases().stream().filter(r -> r.version().equals(p.tzdbVersion())).findFirst();
    return recorded.isPresent() && !recorded.get().publishedAt().isAfter(p.writtenAt())
        ? p.writtenAt()
        : null;
  }

  private static LocalDateTime currentOccurrence(Payment p) {
    try {
      return p.recurrence()
          .dateOf(p.occurrenceNo())
          .map(date -> date.atTime(p.recurrence().localTime()))
          .orElse(null);
    } catch (DateTimeException | ArithmeticException e) {
      return null; // absurd legacy interval: a person decides, and the scan carries on
    }
  }
}
