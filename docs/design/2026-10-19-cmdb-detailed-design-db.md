# CMDB 数据库详细设计（PostgreSQL 16）

| 项目 | 内容 |
|---|---|
| 版本 | V1.0（评审稿） |
| 日期 | 2026-10-19 |
| 上游 | 《概要设计》V1.0 第 4 章 |
| 范围 | 全量 DDL、索引、分区、初始化数据、Flyway 规划 |

## 0. 约定

| 项 | 约定 |
|---|---|
| 字符集/时区 | UTF8；所有时间列用 `timestamptz`，存储 UTC，展示按用户时区 |
| 命名 | 表/列 `snake_case`；主键 `id`；外键 `<entity>_id`；布尔 `is_*` 或 `enabled` |
| 主键 | 字典/流水表 `bigserial`；业务实体 `uuid`（应用生成 UUIDv7，便于排序） |
| 公共列 | 业务表统一带 `tenant_id`、`created_at`、`updated_at`、`created_by`、`updated_by`、`version` |
| 软删除 | `deleted_at timestamptz`，唯一索引加 `WHERE deleted_at IS NULL` |
| 扩展属性 | `attrs jsonb`，GIN 索引 `jsonb_path_ops`；高频过滤字段提升为生成列 |
| 外键 | 仅在同一限界上下文内建 FK；跨模块只存 ID，不建 FK（为将来拆分留余地） |
| 事务 | 单事务只写一个聚合（CI 及其属性/标签/历史），事件走 outbox |
| 扩展 | `pgcrypto`（gen_random_uuid）、`pg_trgm`（模糊搜索）、`vector`（P2 启用） |

## 1. 表清单

| 域 | 表 | 说明 |
|---|---|---|
| 元模型 | ci_type / attr_def / rel_type / model_version | CI 类型、属性、关系类型、模型版本 |
| CI | ci / ci_attr_version / ci_tag / ci_history / ci_lock | 主数据、属性历史、标签、变更历史、字段锁 |
| 关系 | relation / relation_history | 关系与关系历史 |
| 组织与服务 | org_unit / app / service / service_app / service_ci | 业务线/系统/模块、应用、服务、映射 |
| 采集 | cloud_account / collect_task / collect_run / collect_cursor / collect_resource_map | 云账号与采集 |
| 调和与质量 | reconcile_conflict / quality_rule / quality_issue / quality_score / quality_sample / governance_task | 冲突、规则、问题、评分、抽检、治理任务 |
| 变更与影响 | baseline / baseline_item / diff_record / impact_task | 基线、差异、影响分析任务 |
| 开放 | outbox_event / webhook_subscription / webhook_delivery / idempotency_record / api_client | 事件出口与幂等 |
| 安全审计 | app_user / role / permission / role_permission / user_role / audit_log / login_log | 用户权限与审计 |
| Agent | agent / agent_enroll_token / agent_report | Agent 注册、令牌、上报批次 |
| AI | embedding | 向量（P2） |

---

## 2. 元模型

