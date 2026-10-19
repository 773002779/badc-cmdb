# CMDB 接口与流程详细设计

| 项目 | 内容 |
|---|---|
| 版本 | V1.0（评审稿） |
| 日期 | 2026-10-19 |
| 上游 | 《概要设计》V1.0 第 5、6 章；《数据库详细设计》V1.0 |
| 范围 | 接口契约、错误码、状态机、核心时序、关键算法、测试设计、开发规范 |

## 0. 通用约定

### 0.1 请求头

| 头 | 必填 | 说明 |
|---|---|---|
| `Authorization: Bearer <token>` | 是 | OAuth2 access token（人或 client） |
| `X-Request-Id` | 否 | 调用方链路 ID；不传则服务端生成并在响应回传 |
| `Idempotency-Key` | 写接口建议 | 24 小时内同 key 返回首次结果；不同请求体复用同 key 返回 409 |
| `If-Match: "<version>"` | 更新/删除必填 | 乐观锁；版本不匹配返回 412 |
| `Accept-Language` | 否 | `zh-CN`（默认）/`en-US` |
| `Content-Type` | 写接口 | `application/json`；PATCH 用 `application/merge-patch+json` |

### 0.2 响应结构

单对象直接返回资源；列表统一信封：

```json
{
  "items": [],
  "next_cursor": "eyJpZCI6MTAwfQ==",
  "has_more": false
}
```

错误统一：

```json
{
  "code": "CMDB-4220",
  "message": "属性校验失败",
  "details": [{"field": "attrs.private_ip", "reason": "不是合法 IPv4"}],
  "request_id": "req-01J0..."
}
```

### 0.3 错误码

| 码 | HTTP | 含义 |
|---|---|---|
| CMDB-4001 | 400 | 参数格式错误 |
| CMDB-4010 | 401 | 未认证或 token 失效 |
| CMDB-4030 | 403 | 无权限（含字段级/对象级） |
| CMDB-4040 | 404 | 对象不存在 |
| CMDB-4090 | 409 | 幂等键冲突（同 key 不同请求体） |
| CMDB-4091 | 409 | 唯一键冲突 |
| CMDB-4120 | 412 | 版本不匹配（If-Match） |
| CMDB-4220 | 422 | 元模型校验失败 |
| CMDB-4290 | 429 | 触发限流 |
| CMDB-5001 | 500 | 内部错误 |
| CMDB-5030 | 503 | 图库不可用（降级只读，1 跳查询走 PG） |
| CMDB-5031 | 503 | 依赖的云 API 不可用（采集任务延后） |

### 0.4 分页、限流、版本

- 游标分页，`page_size` 默认 20、最大 200；游标为 base64(`{"id":...,"sort":...}`)。
- 限流按 client + 路由；响应头 `X-RateLimit-Limit/Remaining/Reset`；超限 429 + `Retry-After`。
- 版本：路径 `/api/v1`；破坏性变更升 `/api/v2`，旧版至少保留 6 个月并在响应头 `Deprecation` 标注。

---

## 1. 接口明细

### 1.1 查询 CI 列表 `GET /cis`

| 参数 | 类型 | 说明 |
|---|---|---|
| `type` | string | CI 类型 code，可重复 |
| `status` | string | 生命周期状态，可重复 |
| `env` | string | prod/staging/dev |
| `owner_id` | long | 负责人 |
| `org_unit_id` | long | 所属系统/模块（含子树） |
| `tag` | string | `key:value`，可重复，AND 语义 |
| `ip` | string | 精确匹配私网/公网 IP |
| `name_like` | string | 模糊搜索（trigram） |
| `updated_since` | datetime | 增量同步 |
| `cursor` / `page_size` | string/int | 分页 |

响应项：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | uuid | CI ID |
| `type` | string | 类型 code |
| `name` | string | 名称 |
| `status` / `env` | string | 状态/环境 |
| `owner` | object | `{id, name}` |
| `org_unit` | object | `{id, name, path}` |
| `tags` | object | 标签键值 |
| `attrs` | object | 属性；无权限字段返回 `null` 并在 `masked` 中列出 |
| `quality_score` | int | 0–100 |
| `confidence` | number | 0–1 |
| `source` | string | 数据来源 |
| `version` | long | 乐观锁版本 |
| `updated_at` | datetime | 最后更新时间 |

