package io.github.vtallahq.rebase.migrator.migration;

/** What to do when the corrected time has already passed. */
public enum LateAction {
  RUN_NOW,
  SKIP_NOTIFY,
  ASK
}
