# rules

A plain Java 21 library (no Spring, no database, no runtime dependencies). It loads IANA tzdata releases side by side, finds where they disagree, and decides what each stored future payment meant.

Package `io.github.vtallahq.rebase.rules`.

## Use

```java
List<TzRelease> releases = TzRelease.bundledVersions().stream().map(TzRelease::bundled).toList();
TzHistory history = TzHistory.of(releases);            // newest release is the target
RegionZones regions = RegionZones.canada();
WriterHistory writers = WriterHistory.unknown()
    .with("4.1", "2026a")                              // always shipped 2026a
    .with("4.2", "2026a", start, upgraded)             // [from, to); overlaps mean "either"
    .with("4.2", "2026c", upgraded, end);
CustomerPatterns patterns = CustomerPatterns.from(allRows, history, regions);

Classifier classifier =
    new Classifier(history, regions, writers, patterns, ScoringRules.DEFAULT);
Classification c = classifier.classify(
    new StoredPayment.UtcWithZone(id, customerId, writtenAt, "4.1", dueAt, "America/Vancouver"),
    now);
```

| Type | Purpose |
|---|---|
| `TzRelease` | `bundled(version)`, `load(path, sha256)`, `rules(zoneId)`, `publishedAt()` |
| `TzDiff` | `compare(old, new)`: every period where offsets differ, for every zone |
| `TzHistory` | Releases a writer may have used, plus the target |
| `StoredPayment` | `LocalWithZone` (a), `UtcWithZone` (b), `UtcWithRegion` (c), `Recurring` (d) |
| `Classifier` | Turns a row into a `Classification`. Thread-safe |
| `Classification` | `outcome()`, `reason()`, `correctedUtc()`, `intendedLocal()`, `correctedTimePassed()`, `candidates()`, `evidence()` |
| `Baselines` | The one-line shift, and the shift with a created-before cutoff |

`correctedUtc()` is null when a person must decide, and for a recurring rule with no stored next run. If `correctedTimePassed()` is true, apply the late-payment policy instead of moving the row.

Build and test from the repo root: `./mvnw -pl rules verify`. It fails below 90% line or branch coverage.

## Loading tzdata

`TzSource` parses the text in the official `tzdataXXXX.tar.gz` and builds `java.time.zone.ZoneRules`. The JVM's own timezone data is never read.

| Option | Why not |
|---|---|
| JDK's `TzdbZoneRulesCompiler` | GPL source, and it is a build tool rather than an API |
| Compiled TZif files | Needs `zic` wherever a release is added, and the repeating rules after the last listed change are a POSIX string that still has to be parsed |
| `ZoneRulesProvider` | JVM-wide, so releases would need renamed zones |

The cost is reproducing zic's behaviour. That is why the check below covers every transition instead of a sample. Syntax the parser doesn't know is an error, never a guess.

Seven releases are bundled in `src/main/resources/tzdata`: 2025c and 2026a to 2026f. `SHA256SUMS` is checked on every load. The archives came from `data.iana.org` and their PGP signatures verified against key `7E37 92A9 D8AC F7D6 33BC 1588 ED97 E90E 62AA 7E34` (2026-12-26). tzdata is public domain.

### How it was checked

`tools/reference.sh` builds IANA's own `zic` and `zdump` (tzcode 2026f), compiles all seven archives and records every offset change from 1800 to 2100. On the way it compares the result with the separately built PyPI `tzdata` wheels, read by Python's `zoneinfo`: 598 zones and 119,600 random instants per release, all matching (run 2026-12-26).

`TzReleaseTest` then requires the Java rules to have exactly the same transitions, for all 598 zones in all seven releases.

### Zone facts, confirmed against the data

Zones whose offsets change after 2026-12-26, from `TzDiff`:

| Releases | Zones |
|---|---|
| 2025c to 2026a | Europe/Chisinau, Europe/Tiraspol (the hour of the change moved) |
| 2026a to 2026b | America/Vancouver, Canada/Pacific |
| 2026b to 2026c | America/Edmonton, America/Yellowknife, Canada/Mountain, Africa/Casablanca, Africa/El_Aaiun |
| 2026c to 2026d | America/Inuvik |
| 2026d to 2026e | America/Winnipeg, America/Rainy_River, Canada/Central |
| 2026e to 2026f | America/Havana, Cuba (temporary) |

