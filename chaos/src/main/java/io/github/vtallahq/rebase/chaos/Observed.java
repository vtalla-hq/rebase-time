package io.github.vtallahq.rebase.chaos;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** What the database says happened, read after everything has drained. */
record Observed(
    Map<UUID, Payment> payments,
    List<Run> runs,
    /** Run key of every PaymentRun event, repeats included. */
    List<String> paidEvents,
    /** Run key of every ledger entry. */
    List<String> ledger,
    Map<UUID, Move> moves) {

  record Payment(UUID id, String status, String heldReason, int occurrenceNo, Repeat repeat) {}

  /** The recurrence rule, to work out when later occurrences belonged. */
  record Repeat(io.github.vtallahq.rebase.seed.PaymentRow.Repeat rule, String zone) {}

  record Run(UUID paymentId, int occurrenceNo, Instant dueAt) {
    String key() {
      return paymentId + ":" + occurrenceNo;
    }
  }

  /** The migrator's record for one payment, for the occurrence it saw when it scanned. */
  record Move(int occurrenceNo, String state, Instant proposedDueAt, String lateAction) {
    boolean moved() {
      return state.equals("MOVED") || state.equals("VERIFIED");
    }
  }
}