```sql
CREATE TABLE ci_type (
  id             BIGSERIAL PRIMARY KEY,
  code           VARCHAR(64)  NOT NULL UNIQUE,          -- host / k8s_pod / rds
  name           VARCHAR(128) NOT NULL,
  parent_id      BIGINT REFERENCES ci_type(id),
  level          SMALLINT     NOT NULL DEFAULT 1,        -- 继承层级，便于查子树
  enabled        BOOLEAN      NOT NULL DEFAULT TRUE,
  schema_version INT          NOT NULL DEFAULT 1,
  icon           VARCHAR(64),
  description    TEXT,
  created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
  updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_ci_type_parent ON ci_type(parent_id);

CREATE TABLE attr_def (
  id             BIGSERIAL PRIMARY KEY,
  ci_type_id     BIGINT       NOT NULL REFERENCES ci_type(id) ON DELETE CASCADE,
  code           VARCHAR(64)  NOT NULL,
  name           VARCHAR(128) NOT NULL,
  data_type      VARCHAR(16)  NOT NULL,                  -- string/int/decimal/bool/datetime/enum/json
  required       BOOLEAN      NOT NULL DEFAULT FALSE,
  enum_values    JSONB,                                  -- ["prod","staging"]
  default_value  JSONB,
  validator      VARCHAR(512),                           -- 正则或表达式
  sensitive      BOOLEAN      NOT NULL DEFAULT FALSE,
  authority      VARCHAR(32)  NOT NULL DEFAULT 'cloud_api', -- cloud_api/agent/manual/import/api
  searchable     BOOLEAN      NOT NULL DEFAULT FALSE,
  sort_no        INT          NOT NULL DEFAULT 0,
  description    TEXT,
  UNIQUE (ci_type_id, code)
);
CREATE INDEX idx_attr_def_type ON attr_def(ci_type_id);

CREATE TABLE rel_type (
  id           BIGSERIAL PRIMARY KEY,
  code         VARCHAR(64)  NOT NULL UNIQUE,             -- RUNS_ON / CONNECTS_TO
  name         VARCHAR(128) NOT NULL,
  src_type_id  BIGINT REFERENCES ci_type(id),            -- NULL = 任意
  dst_type_id  BIGINT REFERENCES ci_type(id),
  direction    VARCHAR(8)   NOT NULL DEFAULT 'OUT',      -- OUT / IN / BOTH
  cardinality  VARCHAR(16)  NOT NULL DEFAULT 'N:N',      -- 1:1 / 1:N / N:N
  impact_edge  BOOLEAN      NOT NULL DEFAULT TRUE,       -- 是否参与影响分析
  weight       NUMERIC(4,2) NOT NULL DEFAULT 1.0,
  description  TEXT,
  created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
  updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE model_version (
  id           BIGSERIAL PRIMARY KEY,
  version      INT          NOT NULL,
  snapshot     JSONB        NOT NULL,                    -- 全量元模型快照
  status       VARCHAR(16)  NOT NULL DEFAULT 'draft',    -- draft/published/archived
  published_by VARCHAR(128),
  published_at TIMESTAMPTZ,
  remark       TEXT,
  created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uk_model_version ON model_version(version);
```

## 3. CI 主数据

```sql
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
```

## 4. 关系

```sql
CREATE TABLE relation (
  id         UUID PRIMARY KEY,
  tenant_id  VARCHAR(32)  NOT NULL DEFAULT 'default',
  type_id    BIGINT       NOT NULL REFERENCES rel_type(id),
  src_id     UUID         NOT NULL,
  dst_id     UUID         NOT NULL,
  source     VARCHAR(32)  NOT NULL,
  confidence NUMERIC(3,2) NOT NULL DEFAULT 1.00,
  props      JSONB        NOT NULL DEFAULT '{}'::jsonb,   -- {port:3306, protocol:"tcp"}
  valid_from TIMESTAMPTZ  NOT NULL DEFAULT now(),
  valid_to   TIMESTAMPTZ,                                 -- NULL = 生效中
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
```

## 5. 组织与业务服务

