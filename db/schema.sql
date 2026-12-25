-- Stand-in for the starter pack's db/schema.sql (see README, "Starter pack").
-- Run in a fresh MySQL 8.x database, then run seed.sql and reporting-index.sql.

DROP TABLE IF EXISTS deliveries;
DROP TABLE IF EXISTS recipients;
DROP TABLE IF EXISTS alerts;

CREATE TABLE alerts (
    id      BIGINT       NOT NULL,
    title   VARCHAR(120) NOT NULL,
    message VARCHAR(500) NOT NULL,
    PRIMARY KEY (id)
) ENGINE = InnoDB;

CREATE TABLE recipients (
    id           BIGINT       NOT NULL,
    display_name VARCHAR(120) NOT NULL,
    phone        VARCHAR(32)  NULL,
    email        VARCHAR(190) NULL,
    PRIMARY KEY (id)
) ENGINE = InnoDB;

-- One delivery is one recipient on one channel.
-- channel and status are VARCHAR (not ENUM) so ORDER BY channel is alphabetical.
CREATE TABLE deliveries (
    id            BIGINT      NOT NULL,
    alert_id      BIGINT      NOT NULL,
    recipient_id  BIGINT      NOT NULL,
    channel       VARCHAR(16) NOT NULL,
    status        VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    error_code    VARCHAR(32) NULL,
    attempt_count INT         NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uq_deliveries_alert_recipient_channel (alert_id, recipient_id, channel),
    CONSTRAINT fk_deliveries_alert FOREIGN KEY (alert_id) REFERENCES alerts (id),
    CONSTRAINT fk_deliveries_recipient FOREIGN KEY (recipient_id) REFERENCES recipients (id),
    CONSTRAINT ck_deliveries_channel CHECK (channel IN ('SMS', 'EMAIL')),
    CONSTRAINT ck_deliveries_status CHECK (status IN ('PENDING', 'SENT', 'FAILED'))
) ENGINE = InnoDB;
