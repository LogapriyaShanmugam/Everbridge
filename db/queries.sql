-- The parameterised SQL used by warning.dao.JdbcDeliveryDao, in one place for review.
-- The Java constants are the source of truth; keep this file in step with them.

-- 0. Alert existence (tells an unknown alert from an empty one)
SELECT 1 FROM alerts WHERE id = ?;

-- 1. Load pending work: one query, destination chosen per channel
SELECT d.id,
       d.channel,
       CASE d.channel WHEN 'SMS' THEN r.phone WHEN 'EMAIL' THEN r.email END AS destination,
       a.message
  FROM deliveries d
  JOIN alerts a     ON a.id = d.alert_id
  JOIN recipients r ON r.id = d.recipient_id
 WHERE d.alert_id = ?
   AND d.status = 'PENDING'
 ORDER BY d.id;

-- 2. Record an outcome: one write, only if the row is still PENDING
UPDATE deliveries
   SET status = ?,
       error_code = ?,
       attempt_count = attempt_count + 1
 WHERE id = ?
   AND status = 'PENDING';

-- 3. Summarise by channel: conditional aggregation gives zero counts
SELECT channel,
       COUNT(*)                 AS total,
       SUM(status = 'PENDING')  AS pending,
       SUM(status = 'SENT')     AS sent,
       SUM(status = 'FAILED')   AS failed
  FROM deliveries
 WHERE alert_id = ?
 GROUP BY channel
 ORDER BY channel;

-- 4. Page through failures
SELECT d.id, r.display_name, d.channel, d.error_code
  FROM deliveries d
  JOIN recipients r ON r.id = d.recipient_id
 WHERE d.alert_id = ?
   AND d.status = 'FAILED'
 ORDER BY d.id
 LIMIT ? OFFSET ?;
