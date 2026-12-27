package io.github.vtallahq.rebase.migrator.migration;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import io.github.vtallahq.rebase.rules.Outcome;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Reads and simple writes of the two migration tables.
 *
 * <p>Lock order everywhere: migration, then migration_row by payment_id, then the payment claim. A
 * batch holds the migration row in share mode, so changing the status waits for running batches and
 * no batch can start under the old one.
 */
@Repository
public class MigrationStore {
  private static final String ROW =
      """
      SELECT r.*, COALESCE(r.state IN ('MOVED', 'VERIFIED')
             AND p.row_version = r.moved_row_version, false) AS reversible
      FROM migration_row r JOIN payment p ON p.id = r.payment_id
      """;

  private final JdbcClient jdbc;

  MigrationStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<Migration> find(UUID id) {
    return select("WHERE id = :id", id);
  }

  Optional<Migration> lockShared(UUID id) {
    return select("WHERE id = :id FOR SHARE", id);
  }

  Optional<Migration> lock(UUID id) {
    return select("WHERE id = :id FOR UPDATE", id);
  }

  private Optional<Migration> select(String where, UUID id) {
    return jdbc.sql("SELECT * FROM migration " + where)
        .param("id", id)
        .query(MigrationStore::migration)
        .optional();
  }

  public List<Migration> list(int limit) {
    return jdbc.sql("SELECT * FROM migration ORDER BY created_at DESC, id LIMIT :limit")
        .param("limit", limit)
        .query(MigrationStore::migration)
        .list();
  }

  /** The one migration that needs the engine, if any. */
  Optional<Migration> active() {
    return jdbc.sql("SELECT * FROM migration WHERE status IN ('SCANNING', 'RUNNING', 'REVERTING')")
        .query(MigrationStore::migration)
        .optional();
  }

  void setStatus(UUID id, Migration.Status status, String pauseReason, Instant finishedAt) {
    jdbc.sql(
            """
            UPDATE migration SET status = :status, pause_reason = :reason, finished_at = :finished
            WHERE id = :id
            """)
        .param("status", status.name())
        .param("reason", pauseReason)
        .param("finished", utc(finishedAt))
        .param("id", id)
        .update();
  }

  /** The caller must hold the migration row exclusively, so no batch is using these leases. */
  void releaseLeases(UUID id) {
    jdbc.sql(
            """
            UPDATE migration_row SET state = 'PLANNED', claimed_by = NULL, claim_expires_at = NULL
            WHERE migration_id = :id AND state = 'CLAIMED'
            """)
        .param("id", id)
        .update();
  }

  /** The payment ran, was cancelled or was edited since the scan. Final. */
  void overtaken(UUID migrationId, UUID paymentId) {
    jdbc.sql(
            """
            UPDATE migration_row SET state = 'OVERTAKEN', claimed_by = NULL, claim_expires_at = NULL
            WHERE migration_id = :migration AND payment_id = :payment
            """)
        .param("migration", migrationId)
        .param("payment", paymentId)
        .update();
  }

  public Map<UUID, Map<RowState, Integer>> counts(Collection<UUID> ids) {
    Map<UUID, Map<RowState, Integer>> counts = new HashMap<>();
    ids.forEach(id -> counts.put(id, new EnumMap<>(RowState.class)));
    if (!ids.isEmpty()) {
      jdbc.sql(
              """
              SELECT migration_id, state, count(*) AS n FROM migration_row
              WHERE migration_id IN (:ids) GROUP BY migration_id, state
              """)
          .param("ids", ids)
          .query(
              rs -> {
                counts
                    .get(rs.getObject("migration_id", UUID.class))
                    .put(RowState.valueOf(rs.getString("state")), rs.getInt("n"));
              });
    }
    return counts;
  }

  public Optional<MigrationRow> row(UUID migrationId, UUID paymentId) {
    return jdbc.sql(ROW + "WHERE r.migration_id = :migration AND r.payment_id = :payment")
        .param("migration", migrationId)
        .param("payment", paymentId)
        .query(MigrationStore::row)
        .optional();
  }

  Optional<MigrationRow> lockRow(UUID migrationId, UUID paymentId) {
    return jdbc.sql(
            ROW + "WHERE r.migration_id = :migration AND r.payment_id = :payment FOR UPDATE OF r")
        .param("migration", migrationId)
        .param("payment", paymentId)
        .query(MigrationStore::row)
        .optional();
  }

