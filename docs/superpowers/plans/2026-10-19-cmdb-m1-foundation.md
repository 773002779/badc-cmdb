# CMDB M1 底座与采集 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use subagent-driven-development (recommended) or executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 交付一个可运行、可验收的 CMDB 底座：元模型、CI 写入与查询、关系与图投影、拓扑查询、采集框架与华为云连接器、K8s 基础采集、最小 RBAC/审计。

**Architecture:** 模块化单体（Spring Boot 多模块），PostgreSQL 为权威源，写路径统一走 `CiWriteService` 并写 outbox；Kafka 消费者把变更投影到 Neo4j；查询按“详情走 PG、图走 Neo4j”分流。采集器以 SPI 插件形式接入，M1 只实现华为云与 K8s。

**Tech Stack:** Java 17、Spring Boot 3.2、MyBatis-Plus、Flyway、PostgreSQL 16、Neo4j 5、Kafka 3、Redis、JUnit 5 + Testcontainers、Testcontainers Neo4j/Kafka。

**Spec:** `docs/design/2026-10-19-cmdb-high-level-design.md`、`docs/design/2026-10-19-cmdb-detailed-design-db.md`、`docs/design/2026-10-19-cmdb-detailed-design-api.md`

## Global Constraints

- Java 17；Spring Boot 3.2.x；Maven 多模块；基础包名 `com.acme.cmdb`。
- 数据库：PostgreSQL 16，Flyway 管理，脚本只前进；所有业务表含 `tenant_id VARCHAR(32) DEFAULT 'default'`。
- 时间：`timestamptz`，UTC 存储；API 输入输出 ISO-8601。
- 禁止跨模块注入 Mapper；跨模块只调 `application` 层接口；ArchUnit 在 `mvn verify` 中校验。
- 任何 CI 变更必须经过 `CiWriteService`；事务内只写本聚合 + outbox，不做远程调用。
- 单 CI 点查 P95 ≤200ms；列表 P95 ≤500ms；3 跳拓扑 P95 ≤2s（10 万 CI 基线）。
- 提交信息：`feat:` / `fix:` / `test:` / `chore:`；每个任务结束必须提交一次。
- 金额/时间/枚举等字面值一律用 Spec 中的值，不得自行改写。

## Review Focus

1. **云 API 字段缺失或类型变化**（规格为 null、磁盘列表为空、标签为字符串而非 map）：规范化不得抛异常，缺失值落 `unknown` 并计入质量分。
2. **事件重复、乱序、延迟到达**：不得把新状态回退成旧状态；按资源 `update_time` 与 `ci.version` 丢弃旧事件。
3. **IP 漂移与复用**（同一 IP 先后属于两台主机、NAT 后多主机共享出口 IP）：不得按 IP 合并成一台 CI。
4. **人工锁定字段与自动采集并发**：锁定字段不得被云 API/Agent 覆盖；跳过时写入 `skipped_locked` 审计。
5. **图库不可用**：拓扑/关系查询必须降级（PG 1 跳或返回 `degraded=true`），不得直接 500。

---

## 项目排期与人力

| 阶段 | 范围 | 估算（人天） | 建议人力 |
|---|---|---|---|
| M1 底座与采集 | 本计划 11 个任务 | 61 | 3 后端 + 1 测试 |
| M2 治理与服务 | 事件通道、质量引擎、治理闭环、服务蓝图、Agent | 117 | 3 后端 + 2 前端 + 1 测试 |
| M3 分析与开放 | 影响分析、基线差异、开放 API/Webhook/Kafka、权限审计 | 90 | 3 后端 + 2 前端 + 1 测试 |
| M4 智能与验收 | 上下文包/MCP、压测调优、存量迁移、验收 | 75 | 2 后端 + 1 前端 + 1 测试 |
| 合计 | — | 343 | 加 30% 缓冲 ≈ 445 人天 |

