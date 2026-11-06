# 打回流程改造 · 技术设计与任务分解

> 版本：v1.0（P0-1 / P0-2 / P1-1 ~ P1-5 全量修复）
> 作者：架构师 Bob
> 输入：产品经理《打回流程设计审查缺陷清单》（已确认需求，本文不做产品判断）
> 代码基线：`backend` 403 个 Java 文件 / 218 个 `@Test`；`frontend` React18 + AntD5
> 本轮约束：**只出设计与任务分解，不写业务代码**；Flyway 只新增 V16+

---

## 一、总体方案

### 1.1 一句话主线

**把「打回」从「同一事务内原地重跑 + 状态回溯」改造成「一条可追溯的返工指令（去向 + 原因 + 次数 + 升级）驱动的、异步可观测的、版本化的重生成」，并让打回去向真正落到「重做方」的待办上。**

拆成三层：

| 层 | 现状问题 | 改造后 |
|---|---|---|
| **指令层** | `reject()` 只吃 `reason`，去向只有「原地重生成」一种 | 新增 `rejectTarget`（`REGENERATE / BACK_TO_PREV / MANUAL_EDIT / RETEST_ALL / RETEST_STORY`），落 `stage_approval` 扩展列，实时计算「连续打回次数」，达阈值强制转人工并升级 |
| **执行层** | 生成与状态流转在**同一个 `@Transactional`** 内瞬时完成；`reason` 不进生成上下文 | 打回事务只做「校验 + 留痕 + 状态置位 + 建任务」，生成交给 `GenerationOrchestrator`（异步 + 独立事务），`reason` 经 `GenerationContext` 注入，产物写 `generation_task_id` + `revision_note` |
| **感知层** | `StageApproval` 只写不读；前端零轮询；④ 物理删除旧产物 | 新增 `generation-status` 轮询 + `stage-approvals` 操作记录 + ④ 版本化（`version/active`）+ 版本切换/对比/回滚 + `TodoService` 面向重做方的 `STAGE_REWORK` 待办 |

### 1.2 状态流转图（③④⑧ 三条链，含「原地重生成」与「退回上一节点」）

```mermaid
stateDiagram-v2
    direction TB
    state "① 需求待评审" as S1
    state "需求补充材料中" as SUP
    state "② 需规生成中" as G2
    state "③ 需规待评审" as S3
    state "④ 特性故事生成中" as G4
    state "④ 特性故事待确认" as S4
    state "⑧ 测试报告待确认" as S8
    state "⑧ 测试报告生成中" as G8
    state "⑤ 代码生成评审中" as S5
    state "⑥ 单测验证中" as S6
    state "⑦ 接口测试中" as S7
    state "已完成" as DONE

    [*] --> S1
    S1 --> SUP : ① 打回（REGENERATE/MANUAL_EDIT）
    SUP --> S1 : 重新提交
    S1 --> G2 : ① 确认
    G2 --> S3 : 生成完成

    %% ===== ③ 需规评审 链 =====
    S3 --> G2 : 打回 REGENERATE（异步重生成 v(N+1)）
    S3 --> S4 : 确认 → 自动生成④
    S3 --> SUP : 打回 BACK_TO_PREV（退回①，业务补材料）
    S3 --> S3 : 打回 MANUAL_EDIT（人工在线改需规后复核）

    %% ===== ④ 特性故事 链 =====
    S4 --> G4 : 打回 REGENERATE（异步版本化重生成，旧版 active=false）
    G4 --> S4 : 生成完成（v N+1）
    S4 --> S3 : 打回 BACK_TO_PREV（退回③，需规重评）
    S4 --> S4 : 打回 MANUAL_EDIT（人工改特性/故事后复核）
    S4 --> S5 : ④ 确认

    S5 --> S6
    S6 --> S7
    S7 --> G8
    G8 --> S8

    %% ===== ⑧ 测试报告 链（P1-1：不再重写文档）=====
    S8 --> S5 : 打回 RETEST_ALL / RETEST_STORY（退回⑤重跑）
    S8 --> DONE : ⑧ 确认（全流程完成）

    %% ===== ⑫⑬ 特性级退回（P1-5，可选回退到⑤）=====
    DONE --> S5 : ⑫提测退回 / ⑬UAT退回 且 rejectTo=BACK_TO_SPEC_GEN
    DONE --> DONE : ⑫⑬ 退回 STORY_REWORK（需求状态不变，特性级 REJECTED）
```

**落在 `RequirementStatus` 上的净新增转移（不做新枚举值）**

| # | from | to | 触发 | 备注 |
|---|---|---|---|---|
| 1 | `SPEC_PENDING_REVIEW` | `SUPPLEMENTING` | ③ 打回 `BACK_TO_PREV` | 复用既有 ①「补充材料→重新提交」链路，下游全通 |
| 2 | `FEATURE_STORY_PENDING_CONFIRM` | `SPEC_PENDING_REVIEW` | ④ 打回 `BACK_TO_PREV` | ③ 再确认即触发 ④ 重生成 |
| 3 | `REPORT_PENDING_CONFIRM` | `CODE_GEN_REVIEWING` | ⑧ 打回 `RETEST_ALL/RETEST_STORY` | 复用 `runAutoLoopChain`，替代「重写报告」 |
| 4 | `COMPLETED` | `CODE_GEN_REVIEWING` | ⑫⑬ 退回且 `rejectTo=BACK_TO_SPEC_GEN` | 唯一从终态出边，加投产守卫（已 `RELEASED` 的投产计划引用 → 409） |

> **设计决策（重要）**：**不新增 `RequirementStatus` 枚举值**。理由：
> 1. 前端 `RequirementList.STATUS_STAGE`、`Common.STATUS_COLORS`、`Workbench.TYPE_META`、步骤条倒推（`stageOrder()`）全部与枚举耦合，加值必然连带改 4 处且容易漏；
> 2. 打回的「进行到哪一步 / 第几版 / 谁在重做」本质是**任务态**而非**需求主状态**，用 `generation_task` 承载更内聚；
> 3. 218 个测试中大量断言直接比对 `RequirementStatus`，零新增值 = 零连带。
>
> 仅特性级两个独立枚举新增值（`UAT_REJECTED` / `SUBMIT_TEST_REJECTED`），它们不在需求主链上，改动可控。

### 1.3 同步 vs 异步：哪些留在事务内，哪些改为可观测

| 动作 | 现状 | 改造后 | 理由 |
|---|---|---|---|
| 校验（角色/状态/rejectTarget 合法性） | 同事务 | **保持同步**（事务内） | 失败必须立刻 4xx，不能静默丢 |
| `stage_approval` 打回留痕 | 同事务 | **保持同步**（事务内） | 打回记录不能被生成失败回滚 |
| `stateMachine.transition`（→ `*_GENERATING` / `SUPPLEMENTING` / `SPEC_PENDING_REVIEW` / `CODE_GEN_REVIEWING`） | 同事务 | **保持同步**（事务内） | 前端下一次轮询就能拿到「生成中」 |
| `generation_task` 建单（`PENDING`） | 无 | **保持同步**（事务内） | 任务单是打回的凭据，必须与打回同生共死 |
| `TodoService` 重做待办 | 无（反而生成打回人自己的待办） | **不落表**，改为**按角色实时聚合** | 见 §1.4 |
| **AI 生成（需规/特性故事/报告）** | 同事务同步 | **改为异步**（`GenerationDispatcher` → `aiExecutor`，`afterCommit` 提交，独立 `TransactionTemplate` 事务） | 这是 P0-2 的核心：让 `*_GENERATING` 真实可见；也避免长事务锁 `requirement` 行 |
| 生成完成后的状态推进（→ `*_PENDING_REVIEW` / `*_PENDING_CONFIRM`） | 同事务 | **异步任务内独立事务** | 失败时停在 `*_GENERATING` + `generation_task.state=FAILED`，可重试 |
| `generation_task` 结果回写（`SUCCESS/FAILED`, `versionTo`, `revisionNote`） | 无 | 异步任务内 | 轮询数据源 |
| ⑧ 退回⑤重跑（`runAutoLoopChain`） | 同事务 | **异步**（同上） | ⑤⑥⑦ 可能多轮，同步必然超时 |

**异步开关兜底（保护 218 个测试）**

```yaml
app:
  generation:
    dispatch: ${GENERATION_DISPATCH:ASYNC}   # ASYNC | SYNC
    poll-hint-ms: 1500
```

- `src/test/resources/application-test.yml` 设 `dispatch: SYNC` → 在调用方事务内**内联**执行（与今天行为逐字一致，测试语义零漂移）。
- dev/prod 默认 `ASYNC` → `TransactionSynchronization.afterCommit` 后提交到 `aiExecutor`（`AsyncConfig` 已存在，`corePoolSize=2/max=6`，本次复用不新建线程池；**打回生成与 AI 评审共池需调大 `maxPoolSize` 到 8**，见 T01）。

> **注**：`@Transactional` 测试（如 `StageConfirmServiceTest`）里事务永不提交，`afterCommit` 不会触发。这正是必须保留 `SYNC` 兜底的原因——否则测试中生成永不发生，断言会大面积静默通过（假绿），比报错更危险。

### 1.4 为什么「待办」能自动落到重做方

`TodoService.todosOf(user)` 是**按角色实时聚合**（`rbacService.roleCodesOf` + `requirementRepository.findByArchived(false)` 全表扫描），不落待办表。因此：

- 打回后需求进入 `*_GENERATING`，`status.isWaitingConfirm()==false` → **原本错误地挂在打回人身上的 `STAGE_CONFIRM` 待办在生成期间自动消失**（这就是 P0-2 里「什么都没发生」的假象的根因，被异步化顺带修掉）。生成完成回到 `*_PENDING_CONFIRM` 后该待办会重新出现——此时是**正确**的（确实等打回人复核第 N 版），文案需变成「已按意见生成第 N 版，待你复核」。
- 新增 `STAGE_REWORK` 待办：条件 = 该需求存在 `generation_task.state ∈ {PENDING,RUNNING}` 或「最近一条 `REJECT` 未 `respondedAt`」，且当前用户角色 ∈ `StageRolePolicy.redoOwnerRoles(stage)`。天然只出现在重做方视角。
- **不新增通知表/站内信**（见 §八），弹窗文案改为与能力一致：「已生成重做待办给 {角色}，本页将在生成完成后自动刷新」。

---

## 二、数据模型变更

### 2.1 新增/修改一览

