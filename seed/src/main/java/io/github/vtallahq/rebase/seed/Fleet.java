package io.github.vtallahq.rebase.seed;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;

/**
 * One application and its servers. Every server has its own history of (version, tzdata), because
 * upgrades roll out over days and an operating-system tzdata patch does nothing until a restart.
 */
final class Fleet {
  record Writer(String version, String tzdb) {}

  record Rollout(String version, String date, String tzdb) {}

  private record Span(Instant from, Writer writer) {}

  private final List<List<Span>> servers;

  private Fleet(List<List<Span>> servers) {
    this.servers = servers;
  }

  /** tzdata ships inside the application, so a version means one release on every server. */
  static Fleet bundled(Random random, int serverCount, Rollout... rollouts) {
    List<List<Span>> servers = new ArrayList<>();
    for (int s = 0; s < serverCount; s++) {
      List<Span> spans = new ArrayList<>();
      for (Rollout r : rollouts) {
        Duration stagger =
            spans.isEmpty() ? Duration.ZERO : Duration.ofMinutes(random.nextInt(96 * 60));
        spans.add(new Span(day(r.date()).plus(stagger), new Writer(r.version(), r.tzdb())));
      }
      servers.add(spans);
    }
    return new Fleet(servers);
  }

  /**
   * tzdata comes from the host. Each host is patched 5 to 50 days after a release, and the running
   * process keeps the old rules until it next restarts.
   */
  static Fleet hostPatched(
      Random random, int serverCount, List<String> releases, Instant end, Rollout... versions) {
    List<List<Span>> servers = new ArrayList<>();
    for (int s = 0; s < serverCount; s++) {
      List<Instant> patched = new ArrayList<>();
      for (String release : releases) {
        patched.add(
            Tz.release(release).publishedAt().plus(Duration.ofDays(5 + random.nextInt(46))));
      }
      TreeSet<Instant> restarts = new TreeSet<>();
      List<Instant> deployed = new ArrayList<>();
      for (Rollout v : versions) {
        deployed.add(day(v.date()).plus(Duration.ofMinutes(random.nextInt(96 * 60))));
      }
      deployed.set(0, day(versions[0].date()));
      restarts.addAll(deployed);
      for (Instant t = deployed.getFirst();
          t.isBefore(end);
          t = t.plus(Duration.ofDays(10 + random.nextInt(36)))) {
        restarts.add(t);
      }
      List<Span> spans = new ArrayList<>();
      for (Instant restart : restarts) {
        String version = versions[0].version();
        for (int v = 0; v < versions.length; v++) {
          if (!deployed.get(v).isAfter(restart)) {
            version = versions[v].version();
          }
        }
        String tzdb = releases.getFirst();
        for (int r = 0; r < releases.size(); r++) {
          if (!patched.get(r).isAfter(restart)) {
            tzdb = releases.get(r);
          }
        }
        spans.add(new Span(restart, new Writer(version, tzdb)));
      }
      servers.add(spans);
    }
    return new Fleet(servers);
  }

  /** Someone changes the tzdata of one server by hand and tells nobody. */
  void patchByHand(int server, String date, String tzdb) {
    Instant at = day(date);
    List<Span> spans = servers.get(server);
    String version = on(spans, at).version();
    spans.add(new Span(at, new Writer(version, tzdb)));
    spans.sort(Comparator.comparing(Span::from));
  }

  /** Whichever server happens to take the request. */
  Writer at(Instant when, Random random) {
    return on(servers.get(random.nextInt(servers.size())), when);
  }

  /** Every (version, tzdata) pair this version ran with before {@code end}, and when first. */
  List<AppRelease> observed(String version, Instant end) {
    return servers.stream()
        .flatMap(List::stream)
        .filter(s -> s.writer().version().equals(version) && s.from().isBefore(end))
        .sorted(Comparator.comparing(Span::from))
        .map(s -> new AppRelease(version, s.writer().tzdb(), s.from()))
        .collect(
            java.util.stream.Collectors.toMap(
                AppRelease::tzdbVersion, a -> a, (a, b) -> a, java.util.LinkedHashMap::new))
        .values()
        .stream()
        .toList();
  }

  private static Writer on(List<Span> spans, Instant when) {
    Writer writer = spans.getFirst().writer();
    for (Span span : spans) {
      if (!span.from().isAfter(when)) {
        writer = span.writer();
      }
    }
    return writer;
  }

  private static Instant day(String date) {
    return Instant.parse(date + "T00:00:00Z");
  }
}
