# seed

Fills an empty Rebase database with synthetic payments, and writes what each customer really meant to a file the other services never see.

**Every customer, payment and share on this page is invented.** Nothing was drawn from, or checked against, a real company. The results in `docs/RESULTS.md` depend on this mix: other shares would give other numbers.

```
java -jar seed/target/seed-*-exec.jar --rows 5000 --seed 1 --key data/answer-key.csv
```

Set `REBASE_DB_URL`, `REBASE_DB_USER` and `REBASE_DB_PASSWORD`. The scheduler must have created the schema. The command prints the `REBASE_CLOCK_OFFSET` that makes the services start at the seed's moment, 2027-01-04 15:59:30 UTC (`--as-of` changes it). The same seed, row count, moment and target give the same data.

## The answer key

`data/answer-key.csv` has the columns listed in `docs/CONTRACT.md`, section 9. It is ignored by git, readable by its owner alone, and never written to the database. `PaymentRow`, the type that is written, has no field for it, and a test in `chaos` fails if `rules`, `scheduler` or `migrator` mention the key or depend on this module. In crash runs the services are containers that see just their own jar.

The right time is the intended local time converted with the target release (default 2026f), by `java.time` rules: a skipped time moves later by the gap, a repeated one takes the earlier offset.

## Who wrote the rows

| Application | Servers | Versions | Timezone rules | Known to the team (`app_release`) |
|---|---|---|---|---|
| web | 4 | 8.0 to 8.4 | Shipped with each version: 2025c, 2026b, 2026c, 2026e, 2026f. Each server upgrades up to 4 days after the rollout starts | All five versions |
| mobile | 5 | 3.4, 3.5 | From the host. Patched 5 to 50 days after a release, used after the next restart (every 10 to 45 days). One version runs under several releases | Every release 3.5 ran with. Nothing for 3.4 |
| batch | 1 | 1.9 | 2025c until 14 December 2026, then 2026e, under one version number | Nothing |
| partner | 2 | 2.2, 2.3 | 2025c, then 2026d from October 2026 | 2.3 |

One web server was patched by hand to 2026c in July 2026 and nobody recorded it. `app_release` is wrong for that server, and rows it wrote can mislead a repair.

## What the rows look like

| Choice | Assumed shares |
|---|---|
| Application | web 45%, mobile 30%, partner 15%, batch 10% |
| Storage | web: local time and zone 68%, recurring 32%. mobile: UTC and zone 88%, recurring 12%. partner: UTC and zone 70%, bare UTC 30%. batch: bare UTC |
| Region | BC 30, AB 21, ON 14, MB 11, QC 6, Morocco 5, SK 4, NT 3, Cuba 3, NS 2, NL 1. Tilted on purpose toward places whose rules changed |
| Zone inside a region | Mostly the main one, with small shares elsewhere: the Peace and East Kootenay areas of BC, northwestern Ontario, Inuvik |
| Zone names | Older names such as `Canada/Pacific` on 3% (web) or 12% (others) of rows in zones that have one |
| Another place | 4% of rows with a zone are booked for a zone other than home |
| Habits | 45% of customers have one usual time (used 90% of the time), 25% have two (85%), 30% have none |
| Booked | 45% recently (average 25 days before), 55% evenly since 20 December 2025 |
| Due | 75% within 10 weeks, the rest within about 11 months. 35% on the 1st or 15th |
| Edited later, new time | 12% of one-time rows and unstarted recurring ones. Only the last save is visible |
| Edited later, time untouched | 5% |
| Saved again unread | 3% of the same rows, if stored as UTC. The form showed the time under newer rules and saved it back. The row looks freshly written, but the customer meant the original time |
| Recurring, already running | 65% of recurring rows. The old batch system wrote the current occurrence when the previous one ran |

These situations are drawn at fixed rates, before rows that don't fit are redrawn:

- 3%: the right time has already passed, the stored time has not.
- 6%: due within 15 minutes of the start.
- 2%: inside an hour that the oldest or newest rules skip or repeat.

Cuba is not in `region_zone`, like a region nobody mapped.

Shares are what the generator draws. A draw that cannot exist, such as a stored time before the start, is thrown away, so the finished data differs a little.

## Independence from the classifier

The generator uses `TzRelease` from `rules` to convert times and nothing else. Its author did not read the classifier or scoring source, but did see the scoring table in `rules/README.md` while looking up the public API. The mix above was chosen from the task and `docs/PRIOR_ART.md`, not from those thresholds. Because of that exposure it is not a fully blind test.