```sql
CREATE TABLE org_unit (
  id        BIGSERIAL PRIMARY KEY,
  parent_id BIGINT REFERENCES org_unit(id),
  level     VARCHAR(16) NOT NULL,                        -- line/system/module
  code      VARCHAR(64) NOT NULL,
  name      VARCHAR(128) NOT NULL,
  path      VARCHAR(512) NOT NULL,                       -- 物化路径 "1/3/7"，便于子树查询
  owner_id  BIGINT,
  sort_no   INT NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (level, code)
);
CREATE INDEX idx_org_parent ON org_unit(parent_id);
CREATE INDEX idx_org_path   ON org_unit(path varchar_pattern_ops);

CREATE TABLE app (
  id          BIGSERIAL PRIMARY KEY,
  code        VARCHAR(64)  NOT NULL UNIQUE,
  name        VARCHAR(128) NOT NULL,
  org_unit_id BIGINT REFERENCES org_unit(id),
  owner_id    BIGINT,
  description TEXT,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE service (
  id            BIGSERIAL PRIMARY KEY,
  code          VARCHAR(64)  NOT NULL UNIQUE,
  name          VARCHAR(128) NOT NULL,
  level         VARCHAR(8)   NOT NULL DEFAULT 'P2',      -- P0/P1/P2/P3
  is_core       BOOLEAN      NOT NULL DEFAULT FALSE,
  status        VARCHAR(16)  NOT NULL DEFAULT 'active',  -- active/retired
  org_unit_id   BIGINT REFERENCES org_unit(id),
  biz_owner_id  BIGINT,
  tech_owner_id BIGINT,
  duty_owner_id BIGINT,
  sla           JSONB,                                   -- {availability:"99.9", rto:"30m"}
  description   TEXT,
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_service_core ON service(is_core) WHERE is_core = TRUE;

CREATE TABLE service_app (
  service_id BIGINT NOT NULL REFERENCES service(id) ON DELETE CASCADE,
  app_id     BIGINT NOT NULL REFERENCES app(id)     ON DELETE CASCADE,
  PRIMARY KEY (service_id, app_id)
);

-- 服务直接关联 CI（非应用承载的资源，如共享数据库）
CREATE TABLE service_ci (
  service_id    BIGINT      NOT NULL REFERENCES service(id) ON DELETE CASCADE,
  ci_id         UUID        NOT NULL,
  relation_type VARCHAR(16) NOT NULL DEFAULT 'depends',  -- runs/depends/uses
  PRIMARY KEY (service_id, ci_id)
);
```

## 6. 采集

```sql
CREATE TABLE cloud_account (
  id                BIGSERIAL PRIMARY KEY,
  provider          VARCHAR(16) NOT NULL,                -- huawei/aliyun/tencent
  account_id        VARCHAR(64) NOT NULL,
  alias             VARCHAR(128),
  credential_cipher TEXT        NOT NULL,                -- KMS 信封加密
  credential_key_id VARCHAR(128),
  regions           JSONB       NOT NULL,                -- ["cn-north-4"]
  status            VARCHAR(16) NOT NULL DEFAULT 'active',
  last_check_at     TIMESTAMPTZ,
  last_check_result JSONB,
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (provider, account_id)
);

CREATE TABLE collect_task (
  id            BIGSERIAL PRIMARY KEY,
  account_id    BIGINT      NOT NULL REFERENCES cloud_account(id) ON DELETE CASCADE,
  resource_type VARCHAR(64) NOT NULL,
  mode          VARCHAR(16) NOT NULL,                    -- full/incr/event
  cron_expr     VARCHAR(64),
  enabled       BOOLEAN     NOT NULL DEFAULT TRUE,
  config        JSONB       NOT NULL DEFAULT '{}'::jsonb,
  last_run_at   TIMESTAMPTZ,
  next_run_at   TIMESTAMPTZ,
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_task_due ON collect_task(next_run_at) WHERE enabled = TRUE;

CREATE TABLE collect_run (
  id           BIGSERIAL PRIMARY KEY,
  task_id      BIGINT      NOT NULL REFERENCES collect_task(id) ON DELETE CASCADE,
  trigger_type VARCHAR(16) NOT NULL DEFAULT 'schedule',  -- schedule/manual/event
  started_at   TIMESTAMPTZ NOT NULL,
  finished_at  TIMESTAMPTZ,
  status       VARCHAR(16) NOT NULL,                     -- running/success/partial/failed
  stats        JSONB,                                    -- {created,updated,deleted,failed}
  error        TEXT
);
CREATE INDEX idx_run_task ON collect_run(task_id, started_at DESC);

CREATE TABLE collect_cursor (
  task_id       BIGINT      NOT NULL REFERENCES collect_task(id) ON DELETE CASCADE,
  region        VARCHAR(32) NOT NULL,
  resource_type VARCHAR(64) NOT NULL,
  cursor        VARCHAR(256),
  updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (task_id, region, resource_type)
);

-- 云资源与 CI 的映射，用于对账与“本轮未出现”判定
CREATE TABLE collect_resource_map (
  id            BIGSERIAL PRIMARY KEY,
  account_id    BIGINT      NOT NULL,
  region        VARCHAR(32) NOT NULL,
  resource_type VARCHAR(64) NOT NULL,
  resource_id   VARCHAR(128) NOT NULL,
  ci_id         UUID        NOT NULL,
  state         VARCHAR(16) NOT NULL DEFAULT 'present',  -- present/missing
  last_seen_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (account_id, region, resource_type, resource_id)
);
CREATE INDEX idx_crm_ci ON collect_resource_map(ci_id);
CREATE INDEX idx_crm_missing ON collect_resource_map(state, last_seen_at) WHERE state = 'missing';
```