### 1.2 创建 CI `POST /cis`

```json
{
  "type": "host",
  "name": "aaa-order-01",
  "unique_key": "manual:default:aaa-order-01",
  "status": "in_use",
  "env": "prod",
  "owner_id": 1024,
  "org_unit_id": 37,
  "tags": {"business_line": "售后", "system": "aaa客服系统", "module": "工单"},
  "attrs": {"private_ip": "10.20.30.40", "spec": "c6.large.2"},
  "lock_attrs": ["owner_id"]
}
```

- `unique_key` 省略时由服务端按类型规则生成（云资源必须由采集器提供，人工 CI 用 `manual:<ns>:<code>`）。
- 校验顺序：权限 → 类型存在 → 必填/枚举/正则 → 唯一键 → 锁定字段。
- 成功返回 `201` + `Location: /api/v1/cis/{id}` + `ETag: "1"`。

### 1.3 更新 CI `PATCH /cis/{id}`

`application/merge-patch+json`，只传要改的字段；`attrs` 按 key 合并，值为 `null` 表示删除该属性。

```json
{
  "status": "maintain",
  "attrs": {"spec": "c6.xlarge.2"},
  "tags": {"module": "话务"},
  "lock_attrs": ["owner_id"]
}
```

- 必须带 `If-Match`；版本不匹配 412。
- 人工修改被锁定的字段：允许，但需 `ci:write` 且写审计；自动来源修改锁定字段：跳过并记 `skipped_locked`。

### 1.4 关系查询 `GET /cis/{id}/relations`

| 参数 | 说明 |
|---|---|
| `direction` | in/out/both，默认 both |
| `types` | 关系类型，可重复 |
| `depth` | 1（默认）或 2；>2 用 `/topology` |
| `cursor` / `page_size` | 分页 |

响应：

```json
{
  "items": [
    {
      "id": "rel-uuid",
      "type": "RUNS_ON",
      "src": {"id": "ci-a", "type": "app", "name": "order-api"},
      "dst": {"id": "ci-b", "type": "host", "name": "aaa-order-01"},
      "source": "k8s",
      "confidence": 0.99,
      "props": {"namespace": "aaa"}
    }
  ],
  "next_cursor": null,
  "has_more": false
}
```

### 1.5 拓扑 `GET /topology`

| 参数 | 说明 |
|---|---|
| `root_type` | ci/service |
| `root_id` | 对应 ID |
| `depth` | 1–3，默认 2 |
| `direction` | in/out/both |
| `types` | 关系类型过滤 |
| `limit` | 节点上限，默认 500、最大 2000 |

响应：`{nodes:[{id,type,name,status,env,level}], edges:[...], truncated:false}`；超过上限时按度数截断并置 `truncated=true`。

### 1.6 影响分析 `POST /impact/analyze`

```json
{
  "target": {"type": "ci", "id": "ci-uuid"},
  "direction": "downstream",
  "max_depth": 5,
  "relation_types": ["RUNS_ON", "CONNECTS_TO", "DEPENDS_ON"],
  "environment": "prod",
  "change_window": {"start": "2026-10-20T02:00:00Z", "end": "2026-10-20T04:00:00Z"},
  "include_paths": true
}
```

响应 `202`：`{"task_id":"...","status":"queued","status_url":"/api/v1/impact/tasks/{id}"}`。

任务结果：

```json
{
  "task_id": "...",
  "status": "success",
  "progress": 100,
  "result": {
    "summary": {"services": 3, "cis": 47, "paths": 5, "partial": false},
    "affected_services": [
      {"id": 12, "code": "aaa-ticket", "name": "工单服务", "level": "P0", "is_core": true,
       "biz_owner": "张三", "tech_owner": "李四", "distance": 2}
    ],
    "affected_cis": [
      {"id": "ci-x", "type": "rds", "name": "aaa-order-db", "owner": "李四", "critical": true}
    ],
    "paths": [
      {"nodes": ["ci-a", "ci-b", "ci-c"], "edges": ["RUNS_ON", "CONNECTS_TO"]}
    ],
    "risk": {
      "level": "high",
      "score": 72,
      "reasons": ["命中核心服务", "生产环境", "数据库单实例无冗余", "扇出 53"]
    }
  }
}
```

