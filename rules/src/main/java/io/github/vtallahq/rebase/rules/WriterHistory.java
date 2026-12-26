package io.github.vtallahq.rebase.rules;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * What is known about the tzdata each application version ran with. Overlapping spans are allowed
 * and mean "either", as during a rolling deploy.
 */
public final class WriterHistory {
  private record Span(String writerVersion, String tzVersion, Instant from, Instant to) {}

  private final List<Span> spans;

  private WriterHistory(List<Span> spans) {
    this.spans = List.copyOf(spans);
  }

  public static WriterHistory unknown() {
    return new WriterHistory(List.of());
  }

  /** This application version always carried this tzdata release. */
  public WriterHistory with(String writerVersion, String tzVersion) {
    return with(writerVersion, tzVersion, Instant.MIN, Instant.MAX);
  }

  /** This application version ran with this tzdata release during [from, to). */
  public WriterHistory with(String writerVersion, String tzVersion, Instant from, Instant to) {
    List<Span> extended = new ArrayList<>(spans);
    extended.add(new Span(writerVersion, tzVersion, from, to));
    return new WriterHistory(extended);
  }

  /** tzdata versions the writer may have used. Empty means nothing is known. */
  Set<String> versionsFor(String writerVersion, Instant writtenAt) {
    Set<String> result = new TreeSet<>();
    for (Span span : spans) {
      if (span.writerVersion.equals(writerVersion)
          && (writtenAt == null
              || (!writtenAt.isBefore(span.from) && writtenAt.isBefore(span.to)))) {
        result.add(span.tzVersion);
      }
    }
    return result;
  }
}
