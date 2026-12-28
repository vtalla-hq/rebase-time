# Contract

What every module may rely on. The SQL in `scheduler/src/main/resources/db/migration` and
`docs/openapi.yaml` are exact; this page explains them. If they disagree with this page, the SQL and
the YAML win, and this page is a bug.

All customers, payments and money are synthetic.

## 1. Who owns what

| Path | Owner | Notes |
|---|---|---|
| `rules/**` | rules worker | Pure library, no Spring, no database |
| `scheduler/**` | lead | Schema, booking, worker, outbox, ledger, `PaymentClaim` |
| `migrator/**` | migrator worker | Spring Boot service on port 8081: scan, move, verify, undo, audit, GraphQL. May add its own service to `docker-compose.yml` |
| `seed/**` | seed worker | Command-line generator and answer key |
| `chaos/**` | proof worker | Kill runs, load, comparison with the answer key |
| `console/**` | console worker | React and TypeScript, not a Maven module |
| `infra/**`, `.github/**` | infra worker | |
| `pom.xml`, `docs/CONTRACT.md`, `docs/openapi.yaml`, `Dockerfile` | lead | Ask for a change |

Only `scheduler` holds Flyway migrations. Need a column? Ask the lead; don't add a second migration
folder, because Flyway in one service would then see history it cannot resolve.

`seed` and `migrator` share no code. The migrator must never read the answer key.

### Using the scheduler as a library

`scheduler` builds a plain jar (depend on it) and a runnable `scheduler-*-exec.jar`. The migrator
depends on the plain jar and does **not** component-scan it. It imports what it needs:

```java
@SpringBootApplication
@Import({ClaimConfiguration.class, SecurityConfiguration.class, ClockConfiguration.class,
         OutboxWriter.class, AuditLog.class, PaymentRepository.class})
```

The plain jar brings the Flyway migrations, so either service may start first. The migrator needs its
own `application.yml` (found first on its classpath) that sets at least `rebase.jwt-secret`,
`rebase.app-version`, `rebase.claim` and `spring.datasource.*`. Leave out `@EnableKafka`-dependent
beans: the migrator only writes to the outbox, and the scheduler publishes.

The scheduler test jar (`type` `test-jar`) has `RebaseContainers`: shared PostgreSQL and Kafka
containers, and `newMigratedDatabase()`.

## 2. How a payment row stores each case

One table, `payment`. **`due_at` is the instant the worker acts on, in every case.** A repair changes
`due_at` and never touches the evidence columns.

| `storage_case` | Set | Must be NULL | What goes stale |
|---|---|---|---|
| `LOCAL_ZONE` (a) | `local_date_time`, `zone_id` | `recur_*` | `due_at`, a cached conversion |
| `UTC_ZONE` (b) | `zone_id` | `local_date_time`, `recur_*` | `due_at`, the sole record of the time |
| `UTC_ONLY` (c) | neither; use `customer.region` | `local_date_time`, `zone_id`, `recur_*` | same |
| `RECURRING` (d) | `zone_id`, `recur_frequency`, `recur_interval`, `recur_start_date`, `recur_local_time`, optional `recur_end_date` | `local_date_time` | `due_at` of the next occurrence |

A check constraint enforces this table. The API writes only (a) and (d); (b) and (c) are legacy shapes
written by `seed`.

Evidence columns, on every row:

- `written_at`: when the application last computed `due_at`, by booking or by advancing a recurrence.
- `writer_app_version`: the application version that did so.
- `tzdb_version`: the timezone rules it used, or NULL. **NULL on all seeded legacy rows**, because
  real systems did not record it. The current scheduler fills it in.
- `app_release (app_version, tzdb_version)`: rules each version was seen running with. Two rows for one
  version mean "either"; none means unknown. The scheduler adds its own pair at startup.

A repair sets `tzdb_version` to the target and leaves `written_at` and `writer_app_version` alone.

Recurrence: occurrence `n` falls on `start_date + n * interval` units, counted from the start date, so
the 31st comes back after a short month. The end date is included. One row is one payment; its current
occurrence is `occurrence_no`. After a run the worker increments it and computes the next `due_at` with
the rules of its own JVM. So a move only ever fixes the next occurrence; later ones are right if the
scheduler itself runs current rules.

Local times are converted with `java.time`: a skipped time moves later by the length of the gap, a
repeated one takes the earlier offset. `rules` sends those rows to a person when they change meaning.

Regions: `customer.region` holds the bare province code (`BC`), or an ISO 3166 code elsewhere (`MA` is
Morocco; a US state would be `US-MA`). `region_zone` lists each region's zones by `position`, most
populous first. Load it into `new RegionZones(map)`. Adding a country is an INSERT.

`payment.status`:

