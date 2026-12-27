package io.github.vtallahq.rebase.migrator.api;

import io.github.vtallahq.rebase.migrator.migration.Migration;
import io.github.vtallahq.rebase.migrator.migration.RowState;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

record MigrationView(
    UUID id,
    String name,
    String fromTzdb,
    String toTzdb,
    Migration.Status status,
    int rolloutPercent,
    int batchSize,
    String pauseReason,
    String createdBy,
    Instant createdAt,
    String approvedBy,
    Instant approvedAt,
    Instant finishedAt,
    Map<RowState, Integer> counts) {}
