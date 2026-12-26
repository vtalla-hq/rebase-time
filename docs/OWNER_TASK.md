# Your task: the claim that stops a payment being run and moved at once

You write one class, `RowLevelPaymentClaim`, in
`scheduler/src/main/java/io/github/vtallahq/rebase/scheduler/claim/`. It implements `PaymentClaim`.

## The problem

Two programs change the same payments:

- The **worker** picks payments whose `due_at` has come, runs them, and marks them done. A repeating
  payment moves on to its next date.
- The **migrator** picks payments with a wrong `due_at` and corrects it.

Each is fine alone. Together, both can pick the same row.

## What goes wrong

A daily payment, stored as 17:00, should be 16:00. It is 17:00 on Monday.

| Step | Worker | Migrator | `due_at` |
|---|---|---|---|
| 1 | | reads the row: Monday 17:00, should be 16:00 | Mon 17:00 |
| 2 | reads the row: due now | | Mon 17:00 |
| 3 | runs Monday, sets the next date | | Tue 16:00 |
| 4 | | writes its correction, meant for Monday | **Mon 16:00** |
| 5 | sees a payment that is overdue, runs it **again** | | |

The unique run key does not help. At step 5 the row says occurrence 1, which has not run yet, so the
second charge looks legal. Tuesday's payment left on Monday.

Now swap steps 3 and 4. The migrator corrects the row while the worker holds an old copy. The worker
runs a time that is no longer true, and the report says "ran at 17:00" for a row we claim we fixed.

## What ships today

`CoarseAdvisoryLockClaim` takes one lock for the whole table. Workers share it. The migrator needs it
alone, so each batch waits for every running payment and then stops all workers until it commits.
It is correct. It also makes a payment in Halifax wait because someone is moving one in Vancouver.

Your version should stop only the payments being moved.

## The rules

Read the comments in `PaymentClaim.java`, `MoveOutcome.java` and `MoveCandidate.java`. In short:

1. A claim lasts until the transaction ends. If the program dies, the claim is gone.
2. While one side holds a payment, the other side is never told it has it.
3. `claimForMove` answers for every candidate: `CLAIMED`, `BUSY` or `CHANGED`.
4. `row_version` goes up by one on every change. If it isn't what the plan expected, say `CHANGED`.
5. Called without a transaction, throw `IllegalStateException`.

## Hints, from gentle to direct

1. Draw the table above for your own design before writing code. Put the lock in it. Ask at every row
   what the other side sees.
2. The baseline's `claimDue` already contains a PostgreSQL feature that keeps two workers apart. Read
   [Explicit Locking](https://www.postgresql.org/docs/18/explicit-locking.html), the part on row-level
   locks, and `SKIP LOCKED` in [SELECT](https://www.postgresql.org/docs/18/sql-select.html).
3. A skipped row and a missing row look the same in the result. How will you tell `BUSY` from
   `CHANGED`? What if the row stops being busy between your two looks?
4. In READ COMMITTED, each statement sees data as of its own start. When a statement waits for a lock,
   what does it see after it gets it? The same docs, chapter 13.2.1, say.
5. Two migrators with overlapping batches can deadlock if they lock in different orders.

## How to work

1. Write the class.
2. In `RowLevelPaymentClaimTest`, remove `@Disabled` and return your class from `newClaim`.
3. In `ClaimConfiguration`, return it for `"row-level"`.
4. Run it (Docker must be running):
   `./mvnw -pl scheduler test -Dtest=RowLevelPaymentClaimTest`

You need all 12 tests in `PaymentClaimContractTest`. The baseline skips two of them, the ones that check
that unrelated payments keep flowing.

`racingWorkersAndMoversRunEveryPaymentOnce` is random, so run it several times:
`-Dtest='RowLevelPaymentClaimTest#racing*' -Dsurefire.rerunFailingTestsCount=0`, in a loop.

## Then break it on purpose

A test you have never seen fail proves little. Take the lock out of `claimForMove`, run the tests, and
see which fail and why. Put it back. That story is your interview answer.

## Questions to be ready for

- Why is the claim inside the same transaction as the write?
- Why not set `claimed = true` in one transaction and move in the next? What if the program dies between?
- Why check `row_version` when the row is locked anyway?
- What does the worker do with a payment it skipped? Who runs it, and when?
- What would you measure to show yours is better than the baseline?
