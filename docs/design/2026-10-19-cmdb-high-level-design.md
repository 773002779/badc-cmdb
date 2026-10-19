# 企业级 CMDB 概要设计

| 项目 | 内容 |
|---|---|
| 文档版本 | V1.0（评审稿） |
| 编制日期 | 2026-10-19 |
| 对应需求 | 《企业级 CMDB 系统需求文档》V1.0 |
| 设计范围 | 模块划分、数据架构、接口设计、关键流程、部署设计 |
| 目标读者 | 架构师、开发、测试、DBA、运维、安全 |

**修订记录**

| 版本 | 日期 | 说明 |
|---|---|---|
| V1.0 | 2026-10-19 | 首版，覆盖需求文档全部 P0/P1 条目的实现方案 |

---

## 0. 设计摘要

一句话：**一个模块化单体（Spring Boot）+ 一组独立采集器 + 一个主机 Agent + 一个前端**，以 PostgreSQL 为权威数据源、Neo4j 为关系投影、Kafka 为事件总线，用统一的写入通道保证“任何来源的数据都走同一套校验、调和与审计”。

三个最重要的设计取舍：

1. **不上微服务**。7–9 人团队、5–6 个月、10 万级 CI，微服务带来的分布式事务、链路排查、部署编排成本远大于收益。用模块化单体 + 明确模块边界（禁止跨模块直接访问表）保留未来拆分可能。
2. **PostgreSQL 是唯一权威源，图库是投影**。所有事务写 PG，通过 outbox → Kafka → 投影器同步到 Neo4j；图库可随时从 PG 全量重建。这样避免“双写谁为准”的长期扯皮。
3. **所有写入收敛到一个 CI Write Service**。云采集、Agent、Excel 导入、人工、开放 API 全部调用同一写入通道，校验、权威源、锁定字段、幂等、审计只实现一次。

---

## 1. 设计目标与约束

| 编号 | 目标/约束 | 设计响应 |
|---|---|---|
| C1 | 10 万 CI、100 万关系、100 事件/秒 | 单表千万级以内用 PG 足够；图查询下沉 Neo4j；事件走 Kafka 分区 |
| C2 | 点查 P95 ≤200ms、关键 API ≤500ms | 详情读 PG + Redis 缓存；列表走覆盖索引；禁止同步大图查询 |
| C3 | 影响分析 P95 ≤3 分钟 | 异步任务 + 图遍历上限 + 结果缓存 + 进度反馈 |
| C4 | 云事件 60 秒内可见 | 事件通道独立于全量任务；单资源增量拉取；端到端埋点 |
| C5 | Java 技术栈、K8s 部署 | Spring Boot 3 / Java 17；Helm 交付；无状态服务水平扩展 |
| C6 | 单租户 + RBAC | `tenant_id` 全表预留、默认 `default`；权限拦截器统一注入 |
| C7 | 本期不集成外部系统 | 只做 REST/Webhook/Kafka/MCP 出口，不写适配器 |
| C8 | 可接受开源二次开发 | 自研核心；开源仅作参考与组件复用（详见 2.5） |
| C9 | 等保三级 | 审计哈希链、字段级权限、传输/存储加密、最小权限 |

---

## 2. 总体架构

### 2.1 架构形态

```
                    ┌─────────────┐
   浏览器 ──────────▶│  cmdb-web   │  Vue3 静态资源（Ingress/Nginx）
                    └──────┬──────┘
                           │ /api
                    ┌──────▼──────────────────────────────┐
                    │           cmdb-server               │
                    │  （模块化单体，无状态，N 副本）      │
                    │  model │ ci │ relation │ graph      │
                    │  discovery │ reconcile │ quality    │
                    │  service-view │ impact │ openapi    │
                    │  ai │ security │ admin              │
                    └───┬────────┬─────────┬───────┬──────┘
                        │        │         │       │
              ┌─────────▼──┐ ┌───▼────┐ ┌──▼───┐ ┌─▼─────────┐
              │ PostgreSQL │ │ Neo4j  │ │Redis │ │  Kafka    │
              │ 权威数据源 │ │ 图投影 │ │缓存  │ │ 事件总线  │
              └────────────┘ └────────┘ └──────┘ └─────┬─────┘
                        ▲                              │
                        │ 写                            │ 订阅
              ┌─────────┴──────────┐          ┌────────▼─────────┐
              │  cmdb-collector    │          │  下游/Webhook    │
              │ （云采集，按账号分片）│         └──────────────────┘
              └─────────┬──────────┘
                        │ 云 API / 事件订阅
              ┌─────────▼──────────┐        ┌──────────────────┐
              │ 华为云/阿里云/腾讯云 │        │ cmdb-agent（Go） │
              └────────────────────┘        │ 主机/中间件采集   │
                                            └──────────────────┘
```

### 2.2 部署单元

| 单元 | 形态 | 副本 | 职责 | 扩展方式 |
|---|---|---|---|---|
| cmdb-server | Spring Boot Jar | 3 | 模型、CI、关系、服务、质量、影响分析、API、审计 | HPA 按 CPU/QPS |
| cmdb-collector | Spring Boot Jar（独立启动类） | 2–4 | 云 API 采集、事件消费、对账 | 按云账号/区域分片 |
| cmdb-agent | Go 二进制 | 每核心主机 1（首期 500–2000 台） | 主机/进程/端口/连接采集 | 随主机部署，按批次灰度 |
| cmdb-web | 静态资源 | 2 | 前端 | CDN/Ingress |
| PostgreSQL | 主备 | 1 主 1 备 | 权威数据 | 垂直扩容 + 读副本（可选） |
| Neo4j | 单机/因果集群 | 1（起步） | 图查询 | 后期集群 |
| Redis | 主从 | 3（哨兵） | 缓存/锁/限流 | 垂直 |
| Kafka | 3 broker | 3 | 事件总线 | 分区扩容 |

### 2.3 技术栈

| 类别 | 选型 | 版本基线 |
|---|---|---|
| 运行时 | OpenJDK | 17（LTS） |
| 框架 | Spring Boot / Spring Security / Spring Data JDBC | 3.2.x |
| 持久层 | MyBatis-Plus 或 Spring Data JDBC（二选一，建议 MyBatis-Plus） | — |
| 迁移 | Flyway | 9.x |
| 图库 | Neo4j Java Driver | 5.x |
| 消息 | Kafka Client | 3.x |
| 缓存 | Lettuce | 6.x |
| 调度 | 自研调度表 + ShedLock（不用 Quartz 集群） | — |
| 前端 | Vue 3 + TypeScript + Vite + AntV G6 + ECharts + Arco Design | — |
| 契约 | springdoc-openapi（OpenAPI 3.1） | — |
| 测试 | JUnit 5 + Testcontainers | — |
| 观测 | Micrometer + Prometheus + OpenTelemetry | — |