| Status | Worker runs it? | Meaning |
|---|---|---|
| `SCHEDULED` | when `due_at <= now` | normal |
| `HELD` | no | waits for a person; `held_reason` starts with `LATE_ASK` or `RUN_FAILED` |
| `COMPLETED`, `SKIPPED`, `CANCELLED` | no | final |

A row waiting for review stays `SCHEDULED` and runs at its stored time if nobody answers. Late is
better than never.

`row_version` starts at 1 and a trigger adds 1 on **every** update, whoever makes it.

`payment_type` is one of `BILL`, `RENT`, `TRANSFER`, `PAYROLL` (the rows of `late_policy`).

## 3. Running once

- **Run key** = `<payment_id>:<occurrence_no>`, the primary key of `payment_run`. It leaves out
  `due_at` on purpose: a moved payment keeps its key.
- One transaction per batch: claim, insert `payment_run`, append the event, finish or advance the
  payment. `payment_run.due_at` is the `due_at` it ran at; compare it with the answer key.
- A payment that throws is rolled back to a savepoint and becomes `HELD`, so it cannot block others.
- Events reach Kafka at least once. The consumer records `consumed_event (consumer, event_id)` in the
  same transaction as its effect. `ledger_entry` (key: run key) is where the fake money moves.

**"Ran exactly once" means:** one `payment_run` and one `ledger_entry` for that run key.

## 4. Claiming: worker against migrator

`PaymentClaim` (in `scheduler`, package `...scheduler.claim`) is the only way to touch a payment's
time. Both calls need an open READ COMMITTED transaction, and claims end with it.

- `claimDue(now, limit)` for the worker.
- `claimForMove(List<MoveCandidate(paymentId, expectedRowVersion)>)` returns per payment:
  `CLAIMED` (move it now, in this transaction), `BUSY` (try again later), `CHANGED` (it ran, was
  cancelled or was edited: never move it).

`rebase.claim` picks the implementation: `row-level` (default) or `coarse`, the baseline it is measured
against. Every process on one database must use the same value: neither sees the other's claims in full.

The migrator must also write `UPDATE payment ... WHERE id = ? AND row_version = ?` and treat 0 rows as
`CHANGED`. The coarse claim does not stop API cancellations. Under the row-level one a cancellation waits
for the move, or makes the row `BUSY`.

## 5. Migration state machines

Both are enforced by triggers. An illegal step raises SQLSTATE 23514.

`migration.status` (only one migration may be active at a time):

```
SCANNING -> READY -> RUNNING <-> PAUSED -> REVERTING -> REVERTED
    |         |         |          |           ^
    v         v         v          v           |
 CANCELLED CANCELLED COMPLETED  COMPLETED -----+
```

`migration_row.state`:

| From | To | When |
|---|---|---|
| (insert) | `UNAFFECTED`, `NEEDS_REVIEW`, `PLANNED` | the scan, or the look for late payments before completing, from the classification |
| `NEEDS_REVIEW` | `PLANNED` | an operator approved a time (`decided_by`, `decided_at`, `proposed_due_at`) |
| `NEEDS_REVIEW` | `REJECTED` | an operator chose to leave it alone. Final |
| `PLANNED` | `CLAIMED` | tx 1: one migrator process leases a batch (`claimed_by`, `claim_expires_at`) |
| `CLAIMED` | `PLANNED` | `BUSY`, or released on pause |
| `CLAIMED` | `CLAIMED` | the lease expired and another process took it over |
| `CLAIMED` | `MOVED` | tx 2: see below |
| `NEEDS_REVIEW`, `PLANNED`, `CLAIMED` | `OVERTAKEN` | `CHANGED`: the payment ran, was cancelled or was edited. Final |
| `MOVED` | `VERIFIED` | tx 3: re-read, and the stored values are what we meant |
| `MOVED`, `VERIFIED` | `REVERTED` | undo. Final |

`CLAIMED` here is a lease between migrator processes. It does not stop the worker. `PaymentClaim` does,
inside tx 2. That is why a migrator that dies never leaves a payment unpayable.

**Tx 2, all or nothing:** lock the `migration_row` and check `claimed_by` is still this process;
`claimForMove`; update `payment`; set `MOVED`, `moved_at` and `moved_row_version` (from
`UPDATE ... RETURNING row_version`), clear the claim columns; append to `audit_log`; append
`PaymentMoved` to the outbox. Lock `migration_row` rows before calling `claimForMove`, in `payment_id`
order, always.

**Resume after a crash:** nothing to repair. `CLAIMED` rows with an expired lease are taken over;
`MOVED` rows are verified.

