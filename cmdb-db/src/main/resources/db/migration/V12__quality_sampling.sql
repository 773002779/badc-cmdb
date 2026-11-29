-- Accuracy sampling (FR-DQ-06 / M2-2 follow-up).
--
-- One row per sampled (period, CI, key attribute). The system value is frozen
-- when the sample is drawn; a data steward verifies it against the real system
-- and the server derives `verified` from the comparison, so the accuracy
-- metric can never be typed in by hand.
--
-- Sampling size: n = z^2 * p(1-p) / e^2 with z=1.96, p=0.98, e=0.03 -> 84 per
-- stratum (CI type); strata smaller than 84 are sampled completely.

CREATE TABLE quality_sample (
  id             BIGSERIAL PRIMARY KEY,
  period         VARCHAR(7)  NOT NULL,               -- YYYY-MM
  ci_id          UUID        NOT NULL,
  ci_type        VARCHAR(64) NOT NULL,
  attr_code      VARCHAR(64) NOT NULL,
  system_value   JSONB,
  actual_value   JSONB,
  verified       BOOLEAN,                            -- null = pending
  note           TEXT,
  sampled_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  verified_by    VARCHAR(128),
  verified_at    TIMESTAMPTZ,
  UNIQUE (period, ci_id, attr_code)
);
CREATE INDEX idx_sample_period ON quality_sample(period, ci_type);
CREATE INDEX idx_sample_ci     ON quality_sample(ci_id);
CREATE INDEX idx_sample_open   ON quality_sample(period) WHERE verified_at IS NULL;

COMMENT ON COLUMN quality_sample.verified IS
  '核验结论：true=系统值与实际一致；null=未核验；false=不一致';