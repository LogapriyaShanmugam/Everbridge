# EXPLAIN for failure pagination, the channel summary and loading pending work

## Failure pagination

The query (statement 4 in `queries.sql`):

```sql
SELECT d.id, r.display_name, d.channel, d.error_code
  FROM deliveries d
  JOIN recipients r ON r.id = d.recipient_id
 WHERE d.alert_id = ? AND d.status = 'FAILED'
 ORDER BY d.id
 LIMIT ? OFFSET ?;
```

The index (`reporting-index.sql`):

```sql
CREATE INDEX idx_deliveries_alert_status_id ON deliveries (alert_id, status, id);
```

All output below is from MySQL 8.4.13.

## On the seed data (alert 101, `LIMIT 2 OFFSET 0`)

```
+-------+--------+--------------------------------+---------+-------------------------------+------+----------+-------+
| table | type   | key                            | key_len | ref                           | rows | filtered | Extra |
+-------+--------+--------------------------------+---------+-------------------------------+------+----------+-------+
| d     | ref    | idx_deliveries_alert_status_id | 74      | const,const                   |    1 |   100.00 | NULL  |
| r     | eq_ref | PRIMARY                        | 8       | public_warning.d.recipient_id |    1 |   100.00 | NULL  |
+-------+--------+--------------------------------+---------+-------------------------------+------+----------+-------+

-> Limit: 2 row(s)
    -> Nested loop inner join
        -> Index lookup on d using idx_deliveries_alert_status_id (alert_id=101, status='FAILED')
        -> Single-row index lookup on r using PRIMARY (id=d.recipient_id)
```

How to read it:

- **`d` / `type = ref`, `ref = const,const`**: MySQL seeks straight to the `(alert_id, status)` prefix using
  both equality predicates. `key_len = 74` confirms two columns are used for the seek: 8 bytes for the
  `BIGINT` plus 66 for the `VARCHAR(16)` status (16 × 4 bytes of utf8mb4 + 2 length bytes).
- **`filtered = 100`, no `Using where`**: every index entry read is a matching row; nothing is read and
  then thrown away.
- **No `Using filesort`**: within one `(alert_id, status)` prefix the entries are already in `id`
  order, so `ORDER BY d.id` costs nothing and the scan stops once `LIMIT + OFFSET` entries are read.
- **`r` / `eq_ref` on `PRIMARY`**: one primary-key lookup per failed delivery returned, to fetch the name.

Seventeen rows cannot show a cost difference, so the same comparison was run at volume.

## At volume (200,000 deliveries, alert 50, `LIMIT 20 OFFSET 40`)

Reproduce with `mysql -uroot < db/explain-at-scale.sql`, run from the project root (it creates and
drops its own scratch database). Add `-p` if the root account has a password. On Windows, in
Command Prompt: `mysql -uroot -p < db\explain-at-scale.sql`.
Each alert has 2,000 deliveries, 200 of them FAILED.

Without the reporting index:

```
| d | ref | uq_deliveries_alert_recipient_channel | key_len 8 | const | rows 2000 | filtered 10.00 | Using where; Using filesort |

-> Limit/Offset: 20/40 row(s)  (cost=770) (actual time=0.935..0.943 rows=20)
    -> Nested loop inner join  (actual rows=60)
        -> Sort: d.id  (actual rows=60)
            -> Filter: (d.status = 'FAILED')  (actual rows=200)
                -> Index lookup on d using uq_deliveries_alert_recipient_channel (alert_id=50)  (actual rows=2000)
        -> Single-row index lookup on r using PRIMARY (id=d.recipient_id)  (loops=60)
```

With the reporting index:

```
| d | ref | idx_deliveries_alert_status_id | key_len 74 | const,const | rows 200 | filtered 100.00 | (none) |

-> Limit/Offset: 20/40 row(s)  (cost=140) (actual time=0.0543..0.0737 rows=20)
    -> Nested loop inner join  (actual rows=60)
        -> Index lookup on d using idx_deliveries_alert_status_id (alert_id=50, status='FAILED')  (actual rows=60)
        -> Single-row index lookup on r using PRIMARY (id=d.recipient_id)  (loops=60)
```