## 7. 调和与质量

```sql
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

CREATE TABLE quality_rule (
  id          BIGSERIAL PRIMARY KEY,
  code        VARCHAR(64)  NOT NULL UNIQUE,
  name        VARCHAR(128) NOT NULL,
  dimension   VARCHAR(16)  NOT NULL,                     -- completeness/accuracy/consistency/unique/timeliness/validity
  target_type VARCHAR(64)  NOT NULL,
  expr        TEXT         NOT NULL,                     -- SQL 或 SpEL
  level       VARCHAR(8)   NOT NULL,                     -- blocker/major/warn/info
  enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
  schedule    VARCHAR(32)  NOT NULL DEFAULT 'daily',     -- daily/hourly/on_change
  last_run_at TIMESTAMPTZ,
  created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE quality_issue (
  id           UUID PRIMARY KEY,
  rule_id      BIGINT      NOT NULL REFERENCES quality_rule(id),
  ci_id        UUID,
  level        VARCHAR(8)  NOT NULL,
  detail       JSONB,
  status       VARCHAR(16) NOT NULL DEFAULT 'open',      -- open/tasking/fixed/verified/closed/ignored
  task_id      UUID,
  occurrence   INT         NOT NULL DEFAULT 1,
  first_seen_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  last_seen_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_issue_status ON quality_issue(status, level);
CREATE INDEX idx_issue_ci     ON quality_issue(ci_id);

CREATE TABLE quality_score (
  id               BIGSERIAL PRIMARY KEY,
  object_type      VARCHAR(16) NOT NULL,                 -- ci/type/system/service
  object_id        VARCHAR(64) NOT NULL,
  score            SMALLINT    NOT NULL,
  dimension_scores JSONB,
  calculated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (object_type, object_id)
);

-- 准确率抽检：按周期分层抽样，记录系统值与核验值
CREATE TABLE quality_sample (
  id            BIGSERIAL PRIMARY KEY,
  period        VARCHAR(7)  NOT NULL,                    -- 2026-10
  ci_id         UUID        NOT NULL,
  ci_type       VARCHAR(64) NOT NULL,
  attr_code     VARCHAR(64) NOT NULL,
  system_value  JSONB,
  verified_value JSONB,
  verified      BOOLEAN,
  sampled_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  verified_by   VARCHAR(128),
  verified_at   TIMESTAMPTZ
);
CREATE INDEX idx_sample_period ON quality_sample(period, ci_type);
CREATE INDEX idx_sample_ci     ON quality_sample(ci_id);

CREATE TABLE governance_task (
  id         UUID PRIMARY KEY,
  issue_id   UUID,
  title      VARCHAR(256) NOT NULL,
  assignee   VARCHAR(128),
  status     VARCHAR(16) NOT NULL DEFAULT 'open',        -- open/assigned/fixed/verified/closed/ignored
  priority   VARCHAR(8)  NOT NULL DEFAULT 'P2',
  due_at     TIMESTAMPTZ,
  closed_at  TIMESTAMPTZ,
  comment    TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_task_assignee ON governance_task(assignee, status);
```

## 8. 基线与影响分析

