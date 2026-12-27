package io.github.vtallahq.rebase.chaos;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * The containers of one chunk. Each service sees its own jar and nothing else of this machine, so
 * the migrator has no path to the answer key.
 */
final class Stack implements AutoCloseable {
  static final String SCHEDULER = "rebase-chaos-scheduler";
  static final String MIGRATOR = "rebase-chaos-migrator";
  static final String BROKEN = "rebase-chaos-broken-worker";
  private static final String POSTGRES = "rebase-chaos-postgres";
  private static final String KAFKA = "rebase-chaos-kafka";
  private static final String NETWORK = "rebase-chaos";
  private static final int DB_PORT = 25432;
  static final int SCHEDULER_PORT = 28080;
  static final int MIGRATOR_PORT = 28081;
  private static final String JRE = "eclipse-temurin:21-jre-alpine-3.23";

  final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
  // The containers live for one chunk and listen on 127.0.0.1 only.
  private final String password = UUID.randomUUID().toString();
  private final String jwtSecret = UUID.randomUUID() + "-" + UUID.randomUUID();
  private final Path jars;
  private final String claim;
  private final int sessionMs;

  Stack(Path jars, String claim, int sessionMs) {
    this.jars = jars;
    this.claim = claim;
    this.sessionMs = sessionMs;
  }

  void startInfrastructure() throws Exception {
    close(); // whatever an interrupted chunk left behind
    docker("network", "create", NETWORK);
    docker(
        "run",
        "-d",
        "--name",
        POSTGRES,
        "--network",
        NETWORK,
        "--network-alias",
        "postgres",
        "--memory",
        "384m",
        "-p",
        "127.0.0.1:" + DB_PORT + ":5432",
        "-e",
        "POSTGRES_DB=rebase",
        "-e",
        "POSTGRES_USER=rebase",
        "-e",
        "POSTGRES_PASSWORD=" + password,
        "postgres:18.7-alpine",
        "postgres",
        "-c",
        "shared_buffers=64MB",
        "-c",
        "max_connections=60");
    docker(
        "run",
        "-d",
        "--name",
        KAFKA,
        "--network",
        NETWORK,
        "--network-alias",
        "kafka",
        "--memory",
        "640m",
        "-e",
        "KAFKA_NODE_ID=1",
        "-e",
        "KAFKA_PROCESS_ROLES=broker,controller",
        "-e",
        "KAFKA_CONTROLLER_QUORUM_VOTERS=1@localhost:9093",
        "-e",
        "KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER",
        "-e",
        "KAFKA_LISTENERS=INTERNAL://:9092,CONTROLLER://:9093",
        "-e",
        "KAFKA_ADVERTISED_LISTENERS=INTERNAL://kafka:9092",
        "-e",
        "KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=INTERNAL:PLAINTEXT,CONTROLLER:PLAINTEXT",
        "-e",
        "KAFKA_INTER_BROKER_LISTENER_NAME=INTERNAL",
        "-e",
        "KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1",
        "-e",
        "KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR=1",
        "-e",
        "KAFKA_TRANSACTION_STATE_LOG_MIN_ISR=1",
        "-e",
        "KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS=0",
        "-e",
        "KAFKA_HEAP_OPTS=-Xms256m -Xmx256m",
        "apache/kafka:4.4.0");
    // Over TCP: the image's first start listens on the socket alone, then restarts.
    waitFor(
        "PostgreSQL",
        60,
        () ->
            exec("docker", "exec", POSTGRES, "pg_isready", "-h", "127.0.0.1", "-U", "rebase").code()
                == 0);
    waitFor(
        "Kafka",
        60,
        () -> exec("docker", "exec", KAFKA, "nc", "-z", "localhost", "9092").code() == 0);
  }

  Db connect() throws Exception {
    return new Db("jdbc:postgresql://127.0.0.1:" + DB_PORT + "/rebase", "rebase", password);
  }

  /** Extra settings are NAME=value pairs. */
  void startScheduler(Duration clockOffset, String... settings) throws Exception {
    startService(SCHEDULER, "scheduler.jar", SCHEDULER_PORT, 8080, clockOffset, settings);
  }

  void startMigrator(Duration clockOffset, String... settings) throws Exception {
    startService(MIGRATOR, "migrator.jar", MIGRATOR_PORT, 8081, clockOffset, settings);
  }

  /** Runs in place of the scheduler's own worker. */
  void startBrokenWorker(BrokenWorker.Mode mode, Duration clockOffset) throws Exception {
    docker(
        "run",
        "-d",
        "--name",
        BROKEN,
        "--network",
        NETWORK,
        "--memory",
        "192m",
        "-e",
        "REBASE_DB_URL=jdbc:postgresql://postgres:5432/rebase",
        "-e",
        "REBASE_DB_PASSWORD=" + password,
        "-e",
        "REBASE_CLOCK_OFFSET=" + clockOffset,
        "-v",
        jars.resolve("chaos.jar").toAbsolutePath() + ":/app.jar:ro",
        JRE,
        "java",
        "-Xmx96m",
        "-jar",
        "/app.jar",
        "broken-worker",
        mode.name());
  }

