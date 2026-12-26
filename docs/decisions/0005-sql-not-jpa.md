# 5. Plain SQL through JdbcClient, not JPA

**Problem.** Correctness here depends on which row is locked, in which statement, and what that statement sees.

**Choice.** Spring's `JdbcClient` with the SQL written out. The database enforces the rest: check constraints,
state machine triggers, a version that bumps itself, an audit log that refuses changes.

**Rejected: JPA and Hibernate.** It decides when to flush and what to re-read from its cache. A payment cached before
the lock was granted is exactly the bug we are avoiding.

**Cost.** Mapping by hand, and triggers that Java code can't see. Each trigger has a test in `SchemaRulesTest`.
