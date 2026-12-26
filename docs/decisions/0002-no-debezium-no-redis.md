# 2. Debezium and Redis are left out

The project plan named both. Neither has a job here.

**Debezium** would read the outbox from PostgreSQL's log instead of polling it. That needs a Kafka Connect
process, logical replication, and care that a stopped connector doesn't fill the disk with kept log. In
return we would save one small indexed query five times a second. Worth it when several services write
events or polling hurts. Neither is true.

**Redis** could hold locks or remembered event IDs. Both must change together with the payment, and Redis is
outside the PostgreSQL transaction. A lock there can expire while its holder is still working.
PostgreSQL's locks end exactly when the transaction does. There is no slow read to cache.

**When to look again.** Debezium: if `rebase_outbox_pending` keeps growing. Redis: if a read shows up as slow
in a measurement.
