-- V6: security, RBAC and audit (DB design section 10).
--
-- The audit table is range-partitioned by created_at so retention is a DROP
-- PARTITION as described by the design. A DEFAULT partition keeps inserts
-- working before the monthly partitions are created.
--
-- Password hashes use the JDK-only PBKDF2 format produced by
-- com.acme.cmdb.security.PasswordHasher: pbkdf2$<iterations>$<saltB64>$<hashB64>.
-- Seed accounts are development credentials and must be rotated in production.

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
  actor_type  VARCHAR(16)  NOT NULL DEFAULT 'user',      -- user/api/agent/system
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

CREATE INDEX idx_audit_created ON audit_log(created_at DESC);
CREATE INDEX idx_audit_actor  ON audit_log(actor, created_at DESC);
CREATE INDEX idx_audit_action ON audit_log(action, created_at DESC);
CREATE INDEX idx_audit_object ON audit_log(object_type, object_id);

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

-- ---------------------------------------------------------------------------
-- Seed permissions, built-in roles and development users.
-- ---------------------------------------------------------------------------
INSERT INTO permission (code, name, resource, action) VALUES
  ('ci:read',            '查看 CI',       'ci',         'read'),
  ('ci:write',           '编辑 CI',       'ci',         'write'),
  ('ci:sensitive:read',  '查看敏感字段',  'ci',         'sensitive_read'),
  ('model:read',         '查看模型',      'model',      'read'),
  ('model:write',        '维护模型',      'model',      'write'),
  ('discovery:read',     '查看采集',      'discovery',  'read'),
  ('discovery:write',    '配置采集',      'discovery',  'write'),
  ('inventory:read',     '导出 Inventory','inventory',  'read'),
  ('audit:read',         '查看审计',      'audit',      'read'),
  ('dashboard:read',     '查看总览',      'dashboard',  'read');

INSERT INTO role (code, name, builtin, description) VALUES
  ('admin',      '管理员', TRUE, '全部权限，含敏感字段与审计'),
  ('maintainer', '运维工程师', TRUE, '维护 CI、模型与采集配置'),
  ('viewer',     '只读用户', TRUE, '只读访问，敏感字段脱敏');

INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id FROM role r JOIN permission p ON
  (r.code = 'admin')
  OR (r.code = 'maintainer' AND p.code IN
      ('ci:read', 'ci:write', 'model:read', 'model:write', 'discovery:read',
       'discovery:write', 'inventory:read', 'dashboard:read'))
  OR (r.code = 'viewer' AND p.code IN
      ('ci:read', 'model:read', 'discovery:read', 'inventory:read', 'dashboard:read'));

INSERT INTO app_user (username, password_hash, display_name, email, source, status) VALUES
  ('admin',    'pbkdf2$120000$V9GbgrNxh8DHfvjp2gYQiQ==$49/jxb3b/hjoUccqRfpSPifTXr9BwhQc+JZAs2uujLo=',
   '平台管理员', 'admin@example.com',    'local', 'active'),
  ('operator', 'pbkdf2$120000$62FfTgV5SGA4c/KYYxfNOw==$5VvmxHIrpn3K/Kn5SqcKMHRX6GD794EXBA2FX2ba1Hg=',
   '运维工程师', 'operator@example.com', 'local', 'active'),
  ('viewer',   'pbkdf2$120000$uMwqJpvLFYB2SXWXUzSi3A==$QLwRfhPDH36PtRkeb1Hs5y8Zjxr2SSHXOdJMNyPsuh0=',
   '只读账号',   'viewer@example.com',   'local', 'active');

INSERT INTO user_role (user_id, role_id)
SELECT u.id, r.id FROM app_user u JOIN role r ON
  (u.username = 'admin'    AND r.code = 'admin')
  OR (u.username = 'operator' AND r.code = 'maintainer')
  OR (u.username = 'viewer'   AND r.code = 'viewer');