按 5–6 人并行、5.5 个月（约 600–660 人天容量）可完成；若保持 8 人，可压缩到约 4.5 个月。M1 的 61 人天按 3 名后端 + 1 名测试、8 周排期，留有约 20% 缓冲。前端 11 个任务约 73 人天，单独成计划：`docs/superpowers/plans/2026-10-19-cmdb-web.md`。

## File Structure

```
cmdb/
├── pom.xml                          父 POM，统一依赖版本
├── cmdb-common/                     错误码、异常、分页、审计注解、租户上下文
├── cmdb-model/                      元模型：实体、校验、模型服务
├── cmdb-core/                       CI 写入/查询、关系、历史、outbox
├── cmdb-graph/                      Neo4j 投影、拓扑与路径查询
├── cmdb-discovery/                  采集任务、调度、连接器 SPI、对账
│   └── src/main/java/.../connector/huawei/   华为云连接器
├── cmdb-openapi/                    REST 控制器、字段级权限、Inventory
├── cmdb-security/                   认证、RBAC、审计切面
├── cmdb-boot/                       启动模块、配置、Flyway
└── docs/                            需求、概要/详细设计、计划
```

职责边界：`cmdb-core` 独占 `ci/relation/ci_history` 写权限；`cmdb-model` 独占元模型表；`cmdb-graph` 只读 PG、写 Neo4j；`cmdb-openapi` 不直接访问 Mapper。

---

### Task 1: 工程骨架与本地依赖

**Files:**
- Create: `pom.xml`、`cmdb-common/pom.xml`、`cmdb-model/pom.xml`、`cmdb-core/pom.xml`、`cmdb-graph/pom.xml`、`cmdb-discovery/pom.xml`、`cmdb-openapi/pom.xml`、`cmdb-security/pom.xml`、`cmdb-boot/pom.xml`
- Create: `cmdb-boot/src/main/java/com/acme/cmdb/CmdbApplication.java`
- Create: `cmdb-boot/src/main/resources/application.yml`
- Create: `cmdb-boot/src/test/java/com/acme/cmdb/ApplicationSmokeTest.java`
- Create: `cmdb-boot/src/test/java/com/acme/cmdb/support/PostgresTestBase.java`

**Interfaces:**
- Consumes: 无
- Produces: 可启动的 Spring Boot 应用；`PostgresTestBase` 提供 `@Container PostgreSQLContainer<?> PG` 与动态数据源属性

- [ ] **Step 1: 写失败测试** `ApplicationSmokeTest.contextLoads()`

```java
@SpringBootTest
class ApplicationSmokeTest extends PostgresTestBase {
  @Test void contextLoads() { assertThat(true).isTrue(); }
}
```

- [ ] **Step 2: 运行确认失败**

Run: `mvn -q -pl cmdb-boot test -Dtest=ApplicationSmokeTest`
Expected: 编译失败（模块/类不存在）

- [ ] **Step 3: 建父 POM 与 8 个模块、启动类、`application.yml`（数据源指向环境变量），`PostgresTestBase` 用 Testcontainers 启动 `postgres:16`**

- [ ] **Step 4: 运行确认通过**

Run: `mvn -q -pl cmdb-boot test -Dtest=ApplicationSmokeTest`
Expected: PASS

- [ ] **Step 5: 提交**

```bash
git add pom.xml cmdb-*/pom.xml cmdb-boot/src
git commit -m "feat: bootstrap multi-module spring boot skeleton"
```

估算 3 人天。

---

### Task 2: 元模型与校验

**Files:**
- Create: `cmdb-boot/src/main/resources/db/migration/V2__model.sql`
- Create: `cmdb-model/src/main/java/com/acme/cmdb/model/domain/CiType.java`、`AttrDef.java`、`RelType.java`
- Create: `cmdb-model/src/main/java/com/acme/cmdb/model/app/ModelService.java`
- Create: `cmdb-model/src/main/java/com/acme/cmdb/model/infra/{CiTypeMapper,AttrDefMapper,RelTypeMapper}.java`
- Create: `cmdb-openapi/src/main/java/com/acme/cmdb/api/ModelController.java`
- Test: `cmdb-model/src/test/java/com/acme/cmdb/model/ModelServiceTest.java`

