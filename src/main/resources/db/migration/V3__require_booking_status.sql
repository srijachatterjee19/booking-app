
-- Ensure every booking has a status.
-- Safe for databases where the constraint was applied manually already.
ALTER TABLE booking
    ALTER COLUMN status
SET
NOT NULL;
