# Scanner trial: Cal.com's schema

What `scan` did on a schema this project did not design. Run on 2026-12-26 on a Windows 11 laptop, in WSL
Ubuntu, against a throwaway PostgreSQL 18.7 container that was deleted afterwards.

**Schema:** [calcom/cal.com](https://github.com/calcom/cal.com) (MIT licence), commit
`f54cedca20f59de526c432f06d26e26ecd71b9ee`. All 595 files in `packages/prisma/migrations` applied in order, no
errors. The application itself was never started.

**Rows:** all made up, by the SQL at the end. Nothing here says anything about Cal.com's real data. I wrote the
rows knowing how the scanner works, so this tests the schema handling, not how accurate it is on real data.

## What it should find

52 bookings at 09:00 local time, 13 in each of four zones, stored as Cal.com stores them: UTC, in a column
without an offset.

| Bookings, per zone | Written | Vancouver, Edmonton, Winnipeg | Toronto |
|---|---|---|---|
| 5 "stale", January 2027 | January 2026, old rules | **wrong now** (15 rows) | fine |
| 3 "fresh", January 2027 | December 2026, new rules | right (9 rows) | fine |
| 3 "summer", July 2027 | January 2026 | right | fine |
| 2 "past" | | over, ignore | ignore |

So of 44 future bookings, 15 need repair.

## What it reported

```
java -jar migrator/target/migrator-0.1.0-SNAPSHOT-exec.jar scan \
  --url jdbc:postgresql://127.0.0.1:55439/postgres --user scan_ro
```

It listed 102 tables, 184 time columns and 9 zone columns. 7 time columns had future values.

| Run | `Booking.startTime` | Verdict |
|---|---|---|
| No options | Not checked. Four possible zones, listed as ready-made `--map` lines | Asked instead of guessing |
| `--map public.Booking.startTime=zone:userId/timeZone` | 20 unaffected, 0 repairable, 24 unclear | True, but not yet useful |
| The same, plus `,written:createdAt` | 20 unaffected, **15 repairable**, 9 unclear | All 15 wrong rows found, no right row called wrong |

The 9 unclear rows are the "fresh" ones. They are right, but a UTC value alone cannot show that: 17:00 UTC could
be 09:00 under the old rules or 10:00 under the new. The scanner has no option to say which rules an app version used.

`BookingDenormalized` copies the same times and declares no foreign key, so nothing was found for it. Naming the
link by hand worked:
`--map public.BookingDenormalized.startTime=zone:userId/public.users.id/timeZone,written:createdAt`
gave "Checked 44: 20 unaffected, 15 wrong and repairable, 9 unclear".

**Nothing was written.** `pg_dump | sha256sum` gave the same hash before and after all four runs. The role had
only `SELECT`. The stronger proof, as a superuser, is `ScanCommandTest.nothingIsEverWritten`.

## What it missed

- **Without `--map` it checked nothing.** Every one of the 7 columns needed a person who knows the app. The first
  version also ended with "0 future times need a change", which reads like good news. It now adds
  `NOT CHECKED: 198 future times in 7 columns`.
- **The guest's zone.** `Attendee.timeZone` was found, but it points at the booking, not the other way round. The
  scanner follows links out of the time's table only.
- **Which zone the app really uses.** Cal.com can take it from the event type, a schedule, a team, a travel
  schedule or the user. One `--map` picks one column for every row.
- **JSON and text.** `EventType.recurringEvent`, `Booking.metadata` and 33 other JSON columns were listed, not
  read. `WebhookScheduledTriggers.payload` is a text column with a copy of the start time inside. It was not
  mentioned at all.
- **Consequences.** `WebhookScheduledTriggers.startAfter` was found, but nothing says it must move with its booking.
- **`OutOfOfficeEntry`** was found, with two possible zones. I did not map it.

## Not tested

A large database, a live one with traffic, PgBouncer, a PostgreSQL older than 18, and any second application.

## Rows used

```sql
-- Made-up people and bookings. 09:00 in each zone, stored the way the app stores it: UTC, no offset.
INSERT INTO users (id, uuid, username, email, "timeZone")
SELECT v.id, gen_random_uuid(), 'synthetic' || v.id, 'synthetic' || v.id || '@example.test', v.tz
FROM (VALUES (1001,'America/Vancouver'), (1002,'America/Edmonton'), (1003,'America/Winnipeg'), (1004,'America/Toronto')) v(id, tz);
INSERT INTO "EventType" (id, title, slug, length, "userId", "timeZone") VALUES (2001, 'Synthetic call', 'synthetic-call', 30, 1001, NULL);
INSERT INTO "Booking" (uid, title, "startTime", "endTime", "userId", "eventTypeId", "createdAt")
SELECT format('syn-%s-%s-%s', z.id, k.kind, n), 'Synthetic ' || k.kind,
  s, s + interval '30 min', z.id, 2001, k.created
FROM (VALUES (1001, 8, 7), (1002, 7, 6), (1003, 6, 5), (1004, 5, 5)) z(id, old_offset, new_offset)
CROSS JOIN (VALUES ('stale', timestamp '2026-01-15 12:00', date '2027-01-04', 5),
                   ('fresh', timestamp '2026-12-10 12:00', date '2027-01-18', 3),
                   ('summer', timestamp '2026-01-15 12:00', date '2027-07-05', 3),
                   ('past', timestamp '2026-01-15 12:00', date '2026-02-02', 2)) k(kind, created, first_day, days)
CROSS JOIN LATERAL generate_series(1, k.days) n
CROSS JOIN LATERAL (SELECT k.first_day + (n - 1) + time '09:00' + make_interval(hours =>
   CASE WHEN k.kind = 'fresh' THEN z.new_offset
        WHEN k.kind = 'summer' THEN CASE z.id WHEN 1001 THEN 7 WHEN 1002 THEN 6 WHEN 1003 THEN 5 ELSE 4 END
        ELSE z.old_offset END) AS s) t;
INSERT INTO "Attendee" (email, name, "timeZone", "bookingId")
SELECT 'guest' || id || '@example.test', 'Synthetic guest', 'America/Halifax', id FROM "Booking";
INSERT INTO "OutOfOfficeEntry" (uuid, start, "end", "userId", "updatedAt")
VALUES ('syn-ooo', '2027-02-01 08:00', '2027-02-06 07:59', 1001, now());
INSERT INTO "WebhookScheduledTriggers" ("jobName", "subscriberUrl", payload, "startAfter")
SELECT 'syn-' || uid, 'https://example.test/hook', json_build_object('startTime', "startTime")::text, "endTime"
FROM "Booking" WHERE title = 'Synthetic stale';
```
