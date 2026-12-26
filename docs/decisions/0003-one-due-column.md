# 3. One `due_at` column for every kind of row

**Problem.** Rows store time in four ways, but the worker and the repair need one thing to act on.

**Choice.** Every row has `due_at`, the instant the worker uses. The columns that say what the customer meant
sit beside it, and a check constraint says which must be filled for each kind. A repair changes `due_at`
and leaves the evidence.

**Rejected: a table per kind.** The worker would need a union over four tables with locks, and a run key
could not point at one table.

**Rejected: store only the local time and convert when needed.** That avoids this bug for new systems. But
then "what is due now" can't use an index, and it isn't what the systems we repair look like.

**Cost.** For rows with a local time, `due_at` is a copy that can go stale. That is the bug this project fixes, so
the row also records which timezone rules made the copy.
