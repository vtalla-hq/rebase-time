package io.github.vtallahq.rebase.scheduler.claim;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Decides who may touch a payment: the worker that runs it or the migrator that moves it.
 *
 * <p>Both methods must be called inside an open READ COMMITTED transaction. A claim lasts until
 * that transaction commits or rolls back, so a crashed holder releases its claims with its
 * connection. While one side holds a payment, the other side must never be told it holds it too.
 *
 * <p>{@code PaymentClaimContractTest} is the executable version of this contract.
 */
public interface PaymentClaim {

  /**
   * For the worker. Claims at most {@code limit} payments that are SCHEDULED with {@code due_at <=
   * now}, earliest first. Two concurrent callers never receive the same payment. Read the payment
   * again after this returns: its due_at may have just been moved.
   */
  List<UUID> claimDue(Instant now, int limit);

  /**
   * For the migrator. Answers for every candidate. CLAIMED means the row still has the expected
   * row_version and will keep it until this transaction ends, unless this transaction changes it.
   */
  Map<UUID, MoveOutcome> claimForMove(List<MoveCandidate> candidates);
}
