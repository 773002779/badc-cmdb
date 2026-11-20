-- V2: configurable meta model (ci_type / attr_def / rel_type / model_version)
-- plus the reference data required by every later module.
-- DDL mirrors docs/design/2026-10-19-cmdb-detailed-design-db.md section 2.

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

-- ---------------------------------------------------------------------------
-- Reference data: 30 CI types (requirements 8.2 / design section 14).
-- ---------------------------------------------------------------------------
INSERT INTO ci_type (code, name, level, description) VALUES
  ('business_line',  '业务线',   1, '业务归属的顶级单元'),
  ('system',         '系统',     1, '业务线下的系统'),
  ('module',         '模块',     1, '系统下的功能模块'),
  ('application',    '应用',     1, '可部署的应用单元'),
  ('service',        '服务',     1, '对外提供的业务服务'),
  ('environment',    '环境',     1, 'prod / staging / test / dev'),
  ('cloud_host',     '云主机',   1, '华为云 ECS / 阿里云 ECS / 腾讯云 CVM'),
  ('bare_metal',     '裸金属',   1, '华为云 BMS / 阿里云裸金属 / 腾讯云黑石'),
  ('k8s_cluster',    '容器集群', 1, '华为云 CCE / 阿里云 ACK / 腾讯云 TKE'),
  ('k8s_node',       '容器节点', 1, 'Kubernetes 节点'),
  ('k8s_workload',   '工作负载', 1, 'Kubernetes Deployment/StatefulSet/DaemonSet/Job/CronJob'),
  ('k8s_pod',        'Pod',      2, 'Kubernetes Pod（继承自 k8s_workload）'),
  ('function',       '函数',     1, '华为云 FunctionGraph / 阿里云 FC / 腾讯云 SCF'),
  ('vpc',            'VPC',      1, '虚拟私有网络'),
  ('subnet',         '子网',     1, '华为云 Subnet / 阿里云 VSwitch / 腾讯云 Subnet'),
  ('load_balancer',  '负载均衡', 1, '华为云 ELB / 阿里云 SLB / 腾讯云 CLB'),
  ('eip',            '弹性IP',   1, '公网弹性 IP'),
  ('nat',            'NAT',      1, 'NAT 网关'),
  ('security_group', '安全组',   1, '安全组规则'),
  ('dns',            '域名',     1, '域名与解析记录'),
  ('cloud_disk',     '云硬盘',   1, '华为云 EVS / 阿里云云盘 / 腾讯云 CBS'),
  ('object_storage', '对象存储', 1, '华为云 OBS / 阿里云 OSS / 腾讯云 COS'),
  ('file_storage',   '文件存储', 1, '华为云 SFS / 阿里云 NAS / 腾讯云 CFS'),
  ('rds',            'RDS',      1, '关系型数据库'),
  ('redis',          'Redis',    1, '缓存实例'),
  ('mongodb',        'MongoDB',  1, '文档数据库实例'),
  ('message_queue',  '消息队列', 1, 'Kafka / RocketMQ / CKafka / TDMQ'),
  ('api_gateway',    'API网关',  1, 'API 网关实例'),
  ('certificate',    '证书',     1, 'SSL 证书'),
  ('waf',            'WAF',      1, 'Web 应用防火墙');

-- k8s_pod inherits every attribute of k8s_workload and may override them.
UPDATE ci_type
   SET parent_id = (SELECT id FROM ci_type WHERE code = 'k8s_workload'),
       level = 2
 WHERE code = 'k8s_pod';

-- ---------------------------------------------------------------------------
-- Reference data: attribute definitions for the most used types.
-- ---------------------------------------------------------------------------
INSERT INTO attr_def (ci_type_id, code, name, data_type, required, enum_values,
                      default_value, validator, sensitive, authority, searchable,
                      sort_no, description)
