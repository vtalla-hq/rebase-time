package io.github.vtallahq.rebase.rules;

/** Stable codes for storing next to a decision. */
public enum Reason {
  /** The stored UTC value already equals the saved local time under the target rules. */
  STORED_MATCHES_TARGET(Outcome.UNAFFECTED),
  /** Every release that could have written the row gives the same meaning as the target. */
  RULES_AGREE(Outcome.UNAFFECTED),
  /** No UTC value is stored, so there is nothing to go stale. */
  NOTHING_STORED(Outcome.UNAFFECTED),
  /** Evidence says the row was written with rules that agree with the target. */
  INFERRED_CURRENT(Outcome.UNAFFECTED),

  /** The local time was saved; the stored UTC value matches it under older rules. */
  LOCAL_TIME_KNOWN(Outcome.REPAIRABLE),
  /** Every release that existed when the row was written gives this one meaning. */
  WRITTEN_BEFORE_CHANGE(Outcome.REPAIRABLE),
  /** Evidence says the row was written with older rules. */
  INFERRED_OUTDATED(Outcome.REPAIRABLE),

  /** The stored time is not in the future, so it belongs to the worker or to a person. */
  ALREADY_DUE(Outcome.NEEDS_HUMAN),
  /** A required column (local time, recurrence rule or stored UTC) is empty. */
  MISSING_DATA(Outcome.NEEDS_HUMAN),
  /** The zone is missing or not in tzdata. */
  ZONE_UNKNOWN(Outcome.NEEDS_HUMAN),
  /** The region is missing or not in the region table. */
  REGION_UNKNOWN(Outcome.NEEDS_HUMAN),
  /** The region has several zones and they lead to different answers. */
  REGION_SPANS_ZONES(Outcome.NEEDS_HUMAN),
  /** Several meanings are possible and the evidence does not separate them. */
  INSUFFICIENT_EVIDENCE(Outcome.NEEDS_HUMAN),
  /** The writer's history and the customer's habits, or the write time, point different ways. */
  CONFLICTING_EVIDENCE(Outcome.NEEDS_HUMAN),
  /** The stored UTC value fits the saved local time or rule under none of the loaded releases. */
  STORED_MATCHES_NO_RELEASE(Outcome.NEEDS_HUMAN),
  /** The target rules skip this local time. */
  LOCAL_TIME_SKIPPED(Outcome.NEEDS_HUMAN),
  /** The target rules repeat this local time and nothing says which one was meant. */
  LOCAL_TIME_REPEATED(Outcome.NEEDS_HUMAN);

  private final Outcome outcome;

  Reason(Outcome outcome) {
    this.outcome = outcome;
  }

  public Outcome outcome() {
    return outcome;
  }
}