**Interfaces:**
- Consumes: Task 1 的 Spring 上下文与数据源
- Produces:
  - `CIType createType(CreateTypeCmd cmd)`
  - `List<AttrDef> attrsOf(long typeId)`（含继承链）
  - `void validate(String typeCode, Map<String,Object> attrs)`，失败抛 `CmdbException("CMDB-4220")`
  - `RelType createRelType(CreateRelTypeCmd cmd)`

- [ ] **Step 1: 写失败测试**

```java
@Test void rejects_duplicate_type_code() {
  service.createType(cmd("host"));
  assertThatThrownBy(() -> service.createType(cmd("host")))
      .isInstanceOf(CmdbException.class)
      .extracting("code").isEqualTo("CMDB-4091");
}
@Test void inherits_attrs_from_parent() { /* k8s_pod extends k8s_workload */ }
@Test void rejects_missing_required_attr() {
  assertThatThrownBy(() -> service.validate("host", Map.of("name", "h1")))
      .extracting("code").isEqualTo("CMDB-4220");
}
```

- [ ] **Step 2: 运行确认失败** `mvn -q -pl cmdb-model test`
- [ ] **Step 3: 建 V2 表（见数据库详细设计第 2 节），实现实体/Mapper/服务/控制器**
- [ ] **Step 4: 运行确认通过** `mvn -q -pl cmdb-model test`
- [ ] **Step 5: 提交** `git commit -m "feat: add ci model with inheritance and validation"`

估算 5 人天。

---

### Task 3: CI 写入服务（唯一键、权威源、历史、outbox）

**Files:**
- Create: `cmdb-boot/src/main/resources/db/migration/V3__ci.sql`
- Create: `cmdb-core/src/main/java/com/acme/cmdb/core/domain/{Ci,CiAttrVersion,CiHistory}.java`
- Create: `cmdb-core/src/main/java/com/acme/cmdb/core/app/{CiWriteService,UniqueKeyBuilder,AuthorityResolver}.java`
- Create: `cmdb-core/src/main/java/com/acme/cmdb/core/infra/{CiMapper,CiHistoryMapper,OutboxMapper}.java`
- Test: `cmdb-core/src/test/java/com/acme/cmdb/core/CiWriteServiceTest.java`

**Interfaces:**
- Consumes: `ModelService.validate`
- Produces:
  - `CiWriteResult write(CiWriteCommand cmd)`；`cmd` 字段：`source, typeCode, uniqueKey, name, attrs, tags, operator, lockAttrs`
  - `String buildUniqueKey(String provider, String account, String region, String type, String resourceId)`
  - `ResolveResult resolve(String attrCode, List<Candidate> candidates)`
  - `CiWriteResult` 含 `ciId, created(boolean), version(long), skippedLocked(List<String>)`

- [ ] **Step 1: 写失败测试**

```java
@Test void create_writes_history_and_outbox() {
  var r = service.write(cmd("host", "huawei:1:cn-north-4:ecs:i-1"));
  assertThat(r.created()).isTrue();
  assertThat(outboxMapper.countByAggregate(r.ciId())).isEqualTo(1);
  assertThat(historyMapper.countByCi(r.ciId())).isEqualTo(1);
}
@Test void locked_attr_is_skipped_for_cloud_source() { /* 断言 skippedLocked 含 owner_id，值不变 */ }
@Test void conflicting_sources_create_conflict() { /* 两个候选值不同 → reconcile_conflict */ }
@Test void update_increments_version() { /* 第二次写入 version=2 */ }
```

- [ ] **Step 2: 运行确认失败**
- [ ] **Step 3: 实现 V3 表与写入服务：查/建 CI → 字段级权威源 → 锁定检查 → 写 ci/ci_attr_version/ci_history/outbox（同一事务）**
- [ ] **Step 4: 运行确认通过**
- [ ] **Step 5: 提交** `git commit -m "feat: ci write service with authority and outbox"`

