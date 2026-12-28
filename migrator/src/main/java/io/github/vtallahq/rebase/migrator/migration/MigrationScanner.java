package io.github.vtallahq.rebase.migrator.migration;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;
import static java.nio.charset.StandardCharsets.UTF_8;

import io.github.vtallahq.rebase.rules.Classification;
import io.github.vtallahq.rebase.rules.Classifier;
import io.github.vtallahq.rebase.rules.CustomerPatterns;
import io.github.vtallahq.rebase.rules.RegionZones;
import io.github.vtallahq.rebase.rules.ScoringRules;
import io.github.vtallahq.rebase.rules.StoredPayment;
import io.github.vtallahq.rebase.rules.TzHistory;
import io.github.vtallahq.rebase.rules.WriterHistory;
import io.github.vtallahq.rebase.scheduler.payment.Payment;
import io.github.vtallahq.rebase.scheduler.payment.PaymentRepository;
import io.github.vtallahq.rebase.scheduler.payment.PaymentStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Queue;
import java.util.UUID;
import java.util.function.Function;
import java.util.zip.CRC32;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Decides every future payment once and stores the decision with its reason. Changes no payment.
 *
 * <p>Pages are inserted in payment order, one transaction each, so after a crash the highest stored
 * payment ID says where to go on. Two processes scanning at once waste work but agree.
 */
@Component
class MigrationScanner {
  private static final UUID BEGINNING = new UUID(0, 0);

  private final MigrationStore store;
  private final PaymentRepository payments;
  private final JdbcClient jdbc;
  private final NamedParameterJdbcTemplate batch;
  private final JsonMapper json;
  private final Clock clock;
  private final TransactionTemplate tx;
  private final CrashPoint.Hook crash;
  private final int pageSize;

  /** Slow to build, so it is kept for the payments that turn up after the scan. */
  private volatile Decider prepared;

  private record Decider(UUID migration, TzHistory history, Classifier classifier) {}

  MigrationScanner(
      MigrationStore store,
      PaymentRepository payments,
      JdbcClient jdbc,
      NamedParameterJdbcTemplate batch,
      JsonMapper json,
      Clock clock,
      PlatformTransactionManager txManager,
      CrashPoint.Hook crash,
      @Value("${rebase.migrator.scan-page}") int pageSize) {
    this.store = store;
    this.payments = payments;
    this.jdbc = jdbc;
    this.batch = batch;
    this.json = json;
    this.clock = clock;
    this.tx = new TransactionTemplate(txManager);
    this.crash = crash;
    this.pageSize = pageSize;
  }

  void scan(Migration m) {
    prepare(m);
    Decider decider = prepared;
    UUID after = lastScanned(m.id());
    while (true) {
      UUID from = after;
      UUID next = tx.execute(s -> scanPage(m, decider, from));
      if (next == null) {
        break;
      }
      crash.reached(CrashPoint.SCAN_PAGE_COMMITTED);
      after = next;
    }
    tx.executeWithoutResult(
        s -> {
          if (isScanning(store.lock(m.id()).orElseThrow())) {
            store.setStatus(m.id(), Migration.Status.READY, null, null);
            crash.reached(CrashPoint.SCAN_END_WRITTEN);
          }
        });
    crash.reached(CrashPoint.SCAN_END_COMMITTED);
  }

  /**
   * Reads every payment once to learn what customers usually do, unless this process has already
   * done so for this migration. Never call it while holding a lock.
   */
  void prepare(Migration m) {
    if (prepared != null && prepared.migration().equals(m.id())) {
      return;
    }
    TzHistory history = TzReleases.history(m.fromTzdb(), m.toTzdb());
    RegionZones regions = regionZones();
    Classifier classifier =
        new Classifier(
            history,
            regions,
            writerHistory(history),
            CustomerPatterns.from(everyPayment(history), history, regions),
            ScoringRules.DEFAULT);
    prepared = new Decider(m.id(), history, classifier);
  }

