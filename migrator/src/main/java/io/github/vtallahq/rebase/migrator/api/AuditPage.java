package io.github.vtallahq.rebase.migrator.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

record AuditPage(List<Entry> items, Long nextCursor) {
  record Entry(
      long id,
      Instant at,
      String actor,
      String action,
      UUID migrationId,
      UUID paymentId,
      Object oldValue,
      Object newValue,
      String reason,
      String approvedBy) {}
}
