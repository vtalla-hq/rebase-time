package io.github.vtallahq.rebase.scheduler;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import io.github.vtallahq.rebase.scheduler.support.RebaseContainers;
import io.micrometer.core.instrument.MeterRegistry;
import io.restassured.builder.RequestSpecBuilder;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.yaml.snakeyaml.Yaml;

/**
 * The whole path with nothing mocked: HTTP, PostgreSQL, the worker, the outbox, Kafka, the ledger.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "rebase.jwt-secret=test-only-secret-test-only-secret",
      "rebase.worker.poll=50ms",
      "rebase.outbox.poll=50ms"
    })
@ActiveProfiles("dev")
class SchedulerEndToEndTest {
  private static final ZoneId VANCOUVER = ZoneId.of("America/Vancouver");
  private static final Duration PATIENCE = Duration.ofSeconds(30);

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired MeterRegistry metrics;
  @Autowired KafkaTemplate<String, String> kafka;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  RequestMappingHandlerMapping mappings;

  private RequestSpecification operator;
  private RequestSpecification auditor;
  private String customerId;

  @DynamicPropertySource
  static void containers(DynamicPropertyRegistry p) {
    String url = RebaseContainers.newDatabaseUrl();
    p.add("spring.datasource.url", () -> url);
    p.add("spring.datasource.username", RebaseContainers.postgres()::getUsername);
    p.add("spring.datasource.password", RebaseContainers.postgres()::getPassword);
    p.add("spring.kafka.bootstrap-servers", RebaseContainers::kafkaBootstrapServers);
  }

  @BeforeEach
  void signIn() {
    operator = as("operator");
    auditor = as("auditor");
    customerId =
        given(operator)
            .body(Map.of("displayName", "Synthetic Customer", "region", "BC"))
            .post("/api/v1/customers")
            .then()
            .statusCode(201)
            .extract()
            .path("id");
  }

  @Test
  void aBookedPaymentRunsOnceAndItsEventIsAppliedOnceEvenWhenSentTwice() {
    LocalDateTime local =
        LocalDateTime.now(VANCOUVER).plusSeconds(2).truncatedTo(ChronoUnit.SECONDS);
    String id =
        given(operator)
            .body(oneTime(local))
            .post("/api/v1/payments")
            .then()
            .statusCode(201)
            .body("storageCase", equalTo("LOCAL_ZONE"))
            .body("dueAt", equalTo(local.atZone(VANCOUVER).toInstant().toString()))
            .extract()
            .path("id");

    await().atMost(PATIENCE).until(() -> ledgerEntries(id) == 1);

    given(auditor).get("/api/v1/payments/" + id).then().body("status", equalTo("COMPLETED"));
    given(auditor)
        .get("/api/v1/payments/" + id + "/runs")
        .then()
        .body("", hasSize(1))
        .body("[0].runKey", equalTo(id + ":0"));

    // What a publisher crash between the Kafka send and the database commit leaves behind.
    double duplicatesBefore = metrics.counter("rebase.ledger.duplicates").count();
    await().atMost(PATIENCE).until(() -> unpublished(id) == 0);
    assertThat(
            jdbc.sql("UPDATE outbox_event SET published_at = NULL WHERE message_key = ?")
                .param(id)
                .update())
        .isEqualTo(1);

    await()
        .atMost(PATIENCE)
        .until(() -> metrics.counter("rebase.ledger.duplicates").count() == duplicatesBefore + 1);
    assertThat(ledgerEntries(id)).isEqualTo(1);
  }

  @Test
  void aRecurringPaymentRunsThenSchedulesTheNextLocalTime() {
    LocalDateTime first =
        LocalDateTime.now(VANCOUVER).plusSeconds(2).truncatedTo(ChronoUnit.SECONDS);
    Map<String, Object> body = payment();
    body.put(
        "recurrence",
        Map.of(
            "frequency",
            "WEEKLY",
            "interval",
            1,
            "startDate",
            first.toLocalDate().toString(),
            "localTime",
            first.toLocalTime().toString()));
    String id =
        given(operator)
            .body(body)
            .post("/api/v1/payments")
            .then()
            .statusCode(201)
            .extract()
            .path("id");

    await().atMost(PATIENCE).until(() -> ledgerEntries(id) == 1);

    given(auditor)
        .get("/api/v1/payments/" + id)
        .then()
        .body("status", equalTo("SCHEDULED"))
        .body("occurrenceNo", equalTo(1))
        .body("dueAt", equalTo(first.plusWeeks(1).atZone(VANCOUVER).toInstant().toString()));
  }

  @Test
  void aPaymentThatCannotRunIsHeldAndDoesNotBlockTheOthers() {
    String broken =
        given(operator).body(nextYear()).post("/api/v1/payments").then().extract().path("id");
    String fine =
        given(operator).body(nextYear()).post("/api/v1/payments").then().extract().path("id");
    // A legacy row whose zone no longer resolves: its next occurrence cannot be computed.
    jdbc.sql(
            """
            UPDATE payment SET storage_case = 'RECURRING', local_date_time = NULL, zone_id = 'Mars/Base',
                recur_frequency = 'DAILY', recur_interval = 1, recur_start_date = CURRENT_DATE,
                recur_local_time = '09:00', due_at = now() - interval '1 hour'
            WHERE id = ?::uuid
            """)
        .param(broken)
        .update();
    jdbc.sql("UPDATE payment SET due_at = now() WHERE id = ?::uuid").param(fine).update();

    await().atMost(PATIENCE).until(() -> ledgerEntries(fine) == 1);
    given(auditor)
        .get("/api/v1/payments/" + broken)
        .then()
        .body("status", equalTo("HELD"))
        .body("heldReason", containsString("RUN_FAILED"));
    assertThat(ledgerEntries(broken)).isZero();
    given(auditor).get("/api/v1/payments/" + broken + "/runs").then().body("", hasSize(0));
  }

  @Test
  void anOperatorAnswersAHeldPaymentAndTheAnswerIsAudited() {
    String run = held();
    String skip = held();

    decide(run, "RUN_NOW").then().statusCode(200).body("status", equalTo("SCHEDULED"));
    decide(skip, "SKIP")
        .then()
        .statusCode(200)
        .body("status", equalTo("SKIPPED"))
        .body("heldReason", nullValue());
    decide(skip, "RUN_NOW").then().statusCode(409);

    await().atMost(PATIENCE).until(() -> ledgerEntries(run) == 1);
    assertThat(ledgerEntries(skip)).isZero();
    assertThat(
            jdbc.sql(
                    "SELECT actor || ' ' || action || ' ' || (new_value ->> 'status') FROM audit_log WHERE payment_id = ?::uuid")
                .param(skip)
                .query(String.class)
                .list())
        .containsExactly("olive-operator HELD_SKIP SKIPPED");
  }

  @Test
  void aRetriedBookingWithTheSameKeyDoesNotBookTwice() {
    String key = UUID.randomUUID().toString();
    Map<String, Object> body = nextYear();
    String first =
        given(operator)
            .header("Idempotency-Key", key)
            .body(body)
            .post("/api/v1/payments")
            .then()
            .statusCode(201)
            .extract()
            .path("id");
    given(operator)
        .header("Idempotency-Key", key)
        .body(body)
        .post("/api/v1/payments")
        .then()
        .statusCode(200)
        .body("id", equalTo(first));

    body.put("amountCents", 999);
    given(operator)
        .header("Idempotency-Key", key)
        .body(body)
        .post("/api/v1/payments")
        .then()
        .statusCode(409);
  }

  @Test
  void cancellingStopsAPaymentOnce() {
    String id =
        given(operator).body(nextYear()).post("/api/v1/payments").then().extract().path("id");
    Map<String, String> reason = Map.of("reason", "customer asked");

    given(operator)
        .body(reason)
        .post("/api/v1/payments/" + id + "/cancel")
        .then()
        .statusCode(200)
        .body("status", equalTo("CANCELLED"));
    given(operator).body(reason).post("/api/v1/payments/" + id + "/cancel").then().statusCode(409);
  }

  @Test
  void rolesDecideWhoMayWrite() {
    given().port(port).get("/api/v1/payments").then().statusCode(401);
    given(auditor).body(nextYear()).post("/api/v1/payments").then().statusCode(403);
    given(auditor).get("/api/v1/payments").then().statusCode(200);
    given()
        .port(port)
        .header("Authorization", "Bearer not-a-token")
        .get("/api/v1/payments")
        .then()
        .statusCode(401);
  }

  @Test
  void badBookingsAreRefusedWithAReason() {
    Map<String, Object> past = oneTime(LocalDateTime.now(VANCOUVER).minusDays(1));
    given(operator)
        .body(past)
        .post("/api/v1/payments")
        .then()
        .statusCode(422)
        .body("detail", containsString("already passed"));

    Map<String, Object> badZone = nextYear();
    badZone.put("zoneId", "Mars/Base");
    given(operator)
        .body(badZone)
        .post("/api/v1/payments")
        .then()
        .statusCode(422)
        .body("detail", containsString("Mars/Base"));

    given(operator).body(payment()).post("/api/v1/payments").then().statusCode(422);

    Map<String, Object> free = nextYear();
    free.put("amountCents", 0);
    given(operator).body(free).post("/api/v1/payments").then().statusCode(400);
  }

  @Test
  void aMessageNobodyCanReadGoesToTheDeadLetterTopicAndTheConsumerCarriesOn() {
    kafka.send("rebase.payment-events.v1", "x", "not json").join();

    LocalDateTime soon = LocalDateTime.now(VANCOUVER).plusSeconds(1);
    String id =
        given(operator).body(oneTime(soon)).post("/api/v1/payments").then().extract().path("id");
    await().atMost(PATIENCE).until(() -> ledgerEntries(id) == 1);

    try (var consumer = deadLetterConsumer()) {
      var records =
          org.springframework.kafka.test.utils.KafkaTestUtils.getRecords(consumer, PATIENCE);
      assertThat(records).extracting(r -> r.value()).contains("not json");
    }
  }

  /** Other modules build against the file, so a path that exists on one side only is a bug. */
  @Test
  @SuppressWarnings("unchecked")
  void theServedPathsAreExactlyTheOnesInTheContract() throws IOException {
    Set<String> written = new TreeSet<>();
    try (var in = Files.newInputStream(Path.of("..", "docs", "openapi.yaml"))) {
      Map<String, Map<String, Object>> paths =
          (Map<String, Map<String, Object>>) new Yaml().<Map<String, Object>>load(in).get("paths");
      paths.forEach(
          (path, methods) ->
              methods.forEach(
                  (method, operation) -> {
                    if (operation instanceof Map<?, ?> o
                        && ((List<String>) o.get("tags")).contains("scheduler")) {
                      written.add(method.toUpperCase(Locale.ROOT) + " " + path);
                    }
                  }));
    }
    Set<String> served = new TreeSet<>();
    mappings
        .getHandlerMethods()
        .keySet()
        .forEach(
            m ->
                m.getPatternValues().stream()
                    .filter(path -> path.startsWith("/api/"))
                    .forEach(
                        path ->
                            m.getMethodsCondition()
                                .getMethods()
                                .forEach(method -> served.add(method + " " + path))));

    assertThat(served).isNotEmpty().isEqualTo(written);
  }

  @Test
  void theReleaseRecordsItsTimezoneRulesAndPrometheusCanScrape() {
    assertThat(jdbc.sql("SELECT tzdb_version FROM app_release").query(String.class).single())
        .matches("20\\d\\d[a-z]");
    given()
        .port(port)
        .get("/actuator/prometheus")
        .then()
        .statusCode(200)
        .body(containsString("rebase_payments_run_total"))
        .body(containsString("rebase_outbox_pending"));
  }

  private org.apache.kafka.clients.consumer.Consumer<String, String> deadLetterConsumer() {
    var consumer =
        new org.apache.kafka.clients.consumer.KafkaConsumer<>(
            Map.<String, Object>of(
                "bootstrap.servers", RebaseContainers.kafkaBootstrapServers(),
                "group.id", UUID.randomUUID().toString(),
                "auto.offset.reset", "earliest"),
            new org.apache.kafka.common.serialization.StringDeserializer(),
            new org.apache.kafka.common.serialization.StringDeserializer());
    consumer.subscribe(List.of("rebase.payment-events.v1-dlt"));
    return consumer;
  }

  private String held() {
    String id =
        given(operator).body(nextYear()).post("/api/v1/payments").then().extract().path("id");
    jdbc.sql(
            "UPDATE payment SET status = 'HELD', held_reason = 'LATE_ASK', due_at = now() WHERE id = ?::uuid")
        .param(id)
        .update();
    return id;
  }

  private io.restassured.response.Response decide(String id, String decision) {
    return given(operator)
        .body(Map.of("decision", decision, "reason", "called the customer"))
        .post("/api/v1/payments/" + id + "/decision");
  }

  private RequestSpecification as(String role) {
    String name = role.equals("operator") ? "olive-operator" : "arlo-auditor";
    String token =
        given()
            .port(port)
            .contentType(ContentType.JSON)
            .body(Map.of("subject", name, "role", role))
            .post("/api/v1/dev/token")
            .then()
            .statusCode(200)
            .extract()
            .path("accessToken");
    return new RequestSpecBuilder()
        .setPort(port)
        .setContentType(ContentType.JSON)
        .addHeader("Authorization", "Bearer " + token)
        .build();
  }

  private Map<String, Object> payment() {
    Map<String, Object> body = new HashMap<>();
    body.put("customerId", customerId);
    body.put("paymentType", "BILL");
    body.put("payee", "Synthetic Hydro");
    body.put("amountCents", 12_345);
    body.put("zoneId", VANCOUVER.getId());
    return body;
  }

  private Map<String, Object> oneTime(LocalDateTime local) {
    Map<String, Object> body = payment();
    body.put("localDateTime", local.toString());
    return body;
  }

  private Map<String, Object> nextYear() {
    return oneTime(LocalDateTime.now(VANCOUVER).plusYears(1).truncatedTo(ChronoUnit.SECONDS));
  }

  private int ledgerEntries(String id) {
    return jdbc.sql("SELECT count(*) FROM ledger_entry WHERE payment_id = ?::uuid")
        .param(id)
        .query(Integer.class)
        .single();
  }

  private int unpublished(String id) {
    return jdbc.sql(
            "SELECT count(*) FROM outbox_event WHERE message_key = ? AND published_at IS NULL")
        .param(id)
        .query(Integer.class)
        .single();
  }
}
