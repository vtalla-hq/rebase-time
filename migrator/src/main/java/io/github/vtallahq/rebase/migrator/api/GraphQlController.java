package io.github.vtallahq.rebase.migrator.api;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toMap;

import io.github.vtallahq.rebase.migrator.migration.MigrationRow;
import io.github.vtallahq.rebase.migrator.migration.MigrationStore;
import io.github.vtallahq.rebase.migrator.migration.RowState;
import io.github.vtallahq.rebase.rules.Outcome;
import io.github.vtallahq.rebase.scheduler.payment.Payment;
import io.github.vtallahq.rebase.scheduler.payment.PaymentRepository;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.graphql.data.method.annotation.SchemaMapping;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Controller;

/** Read-only: the schema has no mutations. Nested payments load in one query per level. */
@Controller
class GraphQlController {
  record StateCount(RowState state, int count) {}

  record RowPage(List<RowView> items, UUID nextCursor) {}

  record Customer(UUID id, String displayName, String region) {}

  record PaymentRun(
      String runKey,
      UUID paymentId,
      int occurrenceNo,
      Instant dueAt,
      Instant ranAt,
      long amountCents) {}

  private final Queries queries;
  private final MigrationStore store;
  private final PaymentRepository payments;
  private final JdbcClient jdbc;

  GraphQlController(
      Queries queries, MigrationStore store, PaymentRepository payments, JdbcClient jdbc) {
    this.queries = queries;
    this.store = store;
    this.payments = payments;
    this.jdbc = jdbc;
  }

  @QueryMapping
  List<MigrationView> migrations(@Argument int first) {
    return queries.migrations(limit(first));
  }

  @QueryMapping
  MigrationView migration(@Argument UUID id) {
    return store.find(id).map(queries::view).orElse(null);
  }

  @QueryMapping
  Payment payment(@Argument UUID id) {
    return payments.find(id).orElse(null);
  }

  @QueryMapping
  AuditPage audit(
      @Argument UUID migrationId,
      @Argument UUID paymentId,
      @Argument int first,
      @Argument Long after) {
    return queries.audit(migrationId, paymentId, after, limit(first));
  }

  @SchemaMapping(typeName = "Migration")
  List<StateCount> counts(MigrationView migration) {
    return migration.counts().entrySet().stream()
        .map(e -> new StateCount(e.getKey(), e.getValue()))
        .toList();
  }

  @SchemaMapping(typeName = "Migration")
  RowPage rows(
      MigrationView migration,
      @Argument RowState state,
      @Argument Outcome classification,
      @Argument String reasonCode,
      @Argument int first,
      @Argument UUID after) {
    int limit = limit(first);
    List<MigrationRow> rows =
        queries.rows(migration.id(), state, classification, reasonCode, after, limit);
    return new RowPage(
        rows.stream().map(queries::view).toList(),
        Queries.next(rows, limit, MigrationRow::paymentId));
  }

  @BatchMapping(typeName = "MigrationRow", field = "payment")
  Map<RowView, Payment> paymentsOf(List<RowView> rows) {
    Map<UUID, Payment> found =
        payments.findAll(rows.stream().map(RowView::paymentId).distinct().toList()).stream()
            .collect(toMap(Payment::id, Function.identity()));
    return rows.stream().distinct().collect(toMap(r -> r, r -> found.get(r.paymentId())));
  }

  @BatchMapping(typeName = "Payment", field = "customer")
  Map<Payment, Customer> customersOf(List<Payment> of) {
    Map<UUID, Customer> found =
        jdbc
            .sql("SELECT id, display_name, region FROM customer WHERE id IN (:ids)")
            .param("ids", of.stream().map(Payment::customerId).distinct().toList())
            .query(Customer.class)
            .list()
            .stream()
            .collect(toMap(Customer::id, Function.identity()));
    return of.stream().distinct().collect(toMap(p -> p, p -> found.get(p.customerId())));
  }

  @BatchMapping(typeName = "Payment", field = "runs")
  Map<Payment, List<PaymentRun>> runsOf(List<Payment> of) {
    Map<UUID, List<PaymentRun>> found =
        jdbc
            .sql("SELECT * FROM payment_run WHERE payment_id IN (:ids) ORDER BY occurrence_no")
            .param("ids", of.stream().map(Payment::id).distinct().toList())
            .query(
                (rs, n) ->
                    new PaymentRun(
                        rs.getString("run_key"),
                        rs.getObject("payment_id", UUID.class),
                        rs.getInt("occurrence_no"),
                        rs.getObject("due_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("ran_at", OffsetDateTime.class).toInstant(),
                        rs.getLong("amount_cents")))
            .list()
            .stream()
            .collect(groupingBy(PaymentRun::paymentId));
    return of.stream()
        .distinct()
        .collect(toMap(p -> p, p -> found.getOrDefault(p.id(), List.of())));
  }

  /** Same bounds as REST, so that one query cannot ask for the whole table. */
  private static int limit(int first) {
    return Math.clamp(first, 1, 200);
  }
}
