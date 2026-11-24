# CMDB M1 验收与性能基线报告

- 版本：`0.1.0-SNAPSHOT`（分支 `feat/m1-tasks-3-9`）
- 日期：2026-11-25
- 范围：M1 Task 1–11（基础平台、CI 读写、关系/拓扑、采集框架、华为云/K8s 规范化、RBAC/审计/Inventory、性能基线）
- 环境：Windows 11 + JDK 21（`--release 17`）+ Maven 3.9.9；无 Docker，使用 zonky embedded PostgreSQL 16.16 与 `neo4j-harness` 5.26 作为集成依赖

## 1. 结论

M1 的 11 个任务全部实现并通过自动化验证：

| 任务 | 能力 | 状态 |
|---|---|---|
| Task 1–2 | 模块骨架、元模型、唯一键、权威源裁决 | ✅ |
| Task 3 | 统一写入路径（校验/锁/版本/历史/冲突/outbox/审计） | ✅ |
| Task 4 | CI 查询 API（游标分页、过滤、搜索、敏感字段脱敏） | ✅ |
| Task 5 | 关系写入、关系历史、outbox 事件 | ✅ |
| Task 6 | Neo4j 投影、拓扑/路径 API、图库降级 | ✅ |
| Task 7 | 采集框架（重试、游标、缺失检测、ShedLock 调度） | ✅ |
| Task 8 | 华为云 8 类资源规范化（fixture 驱动） | ✅ |
| Task 9 | Kubernetes 7 类资源与 ownerRef/selector 关系 | ✅ |
| Task 10 | RBAC、字段级权限、哈希链审计、Ansible Inventory | ✅ |
| Task 11 | 10 万 CI / 100 万关系性能基线 | ✅ |
| 前端 | 总览/资源/详情/拓扑/模型/采集/审计/Inventory，明暗主题 | ✅ |

最新全量构建：`mvn test` **BUILD SUCCESS**，153 个测试全部通过（性能测试默认排除，见第 4 节）。

## 2. 功能验收矩阵

### 2.1 需求覆盖

| 需求 | 验证点 | 证据 |
|---|---|---|
| FR-DIS 云资源发现 | 华为云 ECS/VPC/Subnet/EIP/EVS/RDS/ELB/SG 8 类；K8s Cluster/Node/Workload/Pod/Service/Ingress/PVC 7 类 | `HuaweiConnectorTest`、`K8sConnectorTest`、`ConnectorCollectionTest` |
| 幂等采集 | 同一 fixture 重跑不新增 CI、不涨版本；缺失 3 轮后置 `offline` | `ConnectorCollectionTest`、`CollectServiceTest` |
| 限流/失败 | 连接器失败重试 3 次；云端不可用映射 `CMDB-5031` | `CollectServiceTest`、`GlobalExceptionHandlerTest` |
| FR-MOD 元模型 | 类型/继承/属性/校验器/枚举/关系类型；datetime 仅接受受支持的形状 | `ModelServiceTest`、`ModelApiTest` |
| FR-LCM 生命周期 | 单一写入路径、人工锁、乐观锁、属性级历史、`ci_history` 每版本一行 | `CiWriteServiceTest`、`CiWriteRaceTest`、`CiWriteRollbackTest` |
| FR-DQ 冲突 | 权威源裁决冲突进入 `reconcile_conflict`；失败观测 `applied=false` | `CiWriteCandidateTest` |
| FR-SVC 拓扑 | 深度 1–3、方向、关系类型过滤、路径查询、图库不可用降级 | `TopologyServiceTest`、`GraphProjectorTest` |
| FR-API 查询 | 游标分页无重复、类型/状态/环境/标签/IP/名称过滤、关键词搜索 | `CiApiTest` |
| FR-API Inventory | 按服务/环境/标签分组、过滤、hostvars、5000 台上限 | `RbacAuditTest` |
| FR-SEC 最小 RBAC | viewer 只读、写返回 403 `CMDB-4030`；敏感字段按权限脱敏 | `RbacAuditTest`、`SecurityCoreTest` |
| FR-SEC 审计 | 每条写记录 `hash_prev/hash_self`，校验接口重算最近 N 条 | `RbacAuditTest`、`AuditWriter` |
| 审计完整性 | 事务提交后才写审计；回滚不产生审计；审计失败不阻断写入 | `CiWriteAuditTest`、`CiWriteRollbackTest` |
| 云账号接入 | 页面配置 → 测试连接 → 服务端校验测试令牌 → 加密保存 | `CloudAccountFlowTest` |
| 前端 | 明暗主题、敏感字段标记、拓扑 SVG、测试后保存向导 | 浏览器实测（见第 5 节） |

