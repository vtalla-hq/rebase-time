package io.github.vtallahq.rebase.chaos;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ResultsTest {
  private static final Options COARSE = new Options(new String[] {}, 0);

  @Test
  void theVerdictSaysWhatWasMeasured() {
    Map<String, Long> clean = Map.of("kills", 7L, "chunks", 2L, "kills_of_migrator", 7L);
    assertThat(Results.kills(COARSE, clean))
        .contains("Verdict: **no double, missed or unfinished payments**. 7 kills in 2 chunk(s)")
        .contains("Claim strategy: coarse baseline")
        .doesNotContain("%");
    assertThat(Results.kills(COARSE, Map.of("live.double_runs", 1L)))
        .contains("**FAILED**")
        .contains("| Double runs | 1 |");
  }

  @Test
  void benchReportsTheAddedDelay() {
    assertThat(
            Results.bench(
                COARSE,
                Map.of(
                    "bench.quiet_booking_p95_ms", 10L,
                    "bench.migrating_booking_p95_ms", 25L,
                    "bench.rows_moved", 500L,
                    "bench.move_ms", 2000L)))
        .contains("| Booking request p95, ms | 10 | 25 | 15 |")
        .contains("| Rows moved per second | 250 |")
        .contains("DID NOT COMPLETE")
        .doesNotContain("%");
  }
}
