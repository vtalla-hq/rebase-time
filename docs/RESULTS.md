# Results

The harness in `chaos/` wrote every section but one. The comparison of the two claims puts ten of its runs in one
table. Newest last.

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

## Kills during a live migration (coarse-1000)

- Command: `bash chaos/chaos.sh run --label coarse-1000 --kills 1000 --kills-per-chunk 20 --rows 8000 --batch 1 --chunks 1`
- Settings: `rows=8000 seed=1000 claim=coarse migrator=on broken=none batch=1 load=20 window-ms=1500 kafka-session-ms=6000 kills-per-chunk=20 from=2025c target=2026f`
- Date: 2026-12-27 04:39 EST
- Code: 06bd76b
- Machine: AMD Ryzen 7 5800X 8-Core Processor, 16 threads, 7.7 GB for Linux, Linux 6.18.58.1-microsoft-standard-WSL2, shared with other work
- Claim strategy: coarse baseline (one lock for the whole table)

Verdict: **no double, missed or unfinished payments**. 1000 kills in 65 chunk(s) (migrator 578, scheduler 422), 1000 of them while a migration was active or payments were due.

| Payments | |
|---|---|
| Seeded | 520000 |
| Booked during the run | 90044 |
| Double runs | 0 |
| Missed runs | 0 |
| Bookings confirmed, then lost | 0 |
| Ran at the right time | 574452 |
| Ran at the wrong time | 30667 |
| Held or skipped by late policy | 4925 |

Repair choices on the same rows:

| | Rebase | One-line shift | Shift with cutoff | Recompute saved local times | No fix |
|---|---|---|---|---|---|
| Stale rows | 126483 | 126483 | 126483 | 126483 | 126483 |
| Correct repairs | 95879 | 122808 | 85930 | 31318 | 0 |
| Wrong repairs | 65 | 172062 | 990 | 717 | 0 |
| of those, rows that were right before | 65 | 172062 | 990 | 717 | 0 |
| Sent to review | 57232 | 0 | 0 | 0 | 0 |
| of those, stale | 30272 | 0 | 0 | 0 | 0 |
| Stale, left alone | 332 | 3675 | 40553 | 95165 | 126483 |
| Wrong time if nobody acts further | 30669 | 175737 | 41543 | 95882 | 126483 |

Overtaken by a run before the move: 181. Ran before the scan: 353.

Baselines ran as real SQL on the seeded rows and were rolled back, so they have no kill or double-run figures. All data is synthetic, with an invented mix: see seed/README.md.

## Speed and cost to normal traffic (coarse)

- Command: `bash chaos/chaos.sh bench --label coarse --rows 20000 --batch 100 --load 50`
- Settings: `rows=20000 seed=1000 claim=coarse migrator=on broken=none batch=100 load=50 window-ms=1500 kafka-session-ms=6000 kills-per-chunk=10 from=2025c target=2026f`
- Date: 2026-12-27 04:43 EST
- Code: e864132
- Machine: AMD Ryzen 7 5800X 8-Core Processor, 16 threads, 7.7 GB for Linux, Linux 6.18.58.1-microsoft-standard-WSL2, shared with other work
- Claim strategy: coarse baseline (one lock for the whole table)

One run, no kills. The moves finished; reviews were left open.

| | |
|---|---|
| Rows scanned per second | 3311 |
| Rows moved per second | 588 |
| Rows moved | 3651 |

| | Quiet | Migrating | Added |
|---|---|---|---|
| Booking request p50, ms | 5 | 5 | 0 |
| Booking request p95, ms | 6 | 7 | 1 |
| Delay from due to run p95, ms | 507 | 619 | 112 |
| Booking requests measured | 1000 | 612 | |

The worker polls every 500 ms, which is most of the delay from due to run.

## Speed of the two claims, side by side

- Command, ten times, with `coarse` and `row-level` as `<claim>`:
  `bash chaos/chaos.sh bench --label <claim> --claim <claim> --rows 20000 --batch 100 --load 50`
