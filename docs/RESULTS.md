# Results

Every section was written by the harness in `chaos/`, never by hand. Newest last.

## Kills of the scheduler alone (scheduler-only)

- Command: `bash chaos/chaos.sh run --label scheduler-only --migrator off --kills 5 --kills-per-chunk 5`
- Settings: `rows=3000 seed=1000 claim=coarse migrator=off broken=none batch=2 load=20 window-ms=1500 kafka-session-ms=6000 kills-per-chunk=5 from=2025c target=2026f`
- Date: 2026-12-26 21:49 EST
- Code: 84c6cf6 plus uncommitted changes
- Machine: AMD Ryzen 7 5800X 8-Core Processor, 16 threads, 7.7 GB for Linux, Linux 6.18.58.1-microsoft-standard-WSL2, shared with other work
- Claim strategy: coarse baseline (one lock for the whole table)

Verdict: **no double, missed or unfinished payments**. 5 kills in 1 chunks (scheduler 5), 5 of them while a migration was active or payments were due.

| Payments | |
|---|---|
| Seeded | 3000 |
| Booked during the run | 459 |
| Double runs | 0 |
| Missed runs | 0 |
| Bookings confirmed, then lost | 0 |
| Ran at the right time | 2746 |
| Ran at the wrong time | 713 |
| Held or skipped by late policy | 0 |

Repair choices on the same rows (no migrator in this run):

| | One-line SQL | SQL with cutoff | No fix |
|---|---|---|---|
| Stale rows | 713 | 713 | 713 |
| Correct repairs | 692 | 490 | 0 |
| Wrong repairs | 1035 | 7 | 0 |
| of those, rows that were right before | 1035 | 7 | 0 |
| Sent to review | 0 | 0 | 0 |
| of those, stale | 0 | 0 | 0 |
| Stale, left alone | 21 | 223 | 713 |
| Wrong time if nobody acts further | 1056 | 230 | 713 |

Baselines ran as real SQL on the seeded rows and were rolled back, so they have no kill or double-run figures. All data is synthetic, with an invented mix: see seed/README.md.

## Harness check: deliberately broken worker PAY_THEN_MARK (pays-twice)

- Command: `bash chaos/chaos.sh run --label pays-twice --migrator off --broken PAY_THEN_MARK --kills 5 --kills-per-chunk 5`
- Settings: `rows=3000 seed=1000 claim=coarse migrator=off broken=PAY_THEN_MARK batch=2 load=20 window-ms=1500 kafka-session-ms=6000 kills-per-chunk=5 from=2025c target=2026f`
- Date: 2026-12-26 21:52 EST
- Code: 84c6cf6 plus uncommitted changes
- Machine: AMD Ryzen 7 5800X 8-Core Processor, 16 threads, 7.7 GB for Linux, Linux 6.18.58.1-microsoft-standard-WSL2, shared with other work
- Claim strategy: none (broken worker)

Verdict: **FAILED**. 5 kills in 1 chunks (broken-worker 5), 5 of them while a migration was active or payments were due.

| Payments | |
|---|---|
| Seeded | 3000 |
| Booked during the run | 220 |
| Double runs | 40 |
| Missed runs | 0 |
| Bookings confirmed, then lost | 0 |
| Ran at the right time | 2507 |
| Ran at the wrong time | 713 |
| Held or skipped by late policy | 0 |

Repair choices on the same rows (no migrator in this run):

| | One-line SQL | SQL with cutoff | No fix |
|---|---|---|---|
| Stale rows | 713 | 713 | 713 |
| Correct repairs | 692 | 490 | 0 |
| Wrong repairs | 1035 | 7 | 0 |
| of those, rows that were right before | 1035 | 7 | 0 |
| Sent to review | 0 | 0 | 0 |
| of those, stale | 0 | 0 | 0 |
| Stale, left alone | 21 | 223 | 713 |
| Wrong time if nobody acts further | 1056 | 230 | 713 |

Baselines ran as real SQL on the seeded rows and were rolled back, so they have no kill or double-run figures. All data is synthetic, with an invented mix: see seed/README.md.

## Harness check: deliberately broken worker MARK_THEN_PAY (never-pays)

- Command: `bash chaos/chaos.sh run --label never-pays --migrator off --broken MARK_THEN_PAY --kills 5 --kills-per-chunk 5`
- Settings: `rows=3000 seed=1000 claim=coarse migrator=off broken=MARK_THEN_PAY batch=2 load=20 window-ms=1500 kafka-session-ms=6000 kills-per-chunk=5 from=2025c target=2026f`
- Date: 2026-12-26 21:55 EST
- Code: 84c6cf6 plus uncommitted changes
- Machine: AMD Ryzen 7 5800X 8-Core Processor, 16 threads, 7.7 GB for Linux, Linux 6.18.58.1-microsoft-standard-WSL2, shared with other work
- Claim strategy: none (broken worker)

Verdict: **FAILED**. 5 kills in 1 chunks (broken-worker 5), 5 of them while a migration was active or payments were due.

| Payments | |
|---|---|
| Seeded | 3000 |
| Booked during the run | 213 |
| Double runs | 0 |
| Missed runs | 60 |
| Bookings confirmed, then lost | 0 |
| Ran at the right time | 2458 |
| Ran at the wrong time | 695 |
| Held or skipped by late policy | 0 |

Repair choices on the same rows (no migrator in this run):

| | One-line SQL | SQL with cutoff | No fix |
|---|---|---|---|
| Stale rows | 713 | 713 | 713 |
| Correct repairs | 692 | 490 | 0 |
| Wrong repairs | 1035 | 7 | 0 |
| of those, rows that were right before | 1035 | 7 | 0 |
| Sent to review | 0 | 0 | 0 |
| of those, stale | 0 | 0 | 0 |
| Stale, left alone | 21 | 223 | 713 |
| Wrong time if nobody acts further | 1056 | 230 | 713 |

Baselines ran as real SQL on the seeded rows and were rolled back, so they have no kill or double-run figures. All data is synthetic, with an invented mix: see seed/README.md.