估算 8 人天。

---

### Task 4: CI 查询 API

**Files:**
- Create: `cmdb-core/src/main/java/com/acme/cmdb/core/app/CiQueryService.java`
- Create: `cmdb-openapi/src/main/java/com/acme/cmdb/api/CiController.java`
- Create: `cmdb-openapi/src/main/java/com/acme/cmdb/api/dto/{CiView,CiDetailView,CiQuery}.java`
- Create: `cmdb-openapi/src/main/java/com/acme/cmdb/api/FieldMasker.java`
- Test: `cmdb-openapi/src/test/java/com/acme/cmdb/api/CiControllerTest.java`

**Interfaces:**
- Consumes: `CiMapper`
- Produces:
  - `Page<CiView> list(CiQuery q, CursorPage page)`
  - `CiDetailView get(UUID id)`
  - `Page<CiView> search(String keyword, CursorPage page)`
  - `FieldMasker.mask(CiView view, Set<String> sensitiveAttrs)`

- [ ] **Step 1: 写失败测试**

```java
@Test void cursor_pagination_has_no_duplicates() { /* 插入 25 条，按 10 条翻 3 页，id 不重复 */ }
@Test void filters_by_tag_and_ip() { /* tag=system:aaa & ip=10.20.30.40 */ }
@Test void masks_sensitive_attr() { /* 只读角色请求详情，attrs.password 为 null，masked 含 password */ }
@Test void returns_404_for_unknown_id() { /* code=CMDB-4040 */ }
```

- [ ] **Step 2: 运行确认失败**
- [ ] **Step 3: 实现查询服务、游标分页、过滤、字段裁剪**
- [ ] **Step 4: 运行确认通过**
- [ ] **Step 5: 提交** `git commit -m "feat: ci query api with cursor pagination and masking"`

估算 5 人天。

---

### Task 5: 关系写入与图投影

**Files:**
- Create: `cmdb-boot/src/main/resources/db/migration/V4__relation.sql`
- Create: `cmdb-core/src/main/java/com/acme/cmdb/core/app/RelationService.java`
- Create: `cmdb-graph/src/main/java/com/acme/cmdb/graph/{GraphProjector,GraphRepository}.java`
- Create: `cmdb-graph/src/main/java/com/acme/cmdb/graph/impact/OutboxConsumer.java`
- Test: `cmdb-graph/src/test/java/com/acme/cmdb/graph/GraphProjectorTest.java`

**Interfaces:**
- Consumes: `OutboxEvent`、`RelationService.create`
- Produces:
  - `Relation create(CreateRelationCmd cmd)`（重复活跃关系抛 `CMDB-4091`）
  - `void project(OutboxEvent event)`
  - `void rebuildAll()`
  - `boolean isDegraded()`

- [ ] **Step 1: 写失败测试**（Testcontainers Neo4j）

```java
@Test void creating_relation_projects_edge() { /* 断言 MATCH ()-[r:RUNS_ON]->() 计数为 1 */ }
@Test void duplicate_active_relation_rejected() { /* 第二次 → CMDB-4091 */ }
@Test void older_event_does_not_overwrite_newer() { /* version 3 后再来 version 2，节点 name 不变 */ }
@Test void rebuild_reproduces_same_counts() { /* 清空图库后 rebuild，节点/边数与 PG 一致 */ }
```

- [ ] **Step 2: 运行确认失败**
- [ ] **Step 3: 实现关系写入（PG + outbox）、Kafka 消费、MERGE 投影、重建任务**
- [ ] **Step 4: 运行确认通过**
- [ ] **Step 5: 提交** `git commit -m "feat: relation write and neo4j projection"`

估算 6 人天。

---

### Task 6: 拓扑查询 API

