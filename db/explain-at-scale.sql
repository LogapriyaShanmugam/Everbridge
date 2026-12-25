-- Optional: reproduces the EXPLAIN comparison in db/EXPLAIN.md on 200,000 synthetic deliveries.
-- Run as a user that may create databases; it uses and then drops its own scratch database.
--   mysql -uroot < db/explain-at-scale.sql          (from the project root; add -p if root has a password)
--   mysql -uroot -p < db\explain-at-scale.sql       (Windows Command Prompt)

DROP DATABASE IF EXISTS public_warning_scale;
CREATE DATABASE public_warning_scale;
USE public_warning_scale;
SOURCE db/schema.sql;

SET SESSION cte_max_recursion_depth = 200000;

INSERT INTO alerts (id, title, message)
WITH RECURSIVE n (i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 100)
SELECT i, CONCAT('Alert ', i), 'Synthetic message' FROM n;

INSERT INTO recipients (id, display_name, phone, email)
WITH RECURSIVE n (i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 1000)
SELECT i, CONCAT('Recipient ', i), CONCAT('+1-555-01', LPAD(i, 4, '0')), CONCAT('r', i, '@example.org') FROM n;

-- 100 alerts x 1000 recipients x 2 channels; about 10% FAILED, 60% SENT, 30% PENDING.
INSERT INTO deliveries (id, alert_id, recipient_id, channel, status, error_code, attempt_count)
WITH RECURSIVE n (i) AS (SELECT 0 UNION ALL SELECT i + 1 FROM n WHERE i < 199999)
SELECT i + 1,
       (i DIV 2000) + 1,
       ((i DIV 2) MOD 1000) + 1,
       IF(i MOD 2 = 0, 'SMS', 'EMAIL'),
       CASE WHEN i MOD 10 = 5 THEN 'FAILED' WHEN i MOD 10 < 6 THEN 'SENT' ELSE 'PENDING' END,
       IF(i MOD 10 = 5, 'REJECTED', NULL),
       IF(i MOD 10 < 6, 1, 0)
  FROM n;
ANALYZE TABLE deliveries, recipients;

SELECT 'WITHOUT reporting index' AS plan;
EXPLAIN SELECT d.id, r.display_name, d.channel, d.error_code
  FROM deliveries d JOIN recipients r ON r.id = d.recipient_id
 WHERE d.alert_id = 50 AND d.status = 'FAILED' ORDER BY d.id LIMIT 20 OFFSET 40;
EXPLAIN ANALYZE SELECT d.id, r.display_name, d.channel, d.error_code
  FROM deliveries d JOIN recipients r ON r.id = d.recipient_id
 WHERE d.alert_id = 50 AND d.status = 'FAILED' ORDER BY d.id LIMIT 20 OFFSET 40;

SELECT 'SUMMARY without the covering index' AS plan;
EXPLAIN SELECT channel, COUNT(*) AS total, SUM(status = 'PENDING') AS pending, SUM(status = 'SENT') AS sent, SUM(status = 'FAILED') AS failed
  FROM deliveries WHERE alert_id = 50 GROUP BY channel ORDER BY channel;
EXPLAIN ANALYZE SELECT channel, COUNT(*) AS total, SUM(status = 'PENDING') AS pending, SUM(status = 'SENT') AS sent, SUM(status = 'FAILED') AS failed
  FROM deliveries WHERE alert_id = 50 GROUP BY channel ORDER BY channel;

SOURCE db/reporting-index.sql;
ANALYZE TABLE deliveries;

SELECT 'WITH reporting index' AS plan;
EXPLAIN SELECT d.id, r.display_name, d.channel, d.error_code
  FROM deliveries d JOIN recipients r ON r.id = d.recipient_id
 WHERE d.alert_id = 50 AND d.status = 'FAILED' ORDER BY d.id LIMIT 20 OFFSET 40;
EXPLAIN ANALYZE SELECT d.id, r.display_name, d.channel, d.error_code
  FROM deliveries d JOIN recipients r ON r.id = d.recipient_id
 WHERE d.alert_id = 50 AND d.status = 'FAILED' ORDER BY d.id LIMIT 20 OFFSET 40;

SELECT 'SUMMARY with the covering index' AS plan;
EXPLAIN SELECT channel, COUNT(*) AS total, SUM(status = 'PENDING') AS pending, SUM(status = 'SENT') AS sent, SUM(status = 'FAILED') AS failed
  FROM deliveries WHERE alert_id = 50 GROUP BY channel ORDER BY channel;
EXPLAIN ANALYZE SELECT channel, COUNT(*) AS total, SUM(status = 'PENDING') AS pending, SUM(status = 'SENT') AS sent, SUM(status = 'FAILED') AS failed
  FROM deliveries WHERE alert_id = 50 GROUP BY channel ORDER BY channel;

SELECT 'LOAD PENDING WORK' AS plan;
EXPLAIN SELECT d.id, d.channel, CASE d.channel WHEN 'SMS' THEN r.phone WHEN 'EMAIL' THEN r.email END AS destination, a.message
  FROM deliveries d JOIN alerts a ON a.id = d.alert_id JOIN recipients r ON r.id = d.recipient_id
 WHERE d.alert_id = 50 AND d.status = 'PENDING' ORDER BY d.id;
EXPLAIN ANALYZE SELECT d.id, d.channel, CASE d.channel WHEN 'SMS' THEN r.phone WHEN 'EMAIL' THEN r.email END AS destination, a.message
  FROM deliveries d JOIN alerts a ON a.id = d.alert_id JOIN recipients r ON r.id = d.recipient_id
 WHERE d.alert_id = 50 AND d.status = 'PENDING' ORDER BY d.id;

DROP DATABASE public_warning_scale;