| 表 | 变更 | 目的 |
|---|---|---|
| `generation_task` | **新建** | 生成任务单：状态机、`reason` 快照、版本区间、`revision_note`、错误信息、`payload_json`（retestStoryIds 等）。前端轮询与产物追溯的唯一真源 |
| `stage_approval` | `+ reject_target` / `target_stage` / `reject_seq` / `generation_task_id` / `escalation_level` / `responded_at`；`+` 复合索引 | 打回指令与响应闭环（P0-2 / P1-3 / P1-4） |
| `feature` | `+ version` / `active` / `superseded_at` / `generation_task_id` / `carry_key`；`+` 索引 | ④ 版本化（P1-2） |
| `user_story` | 同上 5 列 + 索引 | ④ 版本化 + 人工成果迁移（P1-2） |
| `spec_document` | `+ generation_task_id` | ③ 产物与「响应了哪条意见」挂钩 |
| `test_report` | `+ generation_task_id` | ⑧ 同上 |
| `feature_phase_record` | ⑫⑬ 退回字段（时间/人/原因/轮次/指定故事） | P1-5 |

### 2.2 Flyway V16（完整 SQL）

`backend/src/main/resources/db/migration/V16__stage_reject_and_generation_versioning.sql`

```sql
-- =====================================================================
-- V16: 打回流程改造 —— 生成任务单 / 打回指令留痕 / ④ 版本化 / ⑫⑬ 退回字段
--
-- 原则：全部为「加表 / 加列 / 加索引」的 additive 变更，不修改、不删除任何
--       历史列与历史数据；V1~V15 一律不动。
-- 兼容：新列对历史行取默认值（feature.user_story 历史行 version=1 / active=TRUE，
--       语义上等价于「唯一的一版且为当前版」）；carry_key 允许为空，由 Java 侧
--       惰性回填（见 §2.5，刻意不在 SQL 里做归一化，避免 SQL 与 Java 算法漂移）。
-- =====================================================================

-- ---------- 1. 生成任务单 ----------
CREATE TABLE generation_task (
    id               BIGINT       PRIMARY KEY,
    requirement_id   BIGINT       NOT NULL,
    stage            VARCHAR(32)  NOT NULL,           -- SPEC_REVIEW / FEATURE_STORY / TEST_REPORT（复用 MergedStageEnum）
    trigger_type     VARCHAR(24)  NOT NULL,           -- AUTO_ADVANCE / REJECT_REGENERATE / REJECT_RETEST / MANUAL_RETRY
    state            VARCHAR(16)  NOT NULL,           -- PENDING / RUNNING / SUCCESS / FAILED
    reject_record_id BIGINT,                          -- 关联 stage_approval.id（action=REJECT）
    reason_text      TEXT,                            -- 打回原因快照（= 生成上下文输入，不可变）
    revision_note    TEXT,                            -- 生成说明：响应了哪条意见 / 本次变更点 / Mock 说明
    version_from     INT,
    version_to       INT,
    payload_json     TEXT,                            -- 扩展载荷：retestStoryIds / targetStage / 指定返工故事
    error_message    TEXT,
    started_at       TIMESTAMP,
    finished_at      TIMESTAMP,
    created_by       BIGINT,
    created_at       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_gt_req_stage ON generation_task (requirement_id, stage, created_at);
CREATE INDEX idx_gt_state ON generation_task (state);

-- ---------- 2. 打回指令留痕（复用 stage_approval，不新建打回表） ----------
ALTER TABLE stage_approval ADD COLUMN reject_target VARCHAR(24);
ALTER TABLE stage_approval ADD COLUMN target_stage VARCHAR(32);
ALTER TABLE stage_approval ADD COLUMN reject_seq INT;
ALTER TABLE stage_approval ADD COLUMN generation_task_id BIGINT;
ALTER TABLE stage_approval ADD COLUMN escalation_level VARCHAR(16);
ALTER TABLE stage_approval ADD COLUMN responded_at TIMESTAMP;
CREATE INDEX idx_sa_req_stage_time ON stage_approval (requirement_id, stage, operate_time);

-- ---------- 3. ④ 版本化：feature ----------
ALTER TABLE feature ADD COLUMN version INT NOT NULL DEFAULT 1;
ALTER TABLE feature ADD COLUMN active BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE feature ADD COLUMN superseded_at TIMESTAMP;
ALTER TABLE feature ADD COLUMN generation_task_id BIGINT;
ALTER TABLE feature ADD COLUMN carry_key VARCHAR(160);
CREATE INDEX idx_feature_req_active ON feature (requirement_id, active, version);

-- ---------- 4. ④ 版本化：user_story ----------
ALTER TABLE user_story ADD COLUMN version INT NOT NULL DEFAULT 1;
ALTER TABLE user_story ADD COLUMN active BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE user_story ADD COLUMN superseded_at TIMESTAMP;
ALTER TABLE user_story ADD COLUMN generation_task_id BIGINT;
ALTER TABLE user_story ADD COLUMN carry_key VARCHAR(160);
CREATE INDEX idx_story_req_active ON user_story (requirement_id, active, version);
CREATE INDEX idx_story_carry ON user_story (requirement_id, carry_key);

-- ---------- 5. 产物反向指回生成任务（③ 需规 / ⑧ 报告） ----------
ALTER TABLE spec_document ADD COLUMN generation_task_id BIGINT;
ALTER TABLE test_report  ADD COLUMN generation_task_id BIGINT;

-- ---------- 6. 特性级 ⑫提测 / ⑬UAT 退回字段 ----------
ALTER TABLE feature_phase_record ADD COLUMN submit_test_reject_time TIMESTAMP;
ALTER TABLE feature_phase_record ADD COLUMN submit_test_reject_operator_id BIGINT;
ALTER TABLE feature_phase_record ADD COLUMN submit_test_reject_operator_name VARCHAR(64);
ALTER TABLE feature_phase_record ADD COLUMN submit_test_reject_reason TEXT;
ALTER TABLE feature_phase_record ADD COLUMN submit_test_reject_round INT NOT NULL DEFAULT 0;
ALTER TABLE feature_phase_record ADD COLUMN submit_test_reject_story_ids VARCHAR(512);
ALTER TABLE feature_phase_record ADD COLUMN uat_reject_time TIMESTAMP;
ALTER TABLE feature_phase_record ADD COLUMN uat_reject_operator_id BIGINT;
ALTER TABLE feature_phase_record ADD COLUMN uat_reject_operator_name VARCHAR(64);
ALTER TABLE feature_phase_record ADD COLUMN uat_reject_reason TEXT;
ALTER TABLE feature_phase_record ADD COLUMN uat_reject_round INT NOT NULL DEFAULT 0;
ALTER TABLE feature_phase_record ADD COLUMN uat_reject_story_ids VARCHAR(512);
```

**为什么 `submit_test_status` / `uat_status` 能在不 ALTER 类型的情况下加枚举值**：两列均为 `VARCHAR(16)`（V1 已确认），`SUBMIT_TEST_REJECTED` = 21 字符 **超长** → 见 V17：

### 2.3 Flyway V17（枚举列宽 + 权限点 + 角色授权）

`backend/src/main/resources/db/migration/V17__reject_permissions_and_status_width.sql`

```sql
-- =====================================================================
-- V17: ⑫⑬ 退回状态列宽 + 新权限点 + 角色授权
--
-- 1) feature_phase_record.submit_test_status 原为 VARCHAR(16)，
--    SUBMIT_TEST_REJECTED 需 21 字符 → 扩到 VARCHAR(24)。
--    uat_status 加 UAT_REJECTED（12 字符）本可容纳，但统一扩到 24 以防后续演进。
--    只扩宽不缩窄，对既有数据无影响。
-- 2) 新增 3 个按钮权限点（menu id 100~102，避开既有 1~97）。
-- =====================================================================

ALTER TABLE feature_phase_record MODIFY COLUMN submit_test_status VARCHAR(24) NOT NULL DEFAULT 'NOT_SUBMITTED';
ALTER TABLE feature_phase_record MODIFY COLUMN uat_status VARCHAR(24) NOT NULL DEFAULT 'NOT_DONE';

INSERT INTO menu (id, parent_id, name, type, permission_code, path, icon, sort, visible) VALUES
 (100, 4, '提测退回',         'BUTTON', 'feature:submit-test-reject', NULL, NULL, 3, TRUE),
 (101, 4, 'UAT 退回',         'BUTTON', 'feature:uat-reject',         NULL, NULL, 4, TRUE),
 (102, 7, '特性版本回滚',     'BUTTON', 'feature:version-rollback',   NULL, NULL, 21, TRUE);

-- 平台管理员：全量
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 7000 + id, 1, id FROM menu WHERE id BETWEEN 100 AND 102;

-- 需求管理员：提测退回 + UAT 退回 + 版本回滚
INSERT INTO role_menu (id, role_id, menu_id) VALUES
 (7201, 2, 100), (7202, 2, 101), (7203, 2, 102);

-- QA：提测退回 + UAT 退回（测试不通过是 QA 的职责）
INSERT INTO role_menu (id, role_id, menu_id) VALUES
 (7401, 4, 100), (7402, 4, 101);
```

> **H2 兼容性确认**：dev 用 `jdbc:h2:mem:aird;MODE=MySQL`。`MODIFY COLUMN` 在 H2 MySQL 兼容模式下支持；若在实施时 H2 报语法错，退化为 H2/MySQL 双写法注释（`ALTER TABLE ... ALTER COLUMN ... VARCHAR(24) NOT NULL`），由 T01 在执行 `mvn -Dtest=Smoke` 时验证后择一。**该项列为 T01 的第一个验收动作**（避免 V17 成为最后一个炸点）。

> ⚠️ **实施红线**：`feature.version` / `user_story.version` 是**业务版本号**，**严禁**加 `@jakarta.persistence.Version` 注解。一旦加上，Hibernate 会把它当乐观锁版本位，任何「新建 v2 + 更新 v1 为 inactive」的批量写都会因版本冲突抛 `OptimisticLockException`，且与 `synchronized transition` 的既有并发模型冲突。字段声明必须为普通 `Integer version`。

### 2.4 ④ 版本化：为什么选方案 A，不选快照表

