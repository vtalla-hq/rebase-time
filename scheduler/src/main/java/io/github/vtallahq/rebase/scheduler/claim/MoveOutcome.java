package io.github.vtallahq.rebase.scheduler.claim;

public enum MoveOutcome {
  /** Yours until the transaction ends. */
  CLAIMED,
  /** Someone else holds it right now. Nothing is wrong; ask again in a later transaction. */
  BUSY,
  /** It ran, was cancelled, was edited or is gone since the plan was made. Never move it. */
  CHANGED
}