  private void startService(
      String name, String jar, int port, int innerPort, Duration clockOffset, String... settings)
      throws Exception {
    List<String> args =
        new ArrayList<>(
            List.of(
                "run",
                "-d",
                "--name",
                name,
                "--network",
                NETWORK,
                "--memory",
                "448m",
                "-p",
                "127.0.0.1:" + port + ":" + innerPort,
                "-e",
                "REBASE_DB_URL=jdbc:postgresql://postgres:5432/rebase",
                "-e",
                "REBASE_DB_USER=rebase",
                "-e",
                "REBASE_DB_PASSWORD=" + password,
                "-e",
                "REBASE_KAFKA=kafka:9092",
                "-e",
                "SPRING_APPLICATION_JSON=" + kafkaSession(),
                "-e",
                "REBASE_JWT_SECRET=" + jwtSecret,
                "-e",
                "REBASE_CLAIM=" + claim,
                "-e",
                "REBASE_CLOCK_OFFSET=" + clockOffset,
                "-e",
                "SPRING_PROFILES_ACTIVE=dev",
                "-v",
                jars.resolve(jar).toAbsolutePath() + ":/app.jar:ro"));
    for (String s : settings) {
      args.add("-e");
      args.add(s);
    }
    // Start-up time dominates a kill run, and the services never live long enough to need C2.
    args.addAll(
        List.of(
            JRE,
            "java",
            "-XX:MaxRAMPercentage=60",
            "-XX:+UseSerialGC",
            "-XX:TieredStopAtLevel=1",
            "-Xshare:auto",
            "-jar",
            "/app.jar"));
    docker(args.toArray(String[]::new));
  }

  /** SIGKILL: no shutdown hook runs, exactly like a crash. */
  void kill(String name) throws Exception {
    docker("kill", "--signal", "KILL", name);
  }

  void restart(String name) throws Exception {
    docker("start", name);
  }

  /**
   * Kafka keeps a killed consumer in its group until this runs out (45 s by default), and no ledger
   * entry is posted meanwhile. Shorter here, so that chunks don't spend their time waiting.
   */
  private String kafkaSession() {
    return ("{\"spring.kafka.consumer.properties\": "
            + "{\"session.timeout.ms\": \"%d\", \"heartbeat.interval.ms\": \"%d\"}}")
        .formatted(sessionMs, sessionMs / 3);
  }

  void remove(String name) throws Exception {
    // Politely: this is the harness tidying up, not a crash it wants to test.
    docker("stop", "--time", "10", name);
    docker("rm", "-f", name);
  }

  void awaitHealthy(String name) throws Exception {
    int port = name.equals(MIGRATOR) ? MIGRATOR_PORT : SCHEDULER_PORT;
    try {
      waitFor(name, 90, () -> healthy(port));
    } catch (IllegalStateException e) {
      throw new IllegalStateException(e.getMessage() + "\n" + logs(name), e);
    }
  }

  private boolean healthy(int port) throws InterruptedException {
    try {
      HttpRequest r =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health"))
              .timeout(Duration.ofSeconds(2))
              .build();
      return http.send(r, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
    } catch (IOException e) {
      return false;
    }
  }

  String logs(String name) throws Exception {
    return exec("docker", "logs", "--tail", "40", name).output();
  }

  @Override
  public void close() throws Exception {
    exec("docker", "rm", "-f", "-v", SCHEDULER, MIGRATOR, BROKEN, POSTGRES, KAFKA);
    exec("docker", "network", "rm", NETWORK);
  }

  interface Check {
    boolean ok() throws Exception;
  }

  static void waitFor(String what, int seconds, Check check) throws Exception {
    Instant end = Instant.now().plusSeconds(seconds);
    while (!check.ok()) {
      if (Instant.now().isAfter(end)) {
        throw new IllegalStateException(what + " not ready after " + seconds + " s");
      }
      Thread.sleep(100);
    }
  }

  private record Result(int code, String output) {}

  private static void docker(String... args) throws Exception {
    List<String> command = new ArrayList<>(List.of("docker"));
    command.addAll(List.of(args));
    Result r = exec(command.toArray(String[]::new));
    if (r.code() != 0) {
      // Not the whole command: it holds the chunk's passwords.
      throw new IllegalStateException("docker " + args[0] + " failed: " + r.output());
    }
  }

  private static Result exec(String... command) throws Exception {
    Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
    String out = new String(p.getInputStream().readAllBytes());
    if (!p.waitFor(60, TimeUnit.SECONDS)) {
      p.destroyForcibly();
      return new Result(-1, out);
    }
    return new Result(p.exitValue(), out);
  }
}