  /** Rows of a batch that this process still leases, locked in payment order. */
  List<MigrationRow> lockLeased(UUID migrationId, Collection<UUID> payments, String owner) {
    return jdbc.sql(
            ROW
                + """
                WHERE r.migration_id = :migration AND r.payment_id IN (:payments)
                  AND r.state = 'CLAIMED' AND r.claimed_by = :owner
                ORDER BY r.payment_id FOR UPDATE OF r
                """)
        .param("migration", migrationId)
        .param("payments", payments)
        .param("owner", owner)
        .query(MigrationStore::row)
        .list();
  }

  /** Rows that undo can still restore, locked in payment order. */
  List<MigrationRow> lockReversible(UUID migrationId, int limit) {
    return jdbc.sql(
            ROW
                + """
                WHERE r.migration_id = :migration AND r.state IN ('MOVED', 'VERIFIED')
                  AND p.row_version = r.moved_row_version
                ORDER BY r.payment_id LIMIT :limit FOR UPDATE OF r
                """)
        .param("migration", migrationId)
        .param("limit", limit)
        .query(MigrationStore::row)
        .list();
  }

  public List<MigrationRow> rows(
      UUID migrationId,
      RowState state,
      Outcome classification,
      String reasonCode,
      UUID after,
      int limit) {
    return jdbc.sql(
            ROW
                + """
                WHERE r.migration_id = :migration
                  AND (:state::text IS NULL OR r.state = :state::text)
                  AND (:classification::text IS NULL OR r.classification = :classification::text)
                  AND (:reason::text IS NULL OR r.reason_code = :reason::text)
                  AND r.payment_id > :after
                ORDER BY r.payment_id LIMIT :limit
                """)
        .param("migration", migrationId)
        .param("state", state == null ? null : state.name())
        .param("classification", classification == null ? null : classification.name())
        .param("reason", reasonCode)
        .param("after", after == null ? new UUID(0, 0) : after)
        .param("limit", limit)
        .query(MigrationStore::row)
        .list();
  }

  LateAction latePolicy(String paymentType) {
    return LateAction.valueOf(
        jdbc.sql("SELECT policy FROM late_policy WHERE payment_type = :type")
            .param("type", paymentType)
            .query(String.class)
            .single());
  }

  private static Migration migration(ResultSet rs, int n) throws SQLException {
    return new Migration(
        rs.getObject("id", UUID.class),
        rs.getString("name"),
        rs.getString("from_tzdb"),
        rs.getString("to_tzdb"),
        Migration.Status.valueOf(rs.getString("status")),
        rs.getInt("rollout_percent"),
        rs.getInt("batch_size"),
        rs.getString("pause_reason"),
        rs.getString("created_by"),
        instant(rs, "created_at"),
        rs.getString("approved_by"),
        instant(rs, "approved_at"),
        instant(rs, "finished_at"));
  }

  private static MigrationRow row(ResultSet rs, int n) throws SQLException {
    String late = rs.getString("late_action");
    return new MigrationRow(
        rs.getObject("migration_id", UUID.class),
        rs.getObject("payment_id", UUID.class),
        Outcome.valueOf(rs.getString("classification")),
        RowState.valueOf(rs.getString("state")),
        rs.getString("reason_code"),
        rs.getString("reason"),
        rs.getString("candidates"),
        rs.getString("evidence"),
        rs.getString("zone_id"),
        rs.getObject("intended_local", LocalDateTime.class),
        instant(rs, "old_due_at"),
        rs.getString("old_status"),
        rs.getInt("old_occurrence_no"),
        rs.getString("old_tzdb_version"),
        rs.getLong("expected_row_version"),
        instant(rs, "proposed_due_at"),
        late == null ? null : LateAction.valueOf(late),
        rs.getObject("moved_row_version", Long.class),
        instant(rs, "moved_at"),
        instant(rs, "verified_at"),
        instant(rs, "reverted_at"),
        rs.getString("decided_by"),
        instant(rs, "decided_at"),
        rs.getString("last_error"),
        rs.getString("failure_accepted_by"),
        rs.getBoolean("reversible"));
  }

  static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant();
  }
}