| 维度 | 方案 A：`version + active` 标记 | 方案 B：`feature_snapshot` / `story_snapshot` 快照表 |
|---|---|---|
| 表数量 | 0 新增（只在既有表加 5 列） | 至少 2 张（严格说 4 张：feature / story / AC / story_repo_link，否则对比只能做到浅层） |
| 历史行迁移 | 默认值即正确（`version=1, active=TRUE`） | 需要一次性全量回填快照（老需求首次重生成时才建快照，逻辑分叉） |
| **对既有查询的冲击** | 需要给 `findByRequirementId` 加 `active` 过滤，**但可用 `@Query` 覆盖同名方法**，调用点零改动（`PipelineService`/`AutoLoopOrchestrator`/`ExcelExportService`/`RequirementService.summary`/`SubmitTestService` 等 12 处全部自动变正确） | 无需改既有查询 |
| 旧版可回滚 | 双向：把 `active` 翻回即可（一次 UPDATE） | 需要「快照 → 实体」的反向物化，容易丢字段 |
| 人工成果保留 | 旧版整体还在，且可通过 `carry_key` 把 AC 澄清/手改故事点/仓库关联**迁移到新版** | 旧版是只读副本，成果留在副本里，新版仍需迁移逻辑 |
| 对比实现 | 两版各查一次，按 `carry_key` 对齐即可 | 从 JSON/blob 反序列化后对比，AC 级要对齐更麻烦 |
| 风险 | 忘记加 `active` 过滤 → 历史故事泄漏进 ⑤⑥⑦/Backlog/Excel | 表数量翻倍 + 双向物化代码 |

**选方案 A。** 关键工程手段是「**用 `@Query` 覆盖同名方法，把安全默认值钉在仓储层**」：

```java
// FeatureRepository（UserStoryRepository 同样处理）
@Query("select f from Feature f where f.requirementId = :rid and f.active = true order by f.code")
List<Feature> findByRequirementId(@Param("rid") Long rid);           // 调用点零改动，语义收紧为「当前版」

@Query("select f from Feature f where f.requirementId = :rid order by f.version asc, f.code asc")
List<Feature> findAllVersionsByRequirementId(@Param("rid") Long rid); // 仅版本切换/对比使用

List<Feature> findByRequirementIdAndVersion(Long rid, Integer version);
long countByRequirementIdAndActiveTrue(Long rid);                     // 替换 countByRequirementId（编译期暴露调用点）
```

**对现有查询的影响面（必须逐个改，遗漏即 bug）**

| 调用点 | 现状 | 处理 |
|---|---|---|
| `PipelineService.generateFeaturesAndStories` | `findByRequirementId` 后**物理删除** | 改为 `...AndActiveTrue` 取旧版 → 置 `active=false`（不删） |
| `PipelineService.generateTestReport` / `AutoLoopOrchestrator.run` | `findByRequirementId` | 仓储覆盖后自动只含当前版 ✅ |
| `RequirementService.summary`（featureCount/storyCount） | `countByRequirementId` + `findByRequirementId().size()` | 改用 `countByRequirementIdAndActiveTrue` / 覆盖后的 list ✅ |
| `RequirementController.userStories(featureId)` | `findByFeatureId` | 仓储覆盖加 `active=true` ✅ |
| `SubmitTestService.toItemVO` | `findByFeatureId` | 同上 ✅ |
| `ExcelExportService` / `SprintService` / `BacklogService` | `findByRequirementId` / `findBySprintId` / `findBySprintIdIsNull` | 前两个覆盖后自动 ✅；**`findBySprintIdIsNull`（Backlog）必须显式加 `active=true`**，否则旧版故事会漂进 Backlog ⚠️ |
| **`ArtifactResultService.groupByStory`** | 按 `artifactResult.userStoryId` 分组，直接 join 故事 | **必须过滤 `active`**，否则 ④ 重生成后 ⑤⑥⑦ 面板会显示已废弃故事的旧文件结果 ⚠️（这是本次最易漏的一处） |
| `AcceptanceCriteria` | 挂在 storyId 上 | 无需改：旧版 story 保留 → AC 保留 ✅ |

### 2.5 `carry_key`：人工成果跨版本迁移的锚点

`carryKey(title)` = 标题归一化（小写、去掉空白/全角空格、去掉标点、保留中日韩与字母数字）。**刻意不在 SQL 里回填**，因为 SQL 的归一化（`LOWER/REPLACE`）无法可靠处理标点，必然与 Java 实现漂移 → 匹配率下降且难排查。改为**读时惰性**：

```
matchedKey(feature/story) = (carry_key != null) ? carry_key : carryKey(title)   // 旧数据自动兜底
```
首次重生成命中后回写 `carry_key`（一次性补齐，无需迁移脚本）。

**迁移的三类人工成果（P1-2 的实质）**

| 人工成果 | 载体 | 迁移规则 |
|---|---|---|
| AC 澄清状态 | `acceptance_criteria.status/clarified_by/clarified_at` | 按 `carry_key` 命中故事 → 按 AC **顺序号**（`AC-{code}-01/02/03`）把旧版 `CLARIFIED` 打到新版同序号 AC 上；内容不一致时仍标记澄清但写 `revision_note` 提示复核 |
| 手改故事点 | `user_story.story_point` + `story_point_source='MANUAL_ADJUSTED'` | 仅当 `MANUAL_ADJUSTED` 时继承；`AI_ESTIMATED` 用新版估值 |
| 故事-仓库关联 | `story_repo_link.userStoryId` | 命中后**改指到新故事 id**（不复制，避免 UNIQUE 冲突），保留 `source=MANUAL` 与 `humanOverridden` |
| 故事/特性牵头人 | `leader` | 命中即继承（人工指派成本最高） |

未命中（新故事）→ 纯新增，无迁移。

### 2.6 打回记录：复用 `StageApproval` 还是新建 `stage_reject_record`？

**复用 `StageApproval`（加 6 个可空列）。** 理由：

1. **操作记录区要按时间线混排**「③ 打回 → AI 重生成完成 → ③ 确认通过」。若打回拆到独立表，前端要两次查询 + 客户端归并排序，分页/游标都会退化；后端也要写 union 查询。单表天然有序。
2. **审计口径统一**：`stage_approval` 已是「卡点动作留痕」的单一来源（`RequirementService.stages()` 已读它渲染 `approvedBy/approvedAt`），打回只是另一种 `action`，不是另一个概念。
3. **`idx_sa_req (requirement_id, stage)` 已存在**，V16 再加 `(requirement_id, stage, operate_time)` 即可支撑「按阶段倒序取最近 N 条」。
4. 新列全部 nullable → 历史行无需回填，`StageConfirmServiceTest` 中对 APPROVE 的断言完全不受影响。
5. 若要独立表，还得处理「同一个语义实体被拆两处」的一致性问题（如同一次打回既有 REJECT 又有 SUBMIT），得不偿失。

### 2.7 打回次数：实时 count，不存冗余计数

- **实时计算**，语义是「**自上次通过以来的连续打回次数**」（P1-3 的「连续」要求）：

```java
// 数据源：stage_approval 按 (requirement_id, stage, operate_time asc)
// 倒序扫描，遇到 action=APPROVE 或 action=ROLLBACK 即停止
int consecutiveRejects(reqId, stage);
```
单需求单阶段记录数经验值 < 10 条，走已有索引 < 1ms，无需缓存。

- **不存 `requirement.reject_count` 冗余字段**：冗余计数需要「确认时清零 / 回滚时回退」两处同步，一旦漏写就永久错位；而它要驱动的只有「阈值判断」与「弹窗提示第几版」，实时算足够。
- 但 `stage_approval.reject_seq` **要存**：它是「该次打回在其 `stage` 内的序号」的**事件快照**（写入时 `= count + 1`，此后不变），不是聚合值。存它的目的是让「第 2 次打回」「第 3 次打回」在时间线上可稳定排序与引用（`generation_task` / 前端文案 / 审计回溯都要用），且并发下由 `requirement` 行写操作串行化保证单调。这与「冗余统计字段」是两件事。
- 升级（escalation）级别也落 `stage_approval.escalation_level` 快照：`NONE / WARN / FORCED_MANUAL`，便于事后追责「第几次开始不许再让 AI 重写」。

---

## 三、接口设计

> 统一响应 `{code, message, data}`（`ApiResponse`），业务异常走 `BusinessException` → `GlobalExceptionHandler` 映射 HTTP 状态。
> 错误码约定沿用既有：**400** 参数非法 / **403** 角色或权限不足 / **404** 资源不存在 / **409** 状态冲突。
> **不涉及**「数据库状态」相关路径（该能力由另一个独立任务负责，本设计不新增任何 `/db-status`、`/datasource`、`/connection` 类路径；新增路径前缀全部落在 `/requirements/{id}/…`、`/features/{id}/…`、`/stories/{id}/…` 下）。

### 3.1 打回（扩展现有）

```
POST /api/v1/requirements/{id}/stages/{stage}/reject
权限点：沿用各卡点权限点 —— REQ_REVIEW: req:confirm / SPEC_REVIEW: spec:confirm
        / FEATURE_STORY: feature:confirm / TEST_REPORT: report:confirm
        （+ StageRolePolicy 双重校验，与 confirm 完全一致）
```

**入参**
```json
{
  "reason": "需规缺少异常分支处理，且未定义批量导入回滚策略",     // 必填，非空
  "rejectTarget": "REGENERATE",      // 可选，缺省按阶段默认；枚举见下表
  "targetStage": "SPEC_REVIEW",      // MANUAL_EDIT / BACK_TO_PREV 时的显式去向（可省略，服务端推导）
  "retestStoryIds": [1001, 1002]     // 仅 TEST_REPORT + RETEST_STORY 必填
}
```

**`stage` × `rejectTarget` 合法矩阵与默认值**

| stage | 合法 `rejectTarget` | 缺省 | 状态效果 |
|---|---|---|---|
| `REQ_REVIEW` | `REGENERATE` / `MANUAL_EDIT` | `REGENERATE` | → `SUPPLEMENTING` |
| `SPEC_REVIEW` | `REGENERATE` / `BACK_TO_PREV` / `MANUAL_EDIT` | `REGENERATE` | `REGENERATE`→`SPEC_GENERATING`；`BACK_TO_PREV`→`SUPPLEMENTING`；`MANUAL_EDIT`→原地 `SPEC_PENDING_REVIEW` |
| `FEATURE_STORY` | `REGENERATE` / `BACK_TO_PREV` / `MANUAL_EDIT` | `REGENERATE` | `REGENERATE`→`FEATURE_STORY_GENERATING`；`BACK_TO_PREV`→`SPEC_PENDING_REVIEW`；`MANUAL_EDIT`→原地 |
| `TEST_REPORT` | `RETEST_ALL` / `RETEST_STORY` | `RETEST_ALL` | 均 → `CODE_GEN_REVIEWING`（异步重跑 ⑤⑥⑦→⑧） |

**出参**
```json
{
  "requirementId": 42,
  "status": "SPEC_GENERATING",
  "statusLabel": "需规生成中",
  "rejectRecordId": 987654321,
  "rejectSeq": 2,
  "escalationLevel": "NONE",
  "generationTaskId": 555000111,
  "generationState": "PENDING",
  "submitterNotifiedRoles": ["REQ_MANAGER"]
}
```

