package io.github.vtallahq.rebase.scheduler.audit;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Appends to audit_log inside the transaction that makes the change. */
@Component
public class AuditLog {
  private final JdbcClient jdbc;
  private final Clock clock;
  private final JsonMapper json;

  public AuditLog(JdbcClient jdbc, Clock clock, JsonMapper json) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.json = json;
  }

  public record Entry(
      String actor,
      String action,
      UUID migrationId,
      UUID paymentId,
      Map<String, ?> oldValue,
      Map<String, ?> newValue,
      String reason,
      String approvedBy) {}

  @Transactional(propagation = Propagation.MANDATORY)
  public void append(Entry e) {
    jdbc.sql(
            """
            INSERT INTO audit_log
                (at, actor, action, migration_id, payment_id, old_value, new_value, reason, approved_by)
            VALUES (:at, :actor, :action, :migration, :payment, :old::jsonb, :new::jsonb, :reason,
                :approvedBy)
            """)
        .param("at", utc(clock.instant()))
        .param("actor", e.actor())
        .param("action", e.action())
        .param("migration", e.migrationId())
        .param("payment", e.paymentId())
        .param("old", e.oldValue() == null ? null : json.writeValueAsString(e.oldValue()))
        .param("new", e.newValue() == null ? null : json.writeValueAsString(e.newValue()))
        .param("reason", e.reason())
        .param("approvedBy", e.approvedBy())
        .update();
  }
}
