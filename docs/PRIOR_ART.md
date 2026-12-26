# Prior art

Checked 2026-12-26.

## Verdict: change the angle (narrow the claim, keep the build)

Finding and repairing stored future times after a rule change is not new. Oracle does it inside its database, including an online mode. Microsoft has done it for calendars since 2007 and shipped a new cmdlet for the 2026 Canadian changes. Google shifted affected Calendar events itself.

The brief's line "We didn't find a tool that repairs the stored data on a live system" is therefore too broad and should not be reused.

What I couldn't find is another tool that does all of this for an ordinary application database such as PostgreSQL:

1. handles rows with mixed or missing history (local time, UTC plus zone, bare UTC, recurring), written under unknown rules;
2. scores the likely meaning and sends unclear rows to a person;
3. coordinates each move with a worker that is executing the same rows, so nothing runs twice or is skipped;
4. can resume after a crash and undo.

**Suggested claim:** "Database and calendar vendors can rebase their own time types. I couldn't find another tool that does it for payment rows in an ordinary PostgreSQL schema, where the original meaning may be lost and a worker is running them at the same time."

Statements below about what a tool lacks mean "not in the pages I read".

## Closest matches (opened and read)

### 1. Oracle `DBMS_DST` and `TIMEZONE_VERSION_UPGRADE_ONLINE`: very close

