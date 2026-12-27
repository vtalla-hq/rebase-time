package io.github.vtallahq.rebase.migrator;

import io.github.vtallahq.rebase.migrator.dbscan.ScanCommand;
import io.github.vtallahq.rebase.scheduler.audit.AuditLog;
import io.github.vtallahq.rebase.scheduler.claim.ClaimConfiguration;
import io.github.vtallahq.rebase.scheduler.config.ClockConfiguration;
import io.github.vtallahq.rebase.scheduler.outbox.OutboxWriter;
import io.github.vtallahq.rebase.scheduler.payment.PaymentRepository;
import io.github.vtallahq.rebase.scheduler.security.SecurityConfiguration;
import java.util.Arrays;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@Import({
  ClaimConfiguration.class,
  SecurityConfiguration.class,
  ClockConfiguration.class,
  OutboxWriter.class,
  AuditLog.class,
  PaymentRepository.class
})
public class MigratorApplication {
  public static void main(String[] args) {
    if (args.length > 0 && args[0].equals("scan")) {
      // Before Spring starts, so that Flyway can never touch somebody else's database.
      System.exit(
          ScanCommand.run(
              Arrays.copyOfRange(args, 1, args.length), System.getenv(), System.out, System.err));
    }
    SpringApplication.run(MigratorApplication.class, args);
  }
}
