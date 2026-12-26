# 1. Run key, transactional outbox, and a consumer that remembers

**Problem.** A payment must take effect once, though the worker, the publisher or the consumer can die
at any moment.

**Choice.** The run, the payment's next state and the event are one PostgreSQL transaction. A publisher
copies events to Kafka at least once. The consumer stores each event ID with its effect.
The run key is payment ID plus occurrence number. It leaves out the time, because a migration changes the
time and must not create a second key.

**Rejected: send to Kafka from the worker.** A crash between the commit and the send loses the event, or
the other way round announces a payment that never happened.

**Rejected: Kafka transactions.** They cover Kafka to Kafka. The payment lives in PostgreSQL.

**Cost.** Events lag by up to one poll (200 ms by default). Published rows stay in `outbox_event`; nothing
deletes them yet.