### 2.4 关键设计决策（ADR 摘要）

| 编号 | 决策 | 备选 | 理由 |
|---|---|---|---|
| ADR-01 | 模块化单体，采集器独立部署 | 微服务 / 纯单体 | 团队规模与交付周期；采集器有独立网络与扩缩容需求 |
| ADR-02 | PG 权威、Neo4j 投影 | 图库权威 / 双写 | 事务一致性、可重建、降低图库故障影响 |
| ADR-03 | 统一写入通道 | 各来源直写 | 校验/权威源/审计只实现一次 |
| ADR-04 | Outbox + Kafka 最终一致 | 事务消息 / CDC | 实现简单、可重放；无需引入 Debezium |
| ADR-05 | 属性 JSONB 当前值 + 变更行历史 | 纯 EAV | 读性能好；历史按需查询 |
| ADR-06 | 搜索用 PG trigram，不引入 ES | OpenSearch | 10 万级足够；少一个运维组件 |
| ADR-07 | 影响分析异步任务 | 同步查询 | 3 分钟指标本身即异步；避免拖垮在线接口 |
| ADR-08 | 审计哈希链 + 月分区 | 仅日志文件 | 防篡改、可检索、可归档 |
| ADR-09 | Agent 用 Go，首期仅核心主机 | Java / 纯 SSH 扫描 | 已确认：Go 资源占用低、单二进制分发；核心主机优先可控制运维风险，验证后再扩全量 |
| ADR-10 | tenant_id 预留不启用 | 立即多租户 | 需求明确不隔离 |

---

## 3. 模块划分

### 3.1 代码结构

```
cmdb/
├── pom.xml
├── cmdb-common/          工具、错误码、统一响应、审计注解、租户上下文
├── cmdb-model/           元模型：CIType/AttrDef/RelType 定义、校验、版本
├── cmdb-core/            CI、关系、标签、生命周期、统一写入服务
├── cmdb-graph/           Neo4j 访问、投影器、拓扑/路径/影响分析算法
├── cmdb-discovery/       云账号、采集任务、调度、连接器 SPI、对账
│   ├── connector-huawei/
│   ├── connector-aliyun/
│   ├── connector-tencent/
│   └── connector-k8s/
├── cmdb-reconcile/       唯一键、权威源、冲突队列、合并/拆分
├── cmdb-quality/         规则引擎、评分、治理任务
├── cmdb-service-view/    业务线/系统/模块/应用/服务、服务蓝图
├── cmdb-openapi/         REST 控制器、Webhook 分发、Kafka 发布、Ansible Inventory
├── cmdb-ai/              上下文包、MCP Server、向量检索（P2）
├── cmdb-security/        认证、RBAC、字段级权限、审计
├── cmdb-admin/           用户、角色、字典、系统配置
├── cmdb-boot/            启动模块、配置、健康检查
├── cmdb-collector/       采集器独立启动模块（复用 discovery）
├── cmdb-web/             前端工程
└── agent/                Go Agent（独立构建）
```

### 3.2 模块职责与依赖规则

| 模块 | 职责 | 允许依赖 |
|---|---|---|
| common | 基础类型、错误码、工具 | 无 |
| model | 元模型读写与校验 | common |
| core | CI/关系主数据、写入服务 | common, model, reconcile(SPI) |
| graph | 图投影与查询 | common, core(事件) |
| discovery | 采集编排、连接器 | common, core(写入), model |
| reconcile | 冲突检测与裁决 | common, model |
| quality | 规则执行、评分 | common, core(只读) |
| service-view | 业务服务与蓝图 | common, core(只读) |
| openapi | 对外接口 | 所有业务模块（只调服务，不调 Mapper） |
| ai | 上下文与 MCP | core/graph/service-view（只读） |
| security | 认证授权审计 | common |
| admin | 管理配置 | common, security |

**硬规则**：模块之间只能通过 Service 接口调用，禁止跨模块注入 Mapper、禁止跨模块直接写对方的表。用 ArchUnit 做编译期检查。

### 3.3 数据访问边界

- `cmdb-core` 拥有 `ci`、`ci_attr_version`、`relation`、`ci_history` 的写权限。
- `cmdb-model` 拥有 `ci_type`、`attr_def`、`rel_type` 的写权限。
- `cmdb-quality` 只读 CI，写 `quality_issue`、`quality_score`。
- 其他模块一律通过 core 的写服务修改 CI。

---

## 4. 数据架构

### 4.1 存储分工

| 存储 | 存什么 | 不存什么 |
|---|---|---|
| PostgreSQL | 元模型、CI 当前值、属性变更历史、关系、业务服务、采集配置、质量、基线、影响任务、审计、用户权限、outbox | 大图遍历结果、原始云 API 响应（落 MinIO） |
| Neo4j | CI 节点、关系边、图索引 | 属性全量、历史版本、审计 |
| Redis | CI 详情缓存、拓扑短缓存、任务进度、限流计数、分布式锁 | 权威数据 |
| Kafka | 领域事件、采集事件、质量事件 | 大对象（只放 ID 与摘要） |
| MinIO | 导出文件、导入原件、云 API 原始快照、审计归档 | — |

### 4.2 一致性策略

```
写请求 → 校验 → 事务{ 写 ci/relation + 写 outbox } → 提交
                                        │
                                  outbox poller
                                        │
                                     Kafka
                          ┌─────────────┼─────────────┐
                    图投影器        Webhook 分发    下游订阅
```

- **事务内**只写 PG（含 outbox），保证业务数据与事件同生共死。
- **投递语义**：outbox poller 至少一次投递；消费者按 `event_id` 幂等。
- **图投影**：`MERGE` 节点/边，带 `version` 防止旧事件覆盖新状态；删除用软删标记 + 定期清理。
- **一致性窗口**：正常 <2 秒；Kafka 积压时降级为“图查询返回 `stale=true`”，前端提示。
- **重建**：提供 `graph-rebuild` 任务，从 PG 全量重放；重建期间图库双写不可用，查询走 PG 兜底（仅 1 跳）。

### 4.3 核心表设计（PostgreSQL）

> 以下为关键列与索引，完整 DDL 在详细设计阶段给出；所有表含 `created_at`、`updated_at`，审计字段略。

**元模型**