### 2.2 关键接口

- `POST /api/v1/auth/login` / `GET /auth/me` / `POST /auth/logout`
- `GET/POST /api/v1/cis`、`PUT /api/v1/cis/{id}`、`GET /{id}/history`
- `GET /api/v1/topology`、`GET /api/v1/topology/paths`
- `GET /api/v1/discovery/providers`、`/cloud-accounts`、`POST /cloud-accounts/test`、`POST/PUT/DELETE /cloud-accounts/{id}`、`POST /{id}/test`
- `GET/POST/PUT/DELETE /api/v1/discovery/collect-tasks`、`POST /{id}/run`、`GET /{id}/runs`、`GET /runs/recent`
- `GET /api/v1/inventory/ansible`
- `GET /api/v1/audit/logs`、`GET /api/v1/audit/verify`
- `GET /api/v1/dashboard/overview`

### 2.3 安全语义

- 认证：HMAC-SHA256 无状态 Bearer Token，TTL 默认 8 小时；权限每次请求从数据库重新加载，改角色立即生效。
- 口令：PBKDF2-HMAC-SHA256，120,000 次迭代，16 字节随机盐；失败登录滑动窗口锁定。
- 字段级权限：`ci:sensitive:read` 才可见敏感属性；其余响应返回 `masked` 列表。
- 审计链：`hash_self = SHA256(hash_prev|actor|action|object_type|object_id|canonical(before)|canonical(after)|created_at)`；写事务使用 advisory lock 串行化，避免分叉。
- 云凭证：AES-256-GCM 加密后落库；API 永不返回密文/明文。
- “测试后保存”：测试成功签发 HMAC 测试令牌，绑定 provider/account/region/凭证哈希，10 分钟有效；保存时服务端校验，缺失/过期/篡改返回 `CMDB-4120`。

## 3. 自动化测试

```text
cmdb-common       (leaf, no tests)
cmdb-db           (schema only)
cmdb-model        17 tests  ✅
cmdb-core         60 tests  ✅
cmdb-graph        10 tests  ✅
cmdb-discovery     9 tests  ✅
cmdb-security      5 tests  ✅
cmdb-boot         52 tests  ✅
--------------------------------
total            153 tests  ✅  BUILD SUCCESS
```

覆盖重点：

- 写入：创建/更新/幂等/锁/冲突/并发/回滚/审计扇出。
- 读取：分页边界、过滤组合、搜索、404/400 语义、脱敏。
- 图：投影版本守卫、关系过期、重建、方向保持、截断、降级。
- 采集：重试、游标推进、缺失计数、offline、华为/K8s 规范化。
- 安全：401/403、字段可见性、哈希链、测试令牌绑定、凭证加密。
- 架构：ArchUnit 模块依赖方向（security 只依赖 common 等）。

## 4. 性能基线

测试命令（默认构建不执行 `@Tag("perf")`）：

```bash
mvn -pl cmdb-boot -am -Dtest=PerfBaselineTest \
    -Dsurefire.excludedGroups= \
    -Dperf.ciCount=100000 -Dperf.samples=1000 -Dperf.topologySamples=50 \
    test
```

数据规模：

- PostgreSQL：100,000 个 `cloud_host` CI，1,000,000 条 `CONNECTS_TO` 活跃关系，100,000 条标签。
- Neo4j：100,000 个 `:CI` 节点，1,000,000 条有向关系（内存 harness，与 CI 主键一致）。

实测结果（2026-11-25，本机）：

| 指标 | P50 | P95 | 目标 | 结论 |
|---|---|---|---|---|
| CI 点查询（含类型/标签解析） | 1 ms | **1 ms** | ≤ 200 ms | ✅ 余量充足 |
| 三跳拓扑（双向，limit=500） | 94 ms | **154 ms** | ≤ 2 s | ✅ 余量充足 |
| 10 万 + 100 万数据装载 | — | — | — | ~2.5 min（含 embedded PG WAL 写入与 Neo4j 导入） |

实现说明：

- 拓扑从“变长路径 MATCH + UNWIND”改为**逐层 BFS**：每层用 `id IN $frontier` 索引命中，按边预算限量，避免稠密图路径爆炸；这是 P95 从 1.8 s（5k/50k 图）降到 154 ms（100k/1M 图）的关键。
- BFS 使用 `startNode/endNode` 保留关系真实方向，`both` 查询不会翻转箭头。
- 点查询走 `(updated_at, id)`/主键索引与 GIN 标签索引，无全表扫描。