**错误码**

| 码 | 场景 | message 示例 |
|---|---|---|
| 400 | `reason` 空 | `打回原因必填` |
| 400 | `rejectTarget` 非法 / 与该 stage 不匹配 | `阶段「需规评审」不支持去向「RETEST_ALL」（合法：REGENERATE/BACK_TO_PREV/MANUAL_EDIT）` |
| 400 | `RETEST_STORY` 缺 `retestStoryIds` | `指定故事返工必须提供 retestStoryIds` |
| 403 | 角色不符 | `当前角色无权打回该阶段` |
| 404 | 需求不存在 | `需求不存在: 42` |
| 409 | 状态非待确认 | `当前阶段状态为「需规生成中」，不可打回` |
| 409 | 连续打回达阈值仍要求 `REGENERATE` | `该阶段已连续打回 3 次（上限 3），请改用「转人工编辑」或「退回上一节点」` |
| 409 | ⑫⑬ 退回时需求已被已投产计划引用 | `需求已纳入已投产计划 REL-2026-001，不可退回开发` |

### 3.2 打回记录查询（P0-2 核心）

```
GET /api/v1/requirements/{id}/stage-approvals?stage=SPEC_REVIEW&action=REJECT&limit=50
权限：仅登录（与 GET /requirements/{id}/detail 口径一致，详情页内可见）
```

**出参**（`operate_time desc`）
```json
[{
  "id": 987654321,
  "stage": "SPEC_REVIEW",
  "stageLabel": "需规评审",
  "action": "REJECT",
  "rejectTarget": "REGENERATE",
  "targetStage": null,
  "rejectSeq": 2,
  "escalationLevel": "NONE",
  "operatorId": 3, "operatorName": "张开发", "operatorRole": "DEVELOPER",
  "operateTime": "2026-11-05T10:12:33Z",
  "comment": "需规缺少异常分支处理…",
  "generationTaskId": 555000111,
  "generationState": "SUCCESS",
  "artifactVersion": 3,
  "revisionNote": "响应打回意见（第2次）：补充异常分支与批量导入回滚策略",
  "respondedAt": "2026-11-05T10:12:41Z"
}]
```
错误码：`404` 需求不存在；`400` `limit>200`。

### 3.3 生成状态查询（供前端轮询，P0-2 核心）

```
GET /api/v1/requirements/{id}/generation-status?stage=SPEC_REVIEW
权限：仅登录
```

**出参**（`stage` 省略时返回最近一条任务）
```json
{
  "requirementId": 42,
  "status": "SPEC_GENERATING",
  "statusLabel": "需规生成中",
  "running": true,
  "task": {
    "id": 555000111,
    "stage": "SPEC_REVIEW",
    "triggerType": "REJECT_REGENERATE",
    "state": "RUNNING",
    "reason": "需规缺少异常分支处理…",
    "revisionNote": null,
    "versionFrom": 2, "versionTo": null,
    "startedAt": "2026-11-05T10:12:34Z",
    "finishedAt": null,
    "errorMessage": null,
    "progressText": "正在按打回意见重写需规 v3（已运行 4s）"
  },
  "pollAfterMs": 1500
}
```
- `running=false` 且 `task=null` → 无进行中生成，前端停止轮询。
- 前端轮询节奏由 `pollAfterMs` 驱动，不硬编码。

**错误码**：`404` 需求不存在。

### 3.4 生成失败重试

```
POST /api/v1/requirements/{id}/generation-status/retry
权限：同该 stage 的卡点权限点
入参：{ "taskId": 555000111 }
出参：{ "generationTaskId": 555000222, "state": "PENDING" }
错误码：403 角色不符 / 404 task 不存在 / 409 该 task 非 FAILED 或已有 RUNNING 任务
```

### 3.5 ④ 版本查询 / 版本清单 / 回滚 / 对比

```
GET /api/v1/requirements/{id}/features?version=latest|N
权限：仅登录
```
- `version=latest`（缺省）= `active=true`（等价于改造前行为，前端零改动可继续工作）
- `version=N` = 该版全部 feature（含 `active=false`）
- 出参在既有 `featureService.toVO` 基础上追加 `version` / `active` / `carryKey` / `supersededAt`
- 错误码：`400` 非法 version（非数字或 <1）/ `404` 需求不存在

```
GET /api/v1/requirements/{id}/user-stories?version=latest|N&featureId=
权限：仅登录
```
（扩展既有接口，行为同上；`featureId` 与 `version` 互斥优先 `featureId`）

```
GET /api/v1/requirements/{id}/feature-versions
权限：仅登录
```
```json
[{
  "version": 2, "active": true,
  "featureCount": 3, "storyCount": 7, "acTotal": 21, "acClarified": 18,
  "generationTaskId": 555000111,
  "revisionNote": "响应打回意见（第1次）：拆分「审核处理」为三个故事",
  "createdAt": "2026-11-05T10:20:00Z", "supersededAt": null
}, {
  "version": 1, "active": false,
  "featureCount": 3, "storyCount": 7, "acTotal": 21, "acClarified": 20,
  "revisionNote": "AI 首次生成（v1）",
  "createdAt": "2026-11-04T09:00:00Z", "supersededAt": "2026-11-05T10:20:00Z"
}]
```

```
POST /api/v1/requirements/{id}/feature-versions/{version}/rollback
权限点：feature:version-rollback（需求管理员 / 平台管理员）
入参：{ "reason": "v2 漏掉了监管报送故事" }
出参：{ "activeVersion": 1, "auditLogId": ... }
错误码：400 缺 reason / 403 无权限 / 404 版本不存在
        / 409 需求已越过 ④（当前状态 ∉ {FEATURE_STORY_PENDING_CONFIRM, FEATURE_STORY_GENERATING}）
```
- 效果：目标版 `active=true`，其余 `active=false` + `superseded_at=now`；写 `stage_approval(action=ROLLBACK, comment=reason)`；**不删除任何数据**。
- 对比本身**不建设后端 diff 接口**：前端 `GET features?version=1` + `?version=2` 各拉一次，按 `carryKey` 在客户端对齐（列表量 < 50 条，无需后端算 diff）。少一个接口 = 少一处一致性负担。

### 3.6 ⑫ 提测退回 / ⑬ UAT 退回（P1-5）

```
POST /api/v1/features/{id}/submit-test/reject        # 主入口（提测管理页按特性行）
POST /api/v1/stories/{id}/submit-test/reject         # PM 指定契约：从故事视角发起，内部转父特性
POST /api/v1/features/{id}/uat/reject
POST /api/v1/stories/{id}/uat/reject
权限点：提测退回 feature:submit-test-reject；UAT 退回 feature:uat-reject
        （角色：REQ_MANAGER / QA；PLATFORM_ADMIN 放行）
```
**入参（4 个接口一致）**
```json
{
  "reason": "UAT 发现审批流退回后状态未回滚",
  "rejectTo": "STORY_REWORK",          // STORY_REWORK（默认）| BACK_TO_SPEC_GEN
  "storyIds": [1001, 1003]             // 可选：指定不合格故事，回填 feature_phase_record.*_reject_story_ids
}
```
**出参**
```json
{
  "featureId": 7001, "requirementId": 42,
  "submitTestStatus": "SUBMIT_TEST_REJECTED", "submitTestStatusLabel": "提测退回",
  "uatStatus": "UAT_REJECTED", "uatStatusLabel": "UAT 不通过",
  "rejectRound": 1,
  "requirementStatus": "COMPLETED",
  "generationTaskId": null,
  "todosCreatedForRoles": ["DEVELOPER", "REQ_MANAGER"]
}
```
**语法/状态规则**

| `rejectTo` | feature 级 | 需求级 |
|---|---|---|
| `STORY_REWORK`（默认） | `submitTestStatus→SUBMIT_TEST_REJECTED` / `uatStatus→UAT_REJECTED`，写退回人/时间/原因/轮次/故事 | **不变**（保持 `COMPLETED`），只挂返工待办 |
| `BACK_TO_SPEC_GEN` | 同上 + `submitTestStatus→NOT_SUBMITTED` | `COMPLETED → CODE_GEN_REVIEWING`，建 `generation_task(trigger=REJECT_RETEST)` 异步重跑 ⑤⑥⑦→⑧→回到 `REPORT_PENDING_CONFIRM` |

错误码：`400` reason 空 / `rejectTo` 非法 / `storyIds` 不属于该特性；`403` 角色不符；
`404` feature/story 不存在；`409` 当前提测状态不可退回（如 `NOT_SUBMITTED`）/ 需求已纳入已投产计划。

**退回后如何重新提测（实测门禁已天然兼容，改动量比预期小）**

核对 `PhaseGateService`（`backend/.../service/PhaseGateService.java:60-90`）后确认：

- `assertFeatureReadyForSubmitTest` 只在 `rec.getSubmitTestStatus() == SUBMITTED` 时抛 409，因此 `SUBMIT_TEST_REJECTED` **可以直接再次提测**，门禁无需改动；
- `assertFeatureReadyForUatComplete` 只要求 `submitTestStatus == SUBMITTED`，而 UAT 退回只改 `uatStatus`、不动 `submitTestStatus`，因此 **UAT 退回后可直接再次标记完成**，门禁同样无需改动；
- 真正要改的只有 3 处：
  1. `SubmitTestService.list()` 的 `status` 分支新增 `SUBMIT_TEST_REJECTED` / `UAT_REJECTED` 两个筛选值；
  2. `toItemVO` 的 `submitDisabledReason` / `uatDisabledReason` 文案（当前 `SUBMITTED` 一律判为「该特性已提测」，退回场景要改成「已提测退回，可重新提测」）；
  3. `submitTest()` / `uatComplete()` 在重提时把 `*_reject_round` 保留、并把 `*_reject_reason` 追加进审计（不覆盖历史）。
- ⚠️ 例外：`rejectTo=BACK_TO_SPEC_GEN` 时需求回退到 `CODE_GEN_REVIEWING`，`isAll8StagesPassed` 会返回 false → 重新提测被拒是**正确行为**（必须先重新走完 ⑤⑥⑦⑧ 并再次确认完成）。


### 3.7 权限点汇总（新增 3 个）

| 权限点 | 挂载菜单 | 授予角色 |
|---|---|---|
| `feature:submit-test-reject` | 4 提测管理 | REQ_MANAGER、QA |
| `feature:uat-reject` | 4 提测管理 | REQ_MANAGER、QA |
| `feature:version-rollback` | 7 需求详情 | REQ_MANAGER |

