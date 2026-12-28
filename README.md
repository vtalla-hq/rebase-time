# Rebase

Repairs future payments that were saved under old time zone rules, while the system that runs them stays up.

In 2026 BC, Alberta, the Northwest Territories and Manitoba stopped changing their clocks. A 9:00 payment in Vancouver saved
earlier for January 2027 was stored as 17:00 UTC. The right time is now 16:00 UTC, so it would run an hour late. Updating the server fixes
new bookings, not saved ones.

**Try the console:** https://rebase-time.vercel.app. It runs in your browser on made-up data, with no server behind it. The real
services run on your own computer. All payments here are synthetic.

![Dry run, 1% trial, full move, a review and the audit log](docs/demo.gif)

## Results

The services were killed at **1,000 random moments** during live migrations: **0 double runs, 0 missed runs, 0 lost bookings**.

The same 528,000 synthetic payments, 128,477 of them stored at the wrong time:

| | Rebase | One-line SQL shift | SQL shift with a cutoff date |
|---|---|---|---|
| Repaired correctly | 97,367 (76%) | 124,744 (97%) | 87,242 (68%) |
| **Good payments made wrong** | **67** | **174,685** | **1,001** |
| Sent to a person | 58,134 | 0 | 0 |
| Still at the wrong time if nobody acts | 31,177 | 178,418 | 42,236 |

- **The trade-off:** Rebase asks a person when it isn't sure. 27,000 of the 58,134 payments it sent to review were fine as they were.
- **Its lead over SQL with a cutoff is real but modest.** The mix of payments is invented, and another mix would give other numbers.
- **Cost while it runs:** payments started 31 ms later than usual, against 278 ms with a lock on the whole table (95th
  percentile, median of five runs each). It moved about 500 payments per second either way.

Commands, machine and dates: [docs/RESULTS.md](docs/RESULTS.md).

## Run it

Needs Docker with Compose, and Python 3. It builds everything, adds 5,000 payments, and repairs them while the scheduler keeps running:

```
python3 demo.py
```

To decide the unclear payments yourself, start the console (needs Node 22 or later) and get a token as an operator:

```
npm ci --prefix console && npm run dev --prefix console
```

`python3 demo.py --stop` deletes the demo.

## How it works

```
bookings --> scheduler --> PostgreSQL <-- migrator <-- console
                |        payments, audit log,   |
                |        events waiting to go   +-- rules: compares two releases of the time zone data
                v
              Kafka --> ledger (ignores repeats)
```

1. **Find:** compare the old and new time zone releases for every zone. No country is hard-coded.
2. **Decide:** work out which local time each customer meant. If two answers are close, a person decides.
3. **Move:** dry run, 1% trial, then the rest. Each move, its log entry and its event are saved together, so a crash loses nothing.
   A move locks only the payments in its batch, so the others [keep running](docs/OWNER_TASK.md).
4. **Undo:** any payment that hasn't run or changed since can be put back.

The migrator can also [scan another PostgreSQL database](docs/SCANNER_TRIAL.md) read-only and list suspect times. It was tried on
Cal.com's real schema, filled with made-up rows.

## Limits and what's not done

- If something else holds one payment for a long time, the migrator keeps retrying the batch that contains it.
- Not tested: killing PostgreSQL or Kafka, two copies of a service, or crashes during an undo.
- A booking made after the migration ends, by software that still has old rules, needs another migration.
- The points behind each decision were set by judgement, not learned from data. The 67 wrong repairs haven't been traced.
- The [AWS files](infra/README.md) have never been applied. Never use the `dev` profile in public: it gives a token to anyone.

## Tests

`./mvnw verify` (Java 21 and Docker) and `npm run check --prefix console`. The kill test is in [chaos/](chaos/README.md). It was also
run against two workers broken on purpose, and it caught both.

## How this was made

Claude Code agents wrote nearly all of the code, tests and docs, working from the owner's brief. Two new agents then tried
to break the hardest part, the lock between running and moving a payment. They found no way to run and move one payment at
once, but they did find five other bugs. Those are fixed, each with a test. The numbers above come from commands anyone can
run again.

## More

[How the claim works](docs/OWNER_TASK.md) · [questions about the code](docs/DEFEND.md) · [decisions](docs/decisions/) · [contract](docs/CONTRACT.md) ·
[prior art](docs/PRIOR_ART.md)

Built with Java, Spring Boot, Maven, PostgreSQL, Flyway, Apache Kafka, GraphQL, Testcontainers, OpenTelemetry, Prometheus,
Grafana, Docker, Terraform, TypeScript and React.