种子脚本：

- `scripts/seed-100k.sql`：可重复执行的 10 万 CI / 100 万关系基线数据。
- `scripts/seed-demo.sql`：27 个 CI、30 条关系的业务演示数据（订单中心、支付、K8s）。

## 5. 前端验收

技术形态：无构建步骤的 ES Module SPA，静态资源由 `cmdb-boot` 直接托管（`/index.html`、`/assets/app.js`、`/assets/app.css`），不引入外部 CDN，离线可用。

浏览器实测（Chrome / 1440×900，localhost:8090）：

- 登录页：品牌分栏、演示账号提示、错误态；登录后进入总览。
- 总览：KPI、状态环形图、类型 Top 8、最近变更、采集运行动态均绑定真实 API。
- 配置项：筛选、搜索、游标分页、行跳转、新建/编辑（动态属性表单、必填校验）。
- CI 详情：属性/标签/一跳关系/变更历史/元信息；无图库时显示降级横幅，不阻塞主内容。
- 拓扑：根节点搜索、1–3 跳、方向、节点上限、SVG 布局、点击节点侧栏、截断提示。
- 模型：33 个 CI 类型卡片 + 11 种关系类型；属性详情弹层。
- 云采集：云账号卡片、连接测试结果（格式/实时标识）、测试通过才可保存、默认任务自动创建；任务/运行记录页签。
- 审计：哈希链校验徽标、审计列表、详情 JSON、分页。
- Inventory：分组/过滤/hostvars，YAML 预览与复制。
- 主题：`data-theme` 切换并持久化，实测 light `#f3f5f9` / dark `#070c14`，卡片与正文同步换色。
- RBAC：导航与写操作按权限隐藏（viewer 无审计、无编辑）。

## 6. 已知缺口与后续工作

| 缺口 | 影响 | 计划 |
|---|---|---|
| 华为云真实 SDK/HTTP 适配器未接入（仅 fixture 规范化器） | 真实账号可配置、可测试格式，但采集运行会返回 `CMDB-5031` | M2 采集增强 |
| K8s fabric8 客户端未接入（仅快照 fixture） | 同上 | M2 |
| outbox 轮询 / Kafka 生产与消费未实现 | 图投影依赖手动重建；无外部事件 | M3-3 开放平台 |
| 云凭证 KMS 信封加密未接入 | 当前为本地 AES-GCM，密钥来自配置 | M3-4 |
| 审计分区自动创建与 180 天归档未实现 | 数据持续进入 default 分区 | 运维脚本 / M3 |
| RBAC 对象级 scope（`canEditService`）未接到服务蓝图接口 | M1 仅字段级+功能级 | M2-4 |
| 质量评分规则、治理闭环、影响分析、基线差异 | 未实现 | M2/M3 |
| 前端未做端到端自动化（仅浏览器手工验证） | 回归依赖后端契约测试 | 后续 Playwright |
| 移动端仅适配到 620px，复杂表格横向滚动 | 可用但非重点 | 后续 |

## 7. 复现步骤

```bash
# 1. 构建与测试（默认排除性能测试）
./.tools/apache-maven-3.9.9/bin/mvn test

# 2. 启动（需 PostgreSQL 16）
CMDB_DB_URL=jdbc:postgresql://localhost:5432/cmdb \
CMDB_DB_USER=cmdb CMDB_DB_PASSWORD=cmdb \
java -jar cmdb-boot/target/cmdb-boot-0.1.0-SNAPSHOT.jar

# 3. 演示数据
psql "$CMDB_DB_URL" -f scripts/seed-demo.sql

# 4. 配置云账号
#    浏览器打开 http://localhost:8080 → 登录 admin/admin123
#    → 云采集 → 添加云账号 → 测试连接 → 保存

# 5. 性能基线（独立数据库）
psql "$CMDB_DB_URL" -f scripts/seed-100k.sql
mvn -pl cmdb-boot -am -Dtest=PerfBaselineTest -Dsurefire.excludedGroups= test
```

> 开发种子账号（V6）：`admin/admin123`、`operator/operator123`、`viewer/viewer123`。生产部署必须修改口令、`CMDB_TOKEN_SECRET`、`CMDB_CREDENTIAL_KEY`，并开启 `CMDB_LIVE_PROBE=true` 进行真实连通性探测。