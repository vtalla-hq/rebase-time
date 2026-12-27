package io.github.vtallahq.rebase.migrator.migration;

import static io.github.vtallahq.rebase.migrator.migration.Rig.NEW_NINE;
import static io.github.vtallahq.rebase.migrator.migration.Rig.OLD_NINE;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vtallahq.rebase.rules.Classification;
import io.github.vtallahq.rebase.rules.Outcome;
import io.github.vtallahq.rebase.rules.Reason;
import io.github.vtallahq.rebase.scheduler.payment.PaymentStatus;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class VerifierRulesTest {
  /** The payment was moved to 16:00Z at version 2, from occurrence 0. */
  @ParameterizedTest
  @CsvSource({
    // late,      recurring, due,   version, status,    occurrence, ran,   passes
    ",            false,     right, 2,       SCHEDULED, 0,          ,      true",
    ",            false,     wrong, 2,       SCHEDULED, 0,          ,      false",
    ",            false,     right, 2,       HELD,      0,          ,      false",
    "RUN_NOW,     false,     right, 2,       SCHEDULED, 0,          ,      true",
    "ASK,         false,     right, 2,       HELD,      0,          ,      true",
    "ASK,         false,     right, 2,       SCHEDULED, 0,          ,      false",
    "ASK,         false,     wrong, 2,       HELD,      0,          ,      false",
    "SKIP_NOTIFY, false,     right, 2,       SKIPPED,   0,          ,      true",
    "SKIP_NOTIFY, false,     right, 2,       SCHEDULED, 0,          ,      false",
    "SKIP_NOTIFY, true,      wrong, 2,       SCHEDULED, 1,          ,      true",
    "SKIP_NOTIFY, true,      right, 2,       COMPLETED, 0,          ,      true",
    "SKIP_NOTIFY, true,      right, 2,       SCHEDULED, 0,          ,      false",
    // It changed again since: only how it ran, if it ran, can be checked.
    ",            false,     wrong, 3,       CANCELLED, 0,          ,      true",
    ",            false,     right, 3,       COMPLETED, 0,          right, true",
    ",            false,     right, 3,       COMPLETED, 0,          wrong, false",
    "SKIP_NOTIFY, true,      right, 3,       SCHEDULED, 1,          ,      true",
    "SKIP_NOTIFY, true,      right, 3,       SCHEDULED, 1,          right, false",
  })
  void aMoveIsVerifiedOnlyIfThePaymentIsWhatWasPromised(
      LateAction late,
      boolean recurring,
      String due,
      long version,
      PaymentStatus status,
      int occurrence,
      String ran,
      boolean passes) {
    var check =
        new RowVerifier.Check(
            UUID.randomUUID(),
            NEW_NINE,
            2,
            late,
            0,
            recurring,
            time(due),
            version,
            status,
            occurrence,
            ran == null ? null : time(ran));

    assertThat(check.problem() == null).as(check.problem()).isEqualTo(passes);
  }

  private static Instant time(String which) {
    return which.equals("right") ? NEW_NINE : OLD_NINE;
  }

  @ParameterizedTest
  @EnumSource(Reason.class)
  void everyReasonIsOnePlainSentence(Reason reason) {
    Instant corrected = reason.outcome() == Outcome.NEEDS_HUMAN ? null : NEW_NINE;
    var c =
        new Classification(
            "id",
            reason,
            OLD_NINE,
            corrected,
            LocalDateTime.parse("2027-01-04T09:00"),
            "America/Vancouver",
            false,
            List.of(),
            List.of());

    assertThat(Reasons.sentence(c, "2026f")).endsWith(".").doesNotContain("null", "%");
  }

  @Test
  void aZoneLeftOpenIsNotPrintedAsNull() {
    var c =
        new Classification(
            "id",
            Reason.WRITTEN_BEFORE_CHANGE,
            OLD_NINE,
            NEW_NINE,
            LocalDateTime.parse("2027-01-04T09:00"),
            null,
            false,
            List.of(),
            List.of());

    assertThat(Reasons.sentence(c, "2026f")).contains("every zone of the region");
  }
}
