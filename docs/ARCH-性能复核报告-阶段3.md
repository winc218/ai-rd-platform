# 阶段 3 性能改动复核报告（架构）

> 复核对象：`main` 性能 4 提交 + Hikari 1 提交（`cef5d5d`、`bdab020`、`8ddbedf`、`467e3c8`、`046cce7`）
> 复核时间：2026-11-07 13:1x–13:4x
> 方式：独立起 jar（带 `org.hibernate.SQL=DEBUG`），按接口逐条数语句；另起 300k/50k 行 H2 file 库做契约、索引与并发复核。**未改任何代码。**
> 契约依据：[`ARCH-改造方案-阶段1.md`](ARCH-改造方案-阶段1.md) §5.1 / §6.6。

---

## 一、结论

**代码侧五项全部达标，可以进入阶段 4。** 审计分页在 30 万行、10 并发的原故障场景下复跑：**20/20 请求全部 200，无 OOM、无 500**（修复前基线为 36.7% 500 或 152s 超时）。分页契约与 §5.1 一致，V21 索引随 Flyway 落地，Hikari 运行态为 20。

遗留两条需要带到阶段 4/5 的风险，均**不要求改代码**：

1. **H2 的全局审计排序仍走 tableScan**：30 万行单请求冷态 1.6s、10 并发热态 P95 337ms（首轮 1.8s）；不 OOM，但 L 档首屏偏慢。MySQL/GoldenDB 下预期走 `idx_al_created_at`（InnoDB 二级索引含主键），**尚未在真实库 EXPLAIN 验证**，需写入部署/压测检查项。
2. **M 档端到端压测原始数据仍未提供**：后端证据是「L 单请求 + S 数据 10 并发冒烟」；阶段 3 的 done-when 要求「M 档压测较基线明显改善且有原始数据」，需测试在阶段 4 补跑后才能勾掉（我用 50k 库的单请求数据只作参考，不算压测）。

另有一条工程债：**新分页契约与导出封顶没有自动化测试**，目前全靠本轮手工证据，回归无护栏（P2，不阻塞）。

---

## 二、逐项 SQL 复核（剔除鉴权后）

测法：`java -jar ... --logging.level.org.hibernate.SQL=DEBUG --app.claim.poll-enabled=false --app.claim.remind-enabled=false`，每个请求前后按日志偏移切片，只数 `org.hibernate.SQL` 行；鉴权固定 4 条（`user_role`、`role`、`role_menu`、`menu`）不计入「接口自身 SQL」。

| 接口 | 后端报数 | 我实测（业务 SQL） | 目标 | 结论 |
|---|---|---|---|---|
| `GET /audit-logs?page=1&size=20` | 2 | **2**（select + count，28 行时因 Spring Data 优化少 count=1；20==size 时实测 2） | 2 | ✅ |
| `GET /audit-logs?...&requirementId=` | — | 1–2（无 count 优化时 2） | — | ✅ |
| `GET /audit-logs/export` | ≤5万 或 400 | 1（28 行，count 被优化跳过）；300k 时 400 前固定取 50001 行 | ≤5万 或 400 | ✅（见风险 4） |
| `GET /release-plans/{id}/selectable-tree` | 5 | **5**（计划 / 投产项 / 已完成需求 / 特性 / 故事） | ≤6 | ✅ |
| `GET /requirements?archived=false` | 2 | **2**（需求 + plan 批量） | ≤3 | ✅ |
| `GET /submit-tests` | 4 | **4**（提测记录 / 特性 / 需求 / 故事） | ≤6 | ✅ |
| `GET /todos` | 7 | **7**（需求 / 打回 / 生成任务 / 阻断 / 认领 / 提测退回 / UAT 退回） | ≤12 | ✅ |

实测原始日志（摘录）：

```
=== requirements?archived=false SQL=6 ===        # 4 鉴权 + 2 业务
=== todos SQL=14 ===                             # 4 鉴权 + 3 身份/RBAC 二次查询 + 7 业务
=== submit-tests SQL=11 ===                      # 4 鉴权 + 3 + 4 业务
=== audit-logs p1 s20 SQL=6 ===                  # 4 鉴权 + select + count
=== selectable-tree SQL=9 ===                    # 4 鉴权 + 5 业务
```

