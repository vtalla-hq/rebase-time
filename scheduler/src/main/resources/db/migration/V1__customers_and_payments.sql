-- All customers, payments and money in this database are synthetic.

CREATE TABLE region_zone (
    region   text     NOT NULL,               -- same codes as customer.region
    position smallint NOT NULL,               -- 1 = most people live in this zone
    zone_id  text     NOT NULL,               -- IANA zone ID
    PRIMARY KEY (region, position),
    UNIQUE (region, zone_id)
);

CREATE TABLE customer (
    id           uuid        PRIMARY KEY,
    display_name text        NOT NULL,
    region       text        NOT NULL,        -- province code (BC); not a foreign key, legacy data can be unmapped
    created_at   timestamptz NOT NULL
);

-- What to do when the corrected time has already passed.
CREATE TABLE late_policy (
    payment_type text PRIMARY KEY,
    policy       text NOT NULL CHECK (policy IN ('RUN_NOW', 'SKIP_NOTIFY', 'ASK'))
);
INSERT INTO late_policy (payment_type, policy) VALUES
    ('BILL', 'RUN_NOW'), ('RENT', 'RUN_NOW'), ('TRANSFER', 'SKIP_NOTIFY'), ('PAYROLL', 'ASK');

-- Which timezone rules each application version was seen running with. Two rows for one version mean
-- "either"; no row means unknown.
CREATE TABLE app_release (
    app_version   text        NOT NULL,
    tzdb_version  text        NOT NULL,
    first_seen_at timestamptz NOT NULL,
    PRIMARY KEY (app_version, tzdb_version)
);

CREATE TABLE payment (
    id                 uuid        PRIMARY KEY,
    customer_id        uuid        NOT NULL REFERENCES customer (id),
    payment_type       text        NOT NULL REFERENCES late_policy (payment_type),
    payee              text        NOT NULL,
    amount_cents       bigint      NOT NULL CHECK (amount_cents > 0),
    currency           text        NOT NULL DEFAULT 'CAD' CHECK (currency ~ '^[A-Z]{3}$'),

    storage_case       text        NOT NULL,
    due_at             timestamptz NOT NULL,  -- the instant the worker acts on, in every case
    local_date_time    timestamp,
    zone_id            text,
    recur_frequency    text        CHECK (recur_frequency IN ('DAILY', 'WEEKLY', 'MONTHLY')),
    recur_interval     integer     CHECK (recur_interval > 0),
    recur_start_date   date,
    recur_end_date     date,
    recur_local_time   time,

    occurrence_no      integer     NOT NULL DEFAULT 0 CHECK (occurrence_no >= 0),
    status             text        NOT NULL DEFAULT 'SCHEDULED'
                                   CHECK (status IN ('SCHEDULED', 'HELD', 'COMPLETED', 'SKIPPED', 'CANCELLED')),
    held_reason        text,

    -- Evidence about how due_at was computed.
    written_at         timestamptz NOT NULL,
    writer_app_version text        NOT NULL,
    tzdb_version       text,                  -- NULL on legacy rows: nobody recorded it

    idempotency_key    text        UNIQUE,
    request_hash       text,
    row_version        bigint      NOT NULL DEFAULT 1,

    CONSTRAINT payment_storage_case CHECK (
        CASE storage_case
            WHEN 'LOCAL_ZONE' THEN local_date_time IS NOT NULL AND zone_id IS NOT NULL
                AND num_nonnulls(recur_frequency, recur_interval, recur_start_date, recur_end_date, recur_local_time) = 0
            WHEN 'UTC_ZONE' THEN local_date_time IS NULL AND zone_id IS NOT NULL
                AND num_nonnulls(recur_frequency, recur_interval, recur_start_date, recur_end_date, recur_local_time) = 0
            WHEN 'UTC_ONLY' THEN local_date_time IS NULL AND zone_id IS NULL
                AND num_nonnulls(recur_frequency, recur_interval, recur_start_date, recur_end_date, recur_local_time) = 0
            WHEN 'RECURRING' THEN local_date_time IS NULL AND zone_id IS NOT NULL
                AND num_nulls(recur_frequency, recur_interval, recur_start_date, recur_local_time) = 0
            ELSE false
        END),
    CONSTRAINT payment_one_time_has_one_occurrence CHECK (storage_case = 'RECURRING' OR occurrence_no = 0),
    CONSTRAINT payment_held_reason CHECK ((status = 'HELD') = (held_reason IS NOT NULL))
);
CREATE INDEX payment_due ON payment (due_at, id) WHERE status = 'SCHEDULED';
CREATE INDEX payment_customer ON payment (customer_id);

-- The database bumps the version so that no writer, including ad hoc SQL, can forget to.
CREATE FUNCTION bump_row_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.row_version := OLD.row_version + 1;
    RETURN NEW;
END $$;
CREATE TRIGGER payment_bump_row_version BEFORE UPDATE ON payment
    FOR EACH ROW EXECUTE FUNCTION bump_row_version();
