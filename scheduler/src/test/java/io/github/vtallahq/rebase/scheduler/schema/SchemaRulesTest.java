package io.github.vtallahq.rebase.scheduler.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import io.github.vtallahq.rebase.scheduler.support.RebaseContainers;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The promises in docs/CONTRACT.md that the database itself keeps. */
class SchemaRulesTest {
  private static HikariDataSource db;
  private static JdbcClient jdbc;

  private final UUID payment = UUID.randomUUID();
  private final UUID migration = UUID.randomUUID();

  @BeforeAll
  static void start() {
    db = RebaseContainers.newMigratedDatabase();
    jdbc = JdbcClient.create(db);
  }

  @AfterAll
  static void stop() {
    db.close();
  }

  @BeforeEach
  void insertPaymentAndMigration() {
    jdbc.sql("TRUNCATE payment, customer, migration CASCADE").update();
    UUID customer = UUID.randomUUID();
    jdbc.sql("INSERT INTO customer VALUES (?, 'Synthetic', 'BC', now())").param(customer).update();
    jdbc.sql(
            """
            INSERT INTO payment (id, customer_id, payment_type, payee, amount_cents, storage_case, due_at,
                zone_id, written_at, writer_app_version)
            VALUES (?, ?, 'BILL', 'Synthetic', 100, 'UTC_ZONE', now(), 'America/Vancouver', now(), 'test')
            """)
        .param(payment)
        .param(customer)
        .update();
    insertMigration(migration);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE audit_log SET reason = 'rewritten'",
        "UPDATE audit_log SET reason = 'rewritten' WHERE false",
        "DELETE FROM audit_log",
        "TRUNCATE audit_log"
      })
  void auditHistoryCannotBeChanged(String attack) {
    jdbc.sql(
            "INSERT INTO audit_log (at, actor, action, reason) VALUES (now(), 'me', 'TEST', 'original')")
        .update();

    assertThatThrownBy(() -> jdbc.sql(attack).update()).hasMessageContaining("append-only");
    assertThat(jdbc.sql("SELECT DISTINCT reason FROM audit_log").query(String.class).list())
        .containsExactly("original");
  }

  @Test
  void anyUpdateBumpsTheRowVersionEvenIfTheWriterSetsIt() {
    jdbc.sql("UPDATE payment SET payee = 'x', row_version = 1 WHERE id = ?")
        .param(payment)
        .update();

    assertThat(jdbc.sql("SELECT row_version FROM payment").query(Long.class).single()).isEqualTo(2);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE payment SET zone_id = NULL",
        "UPDATE payment SET local_date_time = now()",
        "UPDATE payment SET storage_case = 'UTC_ONLY'",
        "UPDATE payment SET storage_case = 'LOCAL_ZONE'",
        "UPDATE payment SET storage_case = 'RECURRING'",
        "UPDATE payment SET storage_case = 'SOMETHING'",
        "UPDATE payment SET occurrence_no = 1",
        "UPDATE payment SET status = 'HELD'"
      })
  void aPaymentRowMustMatchItsStorageCase(String breakIt) {
    assertThatThrownBy(() -> jdbc.sql(breakIt).update()).hasMessageContaining("check constraint");
  }

  @Test
  void migrationRowsFollowTheStateMachine() {
    insertRow("PLANNED");
    String claim = ", claimed_by = 'm1', claim_expires_at = now()";
    String release = ", claimed_by = NULL, claim_expires_at = NULL";

    assertThatThrownBy(() -> to("VERIFIED", ", moved_at = now(), moved_row_version = 2"))
        .hasMessageContaining("illegal migration_row transition PLANNED to VERIFIED");
    assertThatThrownBy(() -> to("CLAIMED", "")).hasMessageContaining("check constraint");
    to("CLAIMED", claim);
    to("PLANNED", release);
    to("CLAIMED", claim);
    to("MOVED", release + ", moved_at = now(), moved_row_version = 2");
    to("VERIFIED", "");
    to("REVERTED", "");
    assertThatThrownBy(() -> to("PLANNED", ""))
        .hasMessageContaining("illegal migration_row transition");
  }

  @Test
  void aRowCannotStartHalfwayThrough() {
    assertThatThrownBy(() -> insertRow("OVERTAKEN")).hasMessageContaining("cannot start in state");
  }

  @Test
  void onlyOneMigrationIsActiveAtATime() {
    assertThatThrownBy(() -> insertMigration(UUID.randomUUID()))
        .hasMessageContaining("migration_one_active");

    jdbc.sql("UPDATE migration SET status = 'CANCELLED' WHERE id = ?").param(migration).update();
    assertThatCode(() -> insertMigration(UUID.randomUUID())).doesNotThrowAnyException();
  }

  @Test
  void aMigrationCannotRunWithoutAnApprover() {
    jdbc.sql("UPDATE migration SET status = 'READY'").update();

    assertThatThrownBy(() -> jdbc.sql("UPDATE migration SET status = 'RUNNING'").update())
        .hasMessageContaining("check constraint");
    assertThat(
            jdbc.sql(
                    "UPDATE migration SET status = 'RUNNING', approved_by = 'op', approved_at = now()")
                .update())
        .isEqualTo(1);
  }

  @Test
  void everyMappedRegionZoneIsReal() {
    assertThat(jdbc.sql("SELECT zone_id FROM region_zone").query(String.class).list())
        .isNotEmpty()
        .allMatch(ZoneId.getAvailableZoneIds()::contains);
  }

  private void insertMigration(UUID id) {
    jdbc.sql(
            """
            INSERT INTO migration (id, name, from_tzdb, to_tzdb, created_by, created_at)
            VALUES (?, 'test', '2025c', '2026e', 'op', now())
            """)
        .param(id)
        .update();
  }

  private void insertRow(String state) {
    jdbc.sql(
            """
            INSERT INTO migration_row (migration_id, payment_id, classification, state, reason_code, reason,
                bucket, old_due_at, old_status, old_occurrence_no, expected_row_version, proposed_due_at)
            VALUES (?, ?, 'REPAIRABLE', ?, 'TEST', 'test', 0, now(), 'SCHEDULED', 0, 1, now())
            """)
        .param(migration)
        .param(payment)
        .param(state)
        .update();
  }

  private void to(String state, String also) {
    jdbc.sql("UPDATE migration_row SET state = ?" + also).param(state).update();
  }
}
