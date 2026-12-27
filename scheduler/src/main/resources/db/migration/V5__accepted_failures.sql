-- A moved payment that failed verification keeps its migration from completing until it passes, is
-- undone, or an operator takes responsibility for it here. MOVED in a completed migration means this.
ALTER TABLE migration_row
    ADD COLUMN failure_accepted_by text,
    ADD CONSTRAINT migration_row_accepted_failure CHECK (
        failure_accepted_by IS NULL OR (last_error IS NOT NULL AND state IN ('MOVED', 'REVERTED')));