```sql
CREATE TABLE baseline (
  id          BIGSERIAL PRIMARY KEY,
  name        VARCHAR(128) NOT NULL,
  scope       JSONB        NOT NULL,                     -- {service_ids:[],type_codes:[]}
  status      VARCHAR(16)  NOT NULL DEFAULT 'active',    -- active/archived
  created_by  VARCHAR(128),
  created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
  approved_by VARCHAR(128),
  approved_at TIMESTAMPTZ
);

CREATE TABLE baseline_item (
  baseline_id BIGINT NOT NULL REFERENCES baseline(id) ON DELETE CASCADE,
  ci_id       UUID   NOT NULL,
  snapshot    JSONB  NOT NULL,
  PRIMARY KEY (baseline_id, ci_id)
);

CREATE TABLE diff_record (
  id          BIGSERIAL PRIMARY KEY,
  baseline_id BIGINT      NOT NULL REFERENCES baseline(id) ON DELETE CASCADE,
  ci_id       UUID        NOT NULL,
  diff_type   VARCHAR(16) NOT NULL,                      -- added/missing/changed
  detail      JSONB       NOT NULL,
  task_id     UUID,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_diff_baseline ON diff_record(baseline_id, diff_type);

CREATE TABLE impact_task (
  id          UUID PRIMARY KEY,
  target_type VARCHAR(16) NOT NULL,                      -- ci/service
  target_id   VARCHAR(64) NOT NULL,
  params      JSONB       NOT NULL,
  status      VARCHAR(16) NOT NULL DEFAULT 'queued',     -- queued/running/success/failed/timeout
  progress    SMALLINT    NOT NULL DEFAULT 0,
  result      JSONB,
  error       TEXT,
  created_by  VARCHAR(128),
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  started_at  TIMESTAMPTZ,
  finished_at TIMESTAMPTZ
);
CREATE INDEX idx_impact_status ON impact_task(status, created_at);
```

## 9. 开放与事件

```sql
CREATE TABLE outbox_event (
  id             BIGSERIAL PRIMARY KEY,
  event_id       UUID        NOT NULL UNIQUE,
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

CREATE TABLE webhook_subscription (
  id           BIGSERIAL PRIMARY KEY,
  name         VARCHAR(128) NOT NULL,
  url          VARCHAR(512) NOT NULL,
  secret_cipher TEXT        NOT NULL,
  events       JSONB       NOT NULL,                     -- ["ci.created","ci.updated"]
  enabled      BOOLEAN     NOT NULL DEFAULT TRUE,
  created_by   VARCHAR(128),
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE webhook_delivery (
  id              BIGSERIAL PRIMARY KEY,
  subscription_id BIGINT      NOT NULL REFERENCES webhook_subscription(id) ON DELETE CASCADE,
  event_id        UUID        NOT NULL,
  status          VARCHAR(16) NOT NULL DEFAULT 'pending',-- pending/delivering/success/failed/dead
  attempts        INT         NOT NULL DEFAULT 0,
  next_retry_at   TIMESTAMPTZ,
  response_code   INT,
  response_body   TEXT,
  created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
  delivered_at    TIMESTAMPTZ
);
CREATE INDEX idx_delivery_retry ON webhook_delivery(next_retry_at) WHERE status IN ('pending','failed');

CREATE TABLE idempotency_record (
  key           VARCHAR(128) PRIMARY KEY,
  client_id     VARCHAR(64),
  request_hash  CHAR(64)     NOT NULL,
  response_code INT          NOT NULL,
  response_body JSONB,
  created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
  expires_at    TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_idem_expire ON idempotency_record(expires_at);

CREATE TABLE api_client (
  id                 BIGSERIAL PRIMARY KEY,
  client_id          VARCHAR(64) NOT NULL UNIQUE,
  client_secret_hash VARCHAR(128) NOT NULL,
  name               VARCHAR(128),
  scopes             JSONB       NOT NULL,
  enabled            BOOLEAN     NOT NULL DEFAULT TRUE,
  created_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);
```

## 10. 安全与审计

