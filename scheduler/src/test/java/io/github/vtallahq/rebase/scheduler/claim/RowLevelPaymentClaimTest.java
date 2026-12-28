package io.github.vtallahq.rebase.scheduler.claim;

import org.springframework.jdbc.core.simple.JdbcClient;

class RowLevelPaymentClaimTest extends PaymentClaimContractTest {
  @Override
  protected PaymentClaim newClaim(JdbcClient jdbc) {
    return new RowLevelPaymentClaim(jdbc);
  }

  @Override
  protected boolean locksOnlyItsOwnRows() {
    return true;
  }
}