**Files:**
- Create: `cmdb-graph/src/main/java/com/acme/cmdb/graph/TopologyService.java`
- Create: `cmdb-openapi/src/main/java/com/acme/cmdb/api/TopologyController.java`
- Create: `cmdb-openapi/src/main/java/com/acme/cmdb/api/dto/TopologyView.java`
- Test: `cmdb-graph/src/test/java/com/acme/cmdb/graph/TopologyServiceTest.java`

**Interfaces:**
- Consumes: `GraphRepository`
- Produces:
  - `TopologyView topology(TopologyQuery q)`；`q` 含 `rootType, rootId, depth(1..3), direction, relTypes, limit`
  - `List<PathView> paths(UUID from, UUID to, int maxDepth)`
  - `TopologyView` 含 `nodes, edges, truncated, degraded`

- [ ] **Step 1: 写失败测试**

```java
@Test void returns_two_hop_neighbors() { /* 构造 A→B→C，depth=2 返回 3 节点 */ }
@Test void truncates_when_over_limit() { /* limit=2 → truncated=true */ }
@Test void degrades_when_graph_down() { /* 关掉 Neo4j，返回 degraded=true 且不抛 500 */ }
```

- [ ] **Step 2: 运行确认失败**
- [ ] **Step 3: 实现拓扑与路径查询、节点上限、降级分支**
- [ ] **Step 4: 运行确认通过**
- [ ] **Step 5: 提交** `git commit -m "feat: topology and path query with degradation"`

估算 4 人天。

---

### Task 7: 采集框架（任务、调度、SPI、对账）

**Files:**
- Create: `cmdb-boot/src/main/resources/db/migration/V5__discovery.sql`
- Create: `cmdb-discovery/src/main/java/com/acme/cmdb/discovery/spi/{CloudConnector,CollectContext,RawResource}.java`
- Create: `cmdb-discovery/src/main/java/com/acme/cmdb/discovery/app/{CollectService,CollectScheduler,ReconcileService}.java`
- Create: `cmdb-discovery/src/main/java/com/acme/cmdb/discovery/infra/{CloudAccountMapper,CollectTaskMapper,CollectRunMapper,ResourceMapMapper}.java`
- Test: `cmdb-discovery/src/test/java/com/acme/cmdb/discovery/CollectServiceTest.java`

**Interfaces:**
- Consumes: `CiWriteService.write`
- Produces:
  - `interface CloudConnector { String provider(); Stream<RawResource> list(CollectContext ctx); }`
  - `CollectStats run(long taskId)`
  - `ReconcileReport reconcile(long accountId, String region)`
  - `RawResource` 含 `resourceType, resourceId, region, account, name, attrs, tags`

- [ ] **Step 1: 写失败测试**（用内存 `FakeConnector`）

```java
@Test void runs_task_and_writes_cis() { /* 3 个 RawResource → 3 个 CI */ }
@Test void advances_cursor() { /* 第二次运行从游标继续 */ }
@Test void marks_missing_after_three_rounds() { /* 资源消失 3 轮后状态 offline */ }
@Test void retries_on_connector_error() { /* 前两次抛异常，第三次成功；run.status=success */ }
```

- [ ] **Step 2: 运行确认失败**
- [ ] **Step 3: 实现账号/任务/游标表、调度（ShedLock）、批写入、对账**
- [ ] **Step 4: 运行确认通过**
- [ ] **Step 5: 提交** `git commit -m "feat: collection framework with connector spi"`

估算 6 人天。

---

### Task 8: 华为云连接器

**Files:**
- Create: `cmdb-discovery/src/main/java/com/acme/cmdb/discovery/connector/huawei/HuaweiConnector.java`
- Create: `cmdb-discovery/src/main/java/com/acme/cmdb/discovery/connector/huawei/HuaweiResourceNormalizer.java`
- Create: `cmdb-discovery/src/test/resources/fixtures/huawei/{ecs,vpc,subnet,eip,evs,rds,elb,sg}.json`
- Test: `cmdb-discovery/src/test/java/com/acme/cmdb/discovery/connector/huawei/HuaweiConnectorTest.java`

