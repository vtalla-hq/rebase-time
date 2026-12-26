package io.github.vtallahq.rebase.scheduler.claim;

import java.util.UUID;

/** A payment somebody wants to move, and the row_version their plan was based on. */
public record MoveCandidate(UUID paymentId, long expectedRowVersion) {}
