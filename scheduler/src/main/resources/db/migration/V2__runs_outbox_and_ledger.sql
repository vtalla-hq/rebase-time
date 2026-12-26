-- The run key deliberately leaves out due_at: moving a payment must not give it a second key.
CREATE TABLE payment_run (
    run_key       text        PRIMARY KEY,
    payment_id    uuid        NOT NULL REFERENCES payment (id),
    occurrence_no integer     NOT NULL,
    due_at        timestamptz NOT NULL,       -- payment.due_at at the moment it ran
    ran_at        timestamptz NOT NULL,
    amount_cents  bigint      NOT NULL,
    CONSTRAINT payment_run_key CHECK (run_key = payment_id::text || ':' || occurrence_no::text)
);
CREATE INDEX payment_run_payment ON payment_run (payment_id, occurrence_no);

CREATE TABLE outbox_event (
    id           bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id     uuid        NOT NULL UNIQUE,
    topic        text        NOT NULL,
    message_key  text        NOT NULL,
    event_type   text        NOT NULL,
    payload      jsonb       NOT NULL,
    traceparent  text,
    created_at   timestamptz NOT NULL,
    published_at timestamptz
);
CREATE INDEX outbox_unpublished ON outbox_event (id) WHERE published_at IS NULL;

CREATE TABLE consumed_event (
    consumer    text        NOT NULL,
    event_id    uuid        NOT NULL,
    consumed_at timestamptz NOT NULL,
    PRIMARY KEY (consumer, event_id)
);

-- Where the fake money moves.
CREATE TABLE ledger_entry (
    run_key      text        PRIMARY KEY,
    payment_id   uuid        NOT NULL,
    amount_cents bigint      NOT NULL,
    currency     text        NOT NULL,
    posted_at    timestamptz NOT NULL
);