### 1.7 服务蓝图 `GET /services/{id}/blueprint`

```json
{
  "service": {"id": 12, "name": "工单服务", "level": "P0", "is_core": true},
  "layers": {
    "apps": [{"id": 5, "name": "ticket-api"}],
    "middleware": [{"id": "ci-mq", "type": "mq", "name": "ticket-mq"}],
    "data": [{"id": "ci-db", "type": "rds", "name": "ticket-db"}],
    "infra": [{"id": "ci-host", "type": "host", "name": "prod-01"}]
  },
  "edges": [{"from": 5, "to": "ci-db", "type": "CONNECTS_TO", "confidence": 0.95}],
  "gaps": [
    {"type": "app_without_resource", "app_id": 5, "hint": "应用未关联运行资源"},
    {"type": "db_without_owner", "ci_id": "ci-db", "hint": "数据库未指定负责人"}
  ],
  "completeness": {"is_complete": false, "missing": 1, "total_rules": 3}
}
```

### 1.8 Ansible 动态 Inventory `GET /inventory/ansible`

| 参数 | 说明 |
|---|---|
| `group_by` | tag/service/env，默认 service |
| `tag` / `service_id` / `env` | 过滤 |
| `include` | `hostvars` 时返回每台主机属性（谨慎使用，限制 5000 台） |

```json
{
  "aaa_ticket": {
    "hosts": ["10.20.30.40", "10.20.30.41"],
    "vars": {"service_code": "aaa-ticket", "env": "prod"}
  },
  "_meta": {"hostvars": {"10.20.30.40": {"ci_id": "ci-b", "owner": "李四"}}}
}
```

### 1.9 质量指标 `GET /quality/metrics`

| 参数 | 说明 |
|---|---|
| `period` | 2026-10（月） |
| `scope` | 全局/业务线/系统 |

```json
{
  "coverage": {"value": 0.967, "managed": 96700, "expected": 100000},
  "accuracy": {"value": 0.991, "sample": 320, "correct": 317, "confidence": 0.95},
  "timeliness": {"p95_seconds": 168},
  "governance": {"closed_rate": 0.93, "open": 41, "closed": 545},
  "by_type": [
    {"type": "host", "coverage": 0.99, "accuracy": 0.995, "score": 94}
  ]
}
```

### 1.10 Agent 接入

**注册 `POST /agents/enroll`**（bootstrap token，无需 OAuth）：

```json
{
  "token": "enroll-xxxx",
  "hostname": "prod-01",
  "machine_id": "9f2c...",
  "ip": "10.20.30.40",
  "os": "CentOS 7.9",
  "version": "1.0.0",
  "csr": "-----BEGIN CERTIFICATE REQUEST-----..."
}
```

响应：`{"agent_id":"uuid","certificate":"...","ca":"...","expires_at":"..."}`；token 单次使用，失败 3 次锁定 1 小时。

**上报 `POST /agents/report`**（mTLS）：

```json
{
  "batch_id": "uuid",
  "kind": "process",
  "collected_at": "2026-10-19T13:20:00Z",
  "items": [
    {"pid": 1234, "name": "java", "cmd": "ticket-api.jar", "ports": [8080],
     "conns": [{"remote_ip": "10.20.31.9", "remote_port": 3306, "state": "ESTABLISHED"}]}
  ]
}
```

响应：`{"accepted": 1, "rejected": []}`；按 `(agent_id, batch_id)` 幂等。

### 1.11 上下文包 `POST /ai/context`

```json
{
  "subject": {"type": "ci", "id": "ci-x"},
  "window": {"from": "2026-10-18T00:00:00Z", "to": "2026-10-19T00:00:00Z"},
  "include": ["relations", "changes", "quality", "owners", "slo"],
  "max_tokens": 2000
}
```

响应：`{context_id, subject, entities[], relations[], changes[], owners[], quality{}, slo{}, citations[]}`；`citations` 中每项含 `ci_id` 与 `source`，供上层引用与校验。

---

## 2. 状态机

### 2.1 CI 生命周期