> 打回本身**不新增权限点**，继续复用 `req:confirm / spec:confirm / feature:confirm / report:confirm`——与 `ConfirmBar` 现有按钮显示逻辑一致（有确认权即有打回权），避免前端还要多查一个 `hasAuthority`。

---

## 四、关键流程时序图

### 4.1 ③ 需规评审打回 → 重生成（reason 注入 + 生成中可观测 + 完成版本提示）

```mermaid
sequenceDiagram
    autonumber
    participant UI as ConfirmBar(前端)
    participant C as RequirementController
    participant SR as StageRejectService
    participant SM as StateMachineService
    participant SA as StageApprovalRepo
    participant GT as GenerationTaskRepo
    participant TL as TodoService
    participant D as GenerationDispatcher
    participant O as GenerationOrchestrator
    participant SD as SpecDocService
    participant MA as MockAiService

    UI->>C: POST /requirements/42/stages/SPEC_REVIEW/reject {reason, rejectTarget=REGENERATE}
    C->>SR: reject(42, SPEC_REVIEW, user, req)
    SR->>SR: 校验角色(StageRolePolicy) + 状态=SPEC_PENDING_REVIEW
    SR->>SA: consecutiveRejects(42, SPEC_REVIEW) → seq=2
    alt seq+1 > maxRounds(3) 且 target=REGENERATE
        SR-->>C: 409 已连续打回 3 次，请改用人工编辑/退回上一节点
    else 未超阈值
        SR->>SA: insert(REJECT, reject_target, reject_seq=2, escalation_level=NONE)
        SR->>GT: insert(stage=SPEC_REVIEW, state=PENDING, reason_text, version_from=2)
        SA-->>SR: approvalId
        SR->>SA: update(generation_task_id=taskId)
        SR->>SM: transition(SPEC_PENDING_REVIEW → SPEC_GENERATING)
        Note over SM,TL: 状态一变，status.isWaitingConfirm()=false<br/>打回人身上的「待确认」待办自动消失（P0-2 假象修复）
        SR->>D: dispatch(taskId, ctx{reason, rejectSeq, versionFrom})
        SR-->>C: {rejectRecordId, rejectSeq=2, generationTaskId, generationState=PENDING}
        C-->>UI: 200 + 弹窗提示「已生成重做待办给 [需求管理员]，生成完成后本页自动刷新」

        alt app.generation.dispatch = ASYNC（dev/prod）
            D->>D: afterCommit → aiExecutor.submit
        else SYNC（test profile）
            D->>O: run(ctx) 内联
        end

        O->>GT: update state=RUNNING, started_at
        O->>SD: generate(req, ctx{reason})
        SD->>MA: generateSpecMarkdown(req, ctx)
        MA-->>SD: markdown = 原正文 + 「〇、本次修订说明（响应打回意见：…）」
        SD->>SD: version = 2+1 = 3, generation_task_id=taskId
        SD-->>O: SpecDocument v3
        O->>GT: update state=SUCCESS, version_to=3, revision_note, finished_at
        O->>SM: transition(SPEC_GENERATING → SPEC_PENDING_REVIEW)
        O->>SA: update(responded_at=now)

        par 前端轮询
            UI->>C: GET /requirements/42/generation-status?stage=SPEC_REVIEW
            C-->>UI: {running:true, progressText:"正在按打回意见重写需规 v3…"}
        and 完成
            UI->>C: GET .../generation-status
            C-->>UI: {running:false, task.state=SUCCESS, versionTo:3, revisionNote:"响应打回意见（第2次）…"}
            UI->>UI: reload() + message「需规已生成 v3，已响应：…」
        end
    end
```

### 4.2 ④ 特性故事打回 → 版本化重生成（旧版保留 + 人工成果迁移）

```mermaid
sequenceDiagram
    autonumber
    participant UI as FeatureStoryPanel(前端)
    participant SR as StageRejectService
    participant GT as GenerationTaskRepo
    participant O as GenerationOrchestrator
    participant FV as FeatureVersionService
    participant FR as FeatureRepo
    participant UR as UserStoryRepo
    participant AC as AcService
    participant RL as StoryRepoLinkRepo
    participant MA as MockAiService
    participant SM as StateMachineService

    UI->>SR: POST /stages/FEATURE_STORY/reject {reason, rejectTarget=REGENERATE}
    SR->>SR: 校验 + 连打次数=1（<3）
    SR->>GT: insert(state=PENDING, version_from=1, reason_text)
    SR->>SM: transition(FEATURE_STORY_PENDING_CONFIRM → FEATURE_STORY_GENERATING)
    SR-->>UI: {generationTaskId, generationState=PENDING}

    Note over O: 异步（或 test 下内联）
    O->>GT: state=RUNNING
    O->>FV: regenerate(req, ctx{reason, versionFrom=1})
    FV->>FR: findAllActiveByRequirementId(42)  ← 旧版，不删
    FV->>UR: findActiveByRequirementId(42)
    FV->>MA: generateFeaturesAndStories(req)
    MA-->>FV: drafts（Mock 下与 v1 内容一致，仅标题/结构确定）

    loop 每个 draft（按 carryKey 对齐旧版）
        alt carryKey 命中旧故事
            FV->>UR: 新建 story(version=2, active=true) + 继承 leader / MANUAL_ADJUSTED 故事点 / taskTemplate
            FV->>AC: 按 AC 序号继承 CLARIFIED 状态（内容不一致则 revision_note 提示复核）
            FV->>RL: 把 story_repo_link.userStoryId 从旧 storyId 改指到新 storyId（保留 source=MANUAL）
        else 未命中
            FV->>UR: 新建 story(version=2, active=true, carry_key=新算)
        end
    end
    FV->>FR: 旧 feature/story: active=false, superseded_at=now
    FV->>GT: state=SUCCESS, version_to=2, revision_note="第2版：响应打回意见…（Mock：故事内容同 v1，差异见版本说明）"
    O->>SM: transition(FEATURE_STORY_GENERATING → FEATURE_STORY_PENDING_CONFIRM)

    UI->>UI: 轮询 generation-status → SUCCESS
    UI->>UI: 版本切换器出现（v2 当前 / v1 历史）+ 「查看 v1 与 v2 差异」
    UI->>UI: 编辑/删除按钮在「历史版本」视图下禁用（只读）
```

### 4.3 ⑧ 测试报告打回 → 退回⑤重跑 → 重新出报告（P1-1）

```mermaid
sequenceDiagram
    autonumber
    participant UI as ReportPanel(前端)
    participant SR as StageRejectService
    participant SM as StateMachineService
    participant GT as GenerationTaskRepo
    participant O as GenerationOrchestrator
    participant AL as AutoLoopOrchestrator
    participant AR as ArtifactResultService
    participant PL as PipelineService
    participant MA as MockAiService

    UI->>SR: POST /stages/TEST_REPORT/reject {reason, rejectTarget=RETEST_STORY, retestStoryIds=[1001]}
    SR->>SR: 校验（⑧ 只接受 RETEST_ALL / RETEST_STORY，其它 → 400）
    SR->>GT: insert(stage=TEST_REPORT, trigger=REJECT_RETEST, payload_json={retestStoryIds:[1001]})
    SR->>SM: transition(REPORT_PENDING_CONFIRM → CODE_GEN_REVIEWING)   ← 新增转移
    SR->>SR: 写 stage_approval(REJECT, reject_target=RETEST_STORY, reject_seq, responded_at=null)
    SR-->>UI: {generationTaskId, status=CODE_GEN_REVIEWING}

    Note over O: 异步重跑（不重写文档）
    O->>GT: state=RUNNING
    O->>PL: runAutoLoopChain(req, blockedStoryIds=null, onlyStoryIds=[1001], reason)
    loop ⑤ → ⑥ → ⑦
        PL->>AL: run(req, stage, onlyStoryIds=[1001])
        AL->>MA: generateFileResults(story=1001, round)
        AL->>AR: upsertAll(...)  ← 仅 1001 的结果刷新，其余沿用
        alt 未通过且轮次未超上限
            AL->>MA: 下一轮（round+1，通过率提升）
        else 超限
            AL-->>PL: BLOCK → transition(BLOCKED)，生成任务 FAILED（原因=阻断）
        end
    end
    PL->>MA: generateTestReport(req, stories, cases, …)   → 复用（不"重写文档"，而是重跑后的新汇总）
    PL->>PL: test_report.version+1, generation_task_id
    PL->>SM: transition(REPORT_PENDING_CONFIRM)  ← 回到 ⑧ 待确认
    O->>GT: state=SUCCESS, version_to=报告v2, revision_note="已退回⑤重跑，返工故事：US-…-003"

    UI->>UI: 轮询提示「已退回⑤重跑（第1轮 / 返工故事 1 条）」→ 完成后「测试报告已重出 v2，请复核」
```

---

## 五、前端改动清单