**Reversible** is a condition, not a state: state is `MOVED` or `VERIFIED`, and
`payment.row_version = migration_row.moved_row_version`. Any run, cancel or edit bumps the version, so
it stops being reversible. Undoing one row is refused while another migration is active, because that one may
already have decided the payment. Undo calls `claimForMove` with `moved_row_version` and restores the `old_*`
columns.

**Verified** means `due_at` equals `proposed_due_at` and `row_version` equals `moved_row_version`, or
the row changed again after the move and any `payment_run` for `old_occurrence_no` has `due_at` equal
to `proposed_due_at`. For a late action other than `RUN_NOW`, check the status it should have set. If
verification fails, leave the row `MOVED`, fill `last_error`, and pause the migration.

**A failed row never counts as done.** Every resume checks it again, and pauses again if it is still
wrong. An operator can correct the payment, undo the row, or let it stand with decision `ACCEPT_FAILURE`,
which needs a `PAUSED` migration and a reason and fills `failure_accepted_by`. An accepted row stays `MOVED`
with its `last_error`, so `MOVED` in a `COMPLETED` migration always means that someone accepted it.

**Trial and rollout:** `bucket` (0 to 99) comes from a stable hash of `payment_id`. A migration moves rows
with `bucket < rollout_percent`. When those are done it goes to `PAUSED` below 100. At 100 it goes to
`COMPLETED` once every row is settled, that is, no row is `NEEDS_REVIEW`, `PLANNED` or `CLAIMED`, and every
`MOVED` row was accepted.

**Open reviews keep it `RUNNING` at 100%.** Answers are taken as they come, approved rows move at the next
poll, and the last answer completes the migration. There is no separate status for waiting: at 100%, only
`NEEDS_REVIEW` is left in `counts` out of the four states above. To undo everything, pause first.

Dry run is the `READY` state: everything is decided and stored, nothing is moved.

**Mapping from `rules`:** `classification` = `Outcome.name()`; `UNAFFECTED`, `REPAIRABLE` and
`NEEDS_HUMAN` insert as states `UNAFFECTED`, `PLANNED` and `NEEDS_REVIEW`. `reason_code` =
`Reason.name()`, `reason` = one readable sentence, `intended_local`, `zone_id`, `proposed_due_at` =
`correctedUtc`, `candidates` and `evidence` = the lists as JSON. To use a row's known `tzdb_version`, pass
`"tzdb:" + version` as the writer version and register that name in `WriterHistory`.

Scan rows with `status = 'SCHEDULED'` and `due_at > now`. A row already due belongs to the worker.

**Late payments:** the scan goes by ID, so it can miss a payment booked while it runs, and it never sees
one booked after it. Before completing at 100%, the migrator therefore decides every such payment that has
no `migration_row` yet. It does this in the transaction that completes the migration, and again as long as
that finds something to move. Rows found this way were not in the dry run: clear ones move under the
approval already given for 100%, unclear ones become reviews and keep the migration open. While it waits
for answers it looks once a minute. Not covered, and in need of another migration: a booking committed after
completion by software that still has the old rules, and a payment whose row is already settled
and that such software then advances to its next occurrence.

### When the corrected time has already passed

Look up `late_policy` by `payment_type`, store the choice in `late_action`:

| Policy | Default for | In tx 2 |
|---|---|---|
| `RUN_NOW` | `BILL`, `RENT` | set `due_at` to the corrected time; the worker picks it up at once |
| `SKIP_NOTIFY` | `TRANSFER` | `PaymentRepository.finishOccurrence(p, SKIPPED)` and event `PaymentSkipped` |
| `ASK` | `PAYROLL` | set `due_at` to the corrected time, `hold(id, "LATE_ASK: ...")`, event `PaymentHeld` |

Decide with the clock inside tx 2, not at scan time.

### Audit

`audit_log` accepts INSERT only; triggers refuse UPDATE, DELETE and TRUNCATE. (Someone who owns the
table can still drop the trigger. That is outside what this protects against.) Write through `AuditLog`
in the same transaction as the change. `actor` is the JWT subject or `system:<component>`.
Actions: `PAYMENT_CANCELLED`, `HELD_RUN_NOW`, `HELD_SKIP` (scheduler); `MIGRATION_CREATED`,
`MIGRATION_STARTED`, `MIGRATION_PAUSED`, `MIGRATION_CANCELLED`, `MIGRATION_REVERTED`, `ROW_MOVED`,
`ROW_REVERTED`, `ROW_APPROVED`, `ROW_REJECTED`, `VERIFY_FAILED`, `ROW_FAILURE_ACCEPTED`,
`LATE_POLICY_CHANGED` (migrator).
Put the approver in `approved_by` for `ROW_MOVED`.

## 6. Kafka

