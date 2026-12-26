package io.github.vtallahq.rebase.scheduler.support;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Containers shared by every test in the JVM. Testcontainers removes them when the JVM ends. */
public final class RebaseContainers {
  public static final String POSTGRES_IMAGE = "postgres:18.7-alpine";
  public static final String KAFKA_IMAGE = "apache/kafka:4.4.0";

  private static final class Postgres {
    static final PostgreSQLContainer INSTANCE =
        new PostgreSQLContainer(POSTGRES_IMAGE)
            .withCreateContainerCmdModifier(c -> c.getHostConfig().withMemory(512L << 20));

    static {
      INSTANCE.start();
    }
  }

  private static final class Kafka {
    static final KafkaContainer INSTANCE =
        new KafkaContainer(KAFKA_IMAGE)
            .withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx256m")
            .withCreateContainerCmdModifier(c -> c.getHostConfig().withMemory(640L << 20));

    static {
      INSTANCE.start();
    }
  }

  private RebaseContainers() {}

  public static PostgreSQLContainer postgres() {
    return Postgres.INSTANCE;
  }

  public static String kafkaBootstrapServers() {
    return Kafka.INSTANCE.getBootstrapServers();
  }

  /** Creates an empty database, so that test classes cannot see each other's payments. */
  public static String newDatabaseUrl() {
    String name = "t" + UUID.randomUUID().toString().replace("-", "");
    PostgreSQLContainer pg = postgres();
    try (Connection c =
            DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
        Statement s = c.createStatement()) {
      s.execute("CREATE DATABASE " + name);
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
    return "jdbc:postgresql://" + pg.getHost() + ":" + pg.getMappedPort(5432) + "/" + name;
  }

  /** A pool on a new database that already has the full schema. */
  public static HikariDataSource newMigratedDatabase() {
    HikariDataSource ds = new HikariDataSource();
    ds.setJdbcUrl(newDatabaseUrl());
    ds.setUsername(postgres().getUsername());
    ds.setPassword(postgres().getPassword());
    ds.setMaximumPoolSize(16);
    Flyway.configure().dataSource(ds).load().migrate();
    return ds;
  }
}
