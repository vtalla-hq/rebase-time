package io.github.vtallahq.rebase.migrator.migration;

import com.zaxxer.hikari.HikariDataSource;
import io.github.vtallahq.rebase.scheduler.audit.AuditLog;
import io.github.vtallahq.rebase.scheduler.claim.ClaimConfiguration;
import io.github.vtallahq.rebase.scheduler.claim.MoveCandidate;
import io.github.vtallahq.rebase.scheduler.claim.MoveOutcome;
import io.github.vtallahq.rebase.scheduler.claim.PaymentClaim;
import io.github.vtallahq.rebase.scheduler.outbox.OutboxWriter;
import io.github.vtallahq.rebase.scheduler.payment.PaymentRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * One migrator process and the scheduler's real worker, on a real database. Building a second Rig
 * on the same database is what a restart, or a second process, looks like.
 */
final class Rig implements AutoCloseable {
  /** An Error, so that nothing in the engine can catch it: what a kill looks like from inside. */
  static final class Killed extends Error {
    Killed(CrashPoint at) {
      super(at.name());
    }
  }

  static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

  /** 09:00 in Vancouver on 4 January under the old rules, then under the new ones. */
  static final Instant OLD_NINE = Instant.parse("2027-01-04T17:00:00Z");

  static final Instant NEW_NINE = Instant.parse("2027-01-04T16:00:00Z");
  static final Instant BEFORE_THE_CHANGE = Instant.parse("2026-01-15T00:00:00Z");
  static final String OPERATOR = "olive-operator";

  final MutableClock clock;
  final JdbcClient jdbc;
  final MigrationEngine engine;
  final MigrationService service;
  final MigrationStore store;
  volatile CrashPoint.Hook hook = point -> {};
  volatile UnaryOperator<Map<UUID, MoveOutcome>> afterClaim = UnaryOperator.identity();

  private final AnnotationConfigApplicationContext context;
  private final Object worker;

  @Configuration
  @EnableTransactionManagement
  static class Transactions {}

  Rig(HikariDataSource db, MutableClock clock) {
    this(db, clock, "row-level");
  }

