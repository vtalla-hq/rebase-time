package io.github.vtallahq.rebase.chaos;

import io.github.vtallahq.rebase.seed.Tz;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Normal traffic: customers booking payments that fall due seconds later. A booking whose answer is
 * lost in a crash is sent again with the same idempotency key, as a real client would.
 */
final class Load implements AutoCloseable {
  /** Unchanged in every release, so the right time does not depend on a repair. */
  private static final String ZONE = "America/Toronto";

  private static final Pattern ID = Pattern.compile("\"id\"\\s*:\\s*\"([0-9a-f-]{36})\"");

  /**
   * @param startedNanos when the request should have left, so a stalled server is not hidden
   */
  record Sample(long startedNanos, long millis) {}

  final Map<UUID, Instant> booked = new ConcurrentHashMap<>();
  final ConcurrentLinkedQueue<Sample> samples = new ConcurrentLinkedQueue<>();
  final ConcurrentLinkedQueue<String> refused = new ConcurrentLinkedQueue<>();
  final AtomicLong retries = new AtomicLong();

  private final HttpClient http;
  private final String token;
  private final String customer;
  private final Duration clockOffset;
  private final String target;
  private final ScheduledExecutorService pool = Executors.newScheduledThreadPool(4);

  Load(HttpClient http, String token, String customer, Duration clockOffset, String target) {
    this.http = http;
    this.token = token;
    this.customer = customer;
    this.clockOffset = clockOffset;
    this.target = target;
  }

  void start(int perSecond) {
    long gap = 1_000_000_000L / perSecond;
    long first = System.nanoTime();
    AtomicLong n = new AtomicLong();
    pool.scheduleAtFixedRate(
        () -> {
          long planned = first + n.getAndIncrement() * gap;
          pool.execute(() -> book(planned));
        },
        0,
        gap,
        TimeUnit.NANOSECONDS);
  }

  private void book(long planned) {
    Instant due =
        Instant.now()
            .plus(clockOffset)
            .plusSeconds(3 + ThreadLocalRandom.current().nextInt(8))
            .truncatedTo(ChronoUnit.SECONDS);
    LocalDateTime local = LocalDateTime.ofInstant(due, ZoneId.of(ZONE));
    String body =
        """
        {"customerId": "%s", "paymentType": "BILL", "payee": "Synthetic load", "amountCents": 100,
         "zoneId": "%s", "localDateTime": "%s"}
        """
            .formatted(customer, ZONE, local.truncatedTo(ChronoUnit.SECONDS));
    HttpRequest request =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + Stack.SCHEDULER_PORT + "/api/v1/payments"))
            .timeout(Duration.ofSeconds(5))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    while (!pool.isShutdown()) {
      try {
        HttpResponse<String> answer = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (answer.statusCode() / 100 == 2) {
          Matcher id = ID.matcher(answer.body());
          if (!id.find()) {
            throw new IllegalStateException("No id in " + answer.body());
          }
          samples.add(new Sample(planned, (System.nanoTime() - planned) / 1_000_000));
          booked.put(UUID.fromString(id.group(1)), Tz.toInstant(local, ZONE, target));
          return;
        }
        if (answer.statusCode() == 422 || answer.statusCode() == 400) {
          refused.add(answer.statusCode() + " " + answer.body());
          return; // the time passed while the scheduler was down
        }
      } catch (IOException e) {
        // the scheduler is dead or restarting
      } catch (InterruptedException e) {
        return;
      }
      retries.incrementAndGet();
      try {
        Thread.sleep(200);
      } catch (InterruptedException e) {
        return;
      }
    }
  }

  static long percentile(List<Long> values, double p) {
    if (values.isEmpty()) {
      return -1;
    }
    List<Long> sorted = values.stream().sorted().toList();
    return sorted.get((int) Math.min(sorted.size() - 1, Math.ceil(p * sorted.size()) - 1));
  }

  /** Waits for requests in flight, so that no booking is made that we don't know about. */
  @Override
  public void close() throws InterruptedException {
    pool.shutdown();
    if (!pool.awaitTermination(10, TimeUnit.SECONDS)) {
      pool.shutdownNow();
    }
  }
}
