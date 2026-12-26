package io.github.vtallahq.rebase.scheduler.claim;

import org.springframework.jdbc.core.simple.JdbcClient;

class CoarseAdvisoryLockClaimTest extends PaymentClaimContractTest {
  @Override
  protected PaymentClaim newClaim(JdbcClient jdbc) {
    return new CoarseAdvisoryLockClaim(jdbc);
  }

  @Override
  protected boolean locksOnlyItsOwnRows() {
    return false;
  }
}