| 文件 | 改什么 | 是否新增组件 |
|---|---|---|
| `frontend/src/api/index.ts` | `requirementApi.reject` 增加 `rejectTarget/targetStage/retestStoryIds`；新增 `stageApprovals`、`generationStatus`、`retryGeneration`、`featureVersions`、`rollbackFeatureVersion`；`requirementApi.features(userStories)` 支持 `version`；`submitTestApi` 增 `rejectSubmitTest/rejectUat`；`storyApi` 增同义方法 | 否 |
| `frontend/src/pages/detail/ConfirmBar.tsx` | 打回弹窗改「**去向选择（Radio）+ 原因（TextArea）」**；按 stage 渲染可选去向；显示「本阶段已连续打回 N 次」；达阈值时置灰 `REGENERATE` 并提示；文案去掉「将通知相关角色处理」，改为实际行为描述 | 否（重构内部） |
| `frontend/src/pages/detail/StageHistoryCard.tsx` | **新增**：卡点区下方「操作记录」时间线（打回人/时间/原因/第几版/去向/生成状态/响应时间） | ✅ 新增 |
| `frontend/src/pages/detail/GenerationStatusBanner.tsx` | **新增**：生成中 `Spin`+进度文案、失败红条+「重试」、完成后「已生成 vN，已响应：…」 | ✅ 新增 |
| `frontend/src/hooks/useGenerationPolling.ts` | **新增**：按 `pollAfterMs` 轮询 `generation-status`，`running=false` 自动停；页面隐藏时暂停（`document.visibilityState`） | ✅ 新增 |
| `frontend/src/pages/RequirementDetail.tsx` | `DetailContext` 增 `generation: {running, task}` + `refreshGeneration`；挂载 `GenerationStatusBanner` 与 `StageHistoryCard`；生成中给阶段内容区加遮罩/`Spin` | 否 |
| `frontend/src/pages/detail/SpecPanel.tsx` | 显示 `generation_task.revision_note`（版本备注）；`running` 时编辑器只读 + 顶部提示「AI 正在按打回意见重写」 | 否 |
| `frontend/src/pages/detail/FeatureStoryPanel.tsx` | 顶部加**版本切换器**（`Select`: v2 当前 / v1 历史）+「对比 v1↔v2」按钮；历史版本视图下隐藏增删改、AC 澄清、关联仓库按钮（只读）；显示 `revisionNote` | 否 |
| `frontend/src/pages/detail/FeatureVersionCompareModal.tsx` | **新增**：按 `carryKey` 对齐的两版故事 diff（新增/删除/字段变更/AC 澄清数变化） | ✅ 新增 |
| `frontend/src/pages/detail/ReportPanel.tsx` | 显示「已退回⑤重跑」状态条（返工故事数/轮次）；`version` 标签；不再提供「重写报告」语义按钮（打回按钮来自 ConfirmBar，label 由后端 `rejectTarget` 文案驱动） | 否 |
| `frontend/src/pages/SubmitTestManage.tsx` | 每行新增「提测退回」「UAT 退回」按钮（按权限点）；退回弹窗含原因 + `rejectTo` + 指定故事（下拉多选该特性下故事）；状态列渲染 `SUBMIT_TEST_REJECTED`(orange) / `UAT_REJECTED`(red) + 退回原因 Tooltip + 第 N 次退回 | 否（弹窗复用内部 Modal） |
| `frontend/src/pages/Workbench.tsx` | `TYPE_META` 增 `STAGE_REWORK`(重做中) / `STAGE_ESCALATION`(打回升级需人工) / `FEATURE_PHASE_REWORK`(特性返工)；顶部统计条加一格「返工中」 | 否 |
| `frontend/src/components/Common.tsx` | `STATUS_COLORS` 增 `FEATURE_STORY_GENERATING` 已有；新增特性级状态色映射 `SUBMIT_TEST_REJECTED`/`UAT_REJECTED`（供提测页复用） | 否 |
| `frontend/src/pages/RequirementList.tsx` | **无新状态**，不改 `STATUS_STAGE`；仅在「当前阶段」单元格补 `打回中` 小标签（来自 `generation.running`，需列表接口带上该字段 → 列为 P2 可选项，见 §八） | 否 |

**统一交互约定**
1. 打回成功后**不关闭到列表页**，停留原页并立即进入轮询态（这是「有变化信号」的关键体感）。
2. 生成中阶段内容区 `Spin` + 顶部 banner，避免用户在旧的 v1 需规上误编辑。
3. 完成后 `message.success` 必须包含**版本号 + 响应的意见摘要**（不是笼统「已打回」）。
4. 历史版本一律只读，并明确标注「历史版本（第 N 版，已被 v(N+1) 取代于 时间）」。

---

## 六、任务分解

> 硬约束：**≤ 5 个任务**；每任务 ≥ 3 个相关文件；T01 必须是基础设施（配置 + 依赖声明 + 建表全部放一起）。
> 并行策略：`T01 → {T02 ∥ T03 ∥ T04} → T05`。T04（前端）按 §3 契约先行开发，不阻塞后端。

---

### T01 · 阶段一：数据模型与基础设施（Flyway V16/V17 + 枚举 + 仓储）

- **涉及文件**
  - `backend/src/main/resources/db/migration/V16__stage_reject_and_generation_versioning.sql`（新增）
  - `backend/src/main/resources/db/migration/V17__reject_permissions_and_status_width.sql`（新增）
  - `backend/src/main/resources/application.yml`（+`app.generation.*`、+`app.stage-reject.max-rounds`、`aiExecutor.maxPoolSize 6→8`）
  - `backend/src/test/resources/application-test.yml`（**新增**，`app.generation.dispatch: SYNC`）
  - `backend/src/main/java/com/bank/aird/enums/`：`GenerationState.java`、`GenerationTrigger.java`、`RejectTarget.java`、`EscalationLevel.java`（新增）；`StageAction.java`（+`ROLLBACK`）；`SubmitTestStatus.java`（+`SUBMIT_TEST_REJECTED`）；`UatStatus.java`（+`UAT_REJECTED`）
  - `backend/src/main/java/com/bank/aird/entity/`：`GenerationTask.java`（新增）；`StageApproval.java`、`Feature.java`、`UserStory.java`、`SpecDocument.java`、`TestReport.java`、`FeaturePhaseRecord.java`（加字段）
  - `backend/src/main/java/com/bank/aird/repository/GenerationTaskRepository.java`（新增）
  - `backend/src/main/java/com/bank/aird/repository/`：`FeatureRepository.java`、`UserStoryRepository.java`（`@Query` 覆盖 `findByRequirementId` / `findByFeatureId` + `findAllVersionsByRequirementId` + `findByRequirementIdAndVersion` + `countByRequirementIdAndActiveTrue`）；`StageApprovalRepository.java`（+`findByRequirementIdAndStageOrderByOperateTimeAsc`、+`findTopByRequirementIdOrderByOperateTimeDesc`）
- **依赖**：无
- **验收标准**
  1. `mvn -q clean test-compile` 通过；应用在 H2(dev) 启动成功、Flyway 从 V15 升到 V17 无错（**V17 的 `MODIFY COLUMN` 是本任务第一个要跑的验证点**，H2 若不支持则按 §2.3 备注切换写法）。
  2. `SELECT * FROM generation_task` 可查；`feature`/`user_story` 历史行 `version=1, active=TRUE`。
  3. `findByRequirementId` 返回结果与改造前逐条一致（演示数据无历史版本）。
  4. 三个新权限点在 `menu` 表存在且 `role_menu` 授权正确（admin 全量、REQ_MANAGER 3 个、QA 2 个）。
- **复杂度**：M

---

### T02 · 阶段二：打回指令 + 异步可观测生成（P0-1 / P0-2 / P1-1 / P1-3 / P1-4 后端）

- **涉及文件**
  - `backend/src/main/java/com/bank/aird/service/StageRejectService.java`（**新增**：去向矩阵校验、`rejectSeq`、阈值升级、留痕、建 `generation_task`、dispatch）
  - `backend/src/main/java/com/bank/aird/service/StageConfirmService.java`（`reject` 委派 + 保留 4 参重载）
  - `backend/src/main/java/com/bank/aird/service/GenerationDispatcher.java`（**新增**：SYNC/ASYNC 双模 + `afterCommit`）
  - `backend/src/main/java/com/bank/aird/service/GenerationOrchestrator.java`（**新增**：`@Async` 任务体 + `TransactionTemplate`，含 FAILED 落库与状态推进）
  - `backend/src/main/java/com/bank/aird/service/GenerationContext.java`（**新增** record：reason/rejectSeq/generationTaskId/versionFrom/retestStoryIds）
  - `backend/src/main/java/com/bank/aird/service/FeatureVersionService.java`（**新增**：版本化重生成 + `carry_key` 匹配 + 三类人工成果迁移 + 旧版 `active=false`）
  - `backend/src/main/java/com/bank/aird/service/SpecDocService.java`（`generate(req, ctx)` 重载，写 `generation_task_id`）
  - `backend/src/main/java/com/bank/aird/service/PipelineService.java`（`generateFeaturesAndStories(req, ctx)` 走版本化；`generateTestReport(req, ctx)`；`runAutoLoopChain` 增 `onlyStoryIds` 参数）
  - `backend/src/main/java/com/bank/aird/service/MockAiService.java`（`generateSpecMarkdown(req, ctx)`：正文追加「本次修订说明」章节；`generateFeaturesAndStories` 返回 `revisionNote`）
  - `backend/src/main/java/com/bank/aird/service/AutoLoopOrchestrator.java`（`run(req, stage, blockedStoryIds, onlyStoryIds)` 重载）
  - `backend/src/main/java/com/bank/aird/service/StateMachineService.java`（新增 §1.2 的 4 条转移）
  - `backend/src/main/java/com/bank/aird/service/StageRolePolicy.java`（+`redoOwnerRoles(stage)`）
  - `backend/src/main/java/com/bank/aird/service/ArtifactResultService.java`（`groupByStory` 过滤 `active` 故事 ⚠️）
  - `backend/src/main/java/com/bank/aird/controller/RequirementController.java`（`reject` 接 `rejectTarget/targetStage/retestStoryIds`）
- **依赖**：T01
- **验收标准**
  1. ③ 打回后：`requirement.status` 立刻变 `SPEC_GENERATING`（接口返回即为该值，不再瞬时跳过）；`generation_task` 有 `PENDING→RUNNING→SUCCESS`；需规 `version+1` 且正文出现「本次修订说明（响应打回意见：…）」。
  2. ④ 打回后：旧版 `active=false`、`superseded_at` 有值；**无任何物理删除**（`count(*)` 递增）；旧故事的 AC 澄清数、`MANUAL_ADJUSTED` 故事点、`story_repo_link` 在新版可见；`ArtifactResultService.groupByStory` 不再返回历史故事行。
  3. ⑧ 打回：不再生成新报告正文前先进入 `CODE_GEN_REVIEWING`；`RETEST_STORY` 只刷新指定故事的文件级结果，其余 `retry_round` 不变；`RETEST_ALL` 全链重跑；最终回到 `REPORT_PENDING_CONFIRM` 且报告 `version+1`。
  4. 连续打回第 4 次且 `rejectTarget=REGENERATE` → 409；`escalation_level` 第 3 次起为 `WARN`。
  5. 生成失败（人为抛错）→ `task=FAILED` + `error_message`，需求停在 `*_GENERATING`，`POST .../generation-status/retry` 可恢复。
  6. `SYNC` 模式下全流程与改造前行为一致（`StageConfirmServiceTest` 全绿）。
- **复杂度**：L

---

### T03 · 阶段三：查询接口 + ⑫⑬ 退回 + 待办重塑（P0-2 读侧 / P1-4 / P1-5 后端）