```sql
CREATE TABLE ci_type (
  id            BIGSERIAL PRIMARY KEY,
  code          VARCHAR(64) NOT NULL UNIQUE,      -- host / k8s_pod / rds
  name          VARCHAR(128) NOT NULL,
  parent_id     BIGINT REFERENCES ci_type(id),
  enabled       BOOLEAN NOT NULL DEFAULT TRUE,
  schema_version INT NOT NULL DEFAULT 1,
  icon          VARCHAR(64)
);

CREATE TABLE attr_def (
  id            BIGSERIAL PRIMARY KEY,
  ci_type_id    BIGINT NOT NULL REFERENCES ci_type(id),
  code          VARCHAR(64) NOT NULL,
  name          VARCHAR(128) NOT NULL,
  data_type     VARCHAR(16) NOT NULL,             -- string/int/bool/datetime/enum/json
  required      BOOLEAN NOT NULL DEFAULT FALSE,
  enum_values   JSONB,
  default_value JSONB,
  validator     VARCHAR(256),                     -- 正则或表达式
  sensitive     BOOLEAN NOT NULL DEFAULT FALSE,
  authority     VARCHAR(32) NOT NULL DEFAULT 'cloud_api', -- cloud_api/agent/manual/import
  sort_no       INT NOT NULL DEFAULT 0,
  UNIQUE (ci_type_id, code)
);

CREATE TABLE rel_type (
  id            BIGSERIAL PRIMARY KEY,
  code          VARCHAR(64) NOT NULL UNIQUE,      -- RUNS_ON / CONNECTS_TO
  name          VARCHAR(128) NOT NULL,
  src_type_id   BIGINT REFERENCES ci_type(id),    -- NULL 表示任意
  dst_type_id   BIGINT REFERENCES ci_type(id),
  direction     VARCHAR(8) NOT NULL DEFAULT 'OUT',-- OUT/IN/BOTH
  impact_edge   BOOLEAN NOT NULL DEFAULT TRUE,
  weight        NUMERIC(4,2) NOT NULL DEFAULT 1.0
);
```

**CI 主数据**

```sql
CREATE TABLE ci (
  id            UUID PRIMARY KEY,
  tenant_id     VARCHAR(32) NOT NULL DEFAULT 'default',
  type_id       BIGINT NOT NULL REFERENCES ci_type(id),
  name          VARCHAR(256) NOT NULL,
  unique_key    VARCHAR(512) NOT NULL,
  status        VARCHAR(16) NOT NULL DEFAULT 'in_use', -- plan/in_use/maintain/idle/offline/archived/deleted
  env           VARCHAR(16),
  owner_id      BIGINT,
  quality_score SMALLINT,
  confidence    NUMERIC(3,2) NOT NULL DEFAULT 1.0,
  source        VARCHAR(32) NOT NULL,             -- cloud_api/agent/manual/import/api
  attrs         JSONB NOT NULL DEFAULT '{}'::jsonb,
  version       BIGINT NOT NULL DEFAULT 1,
  deleted_at    TIMESTAMPTZ
);
CREATE UNIQUE INDEX uk_ci_unique ON ci(type_id, unique_key) WHERE deleted_at IS NULL;
CREATE INDEX idx_ci_type_status ON ci(type_id, status) WHERE deleted_at IS NULL;
CREATE INDEX idx_ci_owner ON ci(owner_id);
CREATE INDEX idx_ci_updated ON ci(updated_at DESC);
CREATE INDEX idx_ci_attrs ON ci USING GIN (attrs jsonb_path_ops);
CREATE INDEX idx_ci_name_trgm ON ci USING GIN (name gin_trgm_ops);

-- 属性级历史（只记录变更过的属性）
CREATE TABLE ci_attr_version (
  id          BIGSERIAL PRIMARY KEY,
  ci_id       UUID NOT NULL,
  attr_code   VARCHAR(64) NOT NULL,
  value       JSONB,
  source      VARCHAR(32) NOT NULL,
  confidence  NUMERIC(3,2),
  changed_by  VARCHAR(128),
  changed_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  request_id  VARCHAR(64)
);
CREATE INDEX idx_cav_ci ON ci_attr_version(ci_id, changed_at DESC);

CREATE TABLE ci_tag (
  ci_id UUID NOT NULL,
  key   VARCHAR(64) NOT NULL,
  value VARCHAR(256),
  PRIMARY KEY (ci_id, key)
);

CREATE TABLE ci_history (
  id          BIGSERIAL PRIMARY KEY,
  ci_id       UUID NOT NULL,
  change_type VARCHAR(16) NOT NULL,               -- create/update/delete/merge
  before_json JSONB,
  after_json  JSONB,
  operator    VARCHAR(128),
  source      VARCHAR(32),
  request_id  VARCHAR(64),
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_cih_ci ON ci_history(ci_id, created_at DESC);
```

**关系**

```sql
CREATE TABLE relation (
  id          UUID PRIMARY KEY,
  tenant_id   VARCHAR(32) NOT NULL DEFAULT 'default',
  type_id     BIGINT NOT NULL REFERENCES rel_type(id),
  src_id      UUID NOT NULL,
  dst_id      UUID NOT NULL,
  source      VARCHAR(32) NOT NULL,
  confidence  NUMERIC(3,2) NOT NULL DEFAULT 1.0,
  props       JSONB NOT NULL DEFAULT '{}'::jsonb,
  valid_from  TIMESTAMPTZ NOT NULL DEFAULT now(),
  valid_to    TIMESTAMPTZ,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uk_rel_active ON relation(type_id, src_id, dst_id) WHERE valid_to IS NULL;
CREATE INDEX idx_rel_src ON relation(src_id) WHERE valid_to IS NULL;
CREATE INDEX idx_rel_dst ON relation(dst_id) WHERE valid_to IS NULL;
```

**业务服务**

```sql
CREATE TABLE org_unit (              -- 业务线/系统/模块，同一张表用 level 区分
  id        BIGSERIAL PRIMARY KEY,
  parent_id BIGINT REFERENCES org_unit(id),
  level     VARCHAR(16) NOT NULL,    -- line/system/module
  code      VARCHAR(64) NOT NULL,
  name      VARCHAR(128) NOT NULL,
  owner_id  BIGINT,
  UNIQUE (level, code)
);

CREATE TABLE app (
  id       BIGSERIAL PRIMARY KEY,
  name     VARCHAR(128) NOT NULL,
  code     VARCHAR(64) UNIQUE,
  owner_id BIGINT,
  org_unit_id BIGINT REFERENCES org_unit(id)
);

CREATE TABLE service (
  id          BIGSERIAL PRIMARY KEY,
  code        VARCHAR(64) NOT NULL UNIQUE,
  name        VARCHAR(128) NOT NULL,
  level       VARCHAR(8) NOT NULL DEFAULT 'P2',  -- P0/P1/P2/P3
  is_core     BOOLEAN NOT NULL DEFAULT FALSE,
  biz_owner_id BIGINT,
  tech_owner_id BIGINT,
  duty_owner_id BIGINT,
  sla_json    JSONB,
  org_unit_id BIGINT REFERENCES org_unit(id)
);

CREATE TABLE service_app (
  service_id BIGINT NOT NULL REFERENCES service(id),
  app_id     BIGINT NOT NULL REFERENCES app(id),
  PRIMARY KEY (service_id, app_id)
);
```

