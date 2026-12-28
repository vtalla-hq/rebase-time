# How the claim works

A walkthrough of the hardest part of the code: how one payment is never run and moved at the same time.
Read it with [RowLevelPaymentClaim.java](../scheduler/src/main/java/io/github/vtallahq/rebase/scheduler/claim/RowLevelPaymentClaim.java) open.

## The problem

Two programs change the same payments:

- The **worker** picks payments whose `due_at` has come, runs them, and marks them done. A repeating
  payment moves on to its next date.
- The **migrator** picks payments with a wrong `due_at` and corrects it.

Each is fine alone. Together, both can pick the same row. Take a daily payment stored as 17:00 that should
be 16:00. It is 17:00 on Monday.

| Step | Worker | Migrator | `due_at` |
|---|---|---|---|
| 1 | | reads the row: Monday 17:00, should be 16:00 | Mon 17:00 |
| 2 | reads the row: due now | | Mon 17:00 |
| 3 | runs Monday, sets the next date | | Tue 16:00 |
| 4 | | writes its correction, meant for Monday | **Mon 16:00** |
| 5 | sees a payment that is overdue, runs it **again** | | |

The unique run key does not help. At step 5 the row says occurrence 1, which has not run yet, so the second
charge looks legal. Tuesday's payment left on Monday.

## The worker's side: `claimDue`

```sql
SELECT id FROM payment WHERE status = 'SCHEDULED' AND due_at <= :now
ORDER BY due_at, id LIMIT :limit FOR NO KEY UPDATE SKIP LOCKED
```

`FOR NO KEY UPDATE` locks each row until the transaction ends. `SKIP LOCKED` passes over rows somebody else
has locked. A payment that is being moved is skipped, and the next poll, half a second later, looks again.

What if a move commits just after this statement started? The statement still sees the old `due_at`. Before
PostgreSQL locks a row that has changed since, it reads the newest version and checks the `WHERE` again. If
the payment is no longer due, it is left out.

## The migrator's side: `claimForMove`

It is given payments and the `row_version` each had when the move was planned. It looks twice:

1. **Lock what is free.** `SELECT id, row_version ... FOR NO KEY UPDATE SKIP LOCKED`.
2. **Look again at what was skipped**, without locking.

| First look | Second look | Answer |
|---|---|---|
| locked, version as planned | not needed | `CLAIMED`: move it now, in this transaction |
| locked, another version | not needed | `CHANGED`: it ran, was cancelled or was edited. Never move it |
| skipped | another version, or no such row | `CHANGED` |
| skipped | version as planned | `BUSY`: ask again later |

The second look is there because a locked row and a deleted row are both just missing from the first.

**What if the holder finishes between the two looks?** If it changed the row, the version went up, and the
answer is `CHANGED`. If it rolled back, the version is the same and the answer is `BUSY`. That is slightly
out of date, and harmless: the next try claims it.

## Back to the table

At step 2 the worker locks the row. At step 4 the migrator can't get it: it hears `BUSY` while the worker
runs, and `CHANGED` afterwards. If the migrator locks the row first, the worker skips it and finds it again
at its new time.

## Questions to be ready for

- **Why is the claim in the same transaction as the write?** The lock ends with the transaction. In two
  transactions there would be a gap between them, and the race would be back.
- **Why not save `claimed = true` and move afterwards?** If the program died in between, the payment would
  stay claimed and nobody would pay it. PostgreSQL drops a dead connection's locks by itself.
- **Why check `row_version` when the row is locked?** The lock protects from now on. The version says
  whether something happened between the plan and the lock.
- **Can two migrators deadlock here?** Not in the claim. A deadlock needs both sides to wait, and
  `SKIP LOCKED` never waits. Two scans could, because an insert does wait, so a scan writes its rows in one
  fixed order.
- **What did it replace?** `CoarseAdvisoryLockClaim`, one lock for the whole table. It is correct, and it
  makes a payment in Halifax wait because someone is moving one in Vancouver. The two are compared in
  [RESULTS.md](RESULTS.md).

- **Why `NO KEY`?** Saving a plan row that refers to a payment puts a light lock on that payment. Plain
  `FOR UPDATE` clashes with it and would call a free payment busy. A review found that;
  `aReferenceFromAnotherTableDoesNotHoldAPayment` guards it.
- **What can still go wrong?** If something else holds one payment for a long time, the migrator keeps asking
  for the batch that contains it. With a batch size of 1, everything behind it waits.

## Check it, then break it

```
./mvnw -pl scheduler -am test -Dtest=RowLevelPaymentClaimTest -Dsurefire.failIfNoSpecifiedTests=false
```

All 14 tests in `PaymentClaimContractTest` run. The old claim skips three, the ones that check that other
work keeps flowing. Each change below was made on purpose on 2026-12-27, and this is what failed:

| Change to the class | Tests that fail |
|---|---|
| `claimForMove` doesn't lock | 6, among them the race: "payments charged a second time" |
| `claimDue` doesn't lock | 6, among them the race |
| the version isn't compared | 3, among them the race |
| `claimForMove` waits instead of skipping | `runningOnePaymentDoesNotStopMovingAnother` |
| plain `FOR UPDATE` in both | `aReferenceFromAnotherTableDoesNotHoldAPayment` |
| `claimForMove` takes a shared lock | `twoMoversNeverHoldTheSamePayment` |
| skipped always means `CHANGED` | 3 |
| skipped always means `BUSY` | `aMoveIsRefusedWhenThePaymentChangedSinceThePlan` |

Try the first one yourself: change `"FOR NO KEY UPDATE SKIP LOCKED"` to `""` in `claimForMove`, run the tests, and
put it back.
