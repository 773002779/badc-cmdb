-- Quality engine (M2-2): declarative rules, issues, runs, score snapshots.
-- Rules are typed (rule_type + JSON params) instead of free-form SQL so the
-- engine never evaluates arbitrary expressions from the database.

CREATE TABLE quality_rule (
  id          BIGSERIAL PRIMARY KEY,
  code        VARCHAR(64)  NOT NULL UNIQUE,
  name        VARCHAR(128) NOT NULL,
  dimension   VARCHAR(16)  NOT NULL,   -- completeness/accuracy/consistency/uniqueness/timeliness/validity
  rule_type   VARCHAR(24)  NOT NULL,   -- required/enum/regex/duplicate/staleness/relation/forbidden_relation/conflict
  target_type VARCHAR(64)  NOT NULL,   -- CI type code, '*' for every type
  params      JSONB        NOT NULL DEFAULT '{}'::jsonb,
  level       VARCHAR(8)   NOT NULL,   -- blocker/major/warn/info
  enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
  description TEXT,
  created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
  updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE quality_issue (
  id            UUID PRIMARY KEY,
  rule_id       BIGINT      NOT NULL REFERENCES quality_rule(id) ON DELETE CASCADE,
  ci_id         UUID        NOT NULL,
  level         VARCHAR(8)  NOT NULL,
  dimension     VARCHAR(16) NOT NULL,
  detail        JSONB       NOT NULL DEFAULT '{}'::jsonb,
  status        VARCHAR(16) NOT NULL DEFAULT 'open',  -- open/resolved/ignored
  first_seen_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  last_seen_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  resolved_at   TIMESTAMPTZ,
  UNIQUE (rule_id, ci_id)
);
CREATE INDEX idx_quality_issue_open ON quality_issue(status, level) WHERE status = 'open';
CREATE INDEX idx_quality_issue_ci   ON quality_issue(ci_id);
CREATE INDEX idx_quality_issue_rule ON quality_issue(rule_id);

CREATE TABLE quality_run (
  id              BIGSERIAL PRIMARY KEY,
  started_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
  finished_at     TIMESTAMPTZ,
  trigger_source  VARCHAR(16) NOT NULL,               -- manual/schedule/ci
  scope           VARCHAR(64),                        -- all/<type>/ci:<uuid>
  rules           INT         NOT NULL DEFAULT 0,
  evaluated       INT         NOT NULL DEFAULT 0,
  issues_opened   INT         NOT NULL DEFAULT 0,
  issues_resolved INT         NOT NULL DEFAULT 0,
  status          VARCHAR(16) NOT NULL DEFAULT 'running',
  error           TEXT
);

CREATE TABLE quality_score_snapshot (
  day        DATE        NOT NULL,
  scope_type VARCHAR(16) NOT NULL,   -- type/service/system
  scope_id   VARCHAR(64) NOT NULL,
  score      INT         NOT NULL,
  issues     INT         NOT NULL DEFAULT 0,
  PRIMARY KEY (day, scope_type, scope_id)
);
CREATE INDEX idx_quality_score_day ON quality_score_snapshot(day DESC, scope_type);

-- ---------------------------------------------------------------------------
-- Permissions
-- ---------------------------------------------------------------------------
INSERT INTO permission (code, name, resource, action) VALUES
  ('quality:read',  '查看质量', 'quality', 'read'),
  ('quality:write', '执行质量', 'quality', 'write')
ON CONFLICT (code) DO NOTHING;

INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
  FROM role r
  JOIN permission p ON p.code IN ('quality:read', 'quality:write')
 WHERE r.code = 'admin'
    OR (r.code = 'maintainer' AND p.code IN ('quality:read', 'quality:write'))
    OR (r.code = 'viewer' AND p.code = 'quality:read')
ON CONFLICT DO NOTHING;

-- ---------------------------------------------------------------------------
-- Built-in rules (each maps to one of the six dimensions)
-- ---------------------------------------------------------------------------
INSERT INTO quality_rule (code, name, dimension, rule_type, target_type, params, level,
                          description) VALUES
  ('host_instance_required', '云主机缺少实例 ID', 'completeness', 'required', 'cloud_host',
   '{"attr":"instance_id"}', 'major', '没有实例 ID 无法与云上资源对账'),
  ('host_stale', '云主机超过 7 天未更新', 'timeliness', 'staleness', 'cloud_host',
   '{"days":7}', 'warn', '采集可能失效或资源已下线'),
  ('host_duplicate_instance', '云主机实例 ID 重复', 'uniqueness', 'duplicate', 'cloud_host',
   '{"attr":"instance_id"}', 'blocker', '同一实例 ID 出现在多条 CI，可能重复纳管'),
  ('subnet_cidr_valid', '子网 CIDR 格式非法', 'validity', 'regex', 'subnet',
   '{"attr":"cidr","pattern":"^\\d{1,3}(\\.\\d{1,3}){3}/\\d{1,2}$"}', 'major',
   'CIDR 必须是 IPv4/前缀长度'),
  ('service_owner_required', '服务缺少负责人', 'completeness', 'required', 'service',
   '{"attr":"owner"}', 'blocker', '服务必须有人负责'),
  ('service_runtime_required', '服务没有运行资源', 'completeness', 'relation', 'service',
   '{"relation":"RUNS_ON","min":1}', 'major', '服务未关联任何运行中的主机或工作负载'),
  ('service_sla_valid', '服务 SLA 等级不在允许范围', 'validity', 'enum', 'service',
   '{"attr":"sla_level","allowed":["99.9","99.95","99.99"]}', 'info',
   '只允许 99.9 / 99.95 / 99.99'),
  ('pod_phase_valid', 'Pod 状态非法', 'validity', 'enum', 'k8s_pod',
   '{"attr":"phase","allowed":["Running","Pending","Succeeded","Failed","Unknown"]}', 'warn',
   'Kubernetes pod phase 枚举'),
  ('workload_image_tag', '工作负载镜像没有 tag', 'validity', 'regex', 'k8s_workload',
   '{"attr":"image","pattern":"^.+:.+$"}', 'warn', '镜像必须带显式 tag，禁止隐式 latest'),
  ('ci_open_conflict', '存在未处理的来源冲突', 'accuracy', 'conflict', '*',
   '{}', 'major', '多源采集冲突未裁决'),
  ('host_cannot_run_on_rds', '主机被错误建模为运行在数据库上', 'consistency',
   'forbidden_relation', 'cloud_host', '{"relation":"RUNS_ON","dst_type":"rds"}', 'major',
   '关系合理性：host 不能 RUNS_ON 数据库');
