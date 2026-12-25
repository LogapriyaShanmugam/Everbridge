-- Reporting indexes (run after schema.sql and seed.sql). Plans and measurements: db/EXPLAIN.md.

-- 1. Failure pagination (required by the brief).
-- The failures query filters on alert_id and status with equality and sorts by
-- id, so this column order lets MySQL walk the index in order and stop after
-- LIMIT + OFFSET entries, with no filesort. InnoDB would append the primary key
-- to (alert_id, status) anyway; naming id makes the intent explicit.
-- The same index serves "load pending work" (alert_id, status = 'PENDING').

CREATE INDEX idx_deliveries_alert_status_id ON deliveries (alert_id, status, id);

-- 2. Channel summary (an addition, not asked for by the brief).
-- The summary reads only alert_id, channel and status, so this index covers it:
-- no row lookups, and entries arrive grouped by channel, so GROUP BY and
-- ORDER BY channel need no temporary table and no filesort.
-- Cost: every recorded outcome changes status, which now maintains two index entries.

CREATE INDEX idx_deliveries_alert_channel_status ON deliveries (alert_id, channel, status);