```
plan ──▶ in_use ──▶ maintain ──▶ in_use
  │         │           │
  │         ├──▶ idle ──┘
  │         └──▶ offline ──▶ archived
  └──────────────────────────▶ deleted（软删，任意状态可入）
```

| 迁移 | 触发 | 规则 |
|---|---|---|
| plan→in_use | 首次发现资源/人工启用 | 需有唯一键 |
| in_use→maintain | 人工/变更窗口 | 需 `ci:write` |
| in_use→idle | 连续 30 天无流量且无告警 | 规则任务 |
| *→offline | 云释放事件/连续 3 轮未发现 | 采集器判定 |
| offline→archived | 30 天 | 定时任务 |
| *→deleted | 人工删除 | 软删，关系失效 |

### 2.2 影响分析任务

```
queued ──▶ running ──▶ success
                  ├──▶ failed（可重试）
                  └──▶ timeout（部分结果，partial=true）
```

### 2.3 治理任务

```
open ──▶ assigned ──▶ fixed ──▶ verified ──▶ closed
  │                                  │
  └──▶ ignored（需理由）              └──▶ open（复核不通过）
```

### 2.4 Webhook 投递

```
pending ──▶ delivering ──▶ success
                    ├──▶ failed ──(退避重试)──▶ delivering
                    └──▶ dead（超过 24h 或 12 次）
```

### 2.5 Agent

```
enrolling ──▶ online ──▶ stale（3 个心跳周期）──▶ offline（24h）──▶ revoked
                 └──────────────────────────────────────────────▶ revoked
```

### 2.6 冲突

```
open ──▶ auto_resolved（规则可裁决）
     ├──▶ manual_resolved（人工仲裁）
     └──▶ ignored（低置信度或无效）
```

---

## 3. 核心时序

### 3.1 全量采集

```mermaid
sequenceDiagram
  participant S as 调度器
  participant C as Collector
  participant API as 云 API
  participant W as CI Write Service
  participant DB as PostgreSQL
  participant K as Kafka
  participant G as 图投影器
  S->>C: 触发 collect_task（分片）
  C->>API: 分页拉取资源（限流）
  API-->>C: 资源列表
  C->>W: batch upsert（200/批）
  W->>DB: 事务：ci + attrs + history + outbox
  DB-->>W: commit
  W->>K: outbox → cmdb.ci.changed
  K->>G: 消费
  G->>G: MERGE 节点/边（按 version 防旧覆盖）
  C->>DB: 写 collect_run 统计 + 游标
```

### 3.2 云事件同步

```mermaid
sequenceDiagram
  participant E as 云事件网关
  participant A as 事件接入
  participant C as Collector
  participant W as Write Service
  participant K as Kafka
  E->>A: 事件推送（验签）
  A->>A: event_id 去重（Redis 24h）
  A->>C: 单资源增量拉取
  C->>W: upsert / 软删
  W->>K: ci.changed
  Note over A,K: 端到端埋点：接收/写库/可查询
```

### 3.3 影响分析

```mermaid
sequenceDiagram
  participant U as 调用方
  participant API as API
  participant T as 任务队列
  participant G as Neo4j
  participant DB as PostgreSQL
  U->>API: POST /impact/analyze
  API->>DB: insert impact_task(queued)
  API-->>U: 202 + task_id
  T->>DB: 取任务（行锁）
  T->>G: 遍历（深度/方向/类型/上限）
  G-->>T: 节点与边
  T->>T: 聚合服务/负责人/路径/风险
  T->>DB: update result/status
  T->>K: impact.completed
  U->>API: GET /impact/tasks/{id}
  API-->>U: 结果
```

### 3.4 Agent 注册与上报

```mermaid
sequenceDiagram
  participant H as 主机
  participant A as Agent
  participant S as CMDB Server
  H->>A: 安装（bootstrap token）
  A->>S: POST /agents/enroll（CSR）
  S->>S: 校验 token、签发证书
  S-->>A: agent_id + cert
  loop 每 30 秒
    A->>S: POST /agents/heartbeat（mTLS）
  end
  loop 每 60 秒
    A->>S: POST /agents/report（增量）
    S->>S: 幂等（agent_id+batch_id）→ 写入/候选关系
  end
```

