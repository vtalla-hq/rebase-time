package io.github.vtallahq.rebase.scheduler.claim;

import org.junit.jupiter.api.Disabled;
import org.springframework.jdbc.core.simple.JdbcClient;

@Disabled("OWNER BUILDS: RowLevelPaymentClaim does not exist yet, see docs/OWNER_TASK.md")
class RowLevelPaymentClaimTest extends PaymentClaimContractTest {
  @Override
  protected PaymentClaim newClaim(JdbcClient jdbc) {
    throw new UnsupportedOperationException("return new RowLevelPaymentClaim(jdbc);");
  }

  @Override
  protected boolean locksOnlyItsOwnRows() {
    return true;
  }
}
