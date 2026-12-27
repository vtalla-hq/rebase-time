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

The same 520,000 synthetic payments, 126,483 of them stored at the wrong time:

| | Rebase | One-line SQL shift | SQL shift with a cutoff date |
|---|---|---|---|
| Repaired correctly | 95,879 (76%) | 122,808 (97%) | 85,930 (68%) |
| **Good payments made wrong** | **65** | **172,062** | **990** |
| Sent to a person | 57,232 | 0 | 0 |
| Still at the wrong time if nobody acts | 30,669 | 175,737 | 41,543 |

- **The trade-off:** Rebase asks a person when it isn't sure. 27,000 of the 57,232 payments it sent to review were fine as they were.
- **Its lead over SQL with a cutoff is real but modest.** The mix of payments is invented, and another mix would give other numbers.
- **Speed, one run:** 588 payments moved per second. At the 95th percentile, booking requests took 1 ms longer and payments
  started 112 ms later than usual. An earlier run showed a longer delay, so don't lean on that figure.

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
4. **Undo:** any payment that hasn't run or changed since can be put back.

The migrator can also [scan another PostgreSQL database](docs/SCANNER_TRIAL.md) read-only and list suspect times. It was tried on
Cal.com's real schema, filled with made-up rows.

## Limits and what's not done

- Workers wait while a batch moves, because one lock covers the whole table. A row-level version is [still to be written](docs/OWNER_TASK.md).
- Not tested: killing PostgreSQL or Kafka, two copies of a service, or crashes during an undo.
- A booking made after the migration ends, by software that still has old rules, needs another migration.
- The points behind each decision were set by judgement, not learned from data. The 65 wrong repairs haven't been traced.
- The [AWS files](infra/README.md) have never been applied. Never use the `dev` profile in public: it gives a token to anyone.

## Tests

`./mvnw verify` (Java 21 and Docker) and `npm run check --prefix console`. The kill test is in [chaos/](chaos/README.md). It was also
run against two workers broken on purpose, and it caught both.

## More

[Questions about the code](docs/DEFEND.md) · [decisions](docs/decisions/) · [contract](docs/CONTRACT.md) ·
[prior art](docs/PRIOR_ART.md)

Built with Java, Spring Boot, Maven, PostgreSQL, Flyway, Apache Kafka, GraphQL, Testcontainers, OpenTelemetry, Prometheus,
Grafana, Docker, Terraform, TypeScript and React.