- **涉及文件**
  - `backend/src/main/java/com/bank/aird/service/StageApprovalQueryService.java`（**新增**：`stage-approvals` 聚合 VO，含 generation_state / artifact_version / responded_at）
  - `backend/src/main/java/com/bank/aird/service/GenerationStatusService.java`（**新增**：`generation-status` + `progressText` + `retry`）
  - `backend/src/main/java/com/bank/aird/controller/RequirementController.java`（+`GET stage-approvals` / `GET generation-status` / `POST generation-status/retry` / `GET feature-versions` / `POST feature-versions/{v}/rollback`；`features`/`user-stories` 接 `version`）
  - `backend/src/main/java/com/bank/aird/service/RequirementService.java`（`stages()` 节点补 `rejectCount` / `lastRejectTarget` / `generationRunning`，不改既有字段）
  - `backend/src/main/java/com/bank/aird/service/SubmitTestService.java`（+`rejectSubmitTest` / `rejectUat`；`list()` 支持 `SUBMIT_TEST_REJECTED` / `UAT_REJECTED`；`toItemVO` 置灰文案分支；重提时保留 `*_reject_round`）
  - `backend/src/main/java/com/bank/aird/service/PhaseGateService.java`（**仅核对后确认无需改动**，若实施中发现 `isAll8StagesPassed` 与退回态冲突再最小调整；本任务负责补一条回归断言）
  - `backend/src/main/java/com/bank/aird/controller/FeatureStoryController.java`（+`features/{id}/submit-test/reject`、`features/{id}/uat/reject`、`stories/{id}/submit-test/reject`、`stories/{id}/uat/reject`）
  - `backend/src/main/java/com/bank/aird/service/TodoService.java`（+`STAGE_REWORK` / `STAGE_ESCALATION` / `FEATURE_PHASE_REWORK`；`STAGE_CONFIRM` 文案按 `lastRejectTarget` 动态化）
  - `backend/src/main/java/com/bank/aird/service/ReleaseGuardService.java`（**新增**或并入 `ReleaseService`：已 `RELEASED` 投产计划引用 → 禁止退回）
- **依赖**：T01（与 T02 并行开发；`stage-approvals` 的 `generation_state` 联调依赖 T02，接口契约先行）
- **验收标准**
  1. `GET stage-approvals` 返回打回+确认混排时间线，`rejectSeq`/`generationState`/`respondedAt` 正确。
  2. `GET generation-status` 在生成中返回 `running=true` + `progressText`；完成后返回 `versionTo` + `revisionNote`。
  3. `GET feature-versions` 列表含两版；`rollback` 后 `active` 翻转、`stage_approval(ROLLBACK)` 有留痕、需求已越过 ④ 时 409。
  4. ⑫提测退回/UAT退回：`SUBMIT_TEST_REJECTED`/`UAT_REJECTED` 落库，退回人/时间/原因/轮次/指定故事齐全；`rejectTo=BACK_TO_SPEC_GEN` 时需求 `COMPLETED→CODE_GEN_REVIEWING` 且建任务。
  5. 退回后可再次提测（`REJECTED→SUBMITTED`），UAT 可再次标记完成。
  6. `todos` 接口：打回后**打回人不再看到**「该阶段待确认」待办；重做方角色看到 `STAGE_REWORK`；达阈值看到 `STAGE_ESCALATION`。
- **复杂度**：M

---

### T04 · 阶段四：前端（去向选择弹窗 + 操作记录 + 轮询 + 版本切换 + ⑫⑬ 退回）

- **涉及文件**：见 §五 全表（13 个文件，其中 4 个新增：`StageHistoryCard.tsx`、`GenerationStatusBanner.tsx`、`FeatureVersionCompareModal.tsx`、`hooks/useGenerationPolling.ts`）
- **依赖**：T01（按 §3 契约开发，可与 T02/T03 并行）
- **验收标准**
  1. 打回弹窗：③④ 出现三选项（按意见重新生成 / 退回上一节点 / 转人工编辑），⑧ 出现两项（重跑全链 / 指定故事返工 + 故事多选），① 只有「补充材料」；达阈值时「重新生成」置灰并提示原因。
  2. 弹窗文案与真实能力一致，不出现「将通知相关角色处理」这类空承诺；改为「已生成重做待办给 [角色]」。
  3. 打回后页面**不跳转**，立即出现生成中 banner，1.5s 轮询，完成后自动 `reload` 并提示新版本号 + 响应意见摘要。
  4. 卡点区出现「操作记录」时间线（打回人/时间/原因/第几版/生成状态）。
  5. ④ 版本切换器可用；切到历史版本时全部编辑类按钮消失/置灰；对比弹窗能列出新增/删除/字段变更。
  6. 提测管理页出现退回按钮与两个新状态标签；退回弹窗可选「指定不合格故事」。
  7. `npm run build` 无 TS 报错；`npm run lint` 无新增 error。
- **复杂度**：M

---

### T05 · 阶段五：测试补齐 + 全量回归 + 端到端走查 + 回滚脚本

- **涉及文件**
  - `backend/src/test/java/com/bank/aird/service/StageRejectServiceTest.java`（**新增**：去向矩阵、seq、阈值 409、留痕字段）
  - `backend/src/test/java/com/bank/aird/service/FeatureVersioningTest.java`（**新增**：版本化不删数据、`carry_key` 命中迁移 AC/故事点/仓库关联、回滚）
  - `backend/src/test/java/com/bank/aird/service/GenerationOrchestratorTest.java`（**新增**：SUCCESS/FAILED/retry、`SYNC` 内联、任务状态机）
  - `backend/src/test/java/com/bank/aird/service/SubmitTestRejectTest.java`（**新增**：⑫⑬ 两状态、重新提测、`rejectTo` 两分支）
  - `backend/src/test/java/com/bank/aird/service/StageConfirmServiceTest.java`（**修改**：补「③ 打回后状态为 SPEC_GENERATING」「④ 打回不删数据」断言；`reject` 4 参重载保持）
  - `backend/src/test/java/com/bank/aird/service/SubmitTestServiceTest.java`（**修改**：`eligibleFeature()` 兼容 `SUBMIT_TEST_REJECTED`；补退回分支）
  - `backend/src/test/java/com/bank/aird/service/AutoLoopOrchestratorTest.java`（**修改**：`onlyStoryIds` 重载断言）
  - `docs/rollback/V16_V17_rollback.sql`（**新增**：手工回滚脚本，**不放 migration 目录**）
  - `README.md`（配置项 `app.generation.dispatch` / `app.stage-reject.max-rounds` 说明）
- **依赖**：T02、T03、T04
- **验收标准**
  1. `mvn test` **全绿**，用例数 ≥ 218 + 新增（不少于 228）；无 `@Disabled` 新增。
  2. 既有 218 个用例**语义未变**（仅 T05 列出的 3 个文件有断言级改动，其余零改动）。
  3. `SYNC` / `ASYNC` 两种模式各跑一遍关键链路测试（`ASYNC` 用 `Awaitility` 或轮询等待，最多 5s）。
  4. 手工端到端（Mock）走查记录：③④⑧ 各打回一次 + ⑫⑬ 各退回一次，截图/日志存入 `docs/`。
  5. 回滚脚本在 H2 上演练可执行（drop 新表 + 回落列宽），确认无残留依赖。
- **复杂度**：M

---

### 6.1 任务依赖图

```mermaid
graph LR
    T01["T01 数据模型与基础设施<br/>Flyway V16/V17 + 枚举 + 仓储<br/>(M)"]
    T02["T02 打回指令 + 异步生成<br/>后端核心 (L)"]
    T03["T03 查询接口 + ⑫⑬ 退回 + 待办<br/>后端读侧 (M)"]
    T04["T04 前端<br/>去向/记录/轮询/版本 (M)"]
    T05["T05 测试补齐 + 回归 + 走查<br/>(M)"]

    T01 --> T02
    T01 --> T03
    T01 --> T04
    T02 --> T05
    T03 --> T05
    T04 --> T05

    classDef infra fill:#e8f0fe,stroke:#3367d6;
    classDef core fill:#fff4e5,stroke:#f29900;
    classDef fe fill:#e6f4ea,stroke:#137333;
    classDef test fill:#fce8e6,stroke:#c5221f;
    class T01 infra;
    class T02,T03 core;
    class T04 fe;
    class T05 test;
```

### 6.2 并行度说明

| 可并行 | 说明 |
|---|---|
| T02 ∥ T03 | 二者只共享 T01 产物与 §3 契约；冲突点在 `RequirementController`（T02 只改 `reject` 方法，T03 只加新方法）→ 建议 T02 先合，T03 rebase |
| T02/T03 ∥ T04 | 前端按 §3 契约 + Mock 兜底数据开发，不阻塞 |
| ❗ 不可并行 | T05 必须最后；T01 的 V16/V17 一旦冻结不允许其他任务改动 |

---

## 七、风险与兼容

### 7.1 对 218 个现有测试的影响

| 测试文件 | 影响 | 处理 |
|---|---|---|
| `StageConfirmServiceTest` | `reject` 新增参数 → **用 4 参重载保持源码兼容**；`rejectWithoutReasonReturns400` 不受影响；`confirm*` 系列不受影响（confirm 路径走 `SYNC` 内联，行为不变） | 零修改即可编译通过；T05 补 2 条新断言 |
| `SubmitTestServiceTest` | 新增枚举值不改既有分支语义；`eligibleFeature()` 的 `NOT_SUBMITTED` 过滤仍成立 | T05 微调（补退回用例），不改既有断言 |
| `AutoLoopOrchestratorTest` | `run(3参)` 保留为重载，旧调用不变 | T05 增 `onlyStoryIds` 用例 |
| `ExcelExportServiceTest` / `ReleaseCascadeRequirementTest` | 用 `findByRequirementId` → 仓储 `@Query` 覆盖后结果集合不变（演示数据无历史版） | 零修改 |
| `SprintServiceTest` / Backlog 相关 | 同上；但 **`findBySprintIdIsNull`（Backlog）必须显式加 `active=true`** | T01 内完成 |
| `StageRolePolicyTest` | 只加方法不改方法 | 零修改 |
| `AcServiceTest` | AC 未改结构 | 零修改 |
| `T10EndToEndIntegrationTest` | 不触碰 ③④⑧ 打回链路 | 零修改 |
| 全部 `@SpringBootTest` | 新增 `application-test.yml` 设 `dispatch=SYNC`，避免异步导致的偶发/假绿 | T01 内完成 |

**结论**：预期 **0 个测试因编译失败而挂**，**0 个测试因行为变更而挂**；`StageConfirmServiceTest` / `SubmitTestServiceTest` / `AutoLoopOrchestratorTest` 会被**增量修改**（只加断言）。

### 7.2 对已有数据的影响