  Rig(HikariDataSource db, MutableClock clock, String claim) {
    this.clock = clock;
    context = new AnnotationConfigApplicationContext();
    TestPropertyValues.of(
            "rebase.app-version=migrator-test",
            "rebase.claim=" + claim,
            "rebase.worker.enabled=true",
            "rebase.worker.batch-size=7",
            "rebase.migrator.lease=30s",
            "rebase.migrator.busy-pause=1ms",
            "rebase.migrator.scan-page=3")
        .applyTo(context);
    context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance());
    // Wrapped, because a dying process must not close the pool its successor uses.
    context.registerBean(DataSource.class, () -> new DelegatingDataSource(db));
    context.registerBean(Clock.class, () -> clock);
    context.registerBean(JdbcClient.class, () -> JdbcClient.create(db));
    context.registerBean(
        NamedParameterJdbcTemplate.class, () -> new NamedParameterJdbcTemplate(db));
    context.registerBean(PlatformTransactionManager.class, () -> new JdbcTransactionManager(db));
    context.registerBean(
        TransactionTemplate.class,
        () -> new TransactionTemplate(context.getBean(PlatformTransactionManager.class)));
    context.registerBean(JsonMapper.class, () -> JsonMapper.builder().build());
    context.registerBean(MeterRegistry.class, SimpleMeterRegistry::new);
    context.registerBean(CrashPoint.Hook.class, () -> point -> hook.reached(point));
    context.registerBean(ClaimSpy.class, () -> new ClaimSpy(this));
    context.register(
        Transactions.class,
        ClaimConfiguration.class,
        PaymentRepository.class,
        AuditLog.class,
        OutboxWriter.class,
        MigrationStore.class,
        MigrationScanner.class,
        RowMover.class,
        RowVerifier.class,
        RowReverter.class,
        MigrationEngine.class,
        MigrationService.class,
        type("io.github.vtallahq.rebase.scheduler.worker.PaymentWorker"));
    context.refresh();
    jdbc = context.getBean(JdbcClient.class);
    engine = context.getBean(MigrationEngine.class);
    service = context.getBean(MigrationService.class);
    store = context.getBean(MigrationStore.class);
    worker = context.getBean(type("io.github.vtallahq.rebase.scheduler.worker.PaymentWorker"));
  }

  /** Lets a test act in the moment between the claim and the write. */
  private static final class ClaimSpy implements BeanPostProcessor {
    private final Rig rig;

    ClaimSpy(Rig rig) {
      this.rig = rig;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String name) {
      if (!(bean instanceof PaymentClaim real)) {
        return bean;
      }
      return new PaymentClaim() {
        @Override
        public List<UUID> claimDue(Instant now, int limit) {
          return real.claimDue(now, limit);
        }

        @Override
        public Map<UUID, MoveOutcome> claimForMove(List<MoveCandidate> candidates) {
          return rig.afterClaim.apply(real.claimForMove(candidates));
        }
      };
    }
  }

  private static Class<?> type(String name) {
    try {
      return Class.forName(name);
    } catch (ClassNotFoundException e) {
      throw new IllegalStateException(e);
    }
  }

  void killAt(CrashPoint at) {
    hook =
        point -> {
          if (point == at) {
            throw new Killed(at);
          }
        };
  }

  void runWorker() {
    ReflectionTestUtils.invokeMethod(worker, "runDue");
  }

  /** Scans, and leaves the migration READY. */
  UUID scanned() {
    UUID id = service.create("winter 2027", "2025c", "2026f", 4, OPERATOR).id();
    engine.runOnce();
    return id;
  }

  Migration start(UUID id, int percent) {
    service.start(id, percent, OPERATOR);
    engine.runOnce();
    return service.get(id);
  }

  Migration.Status status(UUID id) {
    return service.get(id).status();
  }

  RowState state(UUID migration, UUID payment) {
    return service.row(migration, payment).state();
  }

  int count(String sql, Object... params) {
    return jdbc.sql(sql).params(params).query(Integer.class).single();
  }

  /** The whole payment as JSON, without the version that every update raises. */
  String payment(UUID id) {
    return jdbc.sql("SELECT (to_jsonb(p) - 'row_version')::text FROM payment p WHERE id = ?")
        .param(id)
        .query(String.class)
        .single();
  }

  Instant dueAt(UUID payment) {
    return jdbc.sql("SELECT due_at FROM payment WHERE id = ?")
        .param(payment)
        .query(OffsetDateTime.class)
        .single()
        .toInstant();
  }

  // Synthetic payments. Every shape below means 09:00 in Vancouver unless it says otherwise.

  UUID customer(String region) {
    UUID id = UUID.randomUUID();
    jdbc.sql("INSERT INTO customer VALUES (?, 'Synthetic', ?, now())").params(id, region).update();
    return id;
  }

  UUID utcZone(String type, Instant due, Instant writtenAt) {
    return insert(
        customer("BC"), type, "UTC_ZONE", due, writtenAt, "zone_id", "'America/Vancouver'");
  }

  UUID utcZone() {
    return utcZone("BILL", OLD_NINE, BEFORE_THE_CHANGE);
  }

  UUID localZone(String zone, Instant due) {
    return insert(
        customer("BC"),
        "BILL",
        "LOCAL_ZONE",
        due,
        BEFORE_THE_CHANGE,
        "zone_id, local_date_time",
        "'" + zone + "', '2027-01-04T09:00'");
  }

  UUID utcOnly(String region, Instant due) {
    return insert(customer(region), "BILL", "UTC_ONLY", due, BEFORE_THE_CHANGE, "zone_id", "NULL");
  }

  /** Repeats on Mondays from 28 December. Occurrence 1 is 4 January. */
  UUID weekly(String type, String zone, String endDate) {
    return insert(
        customer("BC"),
        type,
        "RECURRING",
        OLD_NINE,
        BEFORE_THE_CHANGE,
        "zone_id, recur_frequency, recur_interval, recur_start_date, recur_local_time,"
            + " recur_end_date, occurrence_no",
        "'%s', 'WEEKLY', 1, '2026-12-28', '09:00', %s, 1"
            .formatted(zone, endDate == null ? "NULL" : "'" + endDate + "'"));
  }

  UUID insert(
      UUID customer,
      String type,
      String storageCase,
      Instant due,
      Instant writtenAt,
      String columns,
      String values) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            INSERT INTO payment (id, customer_id, payment_type, payee, amount_cents, storage_case,
                due_at, written_at, writer_app_version, %s)
            VALUES (?, ?, ?, 'Synthetic', 100, ?, ?, ?, 'legacy-1', %s)
            """
                .formatted(columns, values))
        .params(
            id,
            customer,
            type,
            storageCase,
            due.atOffset(ZoneOffset.UTC),
            writtenAt.atOffset(ZoneOffset.UTC))
        .update();
    return id;
  }

  /** Keeps the version, as no honest writer can. */
  void tamper(String update, Object... params) {
    jdbc.sql("ALTER TABLE payment DISABLE TRIGGER payment_bump_row_version").update();
    jdbc.sql(update).params(params).update();
    jdbc.sql("ALTER TABLE payment ENABLE TRIGGER payment_bump_row_version").update();
  }

  @Override
  public void close() {
    context.close();
  }
}
