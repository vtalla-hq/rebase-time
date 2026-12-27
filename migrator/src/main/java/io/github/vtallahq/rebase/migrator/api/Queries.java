package io.github.vtallahq.rebase.migrator.api;

import io.github.vtallahq.rebase.migrator.migration.Migration;
import io.github.vtallahq.rebase.migrator.migration.MigrationRow;
import io.github.vtallahq.rebase.migrator.migration.MigrationStore;
import io.github.vtallahq.rebase.migrator.migration.RowState;
import io.github.vtallahq.rebase.rules.Outcome;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Reads shared by REST and GraphQL. */
@Component
class Queries {
  private final MigrationStore store;
  private final JdbcClient jdbc;
  private final JsonMapper json;

  Queries(MigrationStore store, JdbcClient jdbc, JsonMapper json) {
    this.store = store;
    this.jdbc = jdbc;
    this.json = json;
  }

  /** Cursor for the next page, or null when this one was not full. */
  static <T, C> C next(List<T> items, int limit, Function<T, C> cursor) {
    return items.size() < limit ? null : cursor.apply(items.getLast());
  }

  List<MigrationView> migrations(int limit) {
    List<Migration> found = store.list(limit);
    var counts = store.counts(found.stream().map(Migration::id).toList());
    return found.stream().map(m -> view(m, counts.get(m.id()))).toList();
  }

  MigrationView view(Migration m) {
    return view(m, store.counts(List.of(m.id())).get(m.id()));
  }

  private static MigrationView view(Migration m, Map<RowState, Integer> counts) {
    return new MigrationView(
        m.id(),
        m.name(),
        m.fromTzdb(),
        m.toTzdb(),
        m.status(),
        m.rolloutPercent(),
        m.batchSize(),
        m.pauseReason(),
        m.createdBy(),
        m.createdAt(),
        m.approvedBy(),
        m.approvedAt(),
        m.finishedAt(),
        counts);
  }

  List<MigrationRow> rows(
      UUID id, RowState state, Outcome classification, String reasonCode, UUID after, int limit) {
    return store.rows(id, state, classification, reasonCode, after, limit);
  }

  RowView view(MigrationRow r) {
    return new RowView(
        r.migrationId(),
        r.paymentId(),
        r.classification(),
        r.state(),
        r.reasonCode(),
        r.reason(),
        r.zoneId(),
        r.intendedLocal(),
        r.oldDueAt(),
        r.proposedDueAt(),
        parse(r.candidates()),
        parse(r.evidence()),
        r.lateAction(),
        r.reversible(),
        r.movedAt(),
        r.verifiedAt(),
        r.revertedAt(),
        r.decidedBy(),
        r.decidedAt(),
        r.lastError(),
        r.failureAcceptedBy());
  }

  AuditPage audit(UUID migrationId, UUID paymentId, Long before, int limit) {
    List<AuditPage.Entry> items =
        jdbc.sql(
                """
                SELECT * FROM audit_log
                WHERE (:migration::uuid IS NULL OR migration_id = :migration::uuid)
                  AND (:payment::uuid IS NULL OR payment_id = :payment::uuid)
                  AND id < :before
                ORDER BY id DESC LIMIT :limit
                """)
            .param("migration", migrationId)
            .param("payment", paymentId)
            .param("before", before == null ? Long.MAX_VALUE : before)
            .param("limit", limit)
            .query(
                (rs, n) ->
                    new AuditPage.Entry(
                        rs.getLong("id"),
                        rs.getObject("at", OffsetDateTime.class).toInstant(),
                        rs.getString("actor"),
                        rs.getString("action"),
                        rs.getObject("migration_id", UUID.class),
                        rs.getObject("payment_id", UUID.class),
                        parse(rs.getString("old_value")),
                        parse(rs.getString("new_value")),
                        rs.getString("reason"),
                        rs.getString("approved_by")))
            .list();
    return new AuditPage(items, next(items, limit, AuditPage.Entry::id));
  }

  private Object parse(String text) {
    return text == null ? null : json.readValue(text, Object.class);
  }
}