**采集**

```sql
CREATE TABLE cloud_account (
  id            BIGSERIAL PRIMARY KEY,
  provider      VARCHAR(16) NOT NULL,             -- huawei/aliyun/tencent
  account_id    VARCHAR(64) NOT NULL,
  alias         VARCHAR(128),
  credential    TEXT NOT NULL,                    -- KMS 密文
  regions       JSONB NOT NULL,
  status        VARCHAR(16) NOT NULL DEFAULT 'active',
  last_check_at TIMESTAMPTZ,
  UNIQUE (provider, account_id)
);

CREATE TABLE collect_task (
  id            BIGSERIAL PRIMARY KEY,
  account_id    BIGINT REFERENCES cloud_account(id),
  resource_type VARCHAR(64) NOT NULL,
  mode          VARCHAR(16) NOT NULL,             -- full/incr/event
  cron_expr     VARCHAR(64),
  enabled       BOOLEAN NOT NULL DEFAULT TRUE,
  config        JSONB NOT NULL DEFAULT '{}'::jsonb,
  last_run_at   TIMESTAMPTZ
);

CREATE TABLE collect_run (
  id          BIGSERIAL PRIMARY KEY,
  task_id     BIGINT NOT NULL,
  started_at  TIMESTAMPTZ NOT NULL,
  finished_at TIMESTAMPTZ,
  status      VARCHAR(16) NOT NULL,               -- running/success/partial/failed
  stats       JSONB,                              -- {created,updated,deleted,failed}
  error       TEXT
);

CREATE TABLE collect_cursor (
  task_id       BIGINT NOT NULL,
  region        VARCHAR(32) NOT NULL,
  resource_type VARCHAR(64) NOT NULL,
  cursor        VARCHAR(256),
  updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (task_id, region, resource_type)
);
```

**调和与质量**

```sql
CREATE TABLE reconcile_conflict (
  id           UUID PRIMARY KEY,
  ci_id        UUID NOT NULL,
  attr_code    VARCHAR(64) NOT NULL,
  candidates   JSONB NOT NULL,                    -- [{source,value,confidence,at}]
  status       VARCHAR(16) NOT NULL DEFAULT 'open', -- open/resolved/ignored
  resolution   JSONB,
  resolved_by  VARCHAR(128),
  resolved_at  TIMESTAMPTZ,
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE quality_rule (
  id          BIGSERIAL PRIMARY KEY,
  code        VARCHAR(64) NOT NULL UNIQUE,
  name        VARCHAR(128) NOT NULL,
  dimension   VARCHAR(16) NOT NULL,               -- completeness/accuracy/consistency/unique/timeliness/validity
  target_type VARCHAR(64) NOT NULL,
  expr        TEXT NOT NULL,                      -- SQL/SpEL 片段
  level       VARCHAR(8) NOT NULL,                -- blocker/major/warn/info
  enabled     BOOLEAN NOT NULL DEFAULT TRUE
);

CREATE TABLE quality_issue (
  id         UUID PRIMARY KEY,
  rule_id    BIGINT NOT NULL,
  ci_id      UUID,
  level      VARCHAR(8) NOT NULL,
  detail     JSONB,
  status     VARCHAR(16) NOT NULL DEFAULT 'open', -- open/tasking/fixed/verified/closed/ignored
  task_id    UUID,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE governance_task (
  id         UUID PRIMARY KEY,
  issue_id   UUID,
  assignee   VARCHAR(128),
  status     VARCHAR(16) NOT NULL DEFAULT 'open',
  due_at     TIMESTAMPTZ,
  closed_at  TIMESTAMPTZ,
  comment    TEXT
);
```

**变更与影响**

```sql
CREATE TABLE baseline (
  id         BIGSERIAL PRIMARY KEY,
  name       VARCHAR(128) NOT NULL,
  scope      JSONB NOT NULL,                      -- {service_ids:[], type_codes:[]}
  status     VARCHAR(16) NOT NULL DEFAULT 'active',
  created_by VARCHAR(128),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE baseline_item (
  baseline_id BIGINT NOT NULL,
  ci_id       UUID NOT NULL,
  snapshot    JSONB NOT NULL,
  PRIMARY KEY (baseline_id, ci_id)
);

CREATE TABLE diff_record (
  id          BIGSERIAL PRIMARY KEY,
  baseline_id BIGINT NOT NULL,
  ci_id       UUID NOT NULL,
  diff_type   VARCHAR(16) NOT NULL,               -- added/missing/changed
  detail      JSONB NOT NULL,
  task_id     UUID,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE impact_task (
  id           UUID PRIMARY KEY,
  target_type  VARCHAR(16) NOT NULL,              -- ci/service
  target_id    VARCHAR(64) NOT NULL,
  params       JSONB NOT NULL,
  status       VARCHAR(16) NOT NULL,              -- queued/running/success/failed
  progress     SMALLINT NOT NULL DEFAULT 0,
  result       JSONB,
  error        TEXT,
  started_at   TIMESTAMPTZ,
  finished_at  TIMESTAMPTZ
);
```

**事件、审计、权限**

