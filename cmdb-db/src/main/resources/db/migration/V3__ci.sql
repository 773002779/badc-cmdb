-- V3: CI aggregate (ci / ci_attr_version / ci_tag / ci_history / ci_lock)
-- plus the two tables the unified write path needs now, even though the
-- database design files them under the quality and open domains:
--   reconcile_conflict  (design section 7, 调和与质量)
--   outbox_event        (design section 9, 开放与事件)
-- DDL mirrors docs/design/2026-10-19-cmdb-detailed-design-db.md sections 3, 7 and 9.
--
-- Flyway rule: migrations only move forward. Later migrations (V8 quality,
-- V11 open) MUST NOT recreate reconcile_conflict / outbox_event.

CREATE TABLE ci (
  id            UUID PRIMARY KEY,
  tenant_id     VARCHAR(32)  NOT NULL DEFAULT 'default',
  type_id       BIGINT       NOT NULL REFERENCES ci_type(id),
  name          VARCHAR(256) NOT NULL,
  unique_key    VARCHAR(512) NOT NULL,
  status        VARCHAR(16)  NOT NULL DEFAULT 'in_use',
  env           VARCHAR(16),
  owner_id      BIGINT,
  org_unit_id   BIGINT,
  quality_score SMALLINT,
  confidence    NUMERIC(3,2) NOT NULL DEFAULT 1.00,
  source        VARCHAR(32)  NOT NULL,                   -- cloud_api/agent/manual/import/api
  attrs         JSONB        NOT NULL DEFAULT '{}'::jsonb,
  version       BIGINT       NOT NULL DEFAULT 1,
  deleted_at    TIMESTAMPTZ,
  created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
  updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
  created_by    VARCHAR(128),
  updated_by    VARCHAR(128)
);
CREATE UNIQUE INDEX uk_ci_unique  ON ci(type_id, unique_key) WHERE deleted_at IS NULL;
CREATE INDEX idx_ci_type_status   ON ci(type_id, status)     WHERE deleted_at IS NULL;
CREATE INDEX idx_ci_owner         ON ci(owner_id);
CREATE INDEX idx_ci_org_unit      ON ci(org_unit_id);
CREATE INDEX idx_ci_env           ON ci(env);
CREATE INDEX idx_ci_updated       ON ci(updated_at DESC);
CREATE INDEX idx_ci_attrs         ON ci USING GIN (attrs jsonb_path_ops);
CREATE INDEX idx_ci_name_trgm     ON ci USING GIN (name gin_trgm_ops);

-- 属性级历史：只记录发生变化的属性
CREATE TABLE ci_attr_version (
  id          BIGSERIAL PRIMARY KEY,
  ci_id       UUID        NOT NULL,
  attr_code   VARCHAR(64) NOT NULL,
  value       JSONB,
  source      VARCHAR(32) NOT NULL,
  confidence  NUMERIC(3,2),
  applied     BOOLEAN     NOT NULL DEFAULT TRUE,          -- false = observation that lost arbitration
  changed_by  VARCHAR(128),
  changed_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  request_id  VARCHAR(64)
);
CREATE INDEX idx_cav_ci   ON ci_attr_version(ci_id, changed_at DESC);
CREATE INDEX idx_cav_attr ON ci_attr_version(attr_code, changed_at DESC);

CREATE TABLE ci_tag (
  ci_id UUID         NOT NULL,
  key   VARCHAR(64)  NOT NULL,
  value VARCHAR(256),
  PRIMARY KEY (ci_id, key)
);
CREATE INDEX idx_ci_tag_kv ON ci_tag(key, value);

CREATE TABLE ci_history (
  id          BIGSERIAL PRIMARY KEY,
  ci_id       UUID        NOT NULL,
  change_type VARCHAR(16) NOT NULL,                      -- create/update/delete/merge/split
  before_json JSONB,
  after_json  JSONB,
  operator    VARCHAR(128),
  source      VARCHAR(32),
  request_id  VARCHAR(64),
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_cih_ci ON ci_history(ci_id, created_at DESC);

-- 人工锁定字段：锁定后自动采集不覆盖
CREATE TABLE ci_lock (
  ci_id      UUID        NOT NULL,
  attr_code  VARCHAR(64) NOT NULL,
  locked_by  VARCHAR(128) NOT NULL,
  locked_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  reason     VARCHAR(256),
  PRIMARY KEY (ci_id, attr_code)
);

-- ---------------------------------------------------------------------------
-- 调和与质量域（design section 7）——写入路径在 V3 就需要。
-- ---------------------------------------------------------------------------
CREATE TABLE reconcile_conflict (
  id          UUID PRIMARY KEY,
  ci_id       UUID        NOT NULL,
  attr_code   VARCHAR(64) NOT NULL,
  candidates  JSONB       NOT NULL,                      -- [{source,value,confidence,at}]
  status      VARCHAR(16) NOT NULL DEFAULT 'open',       -- open/auto_resolved/manual_resolved/ignored
  resolution  JSONB,
  resolved_by VARCHAR(128),
  resolved_at TIMESTAMPTZ,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_conflict_open ON reconcile_conflict(status, created_at) WHERE status = 'open';
CREATE INDEX idx_conflict_ci   ON reconcile_conflict(ci_id);

-- ---------------------------------------------------------------------------
-- 开放与事件域（design section 9）——事务性 outbox，写入路径在 V3 就需要。
-- ---------------------------------------------------------------------------
CREATE TABLE outbox_event (
  id             BIGSERIAL PRIMARY KEY,
  event_id       UUID        NOT NULL UNIQUE,
  tenant_id      VARCHAR(32) NOT NULL DEFAULT 'default',
  aggregate_type VARCHAR(32) NOT NULL,                   -- ci/relation/quality/impact
  aggregate_id   VARCHAR(64) NOT NULL,
  event_type     VARCHAR(64) NOT NULL,                   -- ci.updated
  payload        JSONB       NOT NULL,
  status         VARCHAR(16) NOT NULL DEFAULT 'pending', -- pending/sent/failed
  retry_count    INT         NOT NULL DEFAULT 0,
  created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  sent_at        TIMESTAMPTZ
);
CREATE INDEX idx_outbox_pending ON outbox_event(id) WHERE status = 'pending';