  /**
   * Decides up to a page of payments that have no row yet: booked behind the scan or after it, or
   * due during it and since moved on to their next occurrence. The caller holds the migration row
   * exclusively. Returns true if there may be more, or if {@link #prepare} has to run first.
   */
  boolean addLatePayments(Migration m) {
    Instant now = clock.instant();
    List<UUID> ids =
        jdbc.sql(
                """
                SELECT id FROM payment p WHERE status = 'SCHEDULED' AND due_at > :now
                    AND NOT EXISTS (SELECT 1 FROM migration_row r
                                    WHERE r.migration_id = :migration AND r.payment_id = p.id)
                ORDER BY id LIMIT :limit
                """)
            .param("now", utc(now))
            .param("migration", m.id())
            .param("limit", pageSize)
            .query(UUID.class)
            .list();
    if (ids.isEmpty()) {
      return false;
    }
    Decider decider = prepared;
    if (decider == null || !decider.migration().equals(m.id())) {
      return true;
    }
    insertRows(m, decider, ids, now);
    return ids.size() == pageSize;
  }

  /** Returns the last payment looked at, or null when there is nothing left to do. */
  private UUID scanPage(Migration m, Decider decider, UUID after) {
    if (!isScanning(store.lockShared(m.id()).orElseThrow())) {
      return null; // cancelled
    }
    Instant now = clock.instant();
    List<UUID> ids =
        jdbc.sql(
                """
                SELECT id FROM payment WHERE status = 'SCHEDULED' AND due_at > :now AND id > :after
                ORDER BY id LIMIT :limit
                """)
            .param("now", utc(now))
            .param("after", after)
            .param("limit", pageSize)
            .query(UUID.class)
            .list();
    if (ids.isEmpty()) {
      return null;
    }
    insertRows(m, decider, ids, now);
    return ids.getLast();
  }

  private void insertRows(Migration m, Decider decider, List<UUID> ids, Instant now) {
    List<Payment> page =
        payments.findAll(ids).stream()
            // The worker may have run one between the two reads.
            .filter(p -> p.status() == PaymentStatus.SCHEDULED && p.dueAt().isAfter(now))
            // Two processes may insert the same page. One order, PostgreSQL's own, so that they
            // cannot
            // deadlock. Java compares UUIDs differently.
            .sorted(Comparator.comparing(p -> p.id().toString()))
            .toList();
    Map<UUID, String> regions = regionsOf(page);
    SqlParameterSource[] rows =
        page.stream()
            .map(
                p -> {
                  StoredPayment stored =
                      StoredPaymentAdapter.adapt(p, regions.get(p.customerId()), decider.history());
                  return insertParameters(m, p, decider.classifier().classify(stored, now));
                })
            .toArray(SqlParameterSource[]::new);
    batch.batchUpdate(
        """
        INSERT INTO migration_row (migration_id, payment_id, classification, state, reason_code,
            reason, candidates, evidence, bucket, zone_id, intended_local, old_due_at, old_status,
            old_occurrence_no, old_tzdb_version, expected_row_version, proposed_due_at)
        VALUES (:migration, :payment, :classification, :state, :code, :reason, :candidates::jsonb,
            :evidence::jsonb, :bucket, :zone, :local, :oldDue, :oldStatus, :oldOccurrence, :oldTzdb,
            :version, :proposed)
        ON CONFLICT DO NOTHING
        """,
        rows);
    crash.reached(CrashPoint.SCAN_PAGE_WRITTEN);
  }