---

## 4. 关键算法

### 4.1 唯一键

```
云资源: provider + ":" + account + ":" + region + ":" + type + ":" + resource_id
主机:   云实例 ID 存在 → 用云资源键
        否则 "machine:" + machine_id（取不到时用 hostname + 首块网卡 MAC 的哈希）
人工:   "manual:" + namespace + ":" + code
```

- 全部小写、去空格；长度 >512 时取 `sha256` 前 32 位并保留前缀。
- **禁止**用 IP 作为唯一键；IP 只做属性与索引。

### 4.2 权威源裁决

```
输入: attr_code, 候选值列表 [{source, value, confidence, at}]
1. 若字段被人工锁定 → 保留锁定值（除非来源为 manual）
2. 取 attr_def.authority 与候选 source 匹配的项
3. 多项匹配 → confidence 降序 → at 降序
4. 仍并列且值不同 → 写 reconcile_conflict(status=open)
5. 记录 ci_attr_version（来源、置信度、request_id）
```

### 4.3 影响分析遍历

```
输入: start_ids, direction, max_depth, rel_types, env
frontier = start_ids; visited = start_ids; depth = 0
while frontier not empty and depth < max_depth and |visited| < 50000:
    edges = 按方向/类型/env 查 frontier 的邻接边
    next = 未访问的端点
    visited += next; frontier = next; depth++
if 超时(120s) 或 超节点上限: partial = true
聚合: visited 中的 CI → 所属 app → service（service_app/service_ci）
风险评分见下表
```

| 因子 | 分值 | 判定 |
|---|---|---|
| 命中核心服务 | +40 | `service.is_core=true` |
| 生产环境 | +25 | `env=prod` |
| 单点无冗余 | +20 | 同类资源同服务仅 1 个实例 |
| 高扇出 | +10 | 受影响 CI > 50 |
| 近期变更 | +5 | 24 小时内该服务有变更 |

等级：≥60 高、30–59 中、<30 低。分值只用于排序与展示，最终以 `reasons` 为准。

### 4.4 质量评分

```
weight = {blocker:30, major:10, warn:3, info:1}
ci_score = max(0, 100 - Σ weight(issue.level))
system_score = Σ(ci_score × ci_weight) / Σ ci_weight   // ci_weight 默认 1，核心服务 2
service_score = 同系统算法，作用于服务下 CI
```

### 4.5 覆盖率与准确率

```sql
-- 覆盖率（按月）
SELECT
  COUNT(*) FILTER (WHERE m.ci_id IS NOT NULL)::numeric
  / NULLIF(COUNT(*), 0) AS coverage
FROM collect_resource_map m
WHERE m.account_id = :account AND m.region = :region
  AND m.last_seen_at >= :month_start;

-- 准确率：抽检表（治理员录入）与系统值比对
SELECT COUNT(*) FILTER (WHERE verified)::numeric / COUNT(*) AS accuracy
FROM quality_sample
WHERE period = :period AND ci_type = :type;
```

- 抽样量：`n = z²·p(1-p)/e²`，p=0.98、e=0.03、z=1.96 → 每层 ≥84 条；不足时全检。
- 抽样必须随机（`ORDER BY random()` 取 n），样本与结论留档。

### 4.6 审计哈希链

```
hash_self = SHA256( hash_prev || "|" || actor || "|" || action || "|"
                    || object_type || "|" || object_id || "|"
                    || canonical_json(before/after) || "|" || created_at )
```

- 每日校验：按 `id` 顺序重算，发现断裂立即告警并锁定写入。
- 归档：分区导出 Parquet + 分区哈希一并留存，便于离线复核。

---

## 5. 缓存与失效

| 缓存 | Key | TTL | 失效 |
|---|---|---|---|
| CI 详情 | `ci:{id}:{version}` | 5 分钟 | 收到 `ci.changed` 删除 |
| 服务蓝图 | `svc:{id}:blueprint` | 60 秒 | 服务/关系变更事件 |
| 拓扑子图 | `topo:{root}:{depth}:{hash(params)}` | 30 秒 | 不主动失效 |
| 质量指标 | `quality:metrics:{period}:{scope}` | 5 分钟 | 定时刷新 |
| 限流计数 | `rl:{client}:{route}:{window}` | 窗口长度 | 自然过期 |
| 幂等记录 | `idem:{key}` | 24 小时 | 自然过期 |

