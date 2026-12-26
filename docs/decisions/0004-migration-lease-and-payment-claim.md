# 4. Two separate claims: a lease for migrators, a lock for payments

**Problem.** A row can be wanted by two migrator processes, and by a migrator and the worker.

**Choice.** Between migrators: a stored lease (`CLAIMED`, with an expiry) that survives a crash and is taken over.
Between migrator and worker: `PaymentClaim`, a lock that lives inside the transaction doing the move.

**Rejected: let the stored lease block the worker too.** A migrator that died would leave the payment unpaid until
the lease ran out. A repair tool must not cause the missed payment it came to prevent.

**Rejected: stop the worker for the whole migration.** Simple, but then nothing is live about it.

**For now** the shipped claim is one lock for the table, held for one batch. It is correct and slow. The row-level
version is the project owner's task: `docs/OWNER_TASK.md`.
