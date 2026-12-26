package io.github.vtallahq.rebase.scheduler.claim;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Every process that runs or moves payments must import this and use the same setting. */
@Configuration
public class ClaimConfiguration {
  @Bean
  PaymentClaim paymentClaim(JdbcClient jdbc, @Value("${rebase.claim:coarse}") String kind) {
    return switch (kind) {
      case "coarse" -> new CoarseAdvisoryLockClaim(jdbc);
      case "row-level" ->
          throw new UnsupportedOperationException(
              "rebase.claim=row-level is not written yet: see docs/OWNER_TASK.md");
      default -> throw new IllegalArgumentException("Unknown rebase.claim: " + kind);
    };
  }
}