  private SqlParameterSource insertParameters(Migration m, Payment p, Classification c) {
    return new MapSqlParameterSource()
        .addValue("migration", m.id())
        .addValue("payment", p.id())
        .addValue("classification", c.outcome().name())
        .addValue(
            "state",
            switch (c.outcome()) {
              case UNAFFECTED -> RowState.UNAFFECTED.name();
              case REPAIRABLE -> RowState.PLANNED.name();
              case NEEDS_HUMAN -> RowState.NEEDS_REVIEW.name();
            })
        .addValue("code", c.reason().name())
        .addValue("reason", Reasons.sentence(c, m.toTzdb()))
        .addValue("candidates", json.writeValueAsString(c.candidates()))
        .addValue("evidence", json.writeValueAsString(c.evidence()))
        .addValue("bucket", bucket(p.id()))
        .addValue("zone", c.zoneId())
        .addValue("local", c.intendedLocal())
        .addValue("oldDue", utc(p.dueAt()))
        .addValue("oldStatus", p.status().name())
        .addValue("oldOccurrence", p.occurrenceNo())
        .addValue("oldTzdb", p.tzdbVersion())
        .addValue("version", p.rowVersion())
        .addValue("proposed", utc(c.correctedUtc()));
  }

  /** The same payment is always in the same percentile, in every process and every migration. */
  static int bucket(UUID paymentId) {
    CRC32 crc = new CRC32();
    crc.update(paymentId.toString().getBytes(UTF_8));
    return (int) (crc.getValue() % 100);
  }

  private static boolean isScanning(Migration m) {
    return m.status() == Migration.Status.SCANNING;
  }

  private UUID lastScanned(UUID migrationId) {
    return jdbc.sql(
            """
            SELECT payment_id FROM migration_row WHERE migration_id = :id
            ORDER BY payment_id DESC LIMIT 1
            """)
        .param("id", migrationId)
        .query(UUID.class)
        .optional()
        .orElse(BEGINNING);
  }

  private RegionZones regionZones() {
    Map<String, List<String>> zones = new HashMap<>();
    jdbc.sql("SELECT region, zone_id FROM region_zone ORDER BY region, position")
        .query(
            rs -> {
              zones
                  .computeIfAbsent(rs.getString("region"), k -> new ArrayList<>())
                  .add(rs.getString("zone_id"));
            });
    return new RegionZones(zones);
  }

  private WriterHistory writerHistory(TzHistory history) {
    WriterHistory[] writers = {WriterHistory.unknown()};
    jdbc.sql("SELECT app_version, tzdb_version FROM app_release")
        .query(
            rs -> {
              writers[0] =
                  writers[0].with(rs.getString("app_version"), rs.getString("tzdb_version"));
            });
    for (var release : history.releases()) {
      writers[0] =
          writers[0].with(StoredPaymentAdapter.recorded(release.version()), release.version());
    }
    return writers[0];
  }

  private Map<UUID, String> regionsOf(List<Payment> page) {
    Map<UUID, String> regions = new HashMap<>();
    if (!page.isEmpty()) {
      jdbc.sql("SELECT id, region FROM customer WHERE id IN (:ids)")
          .param("ids", page.stream().map(Payment::customerId).distinct().toList())
          .query(
              rs -> {
                regions.put(rs.getObject("id", UUID.class), rs.getString("region"));
              });
    }
    return regions;
  }

  /** All payments, past ones included: a habit is a habit. Holds one page in memory. */
  private Iterable<StoredPayment> everyPayment(TzHistory history) {
    Function<UUID, List<UUID>> pageAfter =
        after ->
            jdbc.sql("SELECT id FROM payment WHERE id > :after ORDER BY id LIMIT :limit")
                .param("after", after)
                .param("limit", pageSize)
                .query(UUID.class)
                .list();
    return () ->
        new Iterator<>() {
          private final Queue<StoredPayment> page = new ArrayDeque<>();
          private UUID after = BEGINNING;

          @Override
          public boolean hasNext() {
            if (page.isEmpty()) {
              List<UUID> ids = pageAfter.apply(after);
              if (!ids.isEmpty()) {
                after = ids.getLast();
                List<Payment> found = payments.findAll(ids);
                Map<UUID, String> regions = regionsOf(found);
                found.forEach(
                    p ->
                        page.add(
                            StoredPaymentAdapter.adapt(p, regions.get(p.customerId()), history)));
              }
            }
            return !page.isEmpty();
          }

          @Override
          public StoredPayment next() {
            if (!hasNext()) {
              throw new NoSuchElementException();
            }
            return page.remove();
          }
        };
  }
}