缓存只存可重建数据；写路径不读缓存，避免脏读。

---

## 6. 测试设计

| 层次 | 范围 | 工具/方法 |
|---|---|---|
| 单元 | 元模型校验、唯一键、权威源裁决、风险评分、哈希链 | JUnit 5 + 参数化 |
| 集成 | 写入事务 + outbox、图投影、事件幂等、Agent 上报 | Testcontainers（PG/Neo4j/Kafka） |
| 契约 | OpenAPI 与实现一致、错误码、字段级权限 | springdoc + 契约测试 |
| 性能 | 10 万 CI/100 万边、100 事件/秒、导出 10 万 | Gatling/JMeter |
| 安全 | 水平/垂直越权、注入、重放、敏感字段泄露 | 手工 + 自动化扫描 |
| 故障 | Kafka 不可用、Neo4j 宕机、云 API 429、Agent 断网 | 混沌注入 |

关键用例：

1. 同一主机云 API 与 Agent 上报冲突 → 按权威源裁决且留痕。
2. 事件重复投递 10 次 → CI 只更新一次，版本只加 1。
3. 图库宕机 → 查询降级为 PG 1 跳，返回 `degraded=true`。
4. 人工锁定字段后采集更新 → 跳过并记录 `skipped_locked`。
5. 只读用户导出 → 403；服务负责人改非本服务 → 403。
6. 10 万 CI 下 5 跳影响分析 → P95 ≤3 分钟且 `partial=false`。

---

## 7. 开发规范

### 7.1 分层

```
com.example.cmdb.<module>
├── api            Controller / DTO / Assembler
├── application    Service / 事务边界 / 用例编排
├── domain         实体 / 值对象 / 领域服务 / 仓储接口
└── infrastructure Mapper / 外部客户端 / 消息 / 缓存实现
```

- Controller 不写业务逻辑；事务只在 application 层开启。
- 跨模块调用只走 `application` 暴露的接口，禁止注入对方 Mapper。
- 领域异常统一继承 `CmdbException(code, message)`，由全局处理器映射 HTTP 状态。

### 7.2 写入纪律

1. 任何 CI 变更必须经过 `CiWriteService`，禁止直接 UPDATE `ci`。
2. 事务内只写本聚合 + outbox，不做远程调用。
3. 批量写入分批 200，单批失败整体回滚并记录错误行。
4. 所有写操作打 `@Audited`，自动记录 before/after。

### 7.3 日志与追踪

- 结构化 JSON：`timestamp, level, trace_id, request_id, module, action, ci_id, duration_ms`。
- 禁止打印凭据、完整证书、连接串密码；敏感字段统一走 `MaskingUtil`。
- 关键路径打点：采集批次、写入耗时、投影延迟、影响分析阶段耗时。

### 7.4 配置项（节选）

| 配置 | 默认 | 说明 |
|---|---|---|
| `cmdb.discovery.batch-size` | 200 | 采集写入批大小 |
| `cmdb.discovery.max-concurrency` | 4 | 单账号并发 |
| `cmdb.impact.max-depth` | 5 | 影响分析最大深度 |
| `cmdb.impact.max-nodes` | 50000 | 遍历节点上限 |
| `cmdb.impact.timeout-seconds` | 120 | 遍历超时 |
| `cmdb.agent.heartbeat-seconds` | 30 | 心跳周期 |
| `cmdb.agent.stale-multiplier` | 3 | 判定 stale 的倍数 |
| `cmdb.agent.cpu-limit-percent` | 1 | 单机 CPU 上限 |
| `cmdb.audit.retention-days` | 180 | 审计保留 |
| `cmdb.outbox.batch-size` | 500 | 事件投递批大小 |

---

## 8. 已确认事项

1. 字段级权限的敏感字段清单由**数据治理员**维护，安全组会签后生效。
2. 影响分析风险权重**按业务线可配**，未配置时使用全局默认值。
3. 准确率抽检使用**系统内置** `quality_sample` 模块，不引入第三方工具。