SELECT t.id, a.code, a.name, a.data_type, a.required::boolean,
       a.enum_values::jsonb, a.default_value::jsonb, a.validator,
       a.sensitive::boolean, a.authority, a.searchable::boolean,
       a.sort_no::int, a.description
  FROM (VALUES
    ('business_line', 'owner',        '负责人',   'string',   TRUE,  NULL, NULL, NULL, FALSE, 'manual', TRUE,  10, '业务线负责人'),
    ('business_line', 'biz_level',    '业务等级', 'enum',     TRUE,  '["L1","L2","L3","L4"]', NULL, NULL, FALSE, 'manual', TRUE, 20, 'L1 最高'),
    ('business_line', 'cost_center',  '成本中心', 'string',   FALSE, NULL, NULL, NULL, FALSE, 'manual', FALSE, 30, NULL),

    ('system', 'owner',        '负责人',   'string', TRUE,  NULL, NULL, NULL, FALSE, 'manual', TRUE,  10, NULL),
    ('system', 'system_code',  '系统编码', 'string', TRUE,  NULL, NULL, '^[A-Za-z][A-Za-z0-9_-]*$', FALSE, 'manual', TRUE, 20, NULL),
    ('system', 'sla_level',    'SLA 等级', 'enum',   FALSE, '["99.9","99.95","99.99"]', NULL, NULL, FALSE, 'manual', FALSE, 30, NULL),

    ('module', 'owner', '负责人', 'string', FALSE, NULL, NULL, NULL, FALSE, 'manual', TRUE, 10, NULL),

    ('application', 'app_code',  '应用编码', 'string', TRUE,  NULL, NULL, '^[A-Za-z][A-Za-z0-9_-]*$', FALSE, 'manual', TRUE,  10, NULL),
    ('application', 'owner',     '负责人',   'string', TRUE,  NULL, NULL, NULL, FALSE, 'manual', TRUE,  20, NULL),
    ('application', 'language',  '开发语言', 'enum',   FALSE, '["java","go","python","node","other"]', NULL, NULL, FALSE, 'manual', FALSE, 30, NULL),

    ('service', 'service_code', '服务编码', 'string', TRUE,  NULL, NULL, '^[A-Za-z][A-Za-z0-9_-]*$', FALSE, 'manual', TRUE,  10, NULL),
    ('service', 'owner',        '负责人',   'string', TRUE,  NULL, NULL, NULL, FALSE, 'manual', TRUE,  20, NULL),
    ('service', 'sla_level',    'SLA 等级', 'enum',   FALSE, '["99.9","99.95","99.99"]', NULL, NULL, FALSE, 'manual', FALSE, 30, NULL),

    ('environment', 'env_code', '环境编码', 'enum',   TRUE,  '["prod","staging","test","dev"]', NULL, NULL, FALSE, 'manual', TRUE, 10, NULL),
    ('environment', 'region',   '地域',     'string', FALSE, NULL, NULL, NULL, FALSE, 'manual', TRUE, 20, NULL),

    ('cloud_host', 'instance_id', '实例 ID',  'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, '云厂商唯一实例 ID'),
    ('cloud_host', 'spec',        '规格',     'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 20, NULL),
    ('cloud_host', 'image',       '镜像',     'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 30, NULL),
    ('cloud_host', 'status',      '状态',     'enum',   FALSE, '["running","stopped","error"]', NULL, NULL, FALSE, 'cloud_api', TRUE, 40, NULL),
    ('cloud_host', 'private_ip',  '私网 IP',  'string', FALSE, NULL, NULL, '^(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(\.(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}$', FALSE, 'cloud_api', TRUE, 50, NULL),
    ('cloud_host', 'public_ip',   '公网 IP',  'string', FALSE, NULL, NULL, '^(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(\.(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}$', FALSE, 'cloud_api', TRUE, 60, NULL),
    ('cloud_host', 'zone',        '可用区',   'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 70, NULL),
    ('cloud_host', 'tags',        '标签',     'json',   FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 80, NULL),

    ('bare_metal', 'instance_id', '实例 ID', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('bare_metal', 'spec',        '规格',    'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 20, NULL),
    ('bare_metal', 'status',      '状态',    'enum',   FALSE, '["running","stopped","error"]', NULL, NULL, FALSE, 'cloud_api', TRUE, 30, NULL),

    ('k8s_cluster', 'cluster_id',   '集群 ID',   'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('k8s_cluster', 'version',      '版本',      'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 20, NULL),
    ('k8s_cluster', 'network_mode', '网络模式',  'enum',   FALSE, '["overlay","underlay","vpc"]', NULL, NULL, FALSE, 'cloud_api', FALSE, 30, NULL),
    ('k8s_cluster', 'node_count',   '节点数',    'int',    FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 40, NULL),

    ('k8s_node', 'node_name', '节点名', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'agent', TRUE,  10, NULL),
    ('k8s_node', 'ip',        'IP',     'string', FALSE, NULL, NULL, '^(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(\.(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}$', FALSE, 'agent', TRUE, 20, NULL),
    ('k8s_node', 'spec',      '规格',   'string', FALSE, NULL, NULL, NULL, FALSE, 'agent', FALSE, 30, NULL),
    ('k8s_node', 'status',    '状态',   'enum',   FALSE, '["ready","not_ready","unknown"]', NULL, NULL, FALSE, 'agent', TRUE, 40, NULL),

    ('k8s_workload', 'namespace', '命名空间', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'agent', TRUE,  10, NULL),
    ('k8s_workload', 'kind',      '负载类型', 'enum',   TRUE,  '["Deployment","StatefulSet","DaemonSet","Job","CronJob"]', NULL, NULL, FALSE, 'agent', TRUE, 20, NULL),
    ('k8s_workload', 'replicas',  '副本数',   'int',    FALSE, NULL, NULL, NULL, FALSE, 'agent', FALSE, 30, NULL),
    ('k8s_workload', 'image',     '镜像',     'string', FALSE, NULL, NULL, NULL, FALSE, 'agent', FALSE, 40, NULL),

    ('k8s_pod', 'pod_uid',   'Pod UID', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'agent', TRUE,  10, NULL),
    ('k8s_pod', 'ip',        'Pod IP',  'string', FALSE, NULL, NULL, '^(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(\.(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}$', FALSE, 'agent', TRUE, 20, NULL),
    ('k8s_pod', 'phase',     '阶段',    'enum',   FALSE, '["Pending","Running","Succeeded","Failed","Unknown"]', NULL, NULL, FALSE, 'agent', TRUE, 30, NULL),
    ('k8s_pod', 'node_name', '节点名',  'string', FALSE, NULL, NULL, NULL, FALSE, 'agent', TRUE, 40, NULL),

    ('function', 'function_name', '函数名',   'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('function', 'runtime',       '运行时',   'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 20, NULL),
    ('function', 'trigger_type',  '触发器',   'enum',   FALSE, '["http","timer","queue","event"]', NULL, NULL, FALSE, 'cloud_api', FALSE, 30, NULL),

    ('vpc', 'vpc_id', 'VPC ID', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('vpc', 'cidr',   '网段',   'string', TRUE,  NULL, NULL, '^(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(\.(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}/(3[0-2]|[12]?[0-9])$', FALSE, 'cloud_api', TRUE, 20, NULL),
    ('vpc', 'region', '地域',   'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', TRUE, 30, NULL),

    ('subnet', 'subnet_id', '子网 ID', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('subnet', 'cidr',      '网段',    'string', TRUE,  NULL, NULL, '^(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(\.(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}/(3[0-2]|[12]?[0-9])$', FALSE, 'cloud_api', TRUE, 20, NULL),
    ('subnet', 'zone',      '可用区',  'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 30, NULL),
    ('subnet', 'vpc_id',    'VPC ID',  'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', TRUE, 40, NULL),

    ('load_balancer', 'lb_id',     '实例 ID', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('load_balancer', 'vip',       'VIP',     'string', FALSE, NULL, NULL, '^(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(\.(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}$', FALSE, 'cloud_api', TRUE, 20, NULL),
    ('load_balancer', 'listeners', '监听',    'json',   FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 30, NULL),

    ('eip', 'eip_id',   '实例 ID', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('eip', 'address',  '地址',    'string', TRUE,  NULL, NULL, '^(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(\.(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}$', FALSE, 'cloud_api', TRUE, 20, NULL),
    ('eip', 'bound_to', '绑定对象', 'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', TRUE, 30, NULL),

    ('nat', 'nat_id',    '实例 ID', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE, 10, NULL),
    ('nat', 'subnet_id', '子网 ID', 'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', TRUE, 20, NULL),

    ('security_group', 'sg_id', '安全组 ID', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('security_group', 'rules', '规则',      'json',   FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 20, NULL),

    ('dns', 'domain',      '域名',     'string', TRUE,  NULL, NULL, '^[A-Za-z0-9.-]+\.[A-Za-z]{2,}$', FALSE, 'cloud_api', TRUE,  10, NULL),
    ('dns', 'record_type', '记录类型', 'enum',   FALSE, '["A","AAAA","CNAME","MX","TXT"]', NULL, NULL, FALSE, 'cloud_api', FALSE, 20, NULL),

    ('cloud_disk', 'disk_id',     '盘 ID',   'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('cloud_disk', 'size_gb',     '容量(GB)', 'int',   TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 20, NULL),
    ('cloud_disk', 'disk_type',   '盘类型',  'enum',   FALSE, '["ssd","sas","sata","essd"]', NULL, NULL, FALSE, 'cloud_api', FALSE, 30, NULL),
    ('cloud_disk', 'mount_point', '挂载点',  'string', FALSE, NULL, NULL, NULL, FALSE, 'agent', TRUE, 40, NULL),

    ('object_storage', 'bucket', 'Bucket', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('object_storage', 'region', '地域',   'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', TRUE, 20, NULL),
    ('object_storage', 'acl',    '权限',   'enum',   FALSE, '["private","public-read","public-read-write"]', NULL, NULL, FALSE, 'cloud_api', FALSE, 30, NULL),

    ('file_storage', 'fs_id',     '文件系统 ID', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('file_storage', 'protocol',  '协议',        'enum',   FALSE, '["nfs","cifs"]', NULL, NULL, FALSE, 'cloud_api', FALSE, 20, NULL),
    ('file_storage', 'capacity_gb', '容量(GB)',  'int',    FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 30, NULL),

    ('rds', 'instance_id',    '实例 ID',  'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('rds', 'engine',         '引擎',     'enum',   TRUE,  '["mysql","postgresql","sqlserver","mariadb"]', NULL, NULL, FALSE, 'cloud_api', TRUE, 20, NULL),
    ('rds', 'engine_version', '引擎版本', 'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 30, NULL),
    ('rds', 'spec',           '规格',     'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 40, NULL),
    ('rds', 'endpoint',       '连接地址', 'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', TRUE, 50, NULL),
    ('rds', 'port',           '端口',     'int',    FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 60, NULL),

    ('redis', 'instance_id',    '实例 ID',  'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('redis', 'engine_version', '引擎版本', 'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 20, NULL),
    ('redis', 'spec',           '规格',     'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 30, NULL),
    ('redis', 'endpoint',       '连接地址', 'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', TRUE, 40, NULL),
    ('redis', 'port',           '端口',     'int',    FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 50, NULL),

    ('mongodb', 'instance_id',    '实例 ID',  'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('mongodb', 'engine_version', '引擎版本', 'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 20, NULL),
    ('mongodb', 'endpoint',       '连接地址', 'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', TRUE, 30, NULL),
    ('mongodb', 'port',           '端口',     'int',    FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 40, NULL),

    ('message_queue', 'instance_id', '实例 ID', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('message_queue', 'engine',      '引擎',    'enum',   TRUE,  '["kafka","rocketmq","tdmq"]', NULL, NULL, FALSE, 'cloud_api', TRUE, 20, NULL),
    ('message_queue', 'topic_count', 'Topic 数', 'int',  FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 30, NULL),
    ('message_queue', 'endpoint',    '连接地址', 'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', TRUE, 40, NULL),

    ('api_gateway', 'instance_id', '实例 ID', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('api_gateway', 'group_name',  '分组',    'string', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 20, NULL),
    ('api_gateway', 'route_count', '路由数',  'int',    FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 30, NULL),

    ('certificate', 'domain',     '域名',     'string',   TRUE,  NULL, NULL, '^[A-Za-z0-9.-]+\.[A-Za-z]{2,}$', FALSE, 'cloud_api', TRUE,  10, NULL),
    ('certificate', 'expires_at', '到期时间', 'datetime', FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', TRUE, 20, NULL),
    ('certificate', 'issuer',     '颁发者',   'string',   FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 30, NULL),

    ('waf', 'instance_id',       '实例 ID', 'string', TRUE,  NULL, NULL, NULL, FALSE, 'cloud_api', TRUE,  10, NULL),
    ('waf', 'protected_domains', '防护域名', 'json',   FALSE, NULL, NULL, NULL, FALSE, 'cloud_api', FALSE, 20, NULL)
  ) AS a(type_code, code, name, data_type, required, enum_values, default_value,
         validator, sensitive, authority, searchable, sort_no, description)
  JOIN ci_type t ON t.code = a.type_code;

-- ---------------------------------------------------------------------------
-- Reference data: the 11 relation types (requirements 8.3).
-- src_type_id / dst_type_id stay NULL, which means "any CI type".
-- ---------------------------------------------------------------------------
INSERT INTO rel_type (code, name, direction, cardinality, impact_edge, weight, description) VALUES
  ('CONTAINS',     '包含',           'OUT',  'N:N', TRUE,  1.0, '业务线包含系统、系统包含模块、模块包含服务/应用'),
  ('RUNS_ON',      '运行于',         'OUT',  'N:N', TRUE,  1.0, '应用/容器运行于主机或节点'),
  ('DEPLOYS',      '部署',           'OUT',  'N:N', TRUE,  1.0, '工作负载部署镜像、发布单元部署应用'),
  ('CONNECTS_TO',  '连接',           'BOTH', 'N:N', TRUE,  1.0, '网络连接（LB→后端、应用→数据库、主机→中间件）'),
  ('DEPENDS_ON',   '依赖',           'OUT',  'N:N', TRUE,  1.0, '服务依赖服务、应用依赖中间件'),
  ('CALLS',        '调用',           'OUT',  'N:N', TRUE,  1.0, '服务间调用（调用链预留）'),
  ('MOUNTS',       '挂载',           'OUT',  'N:N', TRUE,  1.0, '主机挂载云硬盘/文件存储'),
  ('PROTECTED_BY', '受保护于',       'OUT',  'N:N', FALSE, 1.0, '资源受安全组/WAF 保护（展示用）'),
  ('RESOLVES_TO',  '解析到',         'OUT',  'N:N', TRUE,  1.0, '域名解析到 IP/负载均衡'),
  ('BELONGS_TO',   '归属于',         'OUT',  'N:N', FALSE, 1.0, '资源归属于云账号/项目/标签（归属用）'),
  ('SYNCED_FROM',  '数据来源',       'OUT',  'N:N', FALSE, 1.0, '数据来源标记（血缘用）');

-- ---------------------------------------------------------------------------
-- Initial published model version snapshot.
-- ---------------------------------------------------------------------------
INSERT INTO model_version (version, snapshot, status, published_by, published_at, remark)
SELECT 1,
       jsonb_build_object(
         'ciTypes', (SELECT jsonb_agg(jsonb_build_object('code', code, 'name', name, 'parentCode', parent_code)
                                      ORDER BY id)
                       FROM (SELECT c.id, c.code, c.name, p.code AS parent_code
                               FROM ci_type c LEFT JOIN ci_type p ON p.id = c.parent_id) s),
         'relTypes', (SELECT jsonb_agg(jsonb_build_object('code', code, 'name', name,
                                                          'direction', direction,
                                                          'cardinality', cardinality,
                                                          'impactEdge', impact_edge)
                                       ORDER BY id)
                        FROM rel_type)
       ),
       'published', 'system', now(), 'initial meta model seed';