**Interfaces:**
- Consumes: `CloudConnector`
- Produces: `provider() = "huawei"`；覆盖 8 类资源 → 统一 CI 类型与属性

- [ ] **Step 1: 写失败测试**（fixture 驱动，不连真实云）

```java
@Test void normalizes_ecs_fixture() { /* 字段映射：private_ip/spec/status/az/tags */ }
@Test void rerun_is_idempotent() { /* 同 fixture 跑两次，CI 数不变、version 只加一次 */ }
@Test void missing_field_becomes_unknown_not_exception() { /* spec=null → attrs.spec="unknown" */ }
@Test void maps_eip_binding_relation() { /* EIP→ECS 生成 CONNECTS_TO 候选关系 */ }
```

- [ ] **Step 2: 运行确认失败**
- [ ] **Step 3: 实现 SDK 调用（分页、限流、重试）与规范化；fixture 模式下走本地 JSON**
- [ ] **Step 4: 运行确认通过**
- [ ] **Step 5: 提交** `git commit -m "feat: huawei cloud connector for 8 resource types"`

估算 10 人天。

---

### Task 9: Kubernetes 基础采集

**Files:**
- Create: `cmdb-discovery/src/main/java/com/acme/cmdb/discovery/connector/k8s/K8sConnector.java`
- Create: `cmdb-discovery/src/main/java/com/acme/cmdb/discovery/connector/k8s/K8sNormalizer.java`
- Create: `cmdb-discovery/src/test/resources/fixtures/k8s/cluster-snapshot.json`
- Test: `cmdb-discovery/src/test/java/com/acme/cmdb/discovery/connector/k8s/K8sConnectorTest.java`

**Interfaces:**
- Consumes: `CloudConnector`（通过 `CollectContext.cluster()` 传入 kubeconfig）
- Produces: cluster/node/namespace/workload/pod/service/ingress 的 CI 与 ownerRef 关系

- [ ] **Step 1: 写失败测试**

```java
@Test void maps_pods_to_workload_via_owner_ref() { /* RUNS_ON / DEPLOYS 边 */ }
@Test void terminated_pods_are_sampled() { /* 超过保留窗口的 Pod 不入图，只计数 */ }
@Test void namespace_maps_to_org_unit_tag() { /* ns=aaa → tags.system=aaa */ }
```

- [ ] **Step 2: 运行确认失败**
- [ ] **Step 3: 用 fabric8 client 读取快照（fixture 模式用 JSON），实现规范化与关系生成**
- [ ] **Step 4: 运行确认通过**
- [ ] **Step 5: 提交** `git commit -m "feat: kubernetes collector with owner-ref relations"`

估算 6 人天。

---

### Task 10: 最小 RBAC、审计与 Inventory

**Files:**
- Create: `cmdb-boot/src/main/resources/db/migration/V6__security.sql`
- Create: `cmdb-security/src/main/java/com/acme/cmdb/security/{PermissionEvaluator,AuditAspect,AuditWriter}.java`
- Create: `cmdb-openapi/src/main/java/com/acme/cmdb/api/InventoryController.java`
- Create: `cmdb-openapi/src/main/java/com/acme/cmdb/api/AuditController.java`
- Test: `cmdb-security/src/test/java/com/acme/cmdb/security/RbacAuditTest.java`

**Interfaces:**
- Consumes: `app_user/role/permission/user_role/audit_log` 表
- Produces:
  - `boolean hasPermission(AuthPrincipal p, String code)`；`boolean canEditService(AuthPrincipal p, long serviceId)`
  - `@Audited(action="ci.update")` 切面；`AuditWriter.write(AuditEntry e)` 计算 `hash_self`
  - `Map<String,Object> ansibleInventory(InventoryQuery q)`

- [ ] **Step 1: 写失败测试**

```java
@Test void read_only_user_cannot_write_ci() { /* 403 CMDB-4030 */ }
@Test void update_writes_audit_with_hash_chain() { /* 两条记录 hash_prev 链接正确 */ }
@Test void inventory_groups_by_service() { /* 返回 {group:{hosts:[...]}} */ }
```

