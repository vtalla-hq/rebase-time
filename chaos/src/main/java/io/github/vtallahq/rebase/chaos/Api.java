package io.github.vtallahq.rebase.chaos;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The few calls an operator makes. */
final class Api {
  private final HttpClient http;
  final String token;

  Api(HttpClient http) throws Exception {
    this.http = http;
    this.token =
        field(
            "accessToken",
            post(
                Stack.SCHEDULER_PORT,
                "/api/v1/dev/token",
                "{\"subject\": \"chaos-harness\", \"role\": \"operator\"}",
                null));
  }

  String createCustomer() throws Exception {
    return field(
        "id",
        post(
            Stack.SCHEDULER_PORT,
            "/api/v1/customers",
            "{\"displayName\": \"Synthetic load customer\", \"region\": \"ON\"}",
            token));
  }

  void createMigration(String from, String to, int batch) throws Exception {
    post(
        Stack.MIGRATOR_PORT,
        "/api/v1/migrations",
        "{\"name\": \"chaos\", \"fromTzdb\": \"%s\", \"toTzdb\": \"%s\", \"batchSize\": %d}"
            .formatted(from, to, batch),
        token);
  }

  void startMigration(String id) throws Exception {
    post(Stack.MIGRATOR_PORT, "/api/v1/migrations/" + id + "/start", "{\"percent\": 100}", token);
  }

  /** Leaves the payment as it is: what happens when nobody finds a better answer. */
  void declineReview(String migration, String payment) throws Exception {
    post(
        Stack.MIGRATOR_PORT,
        "/api/v1/migrations/" + migration + "/rows/" + payment + "/decision",
        "{\"decision\": \"REJECT\", \"reason\": \"chaos run: nobody answered\"}",
        token);
  }

  private String post(int port, String path, String body, String bearer) throws Exception {
    HttpRequest.Builder r =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body));
    if (bearer != null) {
      r.header("Authorization", "Bearer " + bearer);
    }
    HttpResponse<String> answer = http.send(r.build(), HttpResponse.BodyHandlers.ofString());
    if (answer.statusCode() / 100 != 2) {
      throw new IllegalStateException(path + " gave " + answer.statusCode() + " " + answer.body());
    }
    return answer.body();
  }

  private static String field(String name, String json) {
    Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
    if (!m.find()) {
      throw new IllegalStateException("No " + name + " in the answer");
    }
    return m.group(1);
  }
}
