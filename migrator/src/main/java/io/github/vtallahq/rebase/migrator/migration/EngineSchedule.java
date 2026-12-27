package io.github.vtallahq.rebase.migrator.migration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
class EngineSchedule {
  @Bean
  @ConditionalOnMissingBean
  CrashPoint.Hook crashHook() {
    return point -> {};
  }

  @Bean
  @ConditionalOnProperty("rebase.migrator.enabled")
  Poller poller(MigrationEngine engine) {
    return new Poller(engine);
  }

  /** An exception is logged by the scheduler, and the next poll carries on from the database. */
  static class Poller {
    private final MigrationEngine engine;

    Poller(MigrationEngine engine) {
      this.engine = engine;
    }

    @Scheduled(fixedDelayString = "${rebase.migrator.poll}")
    void poll() {
      engine.runOnce();
    }
  }
}
