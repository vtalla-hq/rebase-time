package io.github.vtallahq.rebase.migrator.migration;

import io.github.vtallahq.rebase.rules.Outcome;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One payment's part in a migration. The {@code old*} values are the payment at scan time.
 *
 * @param candidates JSON array, as stored
 * @param evidence JSON array, as stored
 * @param failureAcceptedBy the operator who let a failed verification stand
 * @param reversible true if undo was still possible when this was read
 */
public record MigrationRow(
    UUID migrationId,
    UUID paymentId,
    Outcome classification,
    RowState state,
    String reasonCode,
    String reason,
    String candidates,
    String evidence,
    String zoneId,
    LocalDateTime intendedLocal,
    Instant oldDueAt,
    String oldStatus,
    int oldOccurrenceNo,
    String oldTzdbVersion,
    long expectedRowVersion,
    Instant proposedDueAt,
    LateAction lateAction,
    Long movedRowVersion,
    Instant movedAt,
    Instant verifiedAt,
    Instant revertedAt,
    String decidedBy,
    Instant decidedAt,
    String lastError,
    String failureAcceptedBy,
    boolean reversible) {}