```sql
CREATE TABLE outbox_event (
  id             BIGSERIAL PRIMARY KEY,
  event_id       UUID NOT NULL UNIQUE,
  aggregate_type VARCHAR(32) NOT NULL,
  aggregate_id   VARCHAR(64) NOT NULL,
  event_type     VARCHAR(64) NOT NULL,
  payload        JSONB NOT NULL,
  status         VARCHAR(16) NOT NULL DEFAULT 'pending', -- pending/sent/failed
  retry_count    INT NOT NULL DEFAULT 0,
  created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  sent_at        TIMESTAMPTZ
);
CREATE INDEX idx_outbox_pending ON outbox_event(status, id) WHERE status = 'pending';

CREATE TABLE audit_log (
  id          BIGSERIAL,
  tenant_id   VARCHAR(32) NOT NULL DEFAULT 'default',
  actor       VARCHAR(128) NOT NULL,
  actor_type  VARCHAR(16) NOT NULL,               -- user/api/agent/system
  action      VARCHAR(64) NOT NULL,
  object_type VARCHAR(32),
  object_id   VARCHAR(64),
  before_json JSONB,
  after_json  JSONB,
  ip          VARCHAR(64),
  ua          VARCHAR(256),
  request_id  VARCHAR(64),
  hash_prev   CHAR(64),
  hash_self   CHAR(64) NOT NULL,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);
-- 按月建分区，保留 180 天，归档到 MinIO

CREATE TABLE app_user (
  id         BIGSERIAL PRIMARY KEY,
  username   VARCHAR(64) NOT NULL UNIQUE,
  password   VARCHAR(128),
  display    VARCHAR(128),
  source     VARCHAR(16) NOT NULL DEFAULT 'local', -- local/oidc/ldap
  status     VARCHAR(16) NOT NULL DEFAULT 'active'
);

CREATE TABLE role (
  id   BIGSERIAL PRIMARY KEY,
  code VARCHAR(64) NOT NULL UNIQUE,
  name VARCHAR(128) NOT NULL
);

CREATE TABLE permission (
  id   BIGSERIAL PRIMARY KEY,
  code VARCHAR(128) NOT NULL UNIQUE,              -- ci:read / ci:write / audit:read
  name VARCHAR(128) NOT NULL
);

CREATE TABLE role_permission (
  role_id       BIGINT NOT NULL,
  permission_id BIGINT NOT NULL,
  PRIMARY KEY (role_id, permission_id)
);

CREATE TABLE user_role (
  user_id BIGINT NOT NULL,
  role_id BIGINT NOT NULL,
  scope   JSONB,                                  -- {owned_service_ids:[]}，空表示全局
  PRIMARY KEY (user_id, role_id)
);

CREATE TABLE api_client (
  id            BIGSERIAL PRIMARY KEY,
  client_id     VARCHAR(64) NOT NULL UNIQUE,
  client_secret VARCHAR(128) NOT NULL,            -- bcrypt
  name          VARCHAR(128),
  scopes        JSONB NOT NULL,
  enabled       BOOLEAN NOT NULL DEFAULT TRUE
);
```

### 4.4 Neo4j 图模型

```cypher
// 节点：统一 :CI 标签 + 类型标签（便于按类型过滤）
(:CI:Host {id:"uuid", type:"host", name:"...", status:"in_use", env:"prod", updated_at:...})

// 边：关系类型动态，属性统一
(:CI)-[:RUNS_ON {source:"k8s", confidence:0.99, valid_from:...}]->(:CI)
(:CI)-[:CONNECTS_TO {port:3306, source:"agent", confidence:0.8}]->(:CI)

// 约束与索引
CREATE CONSTRAINT ci_id IF NOT EXISTS FOR (n:CI) REQUIRE n.id IS UNIQUE;
CREATE INDEX ci_type IF NOT EXISTS FOR (n:CI) ON (n.type);
CREATE INDEX ci_env  IF NOT EXISTS FOR (n:CI) ON (n.env);
```

- 影响分析：`MATCH p=(start:CI {id:$id})-[:RUNS_ON|CONNECTS_TO|DEPENDS_ON*1..5]->(n)`，带节点上限（默认 50000）与超时（120 秒），超限返回部分结果并标注。
- 拓扑查询：按 root + depth 逐层展开，服务端限制单次返回节点数（默认 2000），前端按需加载。
- 图投影器：消费 `cmdb.ci.changed` / `cmdb.relation.changed`，`MERGE` 写入；带 `updated_at` 比较防止旧事件覆盖。

### 4.5 容量估算

| 数据 | 首年估算 | 存储 |
|---|---|---|
| CI | 10 万 | PG ~1 GB（含 JSONB 与索引） |
| 关系 | 100 万 | PG ~1.5 GB；Neo4j ~2 GB |
| 属性历史 | 500 万行/年 | ~5 GB |
| 审计 | 300–500 万行/年 | ~8 GB（分区 + 归档） |
| 事件 | 峰值 100/s，日均 50 万 | Kafka 保留 7 天，~20 GB |
| 导出/导入文件 | 按需 | MinIO 独立容量 |
| Agent 上报 | 2000 台 × 60 秒 ≈ 33 批/秒 | 可忽略（单批 ≤500 条） |

### 4.6 生命周期

- `ci_history`、`ci_attr_version` 按 2 年保留，超期归档到 MinIO（Parquet）。
- `audit_log` 按 180 天保留（可配），月分区，归档后 drop partition。
- `outbox_event` 已发送记录保留 7 天，定时清理。
- 软删除 CI 保留 90 天后物理清理，关系级联失效。
- Pod 等短生命周期对象：只保留最近 7 天已终止记录，其余聚合为计数。

---

## 5. 接口设计

### 5.1 REST 规范

- 基址 `/api/v1`，JSON；时间统一 ISO-8601 UTC。
- 分页：`cursor`（游标）+ `page_size`（默认 20，最大 200）；不提供 offset 深分页。
- 过滤：`type`、`tag`、`owner`、`system`、`ip`、`domain`、`status`、`updated_since`。
- 错误：`{"code":"CMDB-4001","message":"...","request_id":"..."}`；HTTP 状态语义标准。
- 幂等：写接口支持 `Idempotency-Key`，24 小时内同 key 返回首次结果。
- 并发：`If-Match` / `version` 乐观锁。
- 限流：按 client + 接口，响应头 `X-RateLimit-*`，超限 429。

### 5.2 API 清单（首版）

**CI 与关系**

| 方法 | 路径 | 说明 | Scope |
|---|---|---|---|
| GET | /cis | 列表/过滤/分页 | ci:read |
| POST | /cis | 创建（人工/导入） | ci:write |
| GET | /cis/{id} | 详情（含属性、标签、来源） | ci:read |
| PATCH | /cis/{id} | 局部更新（字段级权限校验） | ci:write |
| DELETE | /cis/{id} | 软删除 | ci:write |
| GET | /cis/{id}/history | 变更历史 | ci:read |
| GET | /cis/{id}/relations | 直接关系（可指定类型/方向） | rel:read |
| GET | /cis/{id}/graph | 以该 CI 为中心的子图 | rel:read |
| POST | /cis/batch | 批量查询（≤500 ID） | ci:read |
| GET | /cis/search | 关键字/模糊搜索 | ci:read |
| POST | /relations | 创建关系 | rel:write |
| DELETE | /relations/{id} | 失效关系 | rel:write |

