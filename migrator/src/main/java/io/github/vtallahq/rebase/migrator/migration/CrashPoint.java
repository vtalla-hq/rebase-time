package io.github.vtallahq.rebase.migrator.migration;

/**
 * Every moment where dying leaves something different behind. {@code *_WRITTEN} is inside the
 * transaction, the others are just after its commit. Tests stop the engine at each one.
 */
public enum CrashPoint {
  SCAN_PAGE_WRITTEN,
  SCAN_PAGE_COMMITTED,
  SCAN_END_WRITTEN,
  SCAN_END_COMMITTED,
  LEASE_WRITTEN,
  LEASE_COMMITTED,
  PAYMENT_UPDATED,
  MOVE_WRITTEN,
  MOVE_COMMITTED,
  VERIFY_WRITTEN,
  VERIFY_COMMITTED,
  VERIFY_FAILURE_WRITTEN,
  FINISH_WRITTEN,
  FINISH_COMMITTED,
  UNDO_PAYMENT_UPDATED,
  UNDO_WRITTEN,
  UNDO_COMMITTED,
  UNDO_END_WRITTEN,
  UNDO_END_COMMITTED;

  /** Does nothing in production. */
  @FunctionalInterface
  public interface Hook {
    void reached(CrashPoint point);
  }
}
