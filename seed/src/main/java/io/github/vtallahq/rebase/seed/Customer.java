package io.github.vtallahq.rebase.seed;

import java.time.Instant;
import java.util.UUID;

/** A row of customer. */
public record Customer(UUID id, String displayName, String region, Instant createdAt) {}
