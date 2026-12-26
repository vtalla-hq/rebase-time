CREATE TABLE migration (
    id              uuid        PRIMARY KEY,
    name            text        NOT NULL,
    from_tzdb       text        NOT NULL,
    to_tzdb         text        NOT NULL,
    status          text        NOT NULL DEFAULT 'SCANNING'
                                CHECK (status IN ('SCANNING', 'READY', 'RUNNING', 'PAUSED', 'COMPLETED',
                                                  'CANCELLED', 'REVERTING', 'REVERTED')),
    rollout_percent smallint    NOT NULL DEFAULT 0 CHECK (rollout_percent BETWEEN 0 AND 100),
    batch_size      integer     NOT NULL DEFAULT 100 CHECK (batch_size BETWEEN 1 AND 10000),
    pause_reason    text,
    created_by      text        NOT NULL,
    created_at      timestamptz NOT NULL,
    approved_by     text,
    approved_at     timestamptz,
    finished_at     timestamptz,
    CHECK (from_tzdb <> to_tzdb),
    CHECK (status IN ('SCANNING', 'READY', 'CANCELLED') OR approved_by IS NOT NULL)
);
-- Two live migrations could each move the same payment.
CREATE UNIQUE INDEX migration_one_active ON migration ((true))
    WHERE status IN ('SCANNING', 'READY', 'RUNNING', 'PAUSED', 'REVERTING');

CREATE TABLE migration_row (
    migration_id         uuid        NOT NULL REFERENCES migration (id),
    payment_id           uuid        NOT NULL REFERENCES payment (id),
    classification       text        NOT NULL CHECK (classification IN ('UNAFFECTED', 'REPAIRABLE', 'NEEDS_HUMAN')),
    state                text        NOT NULL
                                     CHECK (state IN ('UNAFFECTED', 'NEEDS_REVIEW', 'PLANNED', 'CLAIMED', 'MOVED',
                                                      'VERIFIED', 'REVERTED', 'OVERTAKEN', 'REJECTED')),
    reason_code          text        NOT NULL,
    reason               text        NOT NULL,
    candidates           jsonb       NOT NULL DEFAULT '[]',  -- every meaning considered
    evidence             jsonb       NOT NULL DEFAULT '[]',  -- facts behind the choice
    bucket               smallint    NOT NULL CHECK (bucket BETWEEN 0 AND 99),
    zone_id              text,                 -- zone used to interpret the row
    intended_local       timestamp,            -- what we think the customer meant

    -- Snapshot of the payment at scan time; undo restores it.
    old_due_at           timestamptz NOT NULL,
    old_status           text        NOT NULL,
    old_occurrence_no    integer     NOT NULL,
    old_tzdb_version     text,
    expected_row_version bigint      NOT NULL,

    proposed_due_at      timestamptz,
    late_action          text        CHECK (late_action IN ('RUN_NOW', 'SKIP_NOTIFY', 'ASK')),

    claimed_by           text,
    claim_expires_at     timestamptz,
    moved_row_version    bigint,
    moved_at             timestamptz,
    verified_at          timestamptz,
    reverted_at          timestamptz,
    decided_by           text,
    decided_at           timestamptz,
    last_error           text,
    PRIMARY KEY (migration_id, payment_id),
    CHECK ((classification = 'UNAFFECTED') = (state = 'UNAFFECTED')),
    CHECK (state NOT IN ('PLANNED', 'CLAIMED', 'MOVED', 'VERIFIED', 'REVERTED') OR proposed_due_at IS NOT NULL),
    CHECK ((state = 'CLAIMED') = (claimed_by IS NOT NULL AND claim_expires_at IS NOT NULL)),
    CHECK (state NOT IN ('MOVED', 'VERIFIED', 'REVERTED') OR (moved_row_version IS NOT NULL AND moved_at IS NOT NULL))
);
CREATE INDEX migration_row_state ON migration_row (migration_id, state, bucket, payment_id);
CREATE INDEX migration_row_payment ON migration_row (payment_id);

CREATE FUNCTION check_migration_row_state() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.state NOT IN ('UNAFFECTED', 'NEEDS_REVIEW', 'PLANNED') THEN
            RAISE EXCEPTION 'migration_row cannot start in state %', NEW.state USING ERRCODE = 'check_violation';
        END IF;
    ELSIF NEW.state <> OLD.state AND (OLD.state || '>' || NEW.state) NOT IN (
            'NEEDS_REVIEW>PLANNED', 'NEEDS_REVIEW>REJECTED', 'NEEDS_REVIEW>OVERTAKEN',
            'PLANNED>CLAIMED', 'PLANNED>OVERTAKEN',
            'CLAIMED>PLANNED', 'CLAIMED>MOVED', 'CLAIMED>OVERTAKEN',
            'MOVED>VERIFIED', 'MOVED>REVERTED', 'VERIFIED>REVERTED') THEN
        RAISE EXCEPTION 'illegal migration_row transition % to %', OLD.state, NEW.state
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER migration_row_state_machine BEFORE INSERT OR UPDATE ON migration_row
    FOR EACH ROW EXECUTE FUNCTION check_migration_row_state();

CREATE FUNCTION check_migration_status() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status <> OLD.status AND (OLD.status || '>' || NEW.status) NOT IN (
            'SCANNING>READY', 'SCANNING>CANCELLED',
            'READY>RUNNING', 'READY>CANCELLED',
            'RUNNING>PAUSED', 'RUNNING>COMPLETED',
            'PAUSED>RUNNING', 'PAUSED>COMPLETED', 'PAUSED>REVERTING',
            'COMPLETED>REVERTING', 'REVERTING>REVERTED') THEN
        RAISE EXCEPTION 'illegal migration transition % to %', OLD.status, NEW.status
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER migration_state_machine BEFORE UPDATE ON migration
    FOR EACH ROW EXECUTE FUNCTION check_migration_status();

-- No foreign keys: history must not depend on other rows.
CREATE TABLE audit_log (
    id           bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at           timestamptz NOT NULL,
    actor        text        NOT NULL,         -- JWT subject, or system:<component>
    action       text        NOT NULL,
    migration_id uuid,
    payment_id   uuid,
    old_value    jsonb,
    new_value    jsonb,
    reason       text        NOT NULL,
    approved_by  text
);
CREATE INDEX audit_log_payment ON audit_log (payment_id, id);
CREATE INDEX audit_log_migration ON audit_log (migration_id, id);

CREATE FUNCTION audit_log_is_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_log is append-only: % refused', TG_OP USING ERRCODE = 'insufficient_privilege';
END $$;
-- Statement level, so the attempt fails even when no row matches, and TRUNCATE is covered too.
CREATE TRIGGER audit_log_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION audit_log_is_append_only();
