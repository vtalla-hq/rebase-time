package io.github.vtallahq.rebase.scheduler.claim;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Locks only the payments being run or moved. Neither side ever waits for a row: it skips what the
 * other holds, so overlapping batches cannot deadlock whatever order they lock in.
 *
 * <p>NO KEY, because plain FOR UPDATE would also skip a payment that a scan has just referred to:
 * the foreign key check on migration_row holds a KEY SHARE lock on it.
 */
public class RowLevelPaymentClaim implements PaymentClaim {
  private final JdbcClient jdbc;

  public RowLevelPaymentClaim(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public List<UUID> claimDue(Instant now, int limit) {
    requireTransaction();
    // A row moved and committed after this statement began is checked again against the WHERE
    // before
    // it is locked, so an old due_at cannot get through.
    return jdbc.sql(
            """
            SELECT id FROM payment
            WHERE status = 'SCHEDULED' AND due_at <= :now
            ORDER BY due_at, id LIMIT :limit
            FOR NO KEY UPDATE SKIP LOCKED
            """)
        .param("now", utc(now))
        .param("limit", limit)
        .query(UUID.class)
        .list();
  }

  @Override
  public Map<UUID, MoveOutcome> claimForMove(List<MoveCandidate> candidates) {
    requireTransaction();
    if (candidates.isEmpty()) {
      return Map.of();
    }
    List<UUID> ids = candidates.stream().map(MoveCandidate::paymentId).toList();
    // The version returned here is the locked one, not the one from when the statement began.
    Map<UUID, Long> locked = versions(ids, "FOR NO KEY UPDATE SKIP LOCKED");

    // A skipped row and a missing row look the same above, so look again without locking. Versions
    // only grow: a different one is final, and the expected one means that somebody holds the row,
    // or just let go of it unchanged. Asking again later is right for both.
    Set<UUID> skipped = new HashSet<>(ids);
    skipped.removeAll(locked.keySet());
    Map<UUID, Long> seen = skipped.isEmpty() ? Map.of() : versions(List.copyOf(skipped), "");

    Map<UUID, MoveOutcome> outcomes = new HashMap<>();
    for (MoveCandidate c : candidates) {
      Long expected = c.expectedRowVersion();
      outcomes.put(
          c.paymentId(),
          expected.equals(locked.get(c.paymentId()))
              ? MoveOutcome.CLAIMED
              : expected.equals(seen.get(c.paymentId())) ? MoveOutcome.BUSY : MoveOutcome.CHANGED);
    }
    return outcomes;
  }

  private Map<UUID, Long> versions(List<UUID> ids, String locking) {
    Map<UUID, Long> versions = new HashMap<>();
    jdbc.sql("SELECT id, row_version FROM payment WHERE id IN (:ids) " + locking)
        .param("ids", ids)
        .query(
            rs -> {
              versions.put(rs.getObject("id", UUID.class), rs.getLong("row_version"));
            });
    return versions;
  }

  private static void requireTransaction() {
    if (!TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("PaymentClaim needs an open transaction");
    }
  }
}