> 鉴权开销说明：`JwtAuthFilter` 每请求实时加载权限点（`RbacService.permissionsOf`）固定 4 条；`todos`/`submit-tests` 另因 `currentUser()` + `roleCodesOf` 多 3 条。均为改造前既有行为，不在五个处方目标内，未计入上表。

---

## 三、分页契约复核（对照 §5.1）

| 检查点 | 结果 |
|---|---|
| 默认值 `page=1,size=20` | ✅ 不传参时第 1 页 20 条 |
| `page<1` 归一 | ✅ `page=0&size=500` → 响应 `page=1,size=100`，记录数 28（钳制生效） |
| `size` 上限 | ✅ 500 → 100；`size` 下限 → 1（`size=0` 显式传时归一 1，不报错） |
| 响应结构 | ✅ `data{records,total,page,size}`，`records` 字段与 `AuditLogVO` 齐全 |
| 排序稳定性 | ✅ `created_at DESC, id DESC`；28 行翻两页 20+8，去重后 28 个 id，无重复/漏行 |
| 深页 | ✅ `page=9999` 返回空 `records`，`total` 不变 |
| `requirementId` 过滤 | ✅ 不存在的 id → 200 空页（不 404）；存在的 id → `total=3` |
| `stageFromLabel/stageToLabel` | ✅ 有原始枚举的行无 null 标签；`STAGE_CONFIRM` 行标签非空；`CODEGEN*` 先按 `CodeGenStatus` 的规则与代码一致 |
| 单页响应体 | ✅ 20 行 = **5,741 B**（我 28 行数据集）；后端 300k 时 6,165 B，同一量级，< 100 KB |
| 导出结构 | ✅ 28 行 JSON 数组，字段仍为 `id,requirementId,actorName,action,stageFrom,stageTo,detail,createdAt`（外部脚本兼容） |
| 导出封顶 | ✅ 300k 行 → `HTTP 400`、88 B、`{"code":400,"message":"导出上限 5 万条，请按需求筛选后导出"}`；按需求 1 → 200、300 行、44 KB |

**结论：与文档契约一致；删除 `listAll()/listByRequirement()/exportJson()` 后无残留调用（`git grep` 仅剩新签名调用点）。**

---

## 四、V21 索引与迁移

- 启动日志：`Migrating schema "public" to version "21 - audit log pagination"` / `Successfully applied 14 migrations ... now at version v21`；运行态 `flyway.currentVersion=21, appliedCount=14`。
- `INFORMATION_SCHEMA.INDEXES / INDEX_COLUMNS` 实测：

```
idx_al_created_at   | created_at | 1
idx_al_req_created  | requirement_id | 1
idx_al_req_created  | created_at | 2
idx_al_req          | requirement_id | 1     # 旧索引保留
```

- **H2 执行计划（300k 行，ANALYZE 后）**：

```
全局：/* public.audit_log.tableScan */ ORDER BY created_at DESC, id DESC FETCH 20
按需求：/* public.idx_al_req: requirement_id = ? */ ... FETCH 20
```

  即：**过滤查询走索引（6 ms），全局列表在 H2 上不走索引、做 top-N 排序**。我加测 `(created_at, id)` 复合索引，H2 仍选 tableScan，因此**不建议为 H2 改索引**；MySQL 侧应能走 `(created_at)`（二级索引含 PK），但需在目标库 EXPLAIN 验证，已列入部署检查项。

---

## 五、Hikari 与并发

- 运行态 `GET /system/db-status`：`pool.max=20`、`pool.total=5`（`minimum-idle=5`）、`flyway.current=21`。✅
- 后端 10 并发 × 40 请求（4 接口轮转）→ 200 ×40，池增长到 10、无等待超时（其原始数据）。
- 我独立复跑**原故障场景**（300k 审计行，10 并发 `GET /audit-logs?page=1&size=20`，两轮）：

```
round1 codes=[200 x10] min=159ms med=426ms p95=1836ms max=1836ms
round2 codes=[200 x10] min=205ms med=326ms p95=337ms  max=337ms
进程 WorkingSet ≈ 740 MB（300k 库 + 两轮并发后），无 OOM/ERROR
```

  对比基线：M 档并发 10 P95 1.8s + 500；L 档 36.7% 500 / 152s。**修复后同场景 20/20 全 200、无 OOM。**

- 50k（M 档）单请求参考：审计首页 324 ms（冷）/ 26–29 ms（热），深页 73 ms；`requirements` 82 ms、`todos` 58 ms。仅作参考，不替代压测。