**模型**

| 方法 | 路径 | 说明 | Scope |
|---|---|---|---|
| GET | /models/types | CI 类型列表 | model:read |
| POST | /models/types | 新增类型 | model:write |
| GET | /models/types/{code} | 类型详情（含属性） | model:read |
| PUT | /models/types/{code} | 修改（版本+1） | model:write |
| GET | /models/rel-types | 关系类型 | model:read |
| POST | /models/validate | 校验样例数据 | model:read |

**业务服务**

| 方法 | 路径 | 说明 | Scope |
|---|---|---|---|
| GET | /services | 服务目录 | svc:read |
| POST | /services | 创建服务 | svc:write |
| GET | /services/{id} | 服务详情 | svc:read |
| PUT | /services/{id} | 修改（负责人/等级） | svc:write |
| GET | /services/{id}/blueprint | 服务蓝图（分层） | svc:read |
| GET | /services/{id}/cis | 服务关联资源 | svc:read |
| GET | /services/{id}/impact | 服务级影响 | impact:read |

**拓扑与影响**

| 方法 | 路径 | 说明 | Scope |
|---|---|---|---|
| GET | /topology | 按 root+depth 展开 | rel:read |
| GET | /topology/paths | 两节点间路径 | rel:read |
| POST | /impact/analyze | 发起影响分析（异步） | impact:read |
| GET | /impact/tasks/{id} | 任务状态与进度 | impact:read |
| GET | /impact/tasks/{id}/result | 结果 | impact:read |

**质量与治理**

| 方法 | 路径 | 说明 | Scope |
|---|---|---|---|
| GET | /quality/rules | 规则列表 | quality:read |
| POST | /quality/rules | 新增规则 | quality:write |
| POST | /quality/rules/{id}/run | 试跑 | quality:write |
| GET | /quality/issues | 问题列表 | quality:read |
| GET | /quality/scores | 评分（CI/类型/系统/服务） | quality:read |
| GET | /quality/metrics | 覆盖率/准确率/时效 | quality:read |
| GET | /governance/tasks | 治理任务 | quality:read |
| POST | /governance/tasks/{id}/close | 关闭任务 | quality:write |
| POST | /reconcile/conflicts/{id}/resolve | 冲突仲裁 | quality:write |

**采集与对账**

| 方法 | 路径 | 说明 | Scope |
|---|---|---|---|
| GET/POST | /cloud-accounts | 云账号管理 | admin |
| POST | /cloud-accounts/{id}/check | 连通性与权限自检 | admin |
| GET/POST | /collect-tasks | 采集任务 | admin |
| POST | /collect-tasks/{id}/run | 手动触发 | admin |
| GET | /collect-runs | 执行记录 | admin |
| GET | /reconcile/report | 每日对账报告 | admin |
| GET | /agents | Agent 列表与在线状态 | admin |
| POST | /agents/enroll | 注册（bootstrap token 换证书） | agent |
| POST | /agents/heartbeat | 心跳与开销上报 | agent（mTLS） |
| POST | /agents/report | 批量上报采集结果 | agent（mTLS） |
| POST | /agents/{id}/upgrade | 下发升级/回滚 | admin |
| DELETE | /agents/{id} | 吊销证书 | admin |

**变更与基线**

| 方法 | 路径 | 说明 | Scope |
|---|---|---|---|
| GET/POST | /baselines | 基线 | ci:write |
| POST | /baselines/{id}/verify | 核验差异 | ci:write |
| GET | /diffs | 差异列表 | ci:read |

**开放与集成**

| 方法 | 路径 | 说明 | Scope |
|---|---|---|---|
| GET | /inventory/ansible | 动态 Inventory | ci:read |
| GET/POST | /webhooks | 订阅管理 | admin |
| POST | /webhooks/{id}/test | 测试发送 | admin |
| GET | /events/stream | SSE 变更流（可选） | ci:read |
| POST | /export | 异步导出 | ci:read |

**审计与管理**

| 方法 | 路径 | 说明 | Scope |
|---|---|---|---|
| GET | /audit/logs | 审计检索 | audit:read |
| GET | /audit/reports/permission-matrix | 权限矩阵报表 | audit:read |
| GET/POST | /admin/users | 用户 | admin |
| GET/POST | /admin/roles | 角色 | admin |
| GET/POST | /admin/clients | API 客户端 | admin |

**AI**

| 方法 | 路径 | 说明 | Scope |
|---|---|---|---|
| POST | /ai/context | 上下文包 | ai:read |
| POST | /ai/query | 语义查询（预留） | ai:read |
| POST | /mcp | MCP JSON-RPC（或 SSE） | ai:read |

### 5.3 事件（Kafka）

| Topic | 分区键 | 事件类型 | 消费者 |
|---|---|---|---|
| cmdb.ci.changed | ci_id | ci.created/updated/deleted/merged | 图投影、Webhook、下游 |
| cmdb.relation.changed | src_id | relation.created/expired | 图投影、Webhook |
| cmdb.quality.issue | issue_id | quality.issue.created/closed | 治理、Webhook |
| cmdb.impact.completed | task_id | impact.completed | Webhook |
| cmdb.collect.run | account_id | collect.finished/failed | 对账、告警 |

消息体统一信封：

```json
{
  "event_id": "uuid",
  "event_type": "ci.updated",
  "occurred_at": "2026-10-19T13:20:00Z",
  "tenant_id": "default",
  "aggregate": {"type": "ci", "id": "uuid"},
  "payload": {"changes": [{"field": "status", "before": "running", "after": "stopped"}], "version": 12}
}
```

### 5.4 Webhook

- 订阅时选择事件类型，配置 URL 与 secret。
- 签名：`HMAC-SHA256(secret, timestamp + "." + body)`，头 `X-CMDB-Signature`、`X-CMDB-Timestamp`。
- 重试：1s、5s、30s、2m、10m、1h、6h（最长 24h），超过进死信并告警。
- 幂等：`event_id` 供接收方去重。

### 5.5 MCP

- 传输：HTTP JSON-RPC（`POST /mcp`），鉴权沿用 OAuth2 token。
- 工具：`search_ci`、`get_ci`、`list_relations`、`get_topology`、`analyze_impact`、`get_service_blueprint`、`get_change_history`、`get_quality`。
- 所有工具只读；每次调用写审计（actor 为 token 所属 client/user）。

### 5.6 鉴权

- 人：OIDC 授权码 + PKCE；本地账号兜底。
- 系统：client credentials；Scope 与角色权限取交集。
- 对象级：服务负责人校验 `user_role.scope.owned_service_ids`；越权返回 403。