| Topic | Key | Partitions | Written by |
|---|---|---|---|
| `rebase.payment-events.v1` | payment ID | 3 | the outbox publisher only |
| `rebase.payment-events.v1-dlt` | same | 3 | the ledger consumer, for messages it can never process |

Never send to Kafka directly. Call `OutboxWriter.append(type, paymentId, data)` in your transaction.

```json
{"eventId": "uuid", "eventType": "PaymentRun", "occurredAt": "2027-01-04T16:00:00Z", "paymentId": "uuid", "data": {}}
```

Headers: `event-id`, `event-type`, and `traceparent` when tracing is on.

| `eventType` | `data` | From |
|---|---|---|
| `PaymentRun` | `runKey, occurrenceNo, dueAt, ranAt, amountCents, currency` | scheduler |
| `PaymentHeld` | `runKey, reason` | scheduler, migrator |
| `PaymentSkipped` | `runKey, reason` | scheduler, migrator |
| `PaymentCancelled` | `runKey, reason` | scheduler |
| `PaymentMoved` | `migrationId, runKey, oldDueAt, newDueAt, reasonCode` | migrator |
| `PaymentMoveReverted` | `migrationId, runKey, oldDueAt, newDueAt` | migrator |

Consumers must ignore event types they don't know and must drop repeated `eventId`s. Events for one
payment arrive in order unless a publish attempt failed partway, so don't build on order alone.

## 7. HTTP

`docs/openapi.yaml`: tag `scheduler` is served on 8080 and works now; tag `migrator` is for 8081 and
is a specification. Errors are RFC 9457 `application/problem+json`: 400 malformed, 401 no valid token,
403 wrong role, 404, 409 wrong state, 422 well-formed but impossible. Times are UTC instants, except
`localDateTime` and `localTime`, which carry no offset. Lists take `cursor` and `limit` (1 to 200,
default 50) and return `nextCursor`, null on the last page.

GraphQL is read-only and served by the migrator at `POST /graphql`; schema in
`migrator/src/main/resources/graphql/schema.graphqls`.

There is no CORS. The console must be served behind one origin that sends `/graphql`,
`/api/v1/migrations`, `/api/v1/audit` and `/api/v1/late-policies` to 8081 and other `/api/v1` paths to
8080 (Vite's proxy in development, the web server in production).

### Roles

JWT, HS256, secret in `REBASE_JWT_SECRET` (32 bytes or more), issuer `rebase`, claim
`"roles": ["operator"]`.

| Role | May |
|---|---|
| `auditor` | every GET, and GraphQL |
| `operator` | the same, plus every write |

`/actuator/health` and `/actuator/prometheus` need no token, so keep them off the public internet.
Under the `dev` Spring profile, `POST /api/v1/dev/token` gives a token to anyone. Never enable it in public.

## 8. Configuration

| Variable | Default | Meaning |
|---|---|---|
| `REBASE_DB_URL`, `REBASE_DB_USER`, `REBASE_DB_PASSWORD` | localhost, `rebase`, empty | |
| `REBASE_KAFKA` | `localhost:9094` | |
| `REBASE_JWT_SECRET` | none, required | |
| `REBASE_CLAIM` | `row-level` | section 4 |
| `REBASE_CLOCK_OFFSET` | `PT0S` | added to the clock (`P10D` works), so a run can reach January 2027 today. Same value in every process |
| `REBASE_APP_VERSION` | `scheduler-0.1.0` | stored in `writer_app_version` |
| `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT` | unset | OTLP HTTP traces URL (`http://host:4318/v1/traces`); unset means no export. An empty value stops the app |

Take time from the injected `Clock`, never `Instant.now()` or SQL `now()`.

Metrics: `rebase_payments_run_total`, `rebase_payments_held_total`, `rebase_payments_lateness_seconds`,
`rebase_worker_claim_seconds` (time the worker waits for its claim: the cost of a migration to normal
traffic), `rebase_outbox_pending`, `rebase_outbox_published_total`, `rebase_ledger_posted_total`,
`rebase_ledger_duplicates_total`.

## 9. Seed and the answer key

`seed` writes `customer`, `payment` and `app_release` rows directly, never through the API. Leave
`tzdb_version` NULL. Register only the app versions whose rules a real team would plausibly know.
It writes the hidden key to `data/answer-key.csv` (ignored by git), never to the database:

```
payment_id,storage_case,occurrence_no,intended_local,intended_zone,correct_due_at,stored_due_at,writer_tzdb_version
```

`intended_local` is `2027-01-04T09:00:00`; the two instants are UTC with `Z`. One line per payment,
for its current occurrence. Only `chaos` reads this file.

## 10. Building

`./mvnw verify` runs everything and needs Docker. `./mvnw spotless:apply` formats. Versions live in
the root `pom.xml`; Spring Boot manages the rest.
