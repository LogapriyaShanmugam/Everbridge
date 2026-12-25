-- Stand-in for the starter pack's db/seed.sql (see README, "Starter pack").
-- Synthetic destinations only: 555-01xx phone numbers and example.org addresses.

INSERT INTO alerts (id, title, message) VALUES
    (101, 'Flood drill',      'DRILL: River level rising. Move to higher ground. This is a drill.'),
    (102, 'Heat advisory',    'Heat advisory in effect until 20:00. Stay hydrated and avoid the sun.'),
    (103, 'Road closure',     'Bridge Road is closed until further notice.');

INSERT INTO recipients (id, display_name, phone, email) VALUES
    (1, 'Asha Raman',    '+1-555-0101', 'asha.raman@example.org'),
    (2, 'Bilal Khan',    '+1-555-0102', 'bilal.khan@example.org'),
    (3, 'Chitra Iyer',   '+1-555-0103', 'chitra.iyer@example.org'),
    (4, 'Dev Malhotra',  '+1-555-0104', 'dev.malhotra@example.org'),
    (5, 'Esther Paul',   '+1-555-0105', 'esther.paul@example.org'),
    (6, 'Farid Noor',    '+1-555-0106', 'farid.noor@example.org');

-- Alert 101: ten deliveries. Eight are PENDING, one SMS is already SENT and
-- one email is already FAILED. Of the pending rows, 1005 is rejected by the
-- simulator and 1007 throws, so a full run gives 6 sent and 2 failed.
INSERT INTO deliveries (id, alert_id, recipient_id, channel, status, error_code, attempt_count) VALUES
    (1001, 101, 1, 'SMS',   'SENT',    NULL,       1),
    (1002, 101, 1, 'EMAIL', 'FAILED',  'IO_ERROR', 1),
    (1003, 101, 2, 'SMS',   'PENDING', NULL,       0),
    (1004, 101, 2, 'EMAIL', 'PENDING', NULL,       0),
    (1005, 101, 3, 'SMS',   'PENDING', NULL,       0),
    (1006, 101, 3, 'EMAIL', 'PENDING', NULL,       0),
    (1007, 101, 4, 'SMS',   'PENDING', NULL,       0),
    (1008, 101, 4, 'EMAIL', 'PENDING', NULL,       0),
    (1009, 101, 5, 'SMS',   'PENDING', NULL,       0),
    (1010, 101, 5, 'EMAIL', 'PENDING', NULL,       0);

-- Alert 102: a separate batch with one previous failure and six PENDING rows.
INSERT INTO deliveries (id, alert_id, recipient_id, channel, status, error_code, attempt_count) VALUES
    (2001, 102, 1, 'EMAIL', 'FAILED',  'REJECTED', 1),
    (2002, 102, 1, 'SMS',   'PENDING', NULL,       0),
    (2003, 102, 2, 'SMS',   'PENDING', NULL,       0),
    (2004, 102, 2, 'EMAIL', 'PENDING', NULL,       0),
    (2005, 102, 3, 'SMS',   'PENDING', NULL,       0),
    (2006, 102, 3, 'EMAIL', 'PENDING', NULL,       0),
    (2007, 102, 6, 'SMS',   'PENDING', NULL,       0);

-- Alert 103 deliberately has no deliveries.
