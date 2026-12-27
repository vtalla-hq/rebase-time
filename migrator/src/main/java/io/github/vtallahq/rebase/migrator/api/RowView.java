package io.github.vtallahq.rebase.migrator.api;

import io.github.vtallahq.rebase.migrator.migration.LateAction;
import io.github.vtallahq.rebase.migrator.migration.RowState;
import io.github.vtallahq.rebase.rules.Outcome;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

/** {@code candidates} and {@code evidence} are JSON arrays, passed through as stored. */
record RowView(
    UUID migrationId,
    UUID paymentId,
    Outcome classification,
    RowState state,
    String reasonCode,
    String reason,
    String zoneId,
    LocalDateTime intendedLocal,
    Instant oldDueAt,
    Instant proposedDueAt,
    Object candidates,
    Object evidence,
    LateAction lateAction,
    boolean reversible,
    Instant movedAt,
    Instant verifiedAt,
    Instant revertedAt,
    String decidedBy,
    Instant decidedAt,
    String lastError,
    String failureAcceptedBy) {}
