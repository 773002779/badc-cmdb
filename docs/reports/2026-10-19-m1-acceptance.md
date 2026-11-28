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
| Task 5 | 关系写入、关系历史、outbox 事件、outbox 轮询投影与全量重建 | ✅ |
| Task 6 | Neo4j 投影、拓扑/路径 API、图库降级 | ✅ |
| Task 7 | 采集框架（重试、游标、缺失检测、ShedLock 调度）、每日对账 | ✅ |
| Task 8 | 华为云 8 类资源：真实 AK/SK HTTP 适配器 + fixture 规范化 | ✅ |
| Task 9 | Kubernetes 7 类资源：真实 API 快照 + ownerRef/selector 关系 | ✅ |
| Task 10 | RBAC、字段级权限、哈希链审计、Ansible Inventory | ✅ |
| Task 11 | 10 万 CI / 100 万关系性能基线 | ✅ |
| 前端 | 总览/资源/详情/拓扑/模型/采集/审计/Inventory，明暗主题 | ✅ |

最新全量构建：`mvn test` **BUILD SUCCESS**，169 个测试全部通过（性能测试默认排除，见第 4 节）。

## 2. 功能验收矩阵

### 2.1 需求覆盖

| 需求 | 验证点 | 证据 |
|---|---|---|
| FR-DIS 云资源发现 | 华为云 ECS/VPC/Subnet/EIP/EVS/RDS/ELB/SG 8 类；K8s Cluster/Node/Workload/Pod/Service/Ingress/PVC 7 类 | `HuaweiConnectorTest`、`K8sConnectorTest`、`ConnectorCollectionTest`、`HuaweiHttpApiTest`、`K8sHttpApiTest` |
| 幂等采集 | 同一 fixture 重跑不新增 CI、不涨版本；缺失 3 轮后置 `offline` | `ConnectorCollectionTest`、`CollectServiceTest` |
| FR-DIS-13 采集对账 | 云上清单 vs `collect_resource_map`，输出漏采/多采/状态差异；手动接口 + 每日 02:30 定时 | `POST /discovery/reconcile`、`ReconcileScheduler`、浏览器实测 |
| 图投影闭环 | outbox 每 2s 轮询投射到 Neo4j；成功后标记 `sent`，图库故障保留 pending 重试；`/graph/rebuild` 可从 PG 全量重建 | `OutboxProjectionWorkerTest`、演示环境实测（16 条事件自动投射、重建 35 节点/38 边） |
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
- `POST /api/v1/discovery/reconcile`（按账号/区域对账）
- `GET /api/v1/graph/status`、`POST /api/v1/graph/rebuild`（`graph:admin`）
- `GET /api/v1/inventory/ansible`
- `GET /api/v1/audit/logs`、`GET /api/v1/audit/verify`
- `GET /api/v1/dashboard/overview`

### 2.3 安全语义

- 认证：HMAC-SHA256 无状态 Bearer Token，TTL 默认 8 小时；权限每次请求从数据库重新加载，改角色立即生效。
- 口令：PBKDF2-HMAC-SHA256，120,000 次迭代，16 字节随机盐；失败登录滑动窗口锁定。
- 字段级权限：`ci:sensitive:read` 才可见敏感属性；其余响应返回 `masked` 列表。
- 审计链：`hash_self = SHA256(hash_prev|actor|action|object_type|object_id|canonical(before)|canonical(after)|created_at)`；写事务使用 advisory lock 串行化，避免分叉。
- 云凭证：AES-256-GCM 加密后落库；API 永不返回密文/明文。
- 采集只读：华为云只调用 8 个资源查询端点（ECS/VPC/Subnet/EIP/EVS/RDS/ELB/SG），K8s 只调用 `/version` 与各类 list；两者全部为 `GET`，不含创建/变更/删除/action 调用。
- 图管理：`POST /graph/rebuild` 需要 `graph:admin`（V7 迁移，仅 admin 角色），`GET /graph/status` 需要 `ci:read`；图库不可用映射 `CMDB-5032`。
- “测试后保存”：测试成功签发 HMAC 测试令牌，绑定 provider/account/region/凭证哈希，10 分钟有效；保存时服务端校验，缺失/过期/篡改返回 `CMDB-4120`。

## 3. 自动化测试

```text
cmdb-common       (leaf, no tests)
cmdb-db           (schema only)
cmdb-model        17 tests  ✅
cmdb-core         60 tests  ✅
cmdb-graph        14 tests  ✅
cmdb-discovery    21 tests  ✅
cmdb-security      5 tests  ✅
cmdb-boot         52 tests  ✅
--------------------------------
total            169 tests  ✅  BUILD SUCCESS
```

覆盖重点：

