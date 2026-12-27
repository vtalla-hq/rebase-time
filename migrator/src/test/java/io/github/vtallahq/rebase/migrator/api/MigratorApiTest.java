package io.github.vtallahq.rebase.migrator.api;

import static io.restassured.RestAssured.given;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import io.github.vtallahq.rebase.scheduler.support.RebaseContainers;
import io.restassured.builder.RequestSpecBuilder;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.yaml.snakeyaml.Yaml;

/** The real service with its engine polling, over HTTP. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "rebase.jwt-secret=" + MigratorApiTest.SECRET,
      "rebase.migrator.poll=50ms",
      // The rows below are due in January 2027. This keeps them in the future whenever this runs.
      "rebase.clock-offset=PT0S"
    })
class MigratorApiTest {
  static final String SECRET = "test-only-secret-test-only-secret";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  RequestMappingHandlerMapping mappings;

  private RequestSpecification operator;
  private RequestSpecification auditor;

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry p) {
    String url = RebaseContainers.newDatabaseUrl();
    p.add("spring.datasource.url", () -> url);
    p.add("spring.datasource.username", RebaseContainers.postgres()::getUsername);
    p.add("spring.datasource.password", RebaseContainers.postgres()::getPassword);
  }

  @BeforeEach
  void signIn() {
    operator = as("olive-operator", "operator");
    auditor = as("arlo-auditor", "auditor");
  }

  @Test
  void aMigrationFromScanToUndo() {
    UUID stale = payment("2026-01-15T00:00:00Z");
    UUID unclear = payment("2026-12-01T00:00:00Z");
    String id = create().statusCode(202).body("status", equalTo("SCANNING")).extract().path("id");
    create().statusCode(409).contentType("application/problem+json");
    awaitStatus(id, "READY");

    given(auditor)
        .get("/api/v1/migrations/" + id)
        .then()
        .statusCode(200)
        .body("counts.PLANNED", equalTo(1))
        .body("counts.NEEDS_REVIEW", equalTo(1))
        .body("rolloutPercent", equalTo(0))
        .body("approvedBy", nullValue());
    given(auditor)
        .get("/api/v1/migrations/" + id + "/rows?classification=NEEDS_HUMAN")
        .then()
        .statusCode(200)
        .body("nextCursor", nullValue())
        .body("items", hasSize(1))
        .body("items[0].paymentId", equalTo(unclear.toString()))
        .body("items[0].reasonCode", equalTo("INSUFFICIENT_EVIDENCE"))
        .body("items[0].candidates.local", hasItem("2027-01-04T09:00:00"))
        .body("items[0].candidates.correctedUtc", hasItem("2027-01-04T16:00:00Z"))
        .body("items[0].candidates[0].tzVersions", notNullValue())
        .body("items[0].evidence[0].kind", equalTo("WRITE_TIME"))
        .body("items[0].reversible", equalTo(false));
    given(auditor)
        .get("/api/v1/migrations/" + id + "/rows?state=PLANNED")
        .then()
        .body("items[0].intendedLocal", equalTo("2027-01-04T09:00:00"));

    String row = "/api/v1/migrations/" + id + "/rows/" + unclear;
    given(operator)
        .body(Map.of("decision", "APPROVE", "reason", "forgot the time"))
        .post(row + "/decision")
        .then()
        .statusCode(422);
    given(operator)
        .body(Map.of("decision", "REJECT", "reason", "customer confirmed 10:00"))
        .post(row + "/decision")
        .then()
        .statusCode(200)
        .body("state", equalTo("REJECTED"))
        .body("decidedBy", equalTo("olive-operator"));

    given(operator)
        .body(Map.of("percent", 100))
        .post("/api/v1/migrations/" + id + "/start")
        .then()
        .statusCode(200)
        .body("status", equalTo("RUNNING"))
        .body("approvedBy", equalTo("olive-operator"));
    awaitStatus(id, "COMPLETED");

    graphql(
            """
            { migration(id: "%s") {
                status counts { state count }
                rows(state: VERIFIED) { nextCursor items {
                  reversible oldDueAt proposedDueAt intendedLocal candidates evidence lateAction
                  payment { id dueAt amountCents storageCase localDateTime tzdbVersion
                            customer { displayName region } runs { runKey } } } } }
              payment(id: "%s") { status customer { region } }
              nothing: payment(id: "%s") { id }
              gone: migration(id: "%s") { id }
              migrations { id name }
              audit(paymentId: "%s", first: 1) { nextCursor items {
                action actor approvedBy oldValue newValue at } } }
            """
                .formatted(id, unclear, UUID.randomUUID(), UUID.randomUUID(), stale))
        .statusCode(200)
        .body("errors", nullValue())
        .body("data.migration.status", equalTo("COMPLETED"))
        .body("data.migration.counts.state", hasItem("VERIFIED"))
        .body("data.migration.rows.items", hasSize(1))
        .body("data.migration.rows.items[0].reversible", equalTo(true))
        .body("data.migration.rows.items[0].oldDueAt", equalTo("2027-01-04T17:00:00Z"))
        .body("data.migration.rows.items[0].intendedLocal", equalTo("2027-01-04T09:00:00"))
        .body("data.migration.rows.items[0].candidates[0].zoneId", equalTo("America/Vancouver"))
        .body("data.migration.rows.items[0].payment.id", equalTo(stale.toString()))
        .body("data.migration.rows.items[0].payment.dueAt", equalTo("2027-01-04T16:00:00Z"))
        .body("data.migration.rows.items[0].payment.customer.region", equalTo("BC"))
        .body("data.migration.rows.items[0].payment.runs", empty())
        .body("data.payment.status", equalTo("SCHEDULED"))
        .body("data.nothing", nullValue())
        .body("data.gone", nullValue())
        .body("data.migrations[0].id", equalTo(id))
        .body("data.audit.items[0].action", equalTo("ROW_MOVED"))
        .body("data.audit.items[0].approvedBy", equalTo("olive-operator"))
        .body("data.audit.items[0].oldValue.dueAt", equalTo("2027-01-04T17:00:00Z"))
        .body("data.audit.nextCursor", notNullValue());

    given(operator)
        .body(Map.of("reason", "customer objects"))
        .post("/api/v1/migrations/" + id + "/rows/" + stale + "/revert")
        .then()
        .statusCode(200)
        .body("state", equalTo("REVERTED"));
    given(operator)
        .body(Map.of("reason", "all of it"))
        .post("/api/v1/migrations/" + id + "/revert")
        .then()
        .statusCode(202)
        .body("status", equalTo("REVERTING"));
    awaitStatus(id, "REVERTED");

    int newest =
        given(auditor)
            .get("/api/v1/audit?limit=1&migrationId=" + id)
            .then()
            .statusCode(200)
            .body("items", hasSize(1))
            .body("items[0].action", equalTo("MIGRATION_REVERTED"))
            .extract()
            .path("nextCursor");
    given(auditor)
        .get("/api/v1/audit?migrationId=" + id + "&cursor=" + newest)
        .then()
        .body("items.action", hasItem("MIGRATION_CREATED"))
        .body("items.action", hasItem("ROW_REJECTED"));
    given(auditor).get("/api/v1/migrations").then().body("[0].id", equalTo(id));

    // Leaves nothing active behind for the other tests.
    String next = create().statusCode(202).extract().path("id");
    awaitStatus(next, "READY");
    given(operator)
        .body(Map.of("reason", "only a test"))
        .post("/api/v1/migrations/" + next + "/pause")
        .then()
        .statusCode(409);
    given(operator)
        .body(Map.of("reason", "only a test"))
        .post("/api/v1/migrations/" + next + "/cancel")
        .then()
        .statusCode(200)
        .body("status", equalTo("CANCELLED"));
    aFailedVerificationNeedsAPersonsNameOnIt(stale, unclear);
  }

  private void aFailedVerificationNeedsAPersonsNameOnIt(UUID failed, UUID unclear) {
    String id = create().statusCode(202).extract().path("id");
    awaitStatus(id, "READY");
    String rows = "/api/v1/migrations/" + id + "/rows/";
    Map<String, String> accept = Map.of("decision", "ACCEPT_FAILURE", "reason", "asked for 10:00");
    given(operator).body(accept).post(rows + failed + "/decision").then().statusCode(409);

    // One statement, so the engine cannot act on a state in between.
    jdbc.sql(
            """
        DO $$ BEGIN
          UPDATE migration SET status = 'RUNNING', rollout_percent = 1, approved_by = 'x'
              WHERE id = '%1$s';
          UPDATE migration SET status = 'PAUSED' WHERE id = '%1$s';
          UPDATE migration_row SET state = 'CLAIMED', claimed_by = 'x', claim_expires_at = now()
              WHERE migration_id = '%1$s' AND payment_id = '%2$s';
          UPDATE migration_row SET state = 'MOVED', claimed_by = NULL, claim_expires_at = NULL,
              moved_at = now(), moved_row_version = expected_row_version, last_error = 'wrong time'
              WHERE migration_id = '%1$s' AND payment_id = '%2$s';
        END $$
        """
                .formatted(id, failed))
        .update();
    given(auditor).body(accept).post(rows + failed + "/decision").then().statusCode(403);
    given(operator)
        .body(accept)
        .post(rows + failed + "/decision")
        .then()
        .statusCode(200)
        .body("state", equalTo("MOVED"))
        .body("lastError", equalTo("wrong time"))
        .body("failureAcceptedBy", equalTo("olive-operator"));

    given(operator)
        .body(Map.of("percent", 100))
        .post("/api/v1/migrations/" + id + "/start")
        .then()
        .statusCode(200);
    given(operator)
        .body(Map.of("decision", "REJECT", "reason", "answered while it runs"))
        .post(rows + unclear + "/decision")
        .then()
        .statusCode(200);
    awaitStatus(id, "COMPLETED");
    graphql(
            "{ migration(id: \"%s\") { rows(state: MOVED) { items { failureAcceptedBy } } } }"
                .formatted(id))
        .body("data.migration.rows.items.failureAcceptedBy", hasItem("olive-operator"));
  }

  @Test
  void auditorsReadAndOnlyOperatorsWrite() {
    String any = "/api/v1/migrations/" + UUID.randomUUID();
    Map<String, Object> reason = Map.of("reason", "x");
    for (String path :
        List.of(
            "/start",
            "/pause",
            "/cancel",
            "/revert",
            "/rows/" + UUID.randomUUID() + "/revert",
            "/rows/" + UUID.randomUUID() + "/decision")) {
      given(auditor).body(reason).post(any + path).then().statusCode(403);
      given().port(port).body(reason).post(any + path).then().statusCode(401);
    }
    given(auditor)
        .body(Map.of("policy", "ASK"))
        .put("/api/v1/late-policies/BILL")
        .then()
        .statusCode(403);
    given(auditor).body(Map.of()).post("/api/v1/migrations").then().statusCode(403);
    given().port(port).get("/api/v1/audit").then().statusCode(401);
    given()
        .port(port)
        .contentType(ContentType.JSON)
        .body(Map.of("query", "{ migrations { id } }"))
        .post("/graphql")
        .then()
        .statusCode(401);
    given(auditor).get("/api/v1/late-policies").then().statusCode(200).body("", hasSize(4));
  }

  @Test
  void policiesChangeAndBadRequestsExplainThemselves() {
    given(operator)
        .body(Map.of("policy", "ASK"))
        .put("/api/v1/late-policies/RENT")
        .then()
        .statusCode(200)
        .body("policy", equalTo("ASK"));
    given(operator)
        .body(Map.of("policy", "ASK"))
        .put("/api/v1/late-policies/GIFT")
        .then()
        .statusCode(404)
        .contentType("application/problem+json");
    given(operator)
        .body(Map.of("policy", "MAYBE"))
        .put("/api/v1/late-policies/RENT")
        .then()
        .statusCode(400);
    given(operator).body(Map.of("name", "x")).post("/api/v1/migrations").then().statusCode(400);
    given(operator)
        .body(Map.of("name", "x", "fromTzdb", "2026f", "toTzdb", "2025c", "batchSize", 5))
        .post("/api/v1/migrations")
        .then()
        .statusCode(422)
        .body("detail", containsString("2026f"));
    String missing = "/api/v1/migrations/" + UUID.randomUUID();
    given(auditor).get(missing).then().statusCode(404);
    given(auditor).get(missing + "/rows").then().statusCode(404);
    given(auditor).get("/api/v1/migrations/not-a-uuid").then().statusCode(400);
    given(auditor).get("/api/v1/audit?limit=201").then().statusCode(400);
    given(operator).body(Map.of("percent", 0)).post(missing + "/start").then().statusCode(400);
  }

  @Test
  void graphQlCannotWrite() {
    graphql("mutation { cancel(id: \"x\") { id } }").body("errors", hasSize(1));
    graphql("{ __schema { mutationType { name } } }")
        .body("data.__schema.mutationType", nullValue());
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
                        && ((List<String>) o.get("tags")).contains("migrator")) {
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
  void healthAndMetricsNeedNoToken() {
    given().port(port).get("/actuator/health/readiness").then().statusCode(200);
    given().port(port).get("/actuator/prometheus").then().statusCode(200);
  }

  private ValidatableResponse create() {
    return given(operator)
        .body(Map.of("name", "winter 2027", "fromTzdb", "2025c", "toTzdb", "2026f"))
        .post("/api/v1/migrations")
        .then();
  }

  private void awaitStatus(String id, String status) {
    await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> given(auditor).get("/api/v1/migrations/" + id).path("status"), status::equals);
  }

  private ValidatableResponse graphql(String query) {
    return given(auditor).body(Map.of("query", query)).post("/graphql").then();
  }

  private RequestSpecification as(String name, String role) {
    NimbusJwtEncoder encoder =
        new NimbusJwtEncoder(
            new ImmutableSecret<>(new SecretKeySpec(SECRET.getBytes(UTF_8), "HmacSHA256")));
    JwtClaimsSet claims =
        JwtClaimsSet.builder()
            .issuer("rebase")
            .subject(name)
            .expiresAt(Instant.now().plusSeconds(600))
            .claim("roles", List.of(role))
            .build();
    String token =
        encoder
            .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
            .getTokenValue();
    return new RequestSpecBuilder()
        .setPort(port)
        .setContentType(ContentType.JSON)
        .addHeader("Authorization", "Bearer " + token)
        .build();
  }

  private UUID payment(String writtenAt) {
    UUID customer = UUID.randomUUID();
    UUID id = UUID.randomUUID();
    jdbc.sql("INSERT INTO customer VALUES (?, 'Synthetic', 'BC', now())").param(customer).update();
    jdbc.sql(
            """
            INSERT INTO payment (id, customer_id, payment_type, payee, amount_cents, storage_case,
                due_at, zone_id, written_at, writer_app_version)
            VALUES (?, ?, 'BILL', 'Synthetic', 100, 'UTC_ZONE', '2027-01-04T17:00Z',
                'America/Vancouver', ?::timestamptz, 'legacy-1')
            """)
        .params(id, customer, writtenAt)
        .update();
    return id;
  }
}
