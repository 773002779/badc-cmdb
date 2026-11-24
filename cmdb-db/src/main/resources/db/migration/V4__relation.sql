-- V4: relation instance + relation history.
-- DDL mirrors docs/design/2026-10-19-cmdb-detailed-design-db.md section 4.
-- The partially unique index on (type_id, src_id, dst_id) is the duplicate
-- guard for an active relation; expiry keeps history by setting valid_to.

CREATE TABLE relation (
  id         UUID PRIMARY KEY,
  tenant_id  VARCHAR(32)  NOT NULL DEFAULT 'default',
  type_id    BIGINT       NOT NULL REFERENCES rel_type(id),
  src_id     UUID         NOT NULL,
  dst_id     UUID         NOT NULL,
  source     VARCHAR(32)  NOT NULL,
  confidence NUMERIC(3,2) NOT NULL DEFAULT 1.00,
  props      JSONB        NOT NULL DEFAULT '{}'::jsonb,
  valid_from TIMESTAMPTZ  NOT NULL DEFAULT now(),
  valid_to   TIMESTAMPTZ,
  created_by VARCHAR(128),
  created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uk_rel_active ON relation(type_id, src_id, dst_id) WHERE valid_to IS NULL;
CREATE INDEX idx_rel_src ON relation(src_id) WHERE valid_to IS NULL;
CREATE INDEX idx_rel_dst ON relation(dst_id) WHERE valid_to IS NULL;
CREATE INDEX idx_rel_props ON relation USING GIN (props jsonb_path_ops);

CREATE TABLE relation_history (
  id          BIGSERIAL PRIMARY KEY,
  relation_id UUID        NOT NULL,
  change_type VARCHAR(16) NOT NULL,                      -- create/expire/restore
  before_json JSONB,
  after_json  JSONB,
  operator    VARCHAR(128),
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_relh_rel ON relation_history(relation_id, created_at DESC);