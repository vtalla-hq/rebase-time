# chaos

Starts the real services, puts them under load, kills them with SIGKILL at random moments, and compares what happened with the hidden answer key. Needs Linux (or WSL), Docker and Java 21. All data is synthetic: see [`seed/README.md`](../seed/README.md).

```
bash chaos/chaos.sh build                         # after any code change
bash chaos/chaos.sh run --label try --kills 20 --kills-per-chunk 20 --rows 8000 --batch 1
bash chaos/chaos.sh bench --label coarse --rows 20000 --batch 100 --load 50
```

The script takes `/tmp/heavy.lock` itself. **Don't wrap it in `flock /tmp/heavy.lock`: it would wait for itself forever.**

## The 1,000-kill run

```
bash chaos/chaos.sh run --label row-1000 --claim row-level --kills 1000 --kills-per-chunk 20 --rows 8000 --batch 1 --chunks 100
```

The latest run in `docs/RESULTS.md` took 66 chunks and about two and a half hours in the night of 27 December 2026. The earlier one, `coarse-1000`, tested the whole-table lock in the same way. Both used `--chunks 1` in a loop, so other work could take the lock in between.

Each finished chunk is saved in `data/chaos/<label>/`. Stop at any time and give the same command again: it carries on with the next chunk, and an interrupted chunk starts over. `--chunks 1` does one chunk per call. Changing a setting under an existing label is refused. After a code change use a new label, because the harness does not notice that by itself.

At the last kill it appends one section to `docs/RESULTS.md` with the command, machine, date, commit and claim strategy. Without `--claim row-level` the harness uses the whole-table lock; give each claim its own label.

## One chunk

1. Fresh PostgreSQL, Kafka and schema. A new seed gives new rows. The SQL baselines run on them and are rolled back.
2. Scheduler and migrator start at 2027-01-04 15:59:30 UTC, half a minute before many payments are due. Clients book 20 payments a second, due seconds later, and resend a booking with the same key if the answer is lost.
3. A migration scans, is approved and moves rows. Meanwhile the scheduler or the migrator, at random, is killed up to `--window-ms` after it is healthy. One kill in ten doesn't wait for health.
4. The moves finish. The harness declines every open review, so those payments keep their stored time, and the migration must reach `COMPLETED`. The scheduler restarts with its clock past the last payment, so everything runs.
5. The score is taken. If the migration ends early, the chunk has fewer kills and the next one makes up for it.

Each service container sees its own jar and nothing else of the machine, so the migrator cannot read the key.

## What is counted

| Result | Meaning |
|---|---|
| Double run | One run key with two runs, charge events or ledger entries. Also a later occurrence that ran at any time but its own, which is what a move after a run causes |
| Missed run | No run after everything drained, unless the late policy held or skipped it. Also a run without a ledger entry |
| Wrong time | It ran, but not when the customer meant. Reviews are declined, so a stale row sent to review counts here |
| Correct or wrong repair | The row was moved, and the new time matches the key or doesn't |
| Sent to review | Left for a person. The harness never picks a time: it declines them all at the end |

Exit code 3 means a double, missed, lost or unfinished payment. Wrong repairs are reported but don't fail the run: they are about judgement, not safety.

**One-line shift** shifts every affected row by the difference between old and new rules, using the main zone of the region for bare UTC rows. **Shift with cutoff** does that for rows written before any registered application first ran the new rules. **Recompute saved local times** is the usual advice for rows that kept one, `local_date_time AT TIME ZONE zone_id`, and leaves all others alone. It uses PostgreSQL's own timezone data. All three are in `Db.java`. "Wrong time if nobody acts further" is the figure to compare across columns.

## Does it catch anything?

`--migrator off --broken PAY_THEN_MARK` swaps the worker for one that pays and marks as paid in two transactions, with the unique run key removed. `MARK_THEN_PAY` does it the other way round. The first must show double runs, the second missed runs, and both must exit with 3. `--migrator off` alone tests the real scheduler.

## Differences from production

- Kafka's consumer session timeout is 6 s instead of 45 s, and the migrator's lease is 3 s instead of 30 s. Otherwise chunks mostly wait for dead processes to time out. `--kafka-session-ms 45000` restores the first.
- Services run with the JVM's quick compiler alone, to start faster. So `bench` figures say how the claim behaves here, not what a tuned server can do.
- Not covered: killing PostgreSQL or Kafka, network faults, power loss, two copies of a service, and an undo in progress.
