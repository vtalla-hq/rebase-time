package io.github.vtallahq.rebase.migrator.migration;

/** Allowed steps are enforced by a trigger on migration_row. */
public enum RowState {
  UNAFFECTED,
  NEEDS_REVIEW,
  PLANNED,
  CLAIMED,
  MOVED,
  VERIFIED,
  REVERTED,
  OVERTAKEN,
  REJECTED
}