What changed:

| | Without index | With index |
|---|---|---|
| Rows read from `deliveries` | 2,000 (every delivery of the alert) | 60 (`LIMIT + OFFSET`) |
| Status filter | applied after reading each row | part of the index seek |
| Sort | filesort of the 200 failed rows | none, index order is used |
| Optimizer cost | 770 | 140 |
| Measured time | about 0.94 ms | about 0.07 ms |

Without the index MySQL can only narrow by `alert_id` (through the unique key), must read all 2,000
rows of the alert to test `status`, and then sorts the survivors before it can apply the limit. With
the index the work is proportional to the page position, not to the size of the alert.

## Channel summary (alert 50, 2,000 deliveries)

Statement 3 in `queries.sql`. This index is an addition; the brief only asks for the pagination index.

```sql
CREATE INDEX idx_deliveries_alert_channel_status ON deliveries (alert_id, channel, status);
```

Without it:

```
| deliveries | ref | uq_deliveries_alert_recipient_channel | key_len 8 | const | rows 2000 | Using temporary; Using filesort |

-> Sort: deliveries.channel  (actual time=1.85..1.85 rows=2)
    -> Table scan on <temporary>
        -> Aggregate using temporary table
            -> Index lookup on deliveries using uq_deliveries_alert_recipient_channel (alert_id=50)  (cost=700) (actual rows=2000)
```

With it:

```
| deliveries | ref | idx_deliveries_alert_channel_status | key_len 8 | const | rows 2000 | Using index |

-> Group aggregate: count(0), sum(status = 'PENDING'), sum(status = 'SENT'), sum(status = 'FAILED')  (cost=437) (actual time=0.213..0.401 rows=2)
    -> Covering index lookup on deliveries using idx_deliveries_alert_channel_status (alert_id=50)  (cost=237) (actual rows=2000)
```

- **`Using index`**: the query needs only `alert_id`, `channel` and `status`, all in the index, so
  the 2,000 clustered-row lookups disappear.
- **No `Using temporary; Using filesort`**: inside one `alert_id` the entries are ordered by
  `channel`, so MySQL aggregates each group as it streams past and the result is already sorted.
- It still reads every delivery of the alert (2,000 index entries); a summary has to. Measured time
  drops from about 1.85 ms to about 0.40 ms.
- **Cost**: recording an outcome changes `status`, which is part of both secondary indexes, so each
  write maintains two index entries, not one. Worth it if reports are read often; drop this index
  if dispatch throughput matters more than summary latency.

## Load pending work (alert 50, 800 pending)

Statement 1 in `queries.sql`, with both indexes in place:

```
| a | const  | PRIMARY                        | key_len 8  | const       | rows 1   |
| d | ref    | idx_deliveries_alert_status_id | key_len 74 | const,const | rows 800 | filtered 100.00 | (none) |
| r | eq_ref | PRIMARY                        | key_len 8  | d.recipient_id | rows 1 |

-> Nested loop inner join  (cost=560) (actual time=0.045..0.57 rows=800)
    -> Index lookup on d using idx_deliveries_alert_status_id (alert_id=50, status='PENDING')  (actual rows=800)
    -> Single-row index lookup on r using PRIMARY (id=d.recipient_id)  (loops=800)
```

The alert row is read once as a constant, the pagination index seeks straight to the alert's
pending entries in `id` order (no filter, no filesort), and each recipient is one primary-key lookup.

## Notes

- InnoDB appends the primary key to every secondary index, so `(alert_id, status)` alone would behave
  the same. `id` is named explicitly so the ordering guarantee is visible in the DDL.
- The index is not covering: `recipient_id`, `channel` and `error_code` come from the clustered row,
  one lookup per returned row. Adding them would make the index wide for little gain at page size ≤ 50.
- `OFFSET` still walks the skipped entries, so very deep pages get slower. Keyset pagination
  (`AND d.id > :lastSeenId`) on the same index would remove that; the brief asks for limit/offset.
- Recording an outcome (`WHERE id = ? AND status = 'PENDING'`) and the alert-existence check are
  primary-key lookups and need no extra index.