- Links: [DBMS_DST, 19c](https://docs.oracle.com/en/database/oracle/oracle-database/19/arpls/DBMS_DST.html), [Globalization Support Guide, current](https://docs.oracle.com/en/database/oracle/oracle-database/23/nlspg/datetime-data-types-and-time-zone-support.html), [online parameter](https://docs.oracle.com/en/database/oracle/oracle-database/23/refrn/TIMEZONE_VERSION_UPGRADE_ONLINE.html)
- **Finds:** a "prepare window" compares the current rules with a new version, lists affected tables and logs skipped or repeated local times. It can overlap normal operation.
- **Repairs:** `UPGRADE_DATABASE`, `UPGRADE_SCHEMA` and `UPGRADE_TABLE` convert `TIMESTAMP WITH TIME ZONE` data, with one transaction per table.
- **Live use:** older releases need UPGRADE mode for part of the work. From 21c there is an online mode. It still needs one restart, takes minimal locks, and lets applications query everything and modify tables that can be migrated online. Other tables get an exclusive DML lock. Release 26ai can convert small amounts of affected data with individual statements and keeps a history table of actions per table.
- **Limits:** it covers just that Oracle type. The type carries its zone and the database tracks its rule version, so Oracle never has to guess which rules wrote a row. A plain UTC column with a separate zone column is outside it.
- **What this project does that it doesn't:** recovers likely meaning when the row's history is unknown, asks a person when unsure, and coordinates with a payment worker, in PostgreSQL and with row-level undo.

Managed versions exist too: [Autonomous Database `AUTO_DST_UPGRADE`](https://docs.oracle.com/en/cloud/paas/autonomous-database/adbsa/manage-time-zone-file-version.html) updates files and stored data at the next restart. Its page says online restart is not supported for these upgrades.

### 2. Microsoft Outlook and Exchange rebasing tools, 2007: very close in concept

- Links: [what the tool rebases](https://learn.microsoft.com/en-us/archive/blogs/dst2007/what-is-the-rebase-tool), [help desk guide](https://techcommunity.microsoft.com/t5/exchange-team-blog/daylight-saving-time-correction-for-microsoft-office-outlook/ba-p/595201), [Exchange tool, KB 934001 (unofficial archive)](https://mskb.pkisolutions.com/kb/934001), [deployment options and risks](https://technet.microsoft.com/office/cc179114(v=office.12)), [rebasing API](https://learn.microsoft.com/en-us/previous-versions/office/developer/office-2010/ff960276(v=office.14))
- **Finds and repairs:** `tzmove.exe` finds items in the changed period that were created under old rules, lists them, lets the user untick correct ones, moves the rest and sends meeting updates. `msextmz.exe` runs it across many mailboxes, with separate export and update modes.
- **Faced the same ambiguity:** [Exchangepedia](https://exchangepedia.com/2007/02/dst-2007-understanding-what-needs-to-be-done-and-how-to-do-it.html) shows the original tool also moving a single meeting that had been created under the *new* rules. A hotfix added `/ONLYCREATEDPREPATCH`, which limits the move to items created before the patch or before a given UTC time. This is a simple form of this project's write-time signal.
- **Live use:** it worked on mailboxes in service. Microsoft warned of server load and advised small trial batches and off-peak runs.
- **What this project does that it doesn't:** works on application tables rather than calendars, combines several signals instead of one cutoff, and guarantees safety against a worker executing the row.

KB 933146, the hotfix article itself, could not be read. The behaviour above comes from Exchangepedia.

### 3. Microsoft `Invoke-CalendarEventMigration`, 2026: very close, and current

- Links: [cmdlet reference](https://learn.microsoft.com/en-us/powershell/module/exchangepowershell/invoke-calendareventmigration), [Microsoft's Canada guidance](https://support.microsoft.com/en-us/servicing/os/windows/docs/2026/10/canada-2026-time-zone-changes), [admin write-up](https://admin365.blog/2026/11/03/canadas-2026-time-zone-change-outlook-exchange-online-and-power-automate-admin-guide/)
- Moves Exchange Online events from an old zone to a new one, keeping the same local time. It has a preview mode, can be rerun after a timeout, and now documents support for recurring meetings and exceptions. It handles one mailbox at a time, limited to the organiser's default calendar.
- **What this project does that it doesn't:** works outside Exchange, and decides which rules wrote each row instead of relying on the zone stored on the event.

### 4. Google Calendar's 2026 correction: very close, and done at scale on a live service

- Link: [Google Workspace admin help](https://knowledge.workspace.google.com/admin/calendar/manage-canadian-daylight-saving-time-changes)
- Google said it would shift most affected events back an hour in October 2026. "Affected" is decided by zone, event date and a per-region *created before* date. Unclear cases, such as recurring events with exceptions, get a banner with "Move one hour earlier" or "Keep current time".
- This is the same auto-fix-or-ask-a-person split the brief proposes. Google also warns admins not to run their own bulk scripts.
- **What this project does that it doesn't:** is available to other applications, explains each decision, offers undo, and handles jobs that execute rather than events that display.

### 5. Patent US 7,916,580: same core method on paper

- Link: [Maintaining date and time with time zone rule changes](https://patents.google.com/patent/US7916580)
- Claim 1 stores the UTC value with the rule used to convert it, then updates the value when that rule is overridden. The description also covers bulk upgrades of existing business tables using database joins.
- Google Patents lists it as "Expired - Fee Related". That is the site's label, not legal advice.
- **What this project does that it doesn't:** deals with rows where the rule was never recorded, and with live execution.

## Partial matches (opened and read)

| Source | What it does | What this project does that it doesn't |
|---|---|---|
| [Crunchy Data: British Columbia, Time Zones, and Postgres](https://www.crunchydata.com/blog/british-columbia-and-time-zone-changes) ([HN thread](https://news.ycombinator.com/item?id=48634787)) | Gives the one-line `UPDATE` for rows with saved local time. If tzdata already changed, it calls the mixed rows "a data project" and lists manual steps | Automates that data project. Best source for the baseline fix |
| [Jon Skeet: Storing UTC is not a silver bullet](https://codeblog.jonskeet.uk/2019/03/27/storing-utc-is-not-a-silver-bullet/) | Sample code: UTC to local under the recorded old rules, then back to UTC under new ones | Handles unrecorded rules and live moves |
| [DateTimeParser guide](https://hexdocs.pm/date_time_parser/future-utc-datetime.html) and [CodeOpinion](https://codeopinion.com/just-store-utc-not-so-fast-handling-time-zones-is-complicated/) | Advice: save local time and zone (CodeOpinion adds the tzdb version), recompute on change | A tool for data that did not follow the advice |
| [hashtracks-web PR 3198](https://github.com/johnrclem/hashtracks-web/pull/3198) | A one-off migration for 13 Alberta rows, guarded by the old value so it is safe to rerun. An earlier repair had broken them because PostgreSQL had older rules than the app | General tool. Good real example of a naive SQL fix going wrong |
| [margince issue 26](https://github.com/margince/margince/issues/26) | Describes the heuristic repair (assume zone, invert old rules, apply new) and advises limiting it to high-value rows | Builds and measures that repair |
| [Temporal issue 13197](https://github.com/temporalio/temporal/issues/13197) | Open request to define whether existing Schedules and pending timers pick up new tzdata | Shows the need in a major scheduler. Not a repair tool |
| [JD Edwards guide, ERP-One](https://www.erp-one.com/insights/canada-2026-time-zone-changes-jd-edwards) | Stored launch times do not recalculate. An operator uses "Reset Schedule" per recurring job | Finds affected rows and moves them in bulk |
| [Rundeck guidance](https://docs.rundeck.com/docs/administration/maintenance/canada-timezone-2026.html) | Swap zones temporarily and check queued one-time runs by hand | Automates the check |
| [tz-2026](https://github.com/raisingchris2026/tz-2026) | Scans runtimes and lockfiles for old timezone data | Checks stored rows, not installed versions |
| [Azure SQL guidance](https://devblogs.microsoft.com/azure-sql/canadas-2026-time-zone-updates-guidance-for-microsoft-sql/) | Scripts find affected instances and database objects that use date functions | Classifies and repairs the rows |
| [DEV: Canada is about to break your scheduler](https://dev.to/vatsalpatel/canada-is-about-to-break-your-scheduler-2817) | Developer write-up. Its table matches the brief's, but was written before 2026e | Not a tool |
| [It's About Time, MSR 2025](https://rohan.padhye.org/files/datetimebugs-msr25.pdf) | Study of date and time bugs in open-source Python code | No repair of stored data |

## Not verified

Seen in search results but not opened. Do not cite as fact.

- [Broadcom dSeries article](https://knowledge.broadcom.com/external/article/443540/permanent-time-zone-dst-changes-in-brit.html): the page did not load. The search summary says stored next-run times need a `scheduleallevents` command to recalculate. If so, it is another vendor recompute step for a live scheduler, so **check it by hand**.
- Microsoft KB 933146 and Message Center posts MC1521581 and MC1526468.
- Oracle Support note 3038054.1. Its content appears to match the public guide above.
- IBM/Lotus Domino: I found forum threads but no vendor repair tool. One 2005 [thread](https://developer.ds.hcl-software.com/t/dst-and-appointments-how-to-fix-advice-needed/61820) that I did open says support would not back scripted changes to repeating appointments.

## Facts checked

Sources: the [IANA tz NEWS file](https://data.iana.org/time-zones/tzdb/NEWS), plus offsets computed for 2027-01-15 from the PyPI `tzdata` packages for 2025c and 2026a to 2026f.

| Region | Zone | Old winter offset | New | Earliest release | Release date | Result |
|---|---|---|---|---|---|---|
| British Columbia | America/Vancouver | UTC-8 | UTC-7 | 2026b | 2026-04-22 | Correct |
| Alberta | America/Edmonton | UTC-7 | UTC-6 | 2026c | 2026-07-08 | Correct |
| Northwest Territories | America/Inuvik | UTC-7 | UTC-6 | 2026d | 2026-09-11 | Correct, but covers just Inuvik |
| Manitoba | America/Winnipeg | UTC-6 | UTC-5 | 2026e | 2026-09-29 | Correct |

The worked example is also correct: 9:00 am in Vancouver on 2027-01-15 is 17:00 UTC under 2026a and 16:00 UTC under 2026b.

### Corrections and additions

1. **Wrong or too broad:** the claim that no tool repairs stored data on a live system. See matches 1 to 4.
2. **Incomplete:** the Northwest Territories row. `America/Yellowknife` links to `America/Edmonton`, so most of the territory changed in **2026c**. `America/Inuvik` alone waited for 2026d.
3. **Missing release:** the latest I found is **2026f** (2026-10-27). Cuba stays on UTC-4 until 2027-11-07. Data from 2026e is still wrong for `America/Havana`.
4. **Non-Canadian test cases:** Morocco moved to permanent UTC+0 on 2026-09-20 (in 2026c). Cuba is a useful second case because its change is temporary.
5. **Legal dates differ from the data:** the changes took legal effect on 2026-03-09 (BC), 2026-06-18 (Alberta), 2026-08-21 (NWT) and 2026-10-31 (Manitoba). tzdata models all four at 2026-11-01 02:00 as a temporary workaround. Compare UTC offsets, not abbreviations or DST flags, which may change again.
6. **Northwestern Ontario** areas that use `America/Winnipeg` follow Manitoba, so a customer's province alone does not identify the zone. This matters for case (c), bare UTC with a province.

## What this means for the design

- Cite Oracle, Microsoft and Google in the README. An interviewer may know them.
- Compare against a created-before cutoff as well as the one-line SQL fix. Microsoft and Google both used a cutoff, so it is the fairer baseline.
- Lead with ambiguous history and safe execution. Those are the parts I couldn't find elsewhere.

### If a bigger change is wanted

1. **Audit tool:** a read-only PostgreSQL scanner that reports which future rows are wrong, which are unclear and why, with repair as an add-on.
2. **Safe live correction of scheduled jobs:** a general engine for moving due times while workers run, with timezone changes as one of several causes.

## Search terms

Web search, standard and extended modes:

- Exchange Calendar Update Tool, msextmz, tzmove, KB 933146, Russia 2014 rebasing
- Oracle DBMS_DST, TIMEZONE_VERSION_UPGRADE_ONLINE
- IBM Lotus Domino DST 2007 calendar repair
- British Columbia, Alberta and Manitoba 2026 with tzdata, stored UTC, appointments, repair script
- GitHub tool to repair stored future UTC timestamps; tzdb version column and backfill; database scanner for affected rows
- Temporal, Quartz, Airflow, Sidekiq, pg_cron with stale next run time after a tzdata update
- Salesforce, ServiceNow, Calendly, Google Calendar with existing events shifted
- Invoke-CalendarEventMigration, MC1521581
- Hacker News on BC and Alberta, and on storing UTC for future events
- scheduled payments, live migration, exactly once, next_run_at
- patents on rebasing after timezone rule changes
- academic studies of date, time and timezone database bugs

GitHub repository search (names and descriptions): tzdata future timestamps, timezone rebase, stored utc timezone rules, tzdb version database migration, tzdata backfill, tzmove, timezone drift repair, tzdata reschedule. None returned a relevant repository.

## Limits

- This was a short search, mostly in English. Private vendor tools, internal scripts and paid support notes would not show up.
- GitHub code search was not used, and GitHub rate limits stopped one repository query ("dst rebase calendar").
- Google Scholar was not searched directly. Academic coverage came from general web search, so it is thin.
- Vendor behaviour comes from documentation. None of these tools was run.
- "I couldn't find another" describes this search. It does not prove that nothing else exists.
