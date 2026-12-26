package io.github.vtallahq.rebase.scheduler.worker;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import io.github.vtallahq.rebase.scheduler.claim.PaymentClaim;
import io.github.vtallahq.rebase.scheduler.outbox.OutboxWriter;
import io.github.vtallahq.rebase.scheduler.payment.Payment;
import io.github.vtallahq.rebase.scheduler.payment.PaymentRepository;
import io.github.vtallahq.rebase.scheduler.payment.PaymentStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs due payments. The run, the next state and the event commit together or not at all. */
@Component
@ConditionalOnProperty("rebase.worker.enabled")
class PaymentWorker {
  private static final Logger log = LoggerFactory.getLogger(PaymentWorker.class);

  private final PaymentClaim claim;
  private final PaymentRepository payments;
  private final OutboxWriter outbox;
  private final JdbcClient jdbc;
  private final Clock clock;
  private final TransactionTemplate batchTx;
  private final TransactionTemplate paymentTx;
  private final int batchSize;
  private final Counter ran;
  private final Counter held;
  private final Timer claimWait;
  private final Timer lateness;

  PaymentWorker(
      PaymentClaim claim,
      PaymentRepository payments,
      OutboxWriter outbox,
      JdbcClient jdbc,
      Clock clock,
      PlatformTransactionManager txManager,
      MeterRegistry metrics,
      @Value("${rebase.worker.batch-size}") int batchSize) {
    this.claim = claim;
    this.payments = payments;
    this.outbox = outbox;
    this.jdbc = jdbc;
    this.clock = clock;
    this.batchTx = new TransactionTemplate(txManager);
    this.paymentTx = new TransactionTemplate(txManager);
    this.paymentTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    this.batchSize = batchSize;
    this.ran = metrics.counter("rebase.payments.run");
    this.held = metrics.counter("rebase.payments.held");
    this.claimWait =
        Timer.builder("rebase.worker.claim").publishPercentileHistogram().register(metrics);
    this.lateness =
        Timer.builder("rebase.payments.lateness").publishPercentileHistogram().register(metrics);
  }

  @Scheduled(fixedDelayString = "${rebase.worker.poll}")
  void runDue() {
    int claimed;
    do {
      Integer n = batchTx.execute(status -> runBatch());
      claimed = n == null ? 0 : n;
    } while (claimed == batchSize);
  }

  private int runBatch() {
    List<UUID> ids = claimWait.record(() -> claim.claimDue(clock.instant(), batchSize));
    for (Payment payment : payments.findAll(ids)) {
      try {
        paymentTx.executeWithoutResult(status -> run(payment));
      } catch (TransientDataAccessException e) {
        throw e; // nothing wrong with this payment: roll the batch back and try again
      } catch (RuntimeException e) {
        // Otherwise one bad row would block every payment behind it, forever.
        log.error("Payment {} cannot run and is held", payment.id(), e);
        payments.hold(payment.id(), "RUN_FAILED: " + e.getMessage());
        outbox.append(
            "PaymentHeld",
            payment.id(),
            Map.of("runKey", payment.runKey(), "reason", "RUN_FAILED"));
        held.increment();
      }
    }
    return ids.size();
  }

  private void run(Payment p) {
    Instant now = clock.instant();
    jdbc.sql(
            """
            INSERT INTO payment_run (run_key, payment_id, occurrence_no, due_at, ran_at, amount_cents)
            VALUES (:key, :payment, :occurrence, :due, :now, :amount)
            """)
        .param("key", p.runKey())
        .param("payment", p.id())
        .param("occurrence", p.occurrenceNo())
        .param("due", utc(p.dueAt()))
        .param("now", utc(now))
        .param("amount", p.amountCents())
        .update();
    outbox.append(
        "PaymentRun",
        p.id(),
        Map.of(
            "runKey", p.runKey(),
            "occurrenceNo", p.occurrenceNo(),
            "dueAt", p.dueAt().toString(),
            "ranAt", now.toString(),
            "amountCents", p.amountCents(),
            "currency", p.currency()));
    payments.finishOccurrence(p, PaymentStatus.COMPLETED);
    ran.increment();
    lateness.record(Duration.between(p.dueAt(), now));
  }
}