- 写入：创建/更新/幂等/锁/冲突/并发/回滚/审计扇出。
- 读取：分页边界、过滤组合、搜索、404/400 语义、脱敏。
- 图：投影版本守卫、关系过期、重建、方向保持、截断、降级；outbox 轮询器（成功标记 `sent`、图库故障保留 pending、未知事件消费、关闭开关）。
- 采集：重试、游标推进、缺失计数、offline、华为/K8s 规范化；真实华为签名与 marker/offset 分页、真实 K8s `continue` 分页与 Token 鉴权由本地 HTTP stub 覆盖；EIP `port_id` 解析为实例。
- 采集只读性：华为适配器的每一次出站请求都是签名 `GET`，且路径集合恰好是 8 个 list/detail 端点（`every_request_is_a_get_against_a_read_only_list_endpoint` 断言方法与路径；`HuaweiSigner` 固定 `GET`，无法签名写请求）；`project_id`/`region` 只接受 URL 安全字符，注入式取值在发请求前被拒绝。
- 真实连接器端到端：演示环境用一个本地 Kubernetes API stub（`/version`、nodes、namespaces、workloads、pods、services、ingresses、PVCs）完成“页面配置 → 测试连接 → 保存 → 手动采集”，一次运行写入 8 个 CI / 8 条关系，Pod 归属经 ReplicaSet 解析为 Deployment，`k8s_pod` 详情含 `pod_uid/ip/phase/node_name` 与 `system=demo-shop` 标签。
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
- 云采集：云账号卡片、连接测试结果（格式/实时标识）、测试通过才可保存、默认任务自动创建；华为云 `Access Key / Secret Key / 项目 ID` 均为必填（由服务端厂商目录下发，前端不硬编码）；账号卡片“对账”按钮打开结果弹层（云上/在管/漏采/多采 + 按资源范围明细）。
- 审计：哈希链校验徽标、审计列表、详情 JSON、分页。
- Inventory：分组/过滤/hostvars，YAML 预览与复制。
- 主题：`data-theme` 切换并持久化，实测 light `#f3f5f9` / dark `#070c14`，卡片与正文同步换色。
- RBAC：导航与写操作按权限隐藏（viewer 无审计、无编辑）。

## 6. 已知缺口与后续工作

| 缺口 | 影响 | 计划 |
|---|---|---|
| 真实云账号端到端冒烟未执行 | 本环境无云外网；华为签名/分页/EIP 端口解析由本地 HTTP stub 测试覆盖，K8s 已在演示环境对本地 API stub 跑通完整采集 | 联调环境执行 |
| EIP 绑定仅对 compute 端口建主机边 | 通过 VPC `GET /ports/{id}` 解析 `device_id`；ELB/NAT 绑定不生成 `cloud_host` 关系（避免错误边） | 联调环境验证 |
| Kafka 生产与消费未实现 | M1 已用 outbox 轮询（2s）投射到 Neo4j，并提供 `POST /graph/rebuild` 与 `GET /graph/status`；Kafka 只影响外部事件消费 | M3-3 开放平台 |
| 对账结果尚未进入治理任务 | M2-3 已关闭：对账差异按 account/region/type/resource 去重生成治理任务（缺失 P1、多余 P2，单次上限 200），对账报告仍只读 | 已完成 |
| 采集吞吐基准未测 | Task 11 只测了点查与三跳拓扑 P95，未给出采集吞吐/耗时基线 | 联调环境补测 |
| 模型版本化/评审/灰度/回滚、类型启停接口未实现 | `ci_type` 有 `enabled/schema_version` 列但无接口；FR-MOD-01/06/08 未覆盖，且 M2–M4 工作包未明确归属 | 需排期 |
| 关系没有独立 REST 接口 | 关系只能由采集写入，查询需借拓扑接口；FR-API 的“关系”读写未提供 | M2 |
| 云凭证 KMS 信封加密未接入 | 当前为本地 AES-GCM，密钥来自配置 | M3-4 |
| 审计分区自动创建与 180 天归档未实现 | 数据持续进入 default 分区 | 运维脚本 / M3 |
| RBAC 对象级 scope（`canEditService`）未接到服务蓝图接口 | M1 仅字段级+功能级 | M2-4 |
| 质量评分规则、治理闭环、影响分析、基线差异 | 质量规则/评分/看板（M2-2）、服务蓝图（M2-4）、治理任务与冲突仲裁（M2-3）已完成；影响分析、基线差异仍未实现 | M3 |
| 前端只覆盖 M1 范围（Web Task 1–5 + 管理/总览的 M1 部分） | M2 已补服务目录/蓝图、质量看板、治理任务与冲突仲裁页面；Web Task 11 的 E2E/可访问性/体积预算仍未做 | 随 M3 接口推进 |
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