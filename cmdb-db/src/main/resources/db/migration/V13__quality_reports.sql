-- Quality reports (FR-DQ-08): generated daily/weekly snapshots, CSV export
-- and subscriptions. The report body is frozen JSON so historical numbers are
-- never recomputed from current data.

CREATE TABLE quality_report (
  id           BIGSERIAL PRIMARY KEY,
  period_type  VARCHAR(8)  NOT NULL,      -- daily/weekly
  period_start DATE        NOT NULL,
  period_end   DATE        NOT NULL,
  generated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  payload      JSONB       NOT NULL,
  UNIQUE (period_type, period_start)
);
CREATE INDEX idx_report_period ON quality_report(period_type, period_start DESC);

CREATE TABLE quality_report_subscription (
  id          BIGSERIAL PRIMARY KEY,
  name        VARCHAR(128) NOT NULL,
  period_type VARCHAR(8)   NOT NULL,
  recipients  VARCHAR(512) NOT NULL,      -- comma separated e-mail addresses
  enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
  created_by  VARCHAR(128),
  created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
  updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE quality_report_delivery (
  id              BIGSERIAL PRIMARY KEY,
  report_id       BIGINT      NOT NULL REFERENCES quality_report(id) ON DELETE CASCADE,
  subscription_id BIGINT      NOT NULL REFERENCES quality_report_subscription(id)
                              ON DELETE CASCADE,
  channel         VARCHAR(16) NOT NULL DEFAULT 'email',
  target          VARCHAR(512) NOT NULL,
  status          VARCHAR(16) NOT NULL,   -- sent/failed/skipped
  error           TEXT,
  created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
  sent_at         TIMESTAMPTZ
);
CREATE INDEX idx_report_delivery ON quality_report_delivery(report_id);