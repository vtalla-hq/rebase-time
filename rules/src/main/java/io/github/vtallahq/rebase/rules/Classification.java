package io.github.vtallahq.rebase.rules;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * The decision for one row.
 *
 * @param correctedUtc when the payment should run; null when a person must decide, and for a
 *     recurring rule with no stored next run
 * @param intendedLocal the local time the customer meant; null if undecided, or if the row is
 *     unaffected in several possible zones that read it differently
 * @param zoneId the zone used, or null if it stayed open
 * @param correctedTimePassed true when {@code correctedUtc} is not after "now", so the caller must
 *     apply its late-payment policy instead of simply moving the row
 * @param candidates every meaning considered, best score first within a zone
 */
public record Classification(
    String paymentId,
    Reason reason,
    Instant storedUtc,
    Instant correctedUtc,
    LocalDateTime intendedLocal,
    String zoneId,
    boolean correctedTimePassed,
    List<Candidate> candidates,
    List<Evidence> evidence) {

  public Classification {
    if (reason.outcome() == Outcome.NEEDS_HUMAN && correctedUtc != null
        || reason.outcome() == Outcome.REPAIRABLE && correctedUtc == null) {
      throw new IllegalArgumentException("Corrected time does not fit " + reason);
    }
    candidates = List.copyOf(candidates);
    evidence = List.copyOf(evidence);
  }

  public Outcome outcome() {
    return reason.outcome();
  }

  /**
   * One possible meaning of the stored value.
   *
   * @param correctedUtc null when the target rules skip or repeat this local time
   * @param tzVersions releases under which the stored value reads this way
   */
  public record Candidate(
      String zoneId,
      LocalDateTime local,
      Instant correctedUtc,
      Set<String> tzVersions,
      double score) {}

  /**
   * One fact used in the decision.
   *
   * @param supports the local time it favours, or null if it favours none
   */
  public record Evidence(Kind kind, LocalDateTime supports, double points, String detail) {
    public enum Kind {
      /** Releases that existed at the write time. */
      WRITE_TIME,
      /** What is known of the writing application's tzdata. */
      WRITER_VERSION,
      /** The customer's other bookings at the same local time. */
      CUSTOMER_PATTERN,
      /** The customer's other bookings name a zone. */
      CUSTOMER_ZONE,
      /** The release or releases under which the stored value fits the saved local time. */
      MATCHING_RELEASE,
      /** The older rules skipped an hour here, so the stored value may have been pushed later. */
      SKIPPED_HOUR
    }
  }
}
