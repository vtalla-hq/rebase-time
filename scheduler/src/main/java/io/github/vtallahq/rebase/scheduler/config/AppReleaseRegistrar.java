package io.github.vtallahq.rebase.scheduler.config;

import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Records which timezone rules this release runs with, so later repairs need not guess. */
@Component
class AppReleaseRegistrar implements ApplicationRunner {
  private final JdbcClient jdbc;
  private final Clock clock;
  private final String appVersion;

  AppReleaseRegistrar(
      JdbcClient jdbc, Clock clock, @Value("${rebase.app-version}") String appVersion) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.appVersion = appVersion;
  }

  @Override
  public void run(ApplicationArguments args) {
    jdbc.sql(
            """
            INSERT INTO app_release (app_version, tzdb_version, first_seen_at)
            VALUES (:app, :tzdb, :now)
            ON CONFLICT DO NOTHING
            """)
        .param("app", appVersion)
        .param("tzdb", TzdbVersion.current())
        .param("now", OffsetDateTime.now(clock))
        .update();
  }
}
