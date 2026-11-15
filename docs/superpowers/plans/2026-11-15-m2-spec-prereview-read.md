# 实施计划 · M2「③ 预评审读侧打通」（2026-11-15）

> 分支：`fix/spec-prereview-read`（worktree `wt/p0-20261115`）　基线：`74a8447`（main，CI 全绿）

## 0. 要解决什么

`POST /requirements/{id}/spec/pre-review` 能真跑、留痕可查，但 **`GET /requirements/{id}/spec` 不返回任何预评审结果**：

- `SpecDocService.toVO`（`:197-215`）只回 `aiMode` / `signature`
- `AiExecutionVO` 无 `execResultJson`，`AiRunQueryService.toVo`（`:166`）解析后只喂三态判断，不往 VO 挂
- 前端 `SpecPreReviewPanel` 的 `result` 只由 POST 回包 `setResult`（`:191`），**刷新即空态**

用户看到的现象：刷新页面，AI 意见消失了，像从没评过。

## 1. 关键设计决定（先说清楚，避免实现时走偏）

### 决定 A：从留痕读，不新建「预评审结果表」

理由：留痕（`skill_execution_log`）已经有了全部事实（score/decision/parseLevel/needsHumanConfirm/specVersion），再建一张表就是**第二个真相源**，两边迟早不一致——项目已经在 `AiStagePolicy` 上吃过「两份名单」的亏。

### 决定 B：必须按 `specVersion` 匹配，匹配不上就返回 null

预评审意见是**针对某一版需规**的。v1 的意见拿来配 v2 的正文，是新造一条假话。所以：
- 留痕里 `exec_result_json.specVersion` ≠ 当前 `doc.version` → **继续往前找**，找不到就返回 null
- 老数据没有 `specVersion` 键 → **不匹配任何版本**（无法证明它针对当前版本）

### 决定 C：失败也要读得出来，不许显示成「没评过」

同一版本上最近一次是失败时，返回该行并带 `execStatus=FAILED` + `errorMessage`。
前端据此显示「上次预评审失败（原因）」，而不是空态——**空态会被读成"没评过"，而实际上是"评了、挂了"**，两者的下一步动作不同。

### 决定 D：只白名单回字段，不回 `execResultJson` 原文

`exec_result_json` 里可能有模型原文。回字段清单（显式枚举）而不是整包 JSON，避免把不该出的东西带出去。

## 2. 任务

| # | 任务 | 文件 | 判据 |
|---|---|---|---|
| T1 | 新增纯读取器：从留痕行挑「当前版本最近一条预评审」 | `ai/SpecPreReviewReader.java` + `ai/SpecPreReviewReaderTest.java` | 纯函数用例 6 条（空/命中/跨版本/失败/无 specVersion/取最新） |
| T2 | `toVO` 挂 `preReview` | `service/SpecDocService.java` | 有留痕时有值、无留痕时 null（键始终存在，前端契约稳定） |
| T3 | 前端纯函数判定「刷新后该显示什么」 | `utils/specPreReview.ts` + `scripts/spec-pre-review-persisted-contract.test.mjs` | none / opinion / failure 三态，且 opinion 必须带版本号 |
| T4 | 面板挂载时用 `preReview` 播种 | `pages/detail/SpecPreReviewPanel.tsx`、`SpecPanel.tsx` | 有 preReview → 直接渲染意见；失败 → 渲染失败块 |

## 3. 刻意不做

- **不改 `AiExecutionVO`** —— 变更纪要提的是「加 `execResultJson` 字段」，但那样前端要拉一次列表再拉一次详情、还要在客户端解析 JSON。直接从读侧给结构化结果，少一跳、少一处解析、少一个可能不一致的口径。若后续「操作记录 · AI 执行」页也要看原文，再单独加字段。
- **不改状态机、不写新表、不加迁移** —— 这一批是纯读侧。
- 不做 AC-37（⑧ 报告与门禁同源），那是编排层结构改造，另开。

## 4. 验收

- [ ] `SpecPreReviewReaderTest` 全绿（含跨版本不误配）
- [ ] 全量 `mvn clean test` 0 失败
- [ ] 前端新增契约脚本全绿 + 既有 8 个不回归 + `tsc --noEmit` 0
- [ ] CI 四个 job 全绿
- [ ] 变异验证：把版本匹配去掉，T1 的跨版本用例必须红