```sql
CREATE TABLE app_user (
  id            BIGSERIAL PRIMARY KEY,
  username      VARCHAR(64)  NOT NULL UNIQUE,
  password_hash VARCHAR(128),
  display_name  VARCHAR(128),
  email         VARCHAR(128),
  phone         VARCHAR(64),
  source        VARCHAR(16)  NOT NULL DEFAULT 'local',   -- local/oidc/ldap
  status        VARCHAR(16)  NOT NULL DEFAULT 'active',
  last_login_at TIMESTAMPTZ,
  created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE role (
  id          BIGSERIAL PRIMARY KEY,
  code        VARCHAR(64)  NOT NULL UNIQUE,
  name        VARCHAR(128) NOT NULL,
  builtin     BOOLEAN      NOT NULL DEFAULT FALSE,
  description TEXT
);

CREATE TABLE permission (
  id       BIGSERIAL PRIMARY KEY,
  code     VARCHAR(128) NOT NULL UNIQUE,                 -- ci:read / ci:write
  name     VARCHAR(128) NOT NULL,
  resource VARCHAR(64)  NOT NULL,
  action   VARCHAR(32)  NOT NULL
);

CREATE TABLE role_permission (
  role_id       BIGINT NOT NULL REFERENCES role(id) ON DELETE CASCADE,
  permission_id BIGINT NOT NULL REFERENCES permission(id) ON DELETE CASCADE,
  PRIMARY KEY (role_id, permission_id)
);

CREATE TABLE user_role (
  user_id BIGINT NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  role_id BIGINT NOT NULL REFERENCES role(id) ON DELETE CASCADE,
  scope   JSONB,                                         -- {owned_service_ids:[1,2]}，空=全局
  PRIMARY KEY (user_id, role_id)
);

CREATE TABLE audit_log (
  id          BIGSERIAL,
  tenant_id   VARCHAR(32)  NOT NULL DEFAULT 'default',
  actor       VARCHAR(128) NOT NULL,
  actor_type  VARCHAR(16)  NOT NULL,                     -- user/api/agent/system
  action      VARCHAR(64)  NOT NULL,                     -- ci.update / export / login
  object_type VARCHAR(32),
  object_id   VARCHAR(64),
  before_json JSONB,
  after_json  JSONB,
  ip          VARCHAR(64),
  ua          VARCHAR(256),
  request_id  VARCHAR(64),
  hash_prev   CHAR(64),
  hash_self   CHAR(64)     NOT NULL,
  created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
  PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);

CREATE TABLE audit_log_default PARTITION OF audit_log DEFAULT;
-- 每月一个分区，示例：
-- CREATE TABLE audit_log_2026_10 PARTITION OF audit_log
--   FOR VALUES FROM ('2026-10-01') TO ('2026-11-01');

CREATE TABLE login_log (
  id         BIGSERIAL PRIMARY KEY,
  username   VARCHAR(64),
  user_id    BIGINT,
  ip         VARCHAR(64),
  ua         VARCHAR(256),
  result     VARCHAR(16) NOT NULL,                       -- success/fail/locked
  reason     VARCHAR(128),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_login_user ON login_log(username, created_at DESC);
```

## 11. Agent

```sql
CREATE TABLE agent (
  id                UUID PRIMARY KEY,
  host_ci_id        UUID,
  hostname          VARCHAR(256) NOT NULL,
  ip                VARCHAR(64),
  version           VARCHAR(32),
  os                VARCHAR(128),
  status            VARCHAR(16) NOT NULL DEFAULT 'online', -- enrolling/online/stale/offline/revoked
  last_heartbeat_at TIMESTAMPTZ,
  cert_serial       VARCHAR(64),
  cert_expires_at   TIMESTAMPTZ,
  labels            JSONB NOT NULL DEFAULT '{}'::jsonb,
  cpu_usage         NUMERIC(5,2),
  mem_usage         NUMERIC(5,2),
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_agent_status ON agent(status, last_heartbeat_at);
CREATE UNIQUE INDEX uk_agent_ci ON agent(host_ci_id) WHERE host_ci_id IS NOT NULL;

CREATE TABLE agent_enroll_token (
  id         BIGSERIAL PRIMARY KEY,
  token_hash CHAR(64)     NOT NULL UNIQUE,
  batch      VARCHAR(64),
  expires_at TIMESTAMPTZ  NOT NULL,
  used_by    UUID,
  used_at    TIMESTAMPTZ,
  created_by VARCHAR(128),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE agent_report (
  id           BIGSERIAL PRIMARY KEY,
  agent_id     UUID        NOT NULL,
  batch_id     UUID        NOT NULL,
  kind         VARCHAR(16) NOT NULL,                     -- snapshot/process/conn/heartbeat
  payload      JSONB       NOT NULL,
  received_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  processed_at TIMESTAMPTZ
);
CREATE INDEX idx_agent_report ON agent_report(agent_id, received_at DESC);
CREATE UNIQUE INDEX uk_agent_batch ON agent_report(agent_id, batch_id);
```

