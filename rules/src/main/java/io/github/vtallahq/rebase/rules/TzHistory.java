package io.github.vtallahq.rebase.rules;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/**
 * The releases that may have written the stored rows, and the one that is right now. Load every
 * release the writers may have run: a row written with a release missing from here is judged
 * against its neighbours.
 */
public record TzHistory(List<TzRelease> releases, TzRelease target) {
  public TzHistory {
    if (!releases.contains(target)) {
      throw new IllegalArgumentException("Target " + target + " must be one of the releases");
    }
    releases = releases.stream().sorted(Comparator.comparing(TzRelease::publishedAt)).toList();
  }

  /** Uses the newest release as the target. */
  public static TzHistory of(List<TzRelease> releases) {
    return new TzHistory(
        releases,
        releases.stream().max(Comparator.comparing(TzRelease::publishedAt)).orElseThrow());
  }

  /**
   * Releases that existed at {@code writtenAt}. The oldest one always counts, standing in for
   * anything older. An unknown write time rules nothing out.
   */
  List<TzRelease> availableAt(Instant writtenAt) {
    if (writtenAt == null) {
      return releases;
    }
    List<TzRelease> available =
        releases.stream().filter(r -> !r.publishedAt().isAfter(writtenAt)).toList();
    return available.isEmpty() ? releases.subList(0, 1) : available;
  }
}