---

## 6. 关键流程

### 6.1 云全量发现

```
调度器（ShedLock 选主）
  → 读取 collect_task（按账号/区域/类型分片）
  → 连接器分页拉取（限流：令牌桶，per account/region）
  → 规范化为 UnifiedResource
  → 调用 CI Write Service（batch upsert）
       → 元模型校验 → 唯一键匹配 → 权威源判定 → 写 ci/attrs + outbox
  → 标记本轮未出现的资源（超过 N 轮未见 → 软删除）
  → 写 collect_run 统计
```

要点：批大小 200；单账号并发 ≤4；失败按资源类型重试 3 次；全量完成后自动触发对账。

### 6.2 云事件同步

```
云事件 → 事件网关（验签、去重表）
  → 解析 resource_id + event_type
  → 查 CI（provider+account+region+type+resource_id）
  → 单资源增量拉取（避免事件字段不全）
  → CI Write Service（upsert 或软删）
  → outbox → Kafka → 图投影/Webhook
```

- 去重：`event_id` 存 Redis（24h）+ 唯一索引兜底。
- 乱序：比较资源 `update_time` 与 `ci.version`，旧事件丢弃并记录。
- 端到端埋点：事件接收时间、写库时间、可查询时间，用于 60 秒指标。

### 6.3 统一写入与调和

```
WriteRequest{source, ciType, uniqueKey, attrs, operator}
  → 权限校验（scope + 对象级）
  → 元模型校验（必填/枚举/类型/约束）
  → 锁定字段检查（人工锁定字段不被非人工来源覆盖）
  → 冲突检测：同字段多来源值不一致 → reconcile_conflict
  → 权威源裁决：按 attr_def.authority + 置信度 + 时间
  → 事务：upsert ci + 写 ci_attr_version + ci_history + outbox
  → 事件发布
```

- 人工写入可指定 `lock=true`，锁定后自动采集只更新未锁定字段。
- 合并/拆分：独立接口，写 `ci_history(change_type=merge)`，关系重挂，图投影跟随。

### 6.4 图投影

- outbox poller 每 200ms 拉取一批（≤500），发送 Kafka。
- 投影器批量消费（≤1000/批），按 `event_id` 幂等，`MERGE` 节点/边，更新 `updated_at`。
- 删除事件：节点打 `deleted=true`，7 天后清理；边立即删除。
- 重建：`POST /admin/graph/rebuild` 触发全量重放，进度可见。

### 6.5 影响分析

```
POST /impact/analyze
  → 校验目标与参数 → 创建 impact_task(queued)
  → 返回 task_id
  → 消费者取任务：
       1. 解析起点（CI 或服务下所有 CI）
       2. Neo4j 遍历（方向/关系类型/深度/环境过滤，节点上限 5 万，超时 120s）
       3. 聚合：受影响服务、资源、负责人、关键路径
       4. 风险评级：核心服务/生产/单点/扇出/跨 AZ/近期变更
       5. 结果写 impact_task.result，状态 success
  → Webhook/事件通知
```

- 结果缓存：相同 `target+params` 10 分钟内复用。
- 超时降级：返回已遍历部分 + `partial=true` + 缺失原因。

### 6.6 质量规则执行

- 规则分两类：SQL 规则（在 PG 上跑，返回违规 CI 列表）、图规则（Neo4j 查询）。
- 调度：每日全量 + 变更触发（单 CI 增量）。
- 结果写 `quality_issue`，按规则级别决定是否生成 `governance_task`。
- 评分：按维度加权，CI 分 = 100 - Σ(违规权重)，系统/服务分 = 子项加权平均。

### 6.7 审计

- 入口：`@Audited` 注解 + AOP；写操作记录 before/after；查询类只记录敏感查询与导出。
- 哈希链：`hash_self = SHA256(hash_prev + canonical(payload))`；每日校验链完整性。
- 查询：按 actor/action/object/时间检索；导出走异步任务并二次审计。

### 6.8 Agent 采集与灰度（Go，首期仅核心主机）

**部署与注册**

- 通过 Ansible/云助手批量分发二进制；注册使用一次性 bootstrap token（按环境/批次签发，24 小时有效、单次使用）。
- Agent 生成密钥对 → CSR → CMDB 签发客户端证书 → 后续全部 mTLS；证书 90 天轮转，吊销即时生效。

**采集与上报**

- 启动全量：OS、CPU/内存/磁盘、网卡、进程、监听端口、已装中间件、容器运行时、TCP 连接对端。
- 之后：进程/端口/连接 60 秒增量，OS/中间件 5 分钟；哈希比对，只上报变化。
- 上报：gzip 批量（≤500 条/批），本地 WAL 断点续传，失败指数退避；只出站，不开放入向端口。

**覆盖策略**

- 覆盖对象 = `service.is_core = true` 的服务所关联主机 + 人工指定标签；服务降级或下线后 7 天自动退出采集。
- 非核心主机：云 API 为主，SSH 扫描（Ansible）按周补采，只取 OS/进程/端口。

**资源与安全**

- 限制：CPU ≤1%（单核）、内存 ≤100MB、磁盘 ≤200MB；超限自动降频并向服务端上报。
- 只读：不执行远程命令、不读取文件内容、不采集环境变量与密钥；采集字段白名单固定。
- 与云 API 合并：machine-id + 云实例 ID 双匹配；冲突按字段权威源裁决。

**升级与卸载**

- 服务端维护版本策略，Agent 拉取二进制（签名校验）→ 灰度 1% → 10% → 50% → 100%，失败自动回滚上一版本。
- 卸载脚本清理 systemd 服务、证书、本地缓存；服务端吊销证书，历史数据保留 90 天。

**健康度**

- 心跳 30 秒；连续 3 个周期未上报标记 stale，24 小时标记 offline 并生成治理任务。
- 看板：在线率、版本分布、采集成功率、单机开销 Top N。

---

## 7. 前端设计

