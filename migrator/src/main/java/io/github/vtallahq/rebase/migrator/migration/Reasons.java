package io.github.vtallahq.rebase.migrator.migration;

import io.github.vtallahq.rebase.rules.Classification;

/** One sentence a person can act on, for each reason code. */
final class Reasons {
  private Reasons() {}

  static String sentence(Classification c, String targetTzdb) {
    return switch (c.reason()) {
      case STORED_MATCHES_TARGET ->
          "The stored time already matches the saved local time under " + targetTzdb + ".";
      case RULES_AGREE ->
          "Every timezone release that could have written this row gives the same time.";
      case NOTHING_STORED -> "No computed time is stored, so nothing can be out of date.";
      case INFERRED_CURRENT ->
          "The evidence says this row was written with rules that are still right.";
      case LOCAL_TIME_KNOWN ->
          "The customer chose %s in %s, and the stored time was computed with older rules."
              .formatted(c.intendedLocal(), c.zoneId());
      case WRITTEN_BEFORE_CHANGE ->
          "This row was written before the rule change was published, so it meant %s in %s."
              .formatted(c.intendedLocal(), where(c));
      case INFERRED_OUTDATED ->
          "The evidence says this row was written with older rules and meant %s in %s."
              .formatted(c.intendedLocal(), where(c));
      case ALREADY_DUE -> "The payment is already due, so it belongs to the worker.";
      case MISSING_DATA ->
          "A value needed to work out the time is missing, or the repeat rule has already ended.";
      case ZONE_UNKNOWN -> "Zone " + c.zoneId() + " is not in the timezone data.";
      case REGION_UNKNOWN -> "The customer's region is not in the region table.";
      case REGION_SPANS_ZONES ->
          "The customer's region uses several zones, and they lead to different times.";
      case INSUFFICIENT_EVIDENCE ->
          "The stored time has several possible meanings and nothing tells them apart.";
      case CONFLICTING_EVIDENCE -> "The evidence points to different meanings.";
      case STORED_MATCHES_NO_RELEASE ->
          "The stored time does not fit the saved local time under any loaded timezone release.";
      case LOCAL_TIME_SKIPPED ->
          "The intended local time does not exist under " + targetTzdb + ": clocks jump over it.";
      case LOCAL_TIME_REPEATED -> "The intended local time happens twice under " + targetTzdb + ".";
    };
  }

  private static String where(Classification c) {
    return c.zoneId() == null ? "every zone of the region" : c.zoneId();
  }
}