- Date: 2026-12-27, 22:36 to 22:54 EST
- Code: 05f2e5b
- Machine: AMD Ryzen 7 5800X 8-Core Processor, 16 threads, 7.7 GB for Linux, shared with other work
- Order: five pairs, and the claim that goes first alternates. Each run moved 3651 rows and finished, without kills.

**Extra delay before a payment starts while a migration runs**, at the 95th percentile, in ms:

| Pair | Whole-table lock (coarse) | Row-level | Quiet to migrating, coarse | Quiet to migrating, row-level |
|---|---|---|---|---|
| 1 | 537 | 92 | 509 to 1046 | 508 to 600 |
| 2 | 174 | 28 | 501 to 675 | 538 to 566 |
| 3 | 258 | 7 | 513 to 771 | 513 to 520 |
| 4 | 278 | 34 | 497 to 775 | 500 to 534 |
| 5 | 322 | 31 | 482 to 804 | 500 to 531 |
| **Median** | **278** | **31** | | |

**Rows moved per second:**

| Pair | Whole-table lock (coarse) | Row-level |
|---|---|---|
| 1 | 458 | 470 |
| 2 | 412 | 358 |
| 3 | 543 | 512 |
| 4 | 511 | 578 |
| 5 | 464 | 542 |
| **Median** | **464** | **512** |

- The row-level claim added less delay in all five pairs.
- Moving speed shows no clear difference: each claim won some pairs. Booking requests don't either: the change at the 95th
  percentile went from -9 to 9 ms with the coarse claim and from -1 to 17 ms with the row-level one.
- Five pairs on a shared computer. The size of the gap would differ on another machine, with another batch size or load.
- The single coarse run above added 112 ms, less than any of these five. It ran on older code, at another time.

## Kills during a live migration (row-1000)

- Command: `bash chaos/chaos.sh run --label row-1000 --claim row-level --kills 1000 --kills-per-chunk 20 --rows 8000 --batch 1 --chunks 1`
- Settings: `rows=8000 seed=1000 claim=row-level migrator=on broken=none batch=1 load=20 window-ms=1500 kafka-session-ms=6000 kills-per-chunk=20 from=2025c target=2026f`
- Date: 2026-12-28 01:40 EST
- Code: 5489b94
- Machine: AMD Ryzen 7 5800X 8-Core Processor, 16 threads, 7.7 GB for Linux, Linux 6.18.58.1-microsoft-standard-WSL2, shared with other work
- Claim strategy: row-level (locks only the payments being run or moved)

Verdict: **no double, missed or unfinished payments**. 1000 kills in 66 chunk(s) (migrator 578, scheduler 422), 1000 of them while a migration was active or payments were due.

| Payments | |
|---|---|
| Seeded | 528000 |
| Booked during the run | 100358 |
| Double runs | 0 |
| Missed runs | 0 |
| Bookings confirmed, then lost | 0 |
| Ran at the right time | 592204 |
| Ran at the wrong time | 31175 |
| Held or skipped by late policy | 4979 |

Repair choices on the same rows:

| | Rebase | One-line shift | Shift with cutoff | Recompute saved local times | No fix |
|---|---|---|---|---|---|
| Stale rows | 128477 | 128477 | 128477 | 128477 | 128477 |
| Correct repairs | 97367 | 124744 | 87242 | 31781 | 0 |
| Wrong repairs | 67 | 174685 | 1001 | 730 | 0 |
| of those, rows that were right before | 67 | 174685 | 1001 | 730 | 0 |
| Sent to review | 58134 | 0 | 0 | 0 | 0 |
| of those, stale | 30776 | 0 | 0 | 0 | 0 |
| Stale, left alone | 334 | 3733 | 41235 | 96696 | 128477 |
| Wrong time if nobody acts further | 31177 | 178418 | 42236 | 97426 | 128477 |

Overtaken by a run before the move: 202. Ran before the scan: 470.

Baselines ran as real SQL on the seeded rows and were rolled back, so they have no kill or double-run figures. All data is synthetic, with an invented mix: see seed/README.md.

The run was stopped once from outside, by a time limit, after chunk 51. The harness starts an interrupted chunk over, so
nothing from an unfinished chunk is counted or checked.