| 数据 | 处理 |
|---|---|
| 老 `feature` / `user_story`（无 `version`） | V16 的 `DEFAULT 1` + `DEFAULT TRUE` 直接正确：唯一一版 = 当前版 |
| 老数据的 `carry_key` 为空 | 读时惰性用 `carryKey(title)` 现算（§2.5），首次重生成命中后回写；**不需要 UPDATE 迁移脚本** |
| 老 `stage_approval`（无新列） | 新列 nullable；查询时 `rejectTarget` 为 null 视作历史「原地重生成」，`respondedAt` 为 null 视作「无需响应」 |
| 老 `feature_phase_record` | 新列 nullable / `round` 默认 0 |
| 老 `spec_document` / `test_report` | `generation_task_id` 为空，前端显示「历史版本（无生成说明）」 |
| 老需求的 ④ 历史（已被物理删除的旧特性/故事） | **不可恢复**，明确告知：本次改造只保证「从现在起不再丢」 |
| `code_sequence` | 版本化会持续消耗 `F-`/`US-` 序号（每版新增一批），编号会更快增长；已评估可接受（3 位补零 → 超过 999 后仍可读） |

### 7.3 回滚方案

| 层级 | 手段 | 影响 |
|---|---|---|
| **首选**：应用级 | 回滚到上一版本镜像（旧代码不读新列、不写新表） | `V16/V17` 是 additive，旧代码可正常在其之上运行 → **零停机语义回滚** |
| 配置级止血 | `app.generation.dispatch: SYNC`（回到同步生成）+ `app.stage-reject.max-rounds: 0`（关闭阈值强制） | 立即退化为「旧行为 + 多了记录」的最保守形态 |
| 数据级 | 执行 `docs/rollback/V16_V17_rollback.sql`（drop `generation_task`、drop 新增索引、把 `feature`/`user_story` 的 `active` 全置 TRUE 后再 drop 列） | **注意**：`active=false` 的历史版本行在 drop 列后会「复活」并全部可见 → 脚本必须先把非当前版行标记为 `archived` 或物理归档到 `*_history` 备份表，否则前端会看到重复故事。**脚本内已按「先备份后 drop」实现** |
| 4 | 禁止使用 Flyway `undo`（`U` 前缀需 Teams 版；项目里 U11~U13 不可依赖） | — |

### 7.4 其他风险

| 风险 | 缓解 |
|---|---|
| 异步任务丢失（进程重启时 `RUNNING` 悬挂） | 启动时 `GenerationTaskRecovery`（T02 内，附加小类）把超过 10 分钟的 `RUNNING` 置 `FAILED(进程重启)`，由用户重试；不引入 scheduler 依赖 |
| `H2` 不支持 `MODIFY COLUMN` | T01 第一个验证动作，已备双写法（§2.3） |
| 版本化后「需求级 storyCount」口径变化 | 统一为 active 计数；`RequirementService.summary` 显式改，T01 编译期暴露所有调用点 |
| `ArtifactResultService.groupByStory` 泄漏历史故事 | 列为 T02 必改项并写进验收标准 ② |
| ⑧ 重跑与 ⑤ 认领门禁冲突 | `runAutoLoopChain` 进入 `UNIT_TEST_VERIFYING` 会过 `ClaimGate`；⑧ 退回时需求已认领完毕 → 门禁天然通过；若认领记录被清则 409，需在 T02 加「退回不清理 claim 记录」的说明 |
| 前端轮询与 `reload` 竞态（生成中用户手动刷新） | `useGenerationPolling` 以 `task.id` 为 key，`reload` 后重置计时器 |
| **Mock 环境诚实性** | 见 §7.5，不接受「看起来有效」 |

### 7.5 Mock 环境下的「真实可见差异」边界（诚实声明）

| 阶段 | Mock 下的差异是否可见 | 具体表现 | 明确做不到的 |
|---|---|---|---|
| ③ 需规 | ✅ **文本级可见** | 正文新增「〇、本次修订说明（响应打回意见：{reason}）」章节；`version+1`；`revision_note` 可查 | 不会真的「按意见调整功能章节内容」——Mock 的正文模板固定 |
| ④ 特性故事 | ⚠️ **仅版本/记录可见** | `version+1`、旧版 `active=false`、`revision_note` 记录「响应第 N 次打回意见」、人工成果迁移可见；**故事清单内容与上一版一致** | 不会真的「因为意见而增删/改写故事」——`MockAiService.generateFeaturesAndStories(req)` 只依赖 `title`，本次**不伪造** |
| ⑧ 测试报告 | ⚠️ **仅版本/记录可见** | 不再重写文档（P1-1 已改为重跑）；重跑后 `test_report.version+1`、返工故事/轮次进 `revision_note`；`RETEST_STORY` 只刷新指定故事的 `artifact_result` | 报告正文的门禁数值是固定值（93.5/100/100），重跑后**数值不变**，不会出现「通过率从 82% 提升到 100%」的假象 |
| ⑤⑥⑦ 重跑 | ✅ 可见 | `retry_round` 递增、`passed` 翻转（概率模型依赖 round）、指定故事的文件级结果更新 | 其余故事结果不变（这是设计意图，非缺陷） |

> 结论：**③ 有文本差异，④⑧ 只有版本与记录差异**。前端文案必须如实表达（例如「已生成第 2 版，本次说明：响应第 1 次打回意见」），不得暗示「内容已按意见重写」。接真实模型时只需替换 `MockAiService` 里 `generateSpecMarkdown/generateFeaturesAndStories` 的 prompt 拼装，`GenerationContext.reason` 已是现成入参。

---

## 八、不做的事（本轮明确排除，避免范围蔓延）

| # | 不做 | 原因 / 后续建议 |
|---|---|---|
| 1 | **不接真实大模型 / 不写 prompt 工程** | 本轮只保证 `reason` 进入生成上下文（`GenerationContext`）。真实模型接入时替换 `MockAiService` 的 3 个生成方法即可，接口已就位 |
| 2 | **不新增 `RequirementStatus` 枚举值**（如 `SPEC_REVISING`） | 见 §1.2 决策；打回的过程态由 `generation_task` 承载。若未来需要「需求列表直接显示打回中」，再加字段也不破坏契约 |
| 3 | **不建站内信 / 邮件 / 企微通知中心** | 复用 `TodoService` 角色聚合即可满足「通知重做方」；真实推送属独立需求 |
| 4 | **不做打回意见的逐条勾选响应**（一条意见一个 `responded_item`） | 本轮只做「一次性 reason + 一段 `revision_note`」。多轮对话式返工是下一个量级 |
| 5 | **不做 ⑤⑥⑦ 的人工打回** | 自闭环已有 `BLOCKED` + 放行/重试/终止三段式，够用；再加人工打回会与阻断处置语义重叠 |
| 6 | **不做 AC 级 diff**（只做到故事级字段 diff） | AC 已在版本化中保留并可继承澄清状态；AC 级 diff 的 ROI 低 |
| 7 | **不做特性级退回后的自动排期/迭代回收** | 退回后故事已在迭代中的处理（是否自动移出 Sprint）属独立议题 |
| 8 | **不做需求列表级「打回中」聚合标签** | §五 中列为 P2；需列表接口额外带 `generation.running` 字段，会加宽列表查询，本轮不做 |
| 9 | **不改 `StageApproval` 为独立打回表** | 见 §2.6 |
| 10 | **不做数据库状态总览页相关任何设计/路径** | 由另一独立任务负责；本设计新增路径均在 `/requirements`、`/features`、`/stories` 命名空间内，无交叉 |
| 11 | **不恢复已被历史物理删除的旧特性/故事** | 数据已丢失，无法恢复；本轮只保证「从现在起不再丢」 |
| 12 | **不做 Flyway `undo` 脚本入库** | 项目内 U11~U13 依赖 Teams 版，不可靠；回滚走 `docs/rollback/*.sql` 手工执行 |

---

## 附录 A：共享知识（给 Engineer）

```
【统一约定】
1. 所有接口返回 {code, message, data}，code=0 成功；异常用 BusinessException(code,msg) 抛出，
   由 GlobalExceptionHandler 转 HTTP（400/403/404/409）。
2. 分页/列表默认按稳定字段排序（feature/story 按 code；stage_approval 按 operate_time desc）。
3. 时间一律 Instant（UTC），DB 列 TIMESTAMP，前端 slice(0,16).replace('T',' ') 显示。

【状态机纪律】
4. 需求状态只允许经 StateMachineService.transition 修改，禁止直接 setStatus 后 save。
5. 本轮新增 4 条转移（§1.2 表），每条必须在 transition 的 action 字段留下可辨识的动作名：
   STAGE_REJECT_BACK_TO_PREV / STAGE_REJECT_MANUAL_EDIT / STAGE_REJECT_RETEST / FEATURE_PHASE_BACK_TO_SPEC。
6. RequirementStatus 不新增枚举值。

【打回纪律】
7. 打回必须：写 stage_approval(REJECT) → 建 generation_task → 再改状态 → 最后 dispatch。
   顺序不可换：任何一步失败都必须整体回滚，不留「打了回但没任务」的半成品。
8. generation_task.reason_text 是打回原因的**不可变快照**，后续任何地方读原因都读它，不再回表查 stage_approval。
9. 生成任务只允许 PENDING→RUNNING→(SUCCESS|FAILED)；FAILED 可经 retry 生成**新 task**，不复用旧 task。
10. 严禁任何打回路径物理删除 feature / user_story / acceptance_criteria / story_repo_link。

【仓储纪律】
11. 所有「按需求查当前产物」的查询必须走 findByRequirementId（已被 @Query 收紧为 active=true）。
    需要历史版本必须显式调 findAllVersionsByRequirementId / findByRequirementIdAndVersion。
12. 新增任何遍历故事的代码，都要自问「这里应该看当前版还是全版本」，默认当前版。

【Mock 诚实纪律】
13. ④⑧ 的 Mock 生成不接 reason（内容不变）。任何前端/文档表述不得声称「内容已按意见重写」。
14. 若未来想让 Mock 也有内容差异，必须显式新增开关并在此处声明，不得偷偷改确定性函数。

【配置】
15. app.generation.dispatch = ASYNC(dev/prod) | SYNC(test)。新增测试若依赖生成产物，必须显式等待或跑在 SYNC。
16. app.stage-reject.max-rounds = 3（连续打回上限，达上限禁止 REGENERATE）。
```

## 附录 B：关键常量

| 常量 | 值 | 位置 |
|---|---|---|
| 连续打回上限 | 3 | `app.stage-reject.max-rounds` |
| 达上限前预警级别 | 第 2 次起 `WARN`，第 3 次 `FORCED_MANUAL` | `EscalationLevel` |
| 轮询间隔 | 1500ms（服务端下发 `pollAfterMs`） | `GenerationStatusService` |
| 悬挂任务回收阈值 | 10 分钟 | `GenerationTaskRecovery` |
| 打回记录查询默认上限 | 50（最大 200） | `StageApprovalQueryService` |
