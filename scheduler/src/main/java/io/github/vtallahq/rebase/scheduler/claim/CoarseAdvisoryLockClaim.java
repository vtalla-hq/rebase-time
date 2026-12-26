package io.github.vtallahq.rebase.scheduler.claim;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Baseline: one lock for the whole table. Workers share it, a move takes it alone, so every batch
 * waits for all running payments and then stops all of them. Correct, and slow by design.
 */
public class CoarseAdvisoryLockClaim implements PaymentClaim {
  static final long LOCK_KEY = 0x5245_4241_5345L; // "REBASE"

  private final JdbcClient jdbc;

  public CoarseAdvisoryLockClaim(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public List<UUID> claimDue(Instant now, int limit) {
    lock("pg_advisory_xact_lock_shared");
    // A separate statement on purpose: its snapshot must be taken after the lock is granted.
    // SKIP LOCKED only keeps workers apart from each other.
    return jdbc.sql(
            """
            SELECT id FROM payment
            WHERE status = 'SCHEDULED' AND due_at <= :now
            ORDER BY due_at, id LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """)
        .param("now", utc(now))
        .param("limit", limit)
        .query(UUID.class)
        .list();
  }

  @Override
  public Map<UUID, MoveOutcome> claimForMove(List<MoveCandidate> candidates) {
    lock("pg_advisory_xact_lock");
    if (candidates.isEmpty()) {
      return Map.of();
    }
    Map<UUID, Long> versions = new HashMap<>();
    jdbc.sql("SELECT id, row_version FROM payment WHERE id IN (:ids)")
        .param("ids", candidates.stream().map(MoveCandidate::paymentId).toList())
        .query(
            rs -> {
              versions.put(rs.getObject("id", UUID.class), rs.getLong("row_version"));
            });
    return candidates.stream()
        .collect(
            Collectors.toMap(
                MoveCandidate::paymentId,
                c ->
                    Long.valueOf(c.expectedRowVersion()).equals(versions.get(c.paymentId()))
                        ? MoveOutcome.CLAIMED
                        : MoveOutcome.CHANGED));
  }

  private void lock(String function) {
    if (!TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("PaymentClaim needs an open transaction");
    }
    jdbc.sql("SELECT " + function + "(:key)").param("key", LOCK_KEY).query(rs -> {});
  }
}
