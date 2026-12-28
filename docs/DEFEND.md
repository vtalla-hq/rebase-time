# Defend it: 20 questions about this code

Practise aloud, with the file open at the line given. Line numbers were checked when this page was written; if the code
moved, search for the function name.

## The idea

**1. What does this do, in one sentence?**
It repairs future payments that were saved under old time zone rules, while the system that runs them stays up, without
running any payment twice or skipping one.
`docs/CONTRACT.md:48`

**2. Why does a stored time go wrong at all?**
"9:00 in Vancouver" was turned into UTC with the rules known that day. BC then changed its rules, so the saved UTC value is
now an hour off. Nothing looks broken until the payment runs.
`docs/decisions/0003-one-due-column.md:15`

**3. Doesn't Oracle already do this?**
For its own time zone column type, yes. Calendar vendors repair their own calendars too. I couldn't find another tool
that does it for ordinary PostgreSQL payment rows where the original meaning may be lost and a worker is running them.
`docs/PRIOR_ART.md:18`

**4. Why not one SQL statement that shifts everything by an hour?**
It also moves rows that were already right. On 528,000 synthetic rows it made 174,685 good ones wrong. A version with a cutoff
date made 1,001 wrong, and this service 67. The price is 58,134 rows sent to a person.
`docs/RESULTS.md:247`, `rules/src/main/java/io/github/vtallahq/rebase/rules/Baselines.java:32`

## Deciding what a row meant

**5. A row holds only a UTC time. How do you know what the customer wanted?**
Often you can't be sure. Each possible local time gets points: which rules the writing app had, and what times this customer
usually books. The scale is log2 odds, so 3 points means 8 to 1.
`rules/src/main/java/io/github/vtallahq/rebase/rules/ScoringRules.java:15`, `rules/src/main/java/io/github/vtallahq/rebase/rules/Classifier.java:245`

**6. Where do those point values come from?**
I set them by judgement; they aren't fitted to data. That is a real weakness. The safety net is the margin: a lead under 3
points goes to a person. With real repair decisions to learn from, I would fit them.
`rules/src/main/java/io/github/vtallahq/rebase/rules/ScoringRules.java:5`

**7. Is Vancouver hard-coded anywhere?**
No. The code compares two official releases of the time zone data for every zone, so it handles the next government that does
this. The releases ship with the project, so results don't depend on the machine.
`rules/src/main/java/io/github/vtallahq/rebase/rules/TzDiff.java:42`

**8. What happens to a row nobody reviews?**
It runs at its stored time. Late is better than never. The migration can't finish while a review is open.
`docs/CONTRACT.md:94`

## Running once

**9. How do you stop a payment running twice?**
Each run has a key: payment ID plus occurrence number, and the database allows each key once. The run, the payment's new
state and the event are saved in one transaction, so a crash leaves all of them or none.
`scheduler/src/main/java/io/github/vtallahq/rebase/scheduler/worker/PaymentWorker.java:110`, `scheduler/src/main/resources/db/migration/V2__runs_outbox_and_ledger.sql:2`

**10. Why isn't the time part of that key?**
A repair changes the time. If the time were in the key, a moved payment would get a second key and could run again.
`docs/decisions/0001-exactly-once-in-effect.md:8`

**11. Kafka can deliver a message twice. Then what?**
The consumer saves the event ID in the same transaction as the money movement. A repeat finds the ID there and does nothing.
`scheduler/src/main/java/io/github/vtallahq/rebase/scheduler/ledger/LedgerConsumer.java:50`

**12. Is that "exactly once"?**
Exactly once in effect. Delivery is at least once, and I say so. Nobody can promise exactly-once delivery over a network.
`scheduler/src/main/java/io/github/vtallahq/rebase/scheduler/outbox/OutboxPublisher.java:26`

**13. Why an outbox table and not a direct send to Kafka?**
A crash between saving and sending would lose the event, or announce a payment that never happened. The table is saved with
the payment, and a separate step copies it to Kafka. The cost is a short delay.
`scheduler/src/main/java/io/github/vtallahq/rebase/scheduler/outbox/OutboxPublisher.java:76`

## The worker and the migrator want the same row

**14. How do you stop a payment being run and moved at the same moment?**
Both sides lock the payment's row, inside the transaction that changes it, and skip rows that are already locked. If the worker
has it, the migrator tries again later. If the migrator has it, the worker finds it at its new time on the next poll.
`scheduler/src/main/java/io/github/vtallahq/rebase/scheduler/claim/RowLevelPaymentClaim.java:30`, `docs/OWNER_TASK.md:6`

**15. A skipped row and a deleted row both look missing. How do you tell them apart?**
A second look, without a lock. The version only ever goes up. If it's still the planned one, somebody holds the row: try again
later. If it's different, or the row is gone, the plan is out of date and the payment is never moved.
`scheduler/src/main/java/io/github/vtallahq/rebase/scheduler/claim/RowLevelPaymentClaim.java:61`

**16. The migrator dies halfway. What needs cleaning up?**
Nothing. Its lease on a batch runs out and another process takes over. Moved rows are checked again. The lease never blocks the
worker, because a dead repair tool must not cause a missed payment.
`docs/decisions/0004-migration-lease-and-payment-claim.md:8`, `migrator/src/main/java/io/github/vtallahq/rebase/migrator/migration/RowMover.java:86`

**17. Can you undo a migration?**
Yes, for rows that haven't run or changed since. Every update raises the row's version number, and undo only touches rows whose
version is still the one it left behind.
`scheduler/src/main/resources/db/migration/V1__customers_and_payments.sql:86`, `docs/CONTRACT.md:169`

## Proof, limits and hindsight

**18. How do you know it works?**
A harness starts the real services, kills them at random moments, and compares every payment with an answer key the migrator can't
read. Over 1,000 kills there were no double, missed or lost payments. To check the harness itself I ran two workers that are wrong on purpose: it caught one paying twice and one skipping.
It doesn't kill PostgreSQL or Kafka.
`chaos/README.md:35`, `docs/RESULTS.md:228`, `docs/RESULTS.md:43`

**19. What breaks first under load?**
Probably the publisher: one at a time copies events to Kafka, and the outbox table is never cleaned up. `rebase_outbox_pending`
shows it. I haven't pushed it that far. It used to be the lock on the whole table, which made payments start 278 ms later during a
move. Locking only the rows being moved brought that to 31 ms (95th percentile, median of five runs each).
`scheduler/src/main/java/io/github/vtallahq/rebase/scheduler/outbox/OutboxPublisher.java:76`, `docs/RESULTS.md:182`

**20. Did AI write this, and what would you do differently?**
Say it plainly: Claude Code agents wrote nearly all of it, the claim and the tests included. I set the goal and the limits, and I
can explain how it works. Say that last part only if it's true on the day you're asked. Differently: a new system should save
the local time and the zone, not just UTC. Then this repair is a recalculation and not a guess.
`docs/decisions/0003-one-due-column.md:12`
