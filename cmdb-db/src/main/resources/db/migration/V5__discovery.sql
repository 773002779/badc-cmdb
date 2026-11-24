-- V5: discovery/collection domain (DB design section 6) plus the ShedLock table.
--
-- Deviation from the design document: collect_resource_map gains miss_count so
-- the "three consecutive rounds not seen -> offline" rule is a deterministic
-- counter instead of comparing timestamps to a configured interval. Existing
-- rows default to 0.

CREATE TABLE cloud_account (
  id                BIGSERIAL PRIMARY KEY,
  provider          VARCHAR(16) NOT NULL,                -- huawei/aliyun/tencent
  account_id        VARCHAR(64) NOT NULL,
  alias             VARCHAR(128),
  credential_cipher TEXT        NOT NULL,                -- KMS envelope ciphertext; never returned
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
  stats        JSONB,                                    -- {created,updated,unchanged,failed,missing}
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

-- Cloud resource <-> CI mapping, used by reconciliation and missing detection.
CREATE TABLE collect_resource_map (
  id            BIGSERIAL PRIMARY KEY,
  account_id    BIGINT      NOT NULL,
  region        VARCHAR(32) NOT NULL,
  resource_type VARCHAR(64) NOT NULL,
  resource_id   VARCHAR(128) NOT NULL,
  ci_id         UUID        NOT NULL,
  state         VARCHAR(16) NOT NULL DEFAULT 'present',  -- present/missing
  miss_count    INT         NOT NULL DEFAULT 0,
  last_seen_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (account_id, region, resource_type, resource_id)
);
CREATE INDEX idx_crm_ci ON collect_resource_map(ci_id);
CREATE INDEX idx_crm_missing ON collect_resource_map(state, last_seen_at) WHERE state = 'missing';

-- ShedLock: single-runner guard for the collector scheduler.
CREATE TABLE shedlock (
  name       VARCHAR(64)  PRIMARY KEY,
  lock_until TIMESTAMPTZ  NOT NULL,
  locked_at  TIMESTAMPTZ  NOT NULL,
  locked_by  VARCHAR(255) NOT NULL
);

-- ---------------------------------------------------------------------------
-- K8s service/ingress/PVC types (FR-DIS-07). The M1 seed had only
-- cluster/node/workload/pod; these three complete the K8s model.
-- ---------------------------------------------------------------------------
INSERT INTO ci_type (code, name, level, description) VALUES
  ('k8s_service', 'K8s Service', 1, 'Kubernetes Service'),
  ('k8s_ingress', 'K8s Ingress', 1, 'Kubernetes Ingress'),
  ('k8s_pvc',     'K8s PVC',     1, 'Kubernetes PersistentVolumeClaim');

INSERT INTO attr_def (ci_type_id, code, name, data_type, required, enum_values,
                      default_value, validator, sensitive, authority, searchable,
                      sort_no, description)
SELECT t.id, a.code, a.name, a.data_type, a.required::boolean,
       a.enum_values::jsonb, NULL, NULL, FALSE, 'agent', a.searchable::boolean,
       a.sort_no::int, a.description
  FROM (VALUES
    ('k8s_service', 'namespace',    '命名空间', 'string', TRUE,  NULL, TRUE,  10, NULL),
    ('k8s_service', 'service_name', '服务名',   'string', TRUE,  NULL, TRUE,  20, NULL),
    ('k8s_service', 'service_type', '类型',     'enum',   FALSE,
     '["ClusterIP","NodePort","LoadBalancer","ExternalName"]', TRUE, 30, NULL),
    ('k8s_service', 'cluster_ip',   'ClusterIP','string', FALSE, NULL, TRUE,  40, NULL),
    ('k8s_service', 'ports',        '端口',     'json',   FALSE, NULL, FALSE, 50, NULL),

    ('k8s_ingress', 'namespace',    '命名空间', 'string', TRUE,  NULL, TRUE,  10, NULL),
    ('k8s_ingress', 'ingress_name', 'Ingress 名','string', TRUE,  NULL, TRUE,  20, NULL),
    ('k8s_ingress', 'hosts',        '域名',     'json',   FALSE, NULL, FALSE, 30, NULL),
    ('k8s_ingress', 'service_name', '后端服务', 'string', FALSE, NULL, TRUE,  40, NULL),

    ('k8s_pvc', 'namespace',     '命名空间',  'string', TRUE,  NULL, TRUE,  10, NULL),
    ('k8s_pvc', 'pvc_name',      'PVC 名',    'string', TRUE,  NULL, TRUE,  20, NULL),
    ('k8s_pvc', 'storage_class', '存储类',    'string', FALSE, NULL, TRUE,  30, NULL),
    ('k8s_pvc', 'capacity_gb',   '容量(GB)',  'int',    FALSE, NULL, FALSE, 40, NULL),
    ('k8s_pvc', 'phase',         '阶段',      'enum',   FALSE,
     '["Pending","Bound","Lost"]', TRUE, 50, NULL)
  ) AS a(type_code, code, name, data_type, required, enum_values, searchable, sort_no,
         description)
  JOIN ci_type t ON t.code = a.type_code;