## 12. AI（P2，表先建）

```sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE embedding (
  id          BIGSERIAL PRIMARY KEY,
  object_type VARCHAR(32) NOT NULL,                      -- ci/service/doc
  object_id   VARCHAR(64) NOT NULL,
  chunk_no    INT         NOT NULL DEFAULT 0,
  content     TEXT        NOT NULL,
  vector      VECTOR(1024),
  model       VARCHAR(64),
  updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (object_type, object_id, chunk_no)
);
CREATE INDEX idx_embedding_vec ON embedding USING hnsw (vector vector_cosine_ops);
```

---

## 13. 分区与归档

| 表 | 策略 | 保留 | 归档 |
|---|---|---|---|
| audit_log | 月分区 | 180 天（可配） | 到期分区导出 Parquet 到 MinIO 后 DROP |
| ci_history / ci_attr_version | 按年分区（第二年起） | 2 年 | 归档到 MinIO |
| outbox_event | 不分区 | 已发送 7 天 | 定时 DELETE |
| agent_report | 不分区 | 30 天 | 定时 DELETE |
| collect_run | 不分区 | 90 天 | 定时 DELETE |

## 14. 初始化数据

**内置角色（7）**：CMDB 管理员、数据治理员、服务负责人、运维工程师、集成系统、审计员、只读用户。

**权限点（节选 40 个）**：`ci:read`、`ci:write`、`ci:delete`、`rel:read`、`rel:write`、`model:read`、`model:write`、`svc:read`、`svc:write`、`impact:read`、`quality:read`、`quality:write`、`audit:read`、`admin`、`ai:read`、`export` 等，按“资源:动作”命名。

**CI 类型（首期 28 个）**：业务线、系统、模块、应用、服务、环境、云主机、裸金属、容器集群、容器节点、工作负载、Pod、函数、VPC、子网、负载均衡、弹性 IP、NAT、安全组、域名、云硬盘、对象存储、文件存储、RDS、Redis、MongoDB、消息队列、API 网关、证书、WAF。

**关系类型（11 个）**：CONTAINS、RUNS_ON、DEPLOYS、CONNECTS_TO、DEPENDS_ON、CALLS、MOUNTS、PROTECTED_BY、RESOLVES_TO、BELONGS_TO、SYNCED_FROM（详见需求文档 8.3）。

## 15. Flyway 迁移规划

| 版本 | 内容 | 是否可回滚 |
|---|---|---|
| V1__extensions.sql | pgcrypto、pg_trgm | 否 |
| V2__model.sql | 元模型 4 表 + CI 类型种子 | 否 |
| V3__ci.sql | CI 5 表 | 否 |
| V4__relation.sql | 关系 2 表 | 否 |
| V5__discovery.sql | 采集 5 表 | 否 |
| V6__security.sql | 用户权限 6 表 + 审计分区 + 角色/权限种子 | 否 |
| V7__service.sql | 组织与服务 5 表 | 否 |
| V8__quality.sql | 调和与质量 6 表 + 规则种子 | 否 |
| V9__agent.sql | Agent 3 表 | 否 |
| V10__impact.sql | 基线/差异/影响 4 表 | 否 |
| V11__open.sql | outbox/webhook/幂等/client 5 表 | 否 |
| V12__ai.sql | 向量表（P2） | 否 |

规则：迁移脚本只前进；破坏性变更拆两步（先加后删），跨两个版本完成。

## 16. 性能注意

- `ci.attrs` 的高频过滤字段（如 `ip`、`instance_id`）在详细设计落地时提升为 `GENERATED ALWAYS AS (attrs->>'ip') STORED` + B 树索引，避免全表 GIN 扫描。
- 列表查询必须带 `type_id` 或 `updated_at` 范围，禁止无条件全表分页。
- `collect_resource_map` 的 `missing` 扫描按 `last_seen_at` 建部分索引。
- 审计写入走批量插入（每批 ≤500），避免高频单条提交。
- 大导出走游标 + 流式写出，不一次加载全量。
