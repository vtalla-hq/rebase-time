package io.github.vtallahq.rebase.migrator.migration;

import java.time.Instant;
import java.util.UUID;

public record Migration(
    UUID id,
    String name,
    String fromTzdb,
    String toTzdb,
    Status status,
    int rolloutPercent,
    int batchSize,
    String pauseReason,
    String createdBy,
    Instant createdAt,
    String approvedBy,
    Instant approvedAt,
    Instant finishedAt) {

  /** Allowed steps are enforced by a trigger on the table. */
  public enum Status {
    SCANNING,
    READY,
    RUNNING,
    PAUSED,
    COMPLETED,
    CANCELLED,
    REVERTING,
    REVERTED
  }
}