`America/Yellowknife` is a link to `America/Edmonton`, so it changed one release before `America/Inuvik`.

The official 2026b archive heads its own NEWS entry "Release 2026a", so the loader takes the release date from the top heading without comparing its version.

## How a row is classified

A row whose stored time is not after `now` is `ALREADY_DUE` and goes to a person. Otherwise:

**(a) Local time and zone.** Nothing is inferred. If the stored UTC value fits the local time under an older release, it is recalculated. If it fits no loaded release, a person decides.

**(b) UTC and zone.** List each local time the value could stand for, using every release published by `writtenAt`. If they all lead to the stored value, the row is unaffected. If only one meaning is possible, use it. Otherwise score them.

**(c) UTC and region.** Solve (b) in every zone the region uses. All zones must give the same answer. A BC row in an affected winter usually goes to a person, because the Peace region was already on UTC-7. The one shortcut: if the customer has at least 3 other bookings with an explicit zone, all in one zone of that region, that zone is used.

**(d) Recurring.** Find the occurrence the stored next run belongs to, then treat it as (a). A rule without a zone goes to a person.

If the target rules skip or repeat the intended local time, a person decides, unless the stored value is already a valid reading of it.

### Scoring for (b)

Points are log2 odds, so 3 points means 8 to 1.

| Evidence | Points |
|---|---|
| Write time before a release was published | That release is ruled out completely |
| Writer's tzdata history points to one meaning | 5 |
| Writer may have run releases that disagree, or is unknown | 0 |
| `n` other bookings by this customer, same zone, same clock time | `log2((n + 0.5) / 0.5)`, at most 4 |

The best meaning wins only if it leads the next one by **3 points**. Otherwise the row is `INSUFFICIENT_EVIDENCE` or `CONFLICTING_EVIDENCE`. In practice:

| Situation | Result |
|---|---|
| No evidence | Person |
| Known writer | Decide |
| 3 matching bookings alone (2.8 points) | Person |
| 4 matching bookings alone (3.2 points) | Decide |
| 8 at one time, 1 at the other (2.5 apart) | Person |
| Known writer, 1 booking against | Decide |
| Known writer, 2 bookings against | Person |
| Writer's release was not yet published at the write time | Person |

These numbers are judgement calls in `ScoringRules`, not fitted to data. Customer patterns use only rows whose meaning is certain, so an ambiguous row never supports itself.

### Reason codes

- **Unaffected:** `STORED_MATCHES_TARGET`, `RULES_AGREE`, `NOTHING_STORED`, `INFERRED_CURRENT`
- **Repairable:** `LOCAL_TIME_KNOWN`, `WRITTEN_BEFORE_CHANGE`, `INFERRED_OUTDATED`
- **Needs a person:** `ALREADY_DUE`, `MISSING_DATA`, `ZONE_UNKNOWN`, `REGION_UNKNOWN`, `REGION_SPANS_ZONES`, `INSUFFICIENT_EVIDENCE`, `CONFLICTING_EVIDENCE`, `STORED_MATCHES_NO_RELEASE`, `LOCAL_TIME_SKIPPED`, `LOCAL_TIME_REPEATED`

## Limits

- `writtenAt` must be when the UTC value was last written. If a row was rewritten later and only `created_at` is known, pass null.
- A writer patched by hand before IANA published a release breaks the write-time rule. Pass null for those rows too.
- Load every release the writers may have used. One that isn't loaded can't be considered.
- Customer patterns can be wrong when a customer deliberately books an unusual time. Four matching bookings is a trade-off, and `ScoringRules` can raise it.
- `region-zones-ca.csv` was compiled by hand from `zone.tab` and the comments in tzdata 2026f. Other countries need their own `RegionZones`.
- The property tests simulate writers that push skipped times forward and take the first of repeated times.