| 页面 | 路由 | 关键能力 |
|---|---|---|
| 资产总览 | /dashboard | 统计卡片、趋势、质量分、Top 问题 |
| 资产检索 | /search | 全局搜索（IP/域名/实例 ID/名称/负责人） |
| CI 列表 | /cis?type= | 过滤、列配置、批量导出 |
| CI 详情 | /cis/:id | 属性、关系、历史、质量、血缘、影响分析入口 |
| 拓扑视图 | /topology | G6 渲染、分层布局、按需加载、路径高亮 |
| 影响分析 | /impact | 发起、进度、结果图、报告导出 |
| 服务目录 | /services | 服务卡片、负责人、完整度 |
| 服务蓝图 | /services/:id | 分层下钻、缺口提示 |
| 质量看板 | /quality | 覆盖率/准确率/时效/闭环率、问题下钻 |
| 治理任务 | /governance | 我的任务、分派、关闭 |
| 采集管理 | /admin/collect | 账号、任务、执行记录、对账报告 |
| 模型管理 | /admin/model | 类型、属性、关系类型、版本对比 |
| 权限与审计 | /admin/* | 用户、角色、客户端、审计检索 |

前端性能：拓扑图节点 >2000 时启用聚合与 WebWorker 布局；首屏路由懒加载；大导出走异步任务 + 通知。

---

## 8. 非功能实现

| 需求 | 实现 |
|---|---|
| 点查 ≤200ms | PG 主键/唯一索引 + Redis 缓存（TTL 5 分钟，事件失效） |
| 列表 ≤500ms | 覆盖索引 + 游标分页；禁止 `%keyword%` 无索引扫描（用 trigram） |
| 3 跳拓扑 ≤2s | Neo4j 索引 + 深度限制 + 单次节点上限 |
| 影响分析 ≤3min | 异步 + 节点/超时上限 + 结果缓存 |
| 事件 ≤60s | 独立消费者组 + 单资源增量 + 端到端埋点 |
| API 99.9% | 3 副本 + 就绪探针 + 限流 + 熔断（Resilience4j） |
| 审计防篡改 | 哈希链 + 月分区 + 归档对象锁（WORM 可选） |
| 等保三级 | TLS、KMS 加密、字段级权限、登录审计、最小权限 |
| 可观测 | Micrometer 指标 / OTel 链路 / 结构化日志；采集健康度与数据时效看板 |
| 备份 | PG 每日全量 + WAL 归档；Neo4j 每日快照；Redis RDB；MinIO 版本化 |

---

## 9. 部署设计

### 9.1 K8s 资源

| 组件 | 副本 | requests | limits | 说明 |
|---|---|---|---|---|
| cmdb-server | 3 | 2C4G | 4C8G | HPA 60% CPU |
| cmdb-collector | 2–4 | 1C2G | 2C4G | 按账号分片，可独立扩容 |
| cmdb-web | 2 | 0.2C256M | 0.5C512M | Nginx |
| PostgreSQL | 主备 | 4C16G | — | 独立节点/云数据库 |
| Neo4j | 1 | 4C16G | — | 数据盘 SSD 200G |
| Redis | 3 | 1C2G | — | 哨兵 |
| Kafka | 3 | 2C4G | — | 数据盘 200G |
| MinIO | 2 | 1C2G | — | 数据盘按需 |

> Agent 不占 K8s 资源，按核心主机数量部署（首期 500–2000 台），单机限制与灰度策略见 6.8。

### 9.2 配置与密钥

- 配置：ConfigMap + 环境变量；敏感项（DB 密码、AK/SK 加密密钥）走 K8s Secret 或外部 KMS。
- 云凭证：CMDB 内以 KMS 信封加密存储，解密仅在采集器内存中。
- 网络：NetworkPolicy 限制 collector 只能出站访问云 API 与内部中间件。

### 9.3 发布

- Helm Chart 三套 values：dev / staging / prod。
- 滚动升级，`maxUnavailable=0`；数据库变更用 Flyway，向后兼容（先加列后用）。
- 回滚：镜像版本回退 + Flyway 前向修复（不自动 downgrade）。

---

## 10. 里程碑映射

| 阶段 | 交付模块 | 可演示能力 |
|---|---|---|
| M1 | common/model/core/graph/discovery(华为云)/openapi 基础 | 单云发现、CI 查询、基础拓扑 |
| M2 | discovery(三云+K8s)、reconcile、quality、service-view、Agent 核心主机试点 | 多云采集、调和、质量看板、服务蓝图、Agent 试点报告 |
| M3 | impact、baseline、openapi 完整、security | 影响分析、基线核验、开放 API、审计 |
| M4 | ai、压测、迁移、验收 | 上下文包/MCP、性能达标、数据迁移 |

---

## 11. 风险与待验证项

| 项 | 验证方式 | 触发条件 |
|---|---|---|
| Neo4j 5 跳遍历在 100 万边下的耗时 | M0 PoC：构造 10 万节点/100 万边，跑 5 跳 | 若 P95 > 3 分钟，改为预计算热点路径或降深度 |
| 云事件覆盖率 | M1 实测三家云事件清单 | 覆盖不足则提高轮询频率并调整指标口径 |
| Outbox 积压 | 压测 100 事件/秒持续 10 分钟 | 积压 > 10 万则扩消费者或批量调优 |
| PG JSONB 查询性能 | 10 万 CI + GIN 索引实测 | 慢查询则把高频过滤字段提升为生成列 |
| Agent 资源占用与灰度 | 核心主机 500–2000 台分批试点，采集间隔 60 秒 | 超 1% CPU 或内存 100MB 则降频/采样；升级失败率 >1% 暂停灰度 |
| 图投影延迟 | 事件到图可查的 P95 | 超 2 秒则增加投影并发或改批量 |

---

## 附录 A：错误码（节选）

| 码 | HTTP | 含义 |
|---|---|---|
| CMDB-4001 | 400 | 参数校验失败 |
| CMDB-4003 | 403 | 无权限（含字段级） |
| CMDB-4004 | 404 | 对象不存在 |
| CMDB-4090 | 409 | 版本冲突（乐观锁） |
| CMDB-4091 | 409 | 唯一键冲突 |
| CMDB-4220 | 422 | 模型校验失败 |
| CMDB-4290 | 429 | 限流 |
| CMDB-5001 | 500 | 内部错误 |
| CMDB-5030 | 503 | 图库不可用（降级只读） |

## 附录 B：与需求条目映射

| 需求 | 设计章节 |
|---|---|
| FR-DIS-01~13 | 3.1 discovery、6.1、6.2 |
| FR-MOD-01~08 | 3.1 model、4.3 元模型表 |
| FR-LCM-01~08 | 3.1 core、6.3、6.5、4.3 基线/差异表 |
| FR-DQ-01~08 | 3.1 quality、6.6 |
| FR-SVC-01~07 | 3.1 service-view、4.3 服务表 |
| FR-API-01~11 | 5.1–5.6 |
| FR-VIS-01~07 | 7 |
| FR-SEC-01~09 | 3.1 security、6.7、8 |
| FR-CLD-01~06 | 4.4、4.6、6.4 |
| FR-AI-01~06 | 3.1 ai、5.5 |
| NFR-01~12 | 4.5、8、9 |