- [ ] **Step 2: 运行确认失败**
- [ ] **Step 3: 实现权限求值、审计切面与哈希链、Inventory 输出**
- [ ] **Step 4: 运行确认通过**
- [ ] **Step 5: 提交** `git commit -m "feat: rbac audit and ansible inventory"`

估算 5 人天。

---

### Task 11: M1 验收与性能基线

**Files:**
- Create: `scripts/seed-100k.sql`
- Create: `cmdb-boot/src/test/java/com/acme/cmdb/perf/PerfBaselineTest.java`
- Create: `docs/reports/2026-10-19-m1-acceptance.md`

**Interfaces:**
- Consumes: 前 10 个任务的全部能力
- Produces: 验收报告（覆盖率、P95 延迟、采集吞吐、已知缺口）

- [ ] **Step 1: 写性能测试**（`@Tag("perf")`，默认不跑）

```java
@Test void point_query_p95_under_200ms() { /* 1000 次随机 CI 查询，P95 断言 ≤200ms */ }
@Test void three_hop_topology_p95_under_2s() { /* 50 次，P95 ≤2s */ }
```

- [ ] **Step 2: 运行确认失败（先无数据/无索引）**
- [ ] **Step 3: 造 10 万 CI / 100 万关系数据，补索引，跑采集吞吐基准**
- [ ] **Step 4: 运行确认通过，记录结果到验收报告**
- [ ] **Step 5: 提交** `git commit -m "test: m1 performance baseline and acceptance report"`

估算 3 人天。

---

## M2–M4 工作包（后续计划按同样格式展开）

| 工作包 | 内容 | 估算（人天） | 依赖 |
|---|---|---|---|
| M2-1 事件通道 | 云事件接入、去重、乱序处理、60 秒埋点 | 15 | M1 采集框架 |
| M2-2 质量引擎 | 六维规则、评分、抽检、看板接口 | 20 | M1 CI 查询 |
| M2-3 治理闭环 | 问题→任务→复核→关闭、SLA、冲突仲裁 UI | 12 | M2-2 |
| M2-4 服务蓝图 | 业务线/系统/模块/应用/服务、完整度计算 | 15 | M1 图投影 |
| M2-5 Agent | Go 采集器、注册/mTLS、增量上报、灰度 | 25 | M1 写入服务 |
| M3-1 影响分析 | 遍历、风险评级、异步任务、报告 | 20 | M2-4 |
| M3-2 基线差异 | 基线快照、核验、差异任务 | 12 | M1 CI 历史 |
| M3-3 开放平台 | Webhook、Kafka、SDK、限流、幂等 | 18 | M1 outbox |
| M3-4 权限审计 | 字段级权限、审计检索、合规报表 | 15 | M1 RBAC |
| M4-1 AI/MCP | 上下文包、MCP 工具、向量检索 | 20 | M3-1 |
| M4-2 压测调优 | 10 万 CI/100 事件每秒/容量验证 | 15 | 全部 |
| M4-3 存量迁移 | Excel 模板、清洗、试运行、回滚 | 15 | M1 导入 |
| M4-4 验收 | 场景验收、安全测试、报告 | 10 | 全部 |
| 前端 | 总览/检索/详情/拓扑/服务/质量/管理页面 | 70 | 各阶段接口 |

## Self-Review

- 覆盖检查：需求 FR-DIS-01~13 中 M1 覆盖 01/03/04/06/07/08/09/10/13；FR-MOD 全量；FR-LCM 的写入/历史；FR-API 的查询/关系/Inventory；FR-SEC 的最小集。未覆盖项均落在 M2–M4 工作包。
- 类型一致性：`CiWriteResult`、`TopologyView`、`CollectStats` 在后续任务中的引用与定义一致。
- Review Focus 5 条均已分配到任务：字段缺失→Task 8；事件乱序→Task 5；IP 漂移→Task 3（唯一键）与 Task 8；锁定字段→Task 3；图库降级→Task 6。
