package io.github.vtallahq.rebase.migrator.migration;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vtallahq.rebase.rules.StoredPayment;
import io.github.vtallahq.rebase.rules.TzHistory;
import io.github.vtallahq.rebase.scheduler.payment.Payment;
import io.github.vtallahq.rebase.scheduler.payment.PaymentStatus;
import io.github.vtallahq.rebase.scheduler.payment.StorageCase;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class StoredPaymentAdapterTest {
  private static final TzHistory HISTORY = TzReleases.history("2026a", "2026e");

  /** 2026c had been published by December 2026, but not by January. */
  @ParameterizedTest
  @CsvSource({
    ",      2026-01-01T00:00:00Z, legacy-1,   true",
    "2025c, 2026-01-01T00:00:00Z, tzdb:2025c, true", // older than anything loaded
    "2026c, 2026-12-01T00:00:00Z, tzdb:2026c, true",
    "2026c, 2026-01-01T00:00:00Z, tzdb:2026c, false", // a repair rewrote due_at later
    "2026f, 2026-12-01T00:00:00Z, tzdb:2026f, false" // newer than the target: not loaded
  })
  void theWriteTimeIsTrustedOnlyIfItFitsTheRecordedRules(
      String tzdb, Instant written, String writer, boolean trusted) {
    StoredPayment p = StoredPaymentAdapter.adapt(payment(tzdb, written), "BC", HISTORY);

    assertThat(p.writerVersion()).isEqualTo(writer);
    assertThat(p.writtenAt()).isEqualTo(trusted ? written : null);
  }

  @Test
  void aBucketIsStable() {
    // Fixed forever: a different hash would change who is in a running trial.
    assertThat(MigrationScanner.bucket(UUID.fromString("00000000-0000-0000-0000-000000000001")))
        .isEqualTo(67);
  }

  private static Payment payment(String tzdb, Instant written) {
    return new Payment(
        UUID.randomUUID(),
        UUID.randomUUID(),
        "BILL",
        "Synthetic",
        100,
        "CAD",
        StorageCase.UTC_ZONE,
        Rig.OLD_NINE,
        null,
        "America/Vancouver",
        null,
        0,
        PaymentStatus.SCHEDULED,
        null,
        written,
        "legacy-1",
        tzdb,
        1);
  }
}