---

## 六、有无新 N+1 / 内存放大

- 五个改动路径的循环体内已无仓库调用（`ReleaseService.selectableTree`、`RequirementService.list`、`SubmitTestService.list`、`TodoService.todosOf`、`AuditLogService.page` 均改为循环前预取）。
- `TodoService.featurePhaseReworkTodos` 对「已归档需求不在 active Map」补了一次 `findAllById`，属正确兜底，不构成 N+1。
- 未发现新增 N+1；`ReleaseService.list`（逐计划 `itemCount`）、`ReleaseService` 导出/渲染（逐特性/故事）等**既有** N+1 仍在，均不在本轮五个处方目标内，未改。
- 内存：审计分页单页 ≤100 行；导出上限 5 万行；批量 IN 的峰值数据量与改造前同量级（只是把 N 次查询换成 1 次大结果集）。

---

## 七、遗留风险与建议

| # | 风险 | 影响 | 建议 | 优先级 |
|---|---|---|---|---|
| R1 | H2 全局审计排序 tableScan；30 万行冷态 1.6–2s | L 档首屏慢，不 OOM | 部署手册/压测加「目标库 EXPLAIN 验证 `idx_al_created_at`」；如 MySQL 也不走索引再评估 keyset 分页 | P1（交付检查项） |
| R2 | M 档端到端压测原始数据缺失 | 阶段 3 done-when 未完全闭环 | 测试在阶段 4 补 M 档三接口压测（含审计页并发 10），把原始输出入库 | P1（阶段门禁） |
| R3 | 分页契约/导出封顶/`stageFromLabel` 无自动化测试 | 后续改动可能静默回归 | 补 1 个 `AuditLogPaginationApiTest`（默认值/钳制/标签/排序/封顶 400）；SQL 条数可选做统计断言 | P2 |
| R4 | 导出超限前先取 50,001 个实体（300k 时 0.24–2.3s、RSS 684MB） | 有界但浪费 | 改「先 count 再决定」或 `Slice` 不分页 count；P2 | P2 |
| R5 | 批量 IN 列表（1000 需求 / 3000 特性）在 GoldenDB 的参数上限未验证 | 极端 L 档可能 SQL 报错 | 部署前用 L 档验证；必要时按 500 分片 | P2 |
| R6 | 鉴权 4–7 条 SQL/请求（既有） | 小表、常数开销，非本轮目标 | 记录，后续可做权限缓存 | P3 |
| R7 | `Constants.AUDIT_PAGE_DEFAULT_SIZE` 定义未使用 | 死常量 | 顺手清理或让 Controller 引用 | P3 |

**明确不要求的改动**：本轮不建议改 V21 索引（H2 复合索引实测仍 tableScan，MySQL 现有索引已足够）；不建议为压测改业务代码。

---

## 八、复核证据命令（可复现）

```powershell
# 1) 起实例 + SQL 日志（关定时任务，避免串 SQL）
java -jar backend/target/ai-rd-platform-1.0.0.jar --server.port=18080 `
  --logging.level.org.hibernate.SQL=DEBUG `
  --app.claim.poll-enabled=false --app.claim.remind-enabled=false

# 2) 登录后逐接口数 SQL（按日志偏移切片，过滤 org.hibernate.SQL）
#    结果见 §二

# 3) 索引与执行计划（300k 行 file 库，Flyway 已跑完）
java -cp .m2\repository\com\h2database\h2\2.2.224\h2-2.2.224.jar org.h2.tools.Shell `
  -url "jdbc:h2:file:...;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE" `
  -user sa -sql "SELECT index_name,column_name,ordinal_position FROM information_schema.index_columns WHERE table_name='audit_log'"
#    → idx_al_created_at(created_at)、idx_al_req_created(requirement_id,created_at)、idx_al_req(requirement_id)

# 4) 原故障场景复跑：300k 行 + 10 并发
#    结果见 §五（20/20 200，p95 首轮 1836ms、次轮 337ms）
```

---

## 九、复核判定

- 五项处方：**通过**（SQL 条数、契约、索引、Hikari 均有独立原始输出）。
- 阶段 3 done-when：代码项全部满足；「M 档压测较基线明显改善且有原始数据」**待测试补跑后勾选**。
- 本报告不提出代码修改要求；R3/R4/R5 记入阶段 4/5 清理清单。
