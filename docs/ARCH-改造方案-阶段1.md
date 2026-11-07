# v1.0 阶段 1 改造方案（架构定稿）

> 版本：2026-11-07 · 基线：`main` @ `3980b58`（工作树另有产品/UI 文档未提交）
> 范围：3 项 P0 口径落地 + 5 条 P1 修复 + 5 个性能处方 + 审计日志分页契约。
> 本文只定方案与边界，不改业务代码；阶段 2 由后端/前端/测试按本文实施。
> 关联文档：[`PROGRESS.md`](PROGRESS.md)（口径）、[`v1.0-P1验收清单.md`](v1.0-P1验收清单.md)（测试执行稿）、[`UI-交互说明-阶段1.md`](UI-交互说明-阶段1.md)（交互稿）。

---

## 0. 结论摘要

1. **P0#3 落点**：门禁放在 `BlockHandlerService.handle` 内、**RBAC/原因校验之后、任何写库与 `stateMachine.transition` 之前**；`StateMachineService.transition` **不改**，保持纯状态机原语。理由见 §3.3。
2. **P1 实际是 5 条（4~8），不是 4 条**。其中 #8 原标注「存疑」，已定位为**接口字段缺失**（不是兜底假值），按缺陷修。
3. **审计日志分页是响应结构变更**（数组 → 分页对象）。仓库内唯一调用方 `auditApi.list()` 是死代码，无实际破坏；外部脚本需按 §5.1 改一行取值路径。
4. **前端没有审计日志页面**（`auditApi` 死代码）。性能处方 1 要在界面上落地，必须新建「系统管理 → 审计日志」只读页签；P1-5 验收也要看审计页时间。**建议批准，按最小只读页做**。
5. **两处口径需要纠正**（见 §2）：④ 门禁判据不是「涉及仓库非空」，而是「非空 **且** 人工确认」；P1#5 根因不是服务端时区，而是前端把 UTC 字符串直接截断展示。

---

## 1. 改动总览

| 类别 | 条目 | 责任方 | 改动量 |
|---|---|---|---|
| P0 | #1「已完成」筛选 | 前端 | S（1 文件） |
| P0 | #2 ④ 中性提示 + 后端门禁状态只读接口 | 后端 + 前端 | S（3 后端 + 4 前端） |
| P0 | #3 阻断放行补 ④ 门禁 | 后端 + 测试 | S（1 后端 + 1 测试） |
| P1 | #4 首次生成文案 | 前端 | S（2 文件） |
| P1 | #5 时间慢 8 小时 | 前端（统一时间函数） | M（1 核心 + 9 处替换） |
| P1 | #6 counts 静默失败 | 前端 | XS（1 行） |
| P1 | #7 Mock 类名语义化 | 后端 + 测试 | S（1 后端 + 1 测试） |
| P1 | #8 测试报告生成时间 | 后端 + 前端 + 测试 | S（3 后端 + 1 前端 + 1 测试） |
| 性能 | 处方 1 审计分页 + 索引（含导出封顶） | 后端 + 前端 + 测试 | M |
| 性能 | 处方 2 `selectableTree` 批量化 | 后端 + 测试 | S |
| 性能 | 处方 3 `RequirementService.list` 预取 plan | 后端 + 测试 | XS |
| 性能 | 处方 4 `submit-tests` / `todos` 批量化 | 后端 + 测试 | M |
| 性能 | 处方 5 Hikari 10 → 20 | 后端 | XS |

**边界纪律**：本轮后端只写 `backend/src/main`；测试只写 `backend/src/test`、压测脚本与 `docs/`（测试文档）；前端只写 `frontend/`；架构师只写本文件。改同一文件前先在群里打招呼。前端没有测试框架（`package.json` 无 vitest/jest），界面类验收一律 Playwright + 25ms DOM 采样。

---

## 2. 现状核实：四处必须先纠正的事实

### F1. ④ 门禁的真实判据是「非空 + 人工确认」，不是「非空」

`PROGRESS.md` 已定口径写「后端只认『涉及仓库非空』」，`UI-交互说明-阶段1.md` C 节也建议「阻断只认仓库为空」。**与代码不符**：

- `RepoScopeResolver.inspectRepoScope`（`RepoScopeResolver.java:369-379`）：
  `confirmed = linkCount > 0 && (任一 link.source == MANUAL || humanOverridden == true || 存在 REPO_LINK_CONFIRM 审计)`。
- `assertRepoScopeConfirmedBeforeFeatureConfirm`（同文件 `:388-400`）按此抛 409。
- 回归用例 `FeatureStoryRepoGateTest#confirmBlockedWhenOnlyAiLinksNotConfirmed` 明确断言：**只有 AI 关联、未人工确认时必须 409**。

**影响**：若前端按「非空即通过」实现，会出现「前端放行 → 后端 409」的体验断裂；若产品按「非空」改判据，会推翻 11-04 的安全修复。
**结论**：后端判据维持代码现状（非空 + 人工确认）；**前端阻断条件只认「仓库为空」**（Chief 定稿的「前后端都以仓库非空为准」落在阻断口径上），「有仓库但待确认」只做中性展示、由后端 409 兜底（详见 §3.2）。`PROGRESS.md` 的措辞建议补一句「后端判据为非空 + 人工确认」，避免被读成要改判据。

### F2. 前端没有审计日志页面

`auditApi.list()` 仅在 `frontend/src/api/index.ts:303` 定义，全仓库无调用方；`App.tsx` 无路由；`SystemManage.tsx` 页签无「审计日志」；原型目录也未实现。`PROGRESS` 的「审计日志页 13.5 MB」是**接口**压测口径。
**结论**：新增最小只读页签（§5.3），否则处方 1 没有界面落点。

### F3. P1#5 根因在前端字符串截断，不是服务端 `time-zone`

后端全部时间字段是 `java.time.Instant`（实体层无 `LocalDateTime`/`Date`），Jackson 按 UTC 输出 `2026-11-07T02:00:00Z`。前端 `formatTime`（`api/reject.ts:396-401`）直接 `slice(0,16).replace('T',' ')`，把 UTC 当本地时间显示；另有 9 处页面直接 `slice(0,19)`。
**结论**：只加 `spring.jackson.time-zone` **修不好**（对 `Instant` 无效）。正确修法是前端按 `Asia/Shanghai` 统一渲染，且必须在 `-Duser.timezone=UTC` 下仍正确。

### F4. P1#8 不是兜底假值，是契约缺字段

`GET /requirements/{id}/test-report`（`RequirementController.java:375-378`）只返回 `{"markdown": ...}`；`PipelineService.getTestReport`（`:216-220`）只取正文。前端 `ReportPanel.tsx:45` 依次取 `generatedAt || createdAt || updatedAt`，三者都不存在 → `formatTime(null)` 显示「—」，同时 `version` 为空导致版本横幅永不出现。
**结论**：扩展响应字段（§4.5），`markdown` 保留，向后兼容。

### F5. P1#4 的可达条件

`buildGeneratedText`（`GenerationStatusBanner.tsx:23-36`）只要拿到 task，就在 `rejectSeq` 为空时拼「（本次为返工触发的重新生成）」；`triggerWordOf(null)` 返回「返工」（`api/reject.ts:239-250`）。首次 ②/④ 生成走同步链路、不落 `generation_task`（`PipelineService.afterReqReviewConfirmed` / `afterSpecReviewConfirmed`），此时无 task、横幅不渲染；但**一旦该阶段存在历史 task（打回后、失败重试后、旧数据），就会被误标成「返工重新生成」**。
**结论**：文案按「本次 task 是否为重生成」判定，而不是按「有没有 rejectSeq」判定（§4.1）。

---

## 3. P0 三项落地方案

### 3.1 P0#1「已完成」筛选项（纯前端）

**口径**：保持手动归档；「已完成」需求在归档前仍留在「在办」，只增加筛选，不自动移出。

**实现**（`frontend/src/pages/RequirementList.tsx`）：

- 状态：`const [statusFilter, setStatusFilter] = useState<'all'|'completed'>('all')`。
- 控件：仅当 `activeTab === 'doing'` 时，在页签行右侧渲染 Segmented「全部 / 只看已完成（N）」；`N = list.filter(r => r.status === 'COMPLETED').length`（用列表数据，不新增接口）。
- 过滤：`visible = statusFilter === 'completed' ? list.filter(r => r.status === 'COMPLETED') : list`。
- 重置：切换「在办/已归档」页签时置回 `'all'`；刷新、翻页不重置；不写 localStorage、不写 URL。
- 空态：筛选后为空显示「暂无已完成需求」；不得显示通用「暂无数据」。
- 归档按钮、计数文案（`doing/archived`）逻辑不变。

**为什么不做接口参数**：列表当前全量返回（无分页），加参数需要同时改 `counts` 口径与前端翻页，收益为零。**风险**：若后续给需求列表加分页，本筛选项必须迁到服务端（`GET /requirements?archived=false&completedOnly=true`），届时 UI 不变、只换数据源。已在 §10 登记。

**测试点**：见 §8-T1（Playwright：默认全部、切完成、切页签重置、空态、计数不变）。

---

### 3.2 P0#2 ④ 门禁提示中性化（后端 1 接口 + 1 文案，前端 4 处）

**口径（对齐 Chief 10-07 定稿 + 代码现状）**：

- **前端阻断条件 = 本需求涉及仓库为空**；仓库非空时前端不预判通过/不通过，只如实展示「已确认 / 待确认」。
- **后端 ④ 门禁判据维持现状不变**：`linkCount > 0 && (MANUAL || humanOverridden || 已执行「确认交付设定」)`（见 §2-F1）。这条不是本轮新增的加严，也不是本轮要放宽的项——`PROGRESS` 的「维持现状」即指它。
- 两者并不矛盾：前端只在「仓库为空」时阻断（此时后端必 409）；「有仓库但待确认」时前端显示中性「待确认」但不拦点击，由后端 409 决定。这样既满足「前后端都以仓库非空为准」的展示口径，又不推翻 11-04 的安全修复。
- 把「⚠ 未确认 / ⛔」改为中性「待确认 / 未关联仓库」；阻断仍由后端 409 兜底。

#### 3.2.1 后端：新增只读门禁状态接口

新增 `GET /api/v1/requirements/{id}/repo-scope`（`ReqRepoLinkController`）：

```json
{ "code": 0, "message": "success",
  "data": { "requirementId": 1001, "linkCount": 2, "manuallyConfirmed": false, "confirmed": false } }
```

- 数据源：`RepoScopeResolver.inspectRepoScope(id)`，**不新增判定逻辑**。
- 权限：与 `GET /requirements/{id}/repo-links` 一致（登录即可，无额外 `@PreAuthorize`）。
- 需求不存在：404（沿用 `BusinessException.notFound`）。
- 复用：前端页头摘要、④ 面板、⑤ 模式选择、交付设定页统一读这一份状态，**不再用 localStorage 的 `confirmed` 当阻断条件**。
- `inspectRepoScope` 内部把 `auditLogService.listByRequirement(id)` 全量扫描（`RepoScopeResolver.java:376`）改为 `existsByRequirementIdAndAction(id, "REPO_LINK_CONFIRM")`（新增仓储方法）。原因：门禁现在会在阻断放行时再次执行，不能每次拉全部审计行。

#### 3.2.2 后端：409 文案中性化（改字不改判据）

`RepoScopeResolver` 抽出通用方法，④ 确认与阻断放行共用：

```java
public void assertRepoScopeConfirmed(Long requirementId, String operation) {
    RepoScopeGate gate = inspectRepoScope(requirementId);
    if (gate.confirmed()) return;
    if (gate.linkCount() == 0) {
        throw BusinessException.conflict("「" + operation + "」前请先在「仓库与交付设定」关联本需求涉及仓库（当前 0 个仓库）。");
    }
    throw BusinessException.conflict("本需求涉及仓库待确认（当前关联 " + gate.linkCount()
            + " 个仓库）。判断口径：至少 1 个手工指定的仓库，或已执行「确认交付设定」。");
}
// 原方法保留签名，内部委派，避免调用点与既有测试大面积改动
public void assertRepoScopeConfirmedBeforeFeatureConfirm(Long id) {
    assertRepoScopeConfirmed(id, "确认特性与故事");
}
```

- 「未人工确认」→「待确认」；保留「仓库与交付设定」「N 个仓库」「判断口径」三个关键词，`FeatureStoryRepoGateTest` 现有断言可继续通过（该用例断言 `contains("判断口径")`）。
- HTTP 状态仍是 409，状态不推进。

#### 3.2.3 前端：4 处展示改为「后端真值 + 中性措辞」

| 文件 | 现状 | 改法 |
|---|---|---|
| `components/DeliverySummaryBar.tsx:37,58-59` | 读 `getDeliveryContract().confirmed`，显示「✅已确认 / ⚠未确认」 | 改读 `repoScopeApi.get(reqId)`；三态：`linkCount=0`→灰「未关联仓库」；`confirmed=false`→灰「待确认」；`confirmed=true`→绿「已确认」。接口失败→「状态未知」，不阻断 |
| `pages/detail/CodeGenModePanel.tsx:49-51` | `gateBlocked = !localStorage.confirmed \|\| links.length===0`，卡片红色 ⛔ | `blocked = linkCount === 0`（后端真值）；`confirmed=false` 只提示「待确认」灰色，不阻断（真正阻断等后端 409）；去掉 ⛔/红色 |
| `pages/detail/FeatureStoryPanel.tsx:335-355` | 只在 `repoLinkCount===0` 时黄色 Alert「尚未确认…」 | 拆两态：0 仓库 → amber「未关联仓库」；有仓库待确认 → 灰「待确认」；文案按 UI 稿 C 节 |
| `pages/detail/RepoLinkPanel.tsx:92` | 移除后 toast「清单变为「未确认」」 | 「已移除该仓库关联；清单变为「待确认」，继续进入代码生成前请重新确认」 |
| `pages/DeliverySetting.tsx` | 确认动作写 localStorage + 后端审计 | 保留动作；`confirmed` 展示改读 `/repo-scope`；localStorage 只用于「只读/重新设定」的 UI 态，**不再作为准入条件** |

新增 `frontend/src/api/repo.ts`：`repoScopeApi.get(reqId)`（`silent: true`，失败不弹错）。

**接口影响面**：新增 1 个只读接口；④ 确认/阻断放行的 409 文案变化；无请求参数/状态码变化。

**测试点**：§8-T2（后端：repo-scope 三态；409 文案中性；前端：无 ⚠/⛔/红、四浏览器会话一致）。

---

### 3.3 P0#3 阻断放行补 ④ 门禁（核心）

#### 3.3.1 现状与缺口

`BlockHandlerService.handle`（`BlockHandlerService.java:50-124`）在 `FORCE_PASS` 分支直接连续调用 `stateMachine.transition`（`:100-103`），全程没有任何 ④ 门禁校验；唯一守卫是 `StageRolePolicy` 角色与放行原因。

`StateMachineService.transition`（`:108-126`）只有两处守卫：合法流转表、进入 ⑥ 时的 `ClaimGate`。**没有**仓库门禁。因此「阻断 → 放行」这条路径可以把未确认仓库的需求继续推进到 ⑥/⑦/⑧；对比 ④ 人工确认路径（`StageConfirmService.java:88-93` 已把门禁放在 transition 之前），两条路径判据不一致。

#### 3.3.2 落点与调用顺序（定稿）

```
BlockHandlerService.handle(requirementId, actionKey, operator, reason)
  1. 解析 action / 校验 400（非法动作）
  2. 加载 requirement，校验必须为 BLOCKED（409）
  3. 取 currentBlock（409）
  4. RBAC：stageRolePolicy.canBlockAction（403）
  5. FORCE_PASS 必须填 reason（400）
  6. ★ if (action == FORCE_PASS)
          repoScopeResolver.assertRepoScopeConfirmed(requirementId, "阻断放行")   // ← 唯一新增守卫
  7. 写 record.action/operator/operateTime（此后才有副作用）
  8. switch：FORCE_PASS / RETRY / TERMINATE → stateMachine.transition(...)
```

**硬约束**：

- 第 6 步必须在第 7、8 步**之前**。放行被拒时：需求仍是 `BLOCKED`、`stage_block_record.action` 仍为 `null`（`currentBlock` 仍能查到），用户补齐仓库后可原地重试，不会留下「已处置但没推进」的脏记录。
- 门禁只加在 `FORCE_PASS`。`RETRY` 是原地重跑、`TERMINATE` 是终态，均不跨 ④→⑤ 边界；按拍板口径「放行前补同一道门禁」执行，不扩大。
- `@Transactional` 已存在：即使将来有人在第 6 步前加了写操作，异常也会回滚；但**不能依赖回滚**，顺序仍以「先校验、后写」为准（铁律 5）。

#### 3.3.3 为什么不把门禁放进 `StateMachineService.transition`

| 方案 | 结论 |
|---|---|
| A. 只放 `BlockHandlerService`（本文选择） | 最小改动，与 ④ 确认路径同源同判据，不动状态机原语；风险是「未来新增的直达 transition 路径」仍可能漏 |
| B. 放进 `transition`，对 `to == CODE_GEN_REVIEWING` 校验 | 能一次覆盖所有进入 ⑤ 的路径，但会给「④ 确认 → afterFeatureStoryConfirmed → 自动链」制造同事务内**重复查询**；且把仓库业务规则耦合进纯状态机，`transition` 的调用方（AI 自动流转、⑫⑬ 退回）会隐含获得 409 语义，超出本轮拍板 |
| C. A+B 双保险 | 两套判据入口，维护成本高，且 B 的行为变更需要单独立项 |

**定稿 A**。若后续要做单一收口，正确做法是新增 `transitionWithRepoGate(...)` 包装，而不是往 `transition` 里塞业务规则。

#### 3.3.4 同源风险（需 Chief 拍板是否同批修）

⑫⑬「退回需规生成」`BACK_TO_SPEC_GEN` 走 `SubmitTestService.applyRequirementLevelReject`（`SubmitTestService.java:436`），`COMPLETED → CODE_GEN_REVIEWING` 同样**不过 ④ 门禁**。它与 P0#3 是同一类洞：进入 ⑤ 的路径不止「④ 确认」一条。

- 建议同批修：在该 `transition` 前加同一行 `assertRepoScopeConfirmed(requirementId, "退回开发重跑")`，改动 1 行 + 1 个用例。
- 风险：若已完成需求的仓库关联后来被删除，退回会被 409 拦下——这是正确行为（没有仓库无法生成代码），但属于行为变更，需拍板。
- 若本轮不修：必须在 `PROGRESS` 记为已知残留，否则「阻断路径已补门禁」会给人错误的安全感。

#### 3.3.5 测试点

新增 `backend/src/test/java/com/bank/aird/service/BlockHandlerRepoGateTest.java`（`@SpringBootTest @Transactional`，仿 `FeatureStoryRepoGateTest`）：

1. **放行被门禁拦下**：需求 `BLOCKED` + 有效 `stage_block_record`（stage=CODE_GEN_REVIEW）+ 无 `ReqRepoLink`；`reqm` 执行 `FORCE_PASS` → 409、消息含「仓库与交付设定」与「0 个仓库」；断言 `requirement.status` 仍 `BLOCKED`、`blockRecord.action == null`、`codeGenTask/artifactResult` 均未新增。
2. **仅有 AI 关联不放行**：插 1 条 `source=AI` 链接 → 仍 409。
3. **人工确认后放行**：插 1 条 `source=MANUAL` 链接 → 放行成功，状态推进，`blockRecord.action=FORCE_PASS`、`forcedPass=true`。
4. **RETRY/TERMINATE 不触发门禁**：无仓库关联时仍可 RETRY（回到 ⑤ 并重新阻断）/ TERMINATE（→ TERMINATED），证明守卫只挂在 FORCE_PASS。
5. **顺序回归**：门禁失败后 `currentBlock(id) != null`（记录仍是待处置态），可再次发起放行。

另在 §8-T3 增加一条浏览器用例：⑧ 完成后退回、断链、放行 → 页面提示与后端 409 一致。

---

## 4. P1 五项：根因、改法、测试

### 4.1 P1#4 首次生成就写「本次为返工触发的重新生成」

**根因**：`GenerationStatusBanner.buildGeneratedText`（`:29-35`）无条件拼接触发短语；`triggerWordOf(null)` 默认「返工」。是否首次生成没有参与判定。

**改法**（`frontend/src/pages/detail/GenerationStatusBanner.tsx`）：

```ts
const isRegen =
  triggerType === 'REJECT_REGENERATE'
  || triggerType === 'REJECT_RETEST'
  || triggerType === 'MANUAL_RETRY'
  || (rejectSeq != null && rejectSeq > 0);

if (!isRegen) {
  return `${base}${revisionNote ? `，本次说明：${revisionNote}` : ''}`;  // 首次生成：不带任何触发短语
}
// 有触发来源才拼「本次为第 M 次X触发的重新生成」
```

- `triggerType` 为空且 `rejectSeq` 为空 → 视为首次生成，只显示「已生成第 N 版」；宁可少说，不臆断「返工」。
- RUNNING 态同源修正：`triggerType` 为空时不显示「AI 正在按返工意见重新生成」，改为「AI 正在生成第 N 版，请稍候…」；`description` 不再渲染「返工意见：—」。
- `api/reject.ts` 的 `triggerWordOf` 默认值保留「返工」（仅在**确认是重生成**时兜底用词），语义注释同步更新。

**影响面**：纯展示；无接口变更。

**人工重试分支的失败注入（已核实，结论：不改后端）**：

- 现状**没有**可复现的真实失败路径：`MockAiService` 被 `ReviewService/SpecDocService/FeatureVersionService/AutoLoopOrchestrator/PipelineService` 直接注入，代码中不存在任何 OpenAI 兼容 HTTP 调用；`ModelConfig` 只做配置存取，改 baseUrl/apiKey 不会触发失败。`GenerationOrchestrator.runAsync` 的 `persistFailure` 在 dev（ASYNC）下可用，但没有能让 Mock 抛异常的入口。
- 因此**不新增后端失败注入开关**（避免为测试改业务代码），改用 Playwright 在浏览器网络层模拟，真实入口不变：
  1. `page.route('**/generation-status*')` 第一次返回 `task.state=FAILED` + `errorMessage`；
  2. 断言红色失败条与「重试」按钮出现；
  3. `page.route('**/generation/*/retry')` 返回 `{generationTaskId: 999}`；
  4. 随后 `generation-status` 返回 `state=SUCCESS, triggerType='MANUAL_RETRY', versionFrom=1, versionTo=2`，断言 toast 为「已生成第 2 版（本次为人工重试触发的重新生成）」，且**不含**「返工」。
- 局限：这是前端分支的确定性验证，不证明后端失败落库链路；后端 `persistFailure` 由既有 `GenerationTaskLifecycleTest` 覆盖。两者合并即满足 P1-4 的「人工重试不含返工」断言，无需降级为单测。

**测试点**：§8-T4（Playwright，按 `v1.0-P1验收清单.md` P1-4 四节点 + 25ms 采样；断言首次生成不出现「返工/打回/退回/重新生成」四词，打回点序号与操作记录一致，未重生成点不出现「已生成新版本」；人工重试分支按上面的路由模拟执行）。

### 4.2 P1#5 时间比本地慢 8 小时

**根因**：`api/reject.ts:396-401` 与 9 处页面把 ISO UTC 字符串直接截断；`Instant` 序列化为 UTC（`...Z`），截断即显示 UTC 墙钟。服务端 `time-zone` 配置不是根因。

**改法**（前端统一时间出口）：

```ts
import dayjs from 'dayjs';
/** 全站展示时区（银行内网统一北京时间；不随浏览器/服务器时区变化）。 */
export const DISPLAY_TZ_OFFSET_MINUTES = 480;

export function formatTime(value?: string | null): string {
  if (!value) return '—';
  const text = String(value);
  if (text.length <= 10) return text;            // 纯日期（LocalDate）原样返回
  const d = dayjs(text);
  if (!d.isValid()) return text;                 // 非法值不猜，原样透出便于排查
  return d.utcOffset(DISPLAY_TZ_OFFSET_MINUTES).format('YYYY-MM-DD HH:mm');
}
```

替换以下直接截断点（全部改为 `formatTime`，必要时新增 `formatTimeSeconds` 返回 `HH:mm:ss`）：

| 文件 | 行 | 现状 |
|---|---|---|
| `pages/detail/ClaimStatusPanel.tsx` | 176、270 | `slice(0,19).replace('T',' ')` |
| `pages/detail/GitLabVerifyPanel.tsx` | 139 | 同上 |
| `pages/detail/ClaimRemindAction.tsx` | 62、112 | 同上 |
| `pages/detail/FeatureStoryPanel.tsx` | 710 | `slice(0,16)` |
| `pages/RepoMemoryPanel.tsx` | 105、108、151 | `slice(0,19)` |
| `pages/SprintDetail.tsx` | 272、328 | `slice(0,16)` |
| `pages/SkillManage.tsx` | 187-188 | 自写 `formatTime` |
| `pages/RepoProfileConfirm.tsx` | 213 | `slice(0,19)` |
| `utils/delivery.ts` | 56 | `lastResetAt` 存的是本地时间串（非展示），保持不动 |

**不改后端时区配置**：`spring.jackson.time-zone` 对 `Instant` 无效；改 JVM 默认时区会影响日志/调度，收益为零。验收要求在 `-Duser.timezone=UTC` 下页面仍显示北京时间，靠前端固定 `+08:00` 满足。

**契约假设**：服务端时间字段必须是带 `Z` 或 `±HH:mm` 的 ISO-8601（当前全部为 `Instant`，满足）；无时区的裸时间串不在契约内，`dayjs` 会按浏览器本地处理，若将来出现需补服务端偏移。

**测试点**：§8-T5（两个 JVM 时区下各跑一遍；五处页面时间与 `Get-Date` 对照 ≤1 分钟；grep 断言 `frontend/src` 无 `slice(0, 19).replace`/`slice(0, 16).replace` 残留）。

### 4.3 P1#6 counts 接口失败弹英文原始报错

**根因**：`api/index.ts:65` `counts: () => client.get('/requirements/counts')` 未带 `silent`，`client.ts:29-31` 拦截器统一 `message.error(msg)`，`msg` 取 axios 英文原文。`RequirementList.tsx:76` 已经 `catch(() => null)`，但拦截器先弹了。

**改法**：`counts: () => client.get('/requirements/counts', SILENT)`（复用文件内 `SILENT` 常量，`:23`）。
**不改**：拦截器全局行为、其它接口。**影响面**：无。
**测试点**：§8-T6（Playwright 注入 abort/500/200 三态，25ms 采样 `.ant-message`，断言英文原文 0 次；页签降级为「在办/已归档」且不出现空括号）。

### 4.4 P1#7 Mock 生成类名与需求语义无关

**根因**：`MockAiService.toPascal`（`:284-289`）从固定词池 `{Order, Account, Payment, Loan, Deposit, Transfer, Billing, Risk}` 按 `id + 标题长度` 取模，标题只参与长度计算，中文语义完全丢失。

**改法**（`MockAiService.java`）：

1. 新增 `topicRootOf(String title)`：按**有序关键词表**（长词优先）匹配，命中即返回词根：

| 关键词（含任一） | 词根 |
|---|---|
| 转账、汇款、付款 | `Transfer` |
| 开户、账户、账号 | `Account` |
| 贷款、信贷、借款 | `Loan` |
| 支付、缴费 | `Payment` |
| 存款、储蓄 | `Deposit` |
| 账单、对账 | `Billing` |
| 风控、风险、反欺诈 | `Risk` |
| 订单、交易 | `Order` |
| 合同、协议 | `Contract` |
| 客户 | `Customer` |
| 报表、统计 | `Report` |
| 报销 | `Reimburse` |
| 审批、审核、受理 | `Review` |
| 查询 | `Query` |

2. 匹配输入 = `req.getTitle() + " " + story.getTitle()`（避免故事标题不含主题词时丢失语义）；无命中 → 兜底 `Story{storyId}`（诚实标注，不伪造语义）。
3. 文件名 = `{Root}{storyId}Service.java` / `Controller` / `Repository` / `ServiceTest` / `{root.lowercase}_api_cases.json`；`storyId` 保证唯一与重跑稳定，不再用 `id % 100` 的伪随机后缀。
4. 删除固定词池与按标题长度取模的逻辑。

**影响面**：仅 Mock 产物文件名与文件内容里的文件名引用；接口结构不变。**风险**：既有截图/文档里的示例文件名会变（可接受，本轮不出验收基线）；`ConflictPrecheckService` 等依赖路径的测试用自造文件名，不受影响。

**播种数据（纠正测试的「零命中」结论）**：种子标题在 `backend/src/main/java/com/bank/aird/init/DataInitializer.java`，不在 `resources`，所以按 `resources` grep 才零命中。现有种子已覆盖 3 个主题，且都已有 ⑤⑥⑦ 产物：

| 主题 | 种子需求 | 状态 | 可用性 |
|---|---|---|---|
| 转账/汇款 | `R8 对公跨境汇款合规校验`（`:306`）；`R1 个人手机银行转账限额管理优化`（`:235`） | R8 已完成（有产物），R1 仅到 ① | **可直接用 R8** |
| 开户/账户 | `R6 个人养老金账户开户`（`:286`）；`R3 企业对公账户线上开户流程`（`:244`） | R6 到 ⑧（有产物） | **可直接用 R6** |
| 贷款 | `R5 小微企业贷款线上审批`（`:262`） | ⑤ 产物已生成、⑥ 阻断 | **可直接用 R5** |
| 支付 | 无 | — | **缺**，需补 |

建议最小改动：把 `R7「手机银行消息推送中心」`（`:297`）改名为「手机银行支付消息推送中心」（已完成、有产物，一处字符串），即补齐第 4 个主题；不必新增需求或迁移。该改动归后端（`DataInitializer`），风险仅为演示数据标题变化。若不改，测试手工建 1 条支付需求并推到 ⑤ 也可，但慢。

**测试点**：新增 `MockAiServiceNamingTest`（纯 JUnit）：四主题标题 → 对应词根；同一 story 连续调用两次文件名一致；转账主题不出现 `Risk/Billing/Deposit`；不同主题词根不同；无主题词时以 `Story` 开头且为合法 Java 标识符；再加一条 DataInitializer 用例断言种子标题到产物文件名的映射（可选）。

### 4.5 P1#8 测试报告「生成时间」来源存疑

**根因**：接口只回 `markdown`（`RequirementController.java:375-378`），前端三个候选字段全空（`ReportPanel.tsx:45`），显示「—」；`version` 也缺失，v2 版本横幅不出现。

**改法**：

1. 后端 `PipelineService` 新增 `testReportDetail(Long requirementId)` 返回（新增 `dto/report/TestReportVO`）：`{ id, requirementId, version, generatedAt, generationTaskId, revisionNote, markdown }`。
   - `generatedAt = TestReport.createdAt`（真实落库时刻，不使用当前时间兜底）。
   - `revisionNote` 由 `generationTaskId` 关联 `generation_task.revisionNote`（历史数据为空则 null）。
   - 无报告：仍抛 404「该需求暂未生成测试报告」。
2. `RequirementController` 改调 `testReportDetail`；**保留 `markdown` 字段**，老前端零改动。
3. 前端 `ReportPanel.tsx`：`generatedAt = report.generatedAt ?? null`，删掉 `|| createdAt || updatedAt` 回退链；`version`、`revisionNote` 直接取接口值；空值显示「—」。
4. `testReportRepository.findTopByRequirementIdOrderByVersionDesc` 已有，保持不变。

**兼容性**：新增字段，响应为叠加式变更；`data.markdown` 不动。

**测试点**：新增 `TestReportDetailApiTest`（`@SpringBootTest`，直接调 controller）：造 v1、v2 两条 `test_report` + 对应 `generation_task` → 断言 `version`、`generatedAt` 分别等于两条记录的 `createdAt`、v2 更晚、`revisionNote` 来自对应任务；无记录 → 404。前端用例见 §8-T7（刷新两次时间不变；v2 时间更新；历史空值显示「—」）。

---

## 5. 审计日志分页 API 契约（定稿）

### 5.1 列表：`GET /api/v1/audit-logs`

**请求参数**（全部可选）：

| 参数 | 类型 | 默认 | 约束 | 说明 |
|---|---|---|---|---|
| `page` | int | `1` | 1 起；`<1` 归一为 1 | 页码（1-based，与 AntD Table `current` 对齐） |
| `size` | int | `20` | `1..100`；越界**钳制**不报错 | 每页条数 |
| `requirementId` | long | 无 | 正整数 | 只查某需求；**不存在或非法都不 404**，返回空页 |

**响应**（`ApiResponse<PageVO<AuditLogVO>>`，复用 `dto/repo/PageVO` 的 `records/total/page/size`）：

```json
{
  "code": 0, "message": "success",
  "data": {
    "records": [
      {
        "id": 18446744073709551,
        "requirementId": 1001,
        "actorId": 2,
        "actorName": "王需求",
        "action": "STAGE_CONFIRM",
        "stageFrom": "FEATURE_STORY_PENDING_CONFIRM",
        "stageTo": "FEATURE_STORY_CONFIRMED",
        "stageFromLabel": "特性故事待确认",
        "stageToLabel": "特性故事已确认",
        "detailJson": "{\"stage\":\"FEATURE_STORY\",\"comment\":\"同意\"}",
        "createdAt": "2026-11-07T02:00:00Z"
      }
    ],
    "total": 300000,
    "page": 1,
    "size": 20
  }
}
```

**字段口径**：

- `records`：按 `created_at DESC, id DESC` 稳定排序（时间相同按雪花 id 倒序，翻页不重复/不跳行）；单页最多 100 行，响应体约 8 KB（20 行）。
- `stageFrom`/`stageTo`：原始枚举名，可能为 null（非状态流转类动作）。
- `stageFromLabel`/`stageToLabel`：服务端解析，前端不再维护映射。解析规则：
  1. `action` 以 `CODEGEN` 开头 → 先按 `CodeGenStatus` 解析（如 `GENERATED`→「已生成」、`BLOCKED`→「模式B 阻断」）；
  2. 否则先按 `RequirementStatus` 解析，再回落 `CodeGenStatus`；
  3. 都解析不到 → `null`，前端显示原始值。
- `detailJson`：原始 JSON 字符串，保留在响应里兼容既有消费者；**页面不展示、不展开**（Chief 定稿：审计页只做列表 + 分页 + 按需求筛选，不做详情/编辑/导出）。
- 权限：`hasAuthority('menu:system')` 不变。
- 错误：参数类型非法由 Spring 返回 400；其它无新增错误码。

**兼容性（重要）**：

- 请求方向：不传 `page/size` 仍可用（取第 1 页 20 条），旧调用不会 400。
- 响应方向：**结构变更**（`data` 从数组变为对象）。仓库内唯一调用方 `frontend/src/api/index.ts:303` 是死代码，本次同步改为分页签名，无实际破坏；外部脚本迁移方式：`resp.data.data` → `resp.data.data.records`，总数取 `resp.data.data.total`。
- 不新增 `/audit-logs/page` 第二端点，避免两套契约长期并存。

**仓储/服务**：

```java
// AuditLogRepository
Page<AuditLog> findAllByOrderByCreatedAtDescIdDesc(Pageable pageable);
Page<AuditLog> findByRequirementIdOrderByCreatedAtDescIdDesc(Long requirementId, Pageable pageable);
boolean existsByRequirementIdAndAction(Long requirementId, String action);
long countByRequirementId(Long requirementId);

// AuditLogService
PageVO<AuditLogVO> page(int page, int size, Long requirementId); // 内部钳制 page/size，total 用 Page.getTotalElements
```

**索引（Flyway V21，新建 `V21__audit_log_pagination.sql`）**：

```sql
CREATE INDEX idx_al_created_at ON audit_log (created_at);
CREATE INDEX idx_al_req_created ON audit_log (requirement_id, created_at);
```

- 全局列表走 `idx_al_created_at`；按需求筛选走 `idx_al_req_created`（现有 `idx_al_req` 保留，不删除，避免 MySQL 索引名/外键差异风险）。
- 迁移只加索引，不加列、不改类型，可在线执行。

### 5.2 导出：`GET /api/v1/audit-logs/export`

同一根因（响应无上限），**本轮必须封顶**，否则 L 档仍能 OOM：

- 新增可选 `requirementId`（支持按需求导出）。
- 上限 `EXPORT_MAX_ROWS = 50000`（常量集中在 `Constants`）；查询用 `PageRequest.of(0, MAX+1)`，命中上限即 400：「导出上限 5 万条，请按需求筛选后导出」。
- 不变：成功时仍返回 `application/json` 附件 `audit-logs.json`，`Content-Disposition` 不变。
- 流式导出（`StreamingResponseBody`）列为 P2：本轮 5 万条（约 13 MB）在 8 GB 堆内安全，不做流式以控制风险。
- **风险**：合规场景可能需要全量导出；文档与错误文案明确「按需求分批导出」。若客户坚持全量，下一轮改流式。

### 5.3 前端页面（最小只读，Chief 已定稿）

**范围硬约束**：只做「列表 + 分页 + 按需求筛选」；**不做**详情展开、编辑、删除、导出入口（导出能力保留在后端 `/audit-logs/export`，不在本页露出）。

- 新增 `frontend/src/pages/system/AuditLogPanel.tsx`：AntD `Table` `size="small"`，服务端分页：
  `pagination={{ current: page, pageSize: size, total, showSizeChanger: true, pageSizeOptions: [10,20,50,100], showQuickJumper: true, showTotal: (t) => \`共 ${t} 条\` }}`。
- 列（5 列，无详情列）：时间（`formatTime`，160px）/ 操作人 / 动作（Tag）/ 阶段变化（`fromLabel → toLabel`，null 显示「—」）/ 需求（有 `requirementId` 时链接到 `/requirements/{id}`）。
- 顶部：可选「按需求 ID 筛选」输入（清空 = 全部）；切换筛选回到第 1 页。
- 状态：加载中骨架、空态「暂无审计记录」、失败「加载失败，请重试」+ 重试按钮（请求带 `silent`，不弹全局英文错误）。
- 注册：`SystemManage.tsx` 的 `TAB_KEYS`、`resolveTabKey`、`items` 增加 `audit`；页签顺序放在「AI 模型配置」之后、「代码生成配置」之前；页头副标题补「审计日志」。
- 接口签名：`auditApi.list({ page, size, requirementId })`，返回类型 `PageVO<AuditLogVO>`。
- 交互细节以 `UI-交互说明-阶段1.md` A 节为准；本文只锁契约与数据流。

---

## 6. 性能处方：实现路径与风险

> 度量方式：`hibernate.generate_statistics=true`（仅 test profile），在调用前 `statistics.clear()`，调用后读 `getPrepareStatementCount()`；压测脚本复用上一轮三档数据。验收阈值以「单请求 SQL 条数」为准，不看单机耗时（耗时受 H2/机器影响）。

### 6.1 处方 1：审计日志分页 + 索引（含导出封顶）

- 现状：`findAllByOrderByCreatedAtDesc()` 全量装载 → 30 万行 → 81.5 MB。契约见 §5。
- 改后：单页 20 行，SQL = 1 条 count + 1 条分页查询；响应 ~8 KB。
- 风险：
  1. `total` 在 30 万行上做 count，H2 约几十 ms；若后续换 GoldenDB 需确认 count 走索引。
  2. 排序字段 `created_at` 无 NOT NULL 约束（DDL 是 `NOT NULL DEFAULT`，实际非空）；`id` 兜底排序保证翻页稳定。
  3. 前端新页首次加载会同时打 count + page，并发 10 压测应纳入。
- 测试：§8-T8（API 契约、翻页稳定性、30 万行 seed 后响应体 < 100 KB、`prepareStatementCount ≤ 2`）。

### 6.2 处方 2：`selectableTree` 批量化

- 现状（`ReleaseService.java:153-193`）：逐需求查特性（`:165`）+ 逐特性查故事（`:168`）+ 逐计划查投产项（`:225-238`）→ 3051 条。
- 改法：
  1. `requirementRepository.findByArchivedAndStatus(false, COMPLETED)`（新增方法，少扫全表）；
  2. `releasePlanRepository.findAll()` 一次，过滤 CANCELLED 得计划 id 集合；
  3. `releaseItemRepository.findByItemType(USER_STORY)` 一次（新增方法），按 `planId` 分组，得到「本计划已加入」「其他计划已加入」两个 id 集合；
  4. `featureRepository.findByRequirementIdIn(reqIds)`（新增 `@Query`，仍 `active = true`）；
  5. `userStoryRepository.findByFeatureIdInAndActiveTrue(featureIds)`（新增 `@Query`）；
  6. 内存组装原有三层树，输出结构、字段、隐藏口径完全不变。
- 预期：3051 → **5 条**。
- 风险：`IN` 列表在 1000 需求 / 2 万故事量级下参数个数过多（H2 可承受；MySQL `max_allowed_packet` 足够，但 GoldenDB 需验证）。若未来 L 档再翻倍，改为按批 500 个 id 分片查询（本轮不做）。
- 测试：§8-T9（输出与改造前逐字段一致 + `prepareStatementCount ≤ 6`）。

### 6.3 处方 3：`RequirementService.list` 预取 plan

- 现状（`RequirementService.java:149-153` + `:176`）：1000 行逐行 `planRepository.findById` → 1003 条。
- 改法：`list()` 先收集非空 `planId` → `planRepository.findAllById` → `Map<Long, RequirementPlan>`；`toListVO(req, planMap)` 新增重载，单条场景（detail/summary）保留原 `toListVO(req)`；字段输出不变。
- 预期：1003 → **2 条**。
- 风险：`planId` 为空的历史数据走 Map miss，`planCode/planName` 不输出（与现状 `ifPresent` 一致）。
- 测试：§8-T10（输出与改造前一致 + SQL ≤ 3）。

### 6.4 处方 4：`submit-tests` / `todos` 批量化

**submit-tests**（`SubmitTestService.list:106-149` + `toItemVO:180-186`）：

- 现状 N+1 三处：逐记录 `featureRepository.findById`（`:129`）、逐行 `requirementRepository.findById`（`:181`）、逐行 `userStoryRepository.findByFeatureId`（`:182`）→ 9008 条。
- 改法：先按过滤条件收集 `featureId` → `featureRepository.findAllById` 一次；过滤 active/keyword 后再收集 `requirementId` → `requirementRepository.findAllById` 一次；再收集 `featureId` → `userStoryRepository.findByFeatureIdInAndActiveTrue` 一次。`toItemVO` 增加 `Map<Long, Requirement>` 与 `Map<Long, List<UserStory>>` 入参；其余字段与排序逻辑不动。
- 预期：9008 → **≤ 6 条**（记录 + 特性 + 需求 + 故事 + RBAC）。
- 风险：`records = findAll()` 全量本身仍是 1 条大查询（每特性 1 行，约 3000 行），不是 N+1，本轮不改成数据库分页（提测管理页无分页交互，加接口参数属于新功能）。
- 测试：§8-T11。

**todos**（`TodoService.todosOf:88-144`）：

- 现状 N+1 四处：逐需求 `lastRejectOf`（`:94`）、逐需求生成任务（`:151`）、逐阻断需求 `currentBlock`（`:118`）、⑫⑬ 返工逐条 `featureRepository.findById` + `requirementRepository.findById`（`:190,194`）→ 4994 条。
- 改法：进入循环前一次性预取并建 Map：
  - `stageApprovalRepository.findByRequirementIdInAndActionOrderByOperateTimeDesc(ids, REJECT)` → 每需求取第一条；
  - `generationTaskRepository.findByRequirementIdInAndStateIn(ids, PENDING/RUNNING)` → 按需求分组；
  - `stageBlockRecordRepository.findByActionIsNullOrderByCreatedAtDesc()` → 每需求第一条（只对 BLOCKED 需求使用）；
  - 返工待办：收集 featureId → `findAllById`，收集 requirementId → `findAllById`。
  - 把上述 Map 作为参数传给 `stageReworkTodos` / `lastRejectOf` 调用点；`claimTodosOf` 与角色查询保持原样。
- 预期：4994 → **≤ 12 条**。
- 风险：一次性把 1000 个需求的所有打回记录装内存（约数千行），可接受；`findByActionIsNullOrderByCreatedAtDesc` 在极端脏数据下可能返回较多行，但「未处置阻断」应恒为个位数。
- 测试：§8-T12。

### 6.5 处方 5：HikariCP 10 → 20

- 现状：`application.yml` 未配置 Hikari，默认 `maximumPoolSize=10`；M/L 档并发 10 时出现等待/500。
- 改法（`backend/src/main/resources/application.yml`，`spring.datasource` 下）：

```yaml
    hikari:
      maximum-pool-size: ${DB_POOL_MAX:20}
      minimum-idle: ${DB_POOL_MIN_IDLE:5}
      connection-timeout: 10000
```

- **必须在处方 2/3/4 合入之后**再调（否则只是把 10 个慢查询变成 20 个，数据库更忙）。
- 风险：生产 GoldenDB/DBA 对单应用连接数有配额；用环境变量覆盖，部署手册写明默认 20、按库配额调整。H2 内存库下 20 连接无压力。
- 测试：§8-T13（并发 10 压测无 500、等待队列为 0、P95 回落）。

### 6.6 SQL 条数验收表（L 档）

| 接口 | 改造前实测 | 目标上限 | 主要手段 |
|---|---|---|---|
| `GET /audit-logs` | 1 条全量（81.5 MB） | 2 条 / 响应 < 100 KB | 分页 + 索引 |
| `GET /audit-logs/export` | 1 条全量 | ≤ 5 万行或 400 | 上限 + 按需求筛选 |
| `selectable-tree` | 3051 | ≤ 6 | 批量 IN + 内存组装 |
| `requirements` 列表 | 1003 | ≤ 3 | plan Map 预取 |
| `submit-tests` | 9008 | ≤ 6 | 特性/需求/故事三层批量 |
| `todos` | 4994 | ≤ 12 | 预取四张表建 Map |

---

## 7. 文件级改动清单

### 7.1 后端（`backend/src/main`）

| 文件 | 改动 | 关联 |
|---|---|---|
| `service/BlockHandlerService.java` | 注入 `RepoScopeResolver`；FORCE_PASS 在写库/transition 前调 `assertRepoScopeConfirmed(id, "阻断放行")` | P0#3 |
| `service/repo/RepoScopeResolver.java` | 新增 `assertRepoScopeConfirmed(id, operation)`；④ 方法委派；`inspectRepoScope` 改用 `existsBy...` | P0#2/#3 |
| `controller/ReqRepoLinkController.java` | 新增 `GET /requirements/{id}/repo-scope` | P0#2 |
| `dto/repo/RepoScopeVO.java`（新） | `{requirementId, linkCount, manuallyConfirmed, confirmed}` | P0#2 |
| `service/AuditLogService.java` | 新增 `page(...)`、`existsAction(...)`、`exportJson(id, maxRows)`；`AuditLogVO` 映射 | 处方 1 / P0#2 |
| `repository/AuditLogRepository.java` | 分页查询、`existsByRequirementIdAndAction`、`countByRequirementId` | 处方 1 |
| `dto/audit/AuditLogVO.java`（新） | 审计行 VO + 阶段标签解析 | 处方 1 |
| `controller/SystemController.java` | `/audit-logs` 改分页返回；`/audit-logs/export` 加 `requirementId` 与封顶 | 处方 1 |
| `service/RequirementService.java` | `list()` 预取 plan Map；新增 `toListVO(req, planMap)` 重载 | 处方 3 |
| `service/ReleaseService.java` | `selectableTree` 5 次批量查询 + 内存组装 | 处方 2 |
| `service/SubmitTestService.java` | `list` / `toItemVO` 批量化（特性、需求、故事） | 处方 4 |
| `service/TodoService.java` | `todosOf` 预取打回/生成任务/阻断/返工特性与需求 | 处方 4 |
| `service/MockAiService.java` | `toPascal` 改语义词根 + `topicRootOf`；三个 `generateFileResults` 调用点传需求标题 | P1#7 |
| `init/DataInitializer.java` | 种子 R7 标题补「支付」主题词（1 处字符串，供 P1-7 验收第 4 主题）；不动种子数量与状态 | P1#7 |
| `service/PipelineService.java` | 新增 `testReportDetail(id)`（含 `generationTaskId → revisionNote`） | P1#8 |
| `dto/report/TestReportVO.java`（新） | 报告详情 VO | P1#8 |
| `controller/RequirementController.java` | `/test-report` 改返回详情 VO（保留 `markdown`） | P1#8 |
| `repository/{Feature,UserStory,Requirement,ReleaseItem,StageApproval,GenerationTask,StageBlockRecord}Repository.java` | 新增批量查询方法（见 §6） | 处方 2/3/4 |
| `resources/db/migration/V21__audit_log_pagination.sql`（新） | `created_at`、`(requirement_id, created_at)` 索引 | 处方 1 |
| `resources/application.yml` | Hikari 20/5/timeout | 处方 5 |
| **不改** `service/StateMachineService.java` | 保持纯状态机；门禁在调用方 | P0#3 |
| **不改** `service/StageConfirmService.java` | ④ 门禁已在 transition 之前 | P0#2 |

### 7.2 前端（`frontend/src`）

| 文件 | 改动 | 关联 |
|---|---|---|
| `api/index.ts` | `counts` 加 `SILENT`；`auditApi.list` 改分页签名 + `PageVO` 类型 | P1#6 / 处方 1 |
| `api/repo.ts` | 新增 `repoScopeApi.get(reqId)`（silent） | P0#2 |
| `api/reject.ts` | `formatTime` 改为 +08:00 渲染；`triggerWordOf` 注释与默认语义收紧 | P1#4/#5 |
| `pages/detail/GenerationStatusBanner.tsx` | 首次生成不拼触发短语；RUNNING 态同源修正 | P1#4 |
| `pages/RequirementList.tsx` | 「已完成」Segmented + 内存过滤 + 页签切换重置 | P0#1 |
| `components/DeliverySummaryBar.tsx` | 三态展示改读 `/repo-scope`，去 ⚠ | P0#2 |
| `pages/detail/CodeGenModePanel.tsx` | 去 localStorage 阻断与 ⛔/红色；仅 `linkCount=0` 阻断提示 | P0#2 |
| `pages/detail/FeatureStoryPanel.tsx` | ④ 提示条拆「未关联/待确认」两态，中性色；`:710` 时间改 `formatTime` | P0#2 / P1#5 |
| `pages/detail/RepoLinkPanel.tsx` | 移除后 toast 改「待确认」 | P0#2 |
| `pages/DeliverySetting.tsx` | 确认态读后端；localStorage 仅作只读 UI 态 | P0#2 |
| `pages/detail/ReportPanel.tsx` | 用 `generatedAt/version/revisionNote`，删回退链 | P1#8 |
| `pages/system/AuditLogPanel.tsx`（新） | 审计只读分页表（仅列表/分页/按需求筛选，无详情与导出入口） | 处方 1 |
| `pages/SystemManage.tsx` | 注册 `audit` 页签 + 副标题 | 处方 1 |
| `pages/detail/ClaimStatusPanel.tsx` | `:176`、`:270` 时间改 `formatTime` | P1#5 |
| `pages/detail/GitLabVerifyPanel.tsx` | `:139` 时间改 `formatTime` | P1#5 |
| `pages/detail/ClaimRemindAction.tsx` | `:62`、`:112` 时间改 `formatTime` | P1#5 |
| `pages/RepoMemoryPanel.tsx` | `:105/108/151` 时间改 `formatTime` | P1#5 |
| `pages/SprintDetail.tsx` | `:272/328` 时间改 `formatTime` | P1#5 |
| `pages/SkillManage.tsx` | `:187-188` 改用统一函数 | P1#5 |
| `pages/RepoProfileConfirm.tsx` | `:213` 时间改 `formatTime` | P1#5 |

### 7.3 测试（`backend/src/test`、压测脚本、浏览器用例）

| 文件/动作 | 内容 | 关联 |
|---|---|---|
| `service/BlockHandlerRepoGateTest.java`（新） | §3.3.5 五个用例 | P0#3 |
| `service/repo/RepoScopeApiTest.java`（新） | `/repo-scope` 三态 + 404 | P0#2 |
| `service/FeatureStoryRepoGateTest.java` | 不改（文案保留「判断口径」等关键词）；若改文案需同步断言 | P0#2 |
| `service/MockAiServiceNamingTest.java`（新） | 四主题词根、稳定性、合法性 | P1#7 |
| `controller/TestReportDetailApiTest.java`（新） | v1/v2 时间与版本、空历史 | P1#8 |
| `controller/AuditLogPaginationApiTest.java`（新） | 默认值、钳制、`requirementId` 过滤、标签、排序稳定 | 处方 1 |
| `service/PerformanceQueryCountTest.java`（新） | 四个接口 SQL 条数上限（§6.6） | 处方 2/3/4 |
| `resources/application-test.yml` | 加 `spring.jpa.properties.hibernate.generate_statistics: true` | 测试支撑 |
| 压测脚本（测试维护） | S/M/L 三档重跑，记录原始输出到 `docs/evidence/` | 验收 |
| Playwright 用例（测试维护） | §8-T1~T7、T13 的浏览器步骤 | P0/P1 |

---

## 8. 测试点汇总

> 后端：`mvn clean test`（须带 ByteBuddy `-DargLine`，见 AGENTS），总数以本次跑的 surefire 汇总为准，禁止沿用旧数字。前端：`npm run typecheck` + `vite build`（沙箱放宽）+ Playwright 真实入口。每条缺陷必须有「改造前失败/改造后通过」的证据或等价说明。

| 编号 | 场景 | 判定 | 责任 |
|---|---|---|---|
| T1 | 「已完成」筛选：默认全部 / 只完成 / 切页签重置 / 空态 / 计数不变 | UI 与列表数据一致，不出现空括号/闪烁 | 前端 + 测试 |
| T2 | ④ 中性提示：无仓库、仅有 AI 关联、人工确认三态；换浏览器会话后展示一致 | 无 ⚠/⛔/红；409 文案含「待确认」且可操作；后端判据不变 | 前端 + 测试 |
| T3 | 阻断放行门禁：无关联 → 409 且仍 BLOCKED；补人工关联 → 放行成功 | `blockRecord.action` 保持 null；状态不提前推进；无 ⑤⑥⑦ 产物 | 后端 + 测试 |
| T4 | P1#4 首次生成/打回/未重生成 + 人工重试（网络层模拟 FAILED→重试→SUCCESS） | 首次文案不含四词；序号与操作记录一致；未重生成不出现「已生成新版本」；人工重试不出现「返工」 | 前端 + 测试 |
| T5 | P1#5 时间：默认与 `-Duser.timezone=UTC` 两次启动，五处页面 | 与本地时间差 ≤1 分钟；无整小时偏移；`grep` 无残留截断 | 前端 + 测试 |
| T6 | P1#6 counts abort/500/200 | 无英文 toast；页签降级；主流程不被阻塞 | 前端 + 测试 |
| T7 | P1#8 报告时间：刷新两次不变；v2 更新；历史空值 | 时间来自 `test_report.created_at`，非当前时刻；v2 晚于 v1 | 后端 + 前端 + 测试 |
| T8 | 审计分页：默认 20/钳制/翻页/需求筛选/标签/30 万行 | 响应 <100 KB、SQL ≤2、翻页无重复 | 后端 + 测试 |
| T9 | `selectable-tree` 输出等价 + SQL ≤6 | 三层树字段/顺序/隐藏口径不变 | 后端 + 测试 |
| T10 | `requirements` 列表 SQL ≤3 + plan 字段一致 | planCode/planName 与改造前一致 | 后端 + 测试 |
| T11 | `submit-tests` SQL ≤6 + 行字段一致 | 排序、置灰原因、退回留痕不变 | 后端 + 测试 |
| T12 | `todos` SQL ≤12 + 待办集合一致 | 四类待办（确认/升级/返工/阻断）不丢不重 | 后端 + 测试 |
| T13 | 并发 10 压测（S/M/L） | L 档审计接口无 OOM/超时；P95 达标；无 500 | 测试 |

---

## 9. 实施顺序与依赖（交 Chief 排阶段 2）

1. **后端第一批**（互不依赖，可并行）：P0#2 文案 + `repo-scope` 接口；P0#3 门禁；P1#7；P1#8；处方 2/3。
2. **后端第二批**：处方 1（分页 + 索引 + 导出封顶）；处方 4（submit-tests / todos）。处方 1 的前端页签可并行开发（契约已定）。
3. **前端**：P1#6（1 行）→ P1#5（统一时间函数 + 替换）→ P1#4 → P0#2 展示 → P0#1 → 审计页。
4. **处方 5（Hikari）最后合**，合入后立即跑三档压测。
5. **测试**：单测/集成随代码走；Playwright 用例在前后端联调后统一执行；压测最后跑，原始输出入库。

**依赖关系**：P0#2 前端依赖 `repo-scope` 接口；审计页依赖分页契约（可 mock）；P1#5 的「审计页时间」样本依赖审计页先落地（其余五处页面不依赖）；处方 4 与处方 5 有顺序要求；P1#8 前端依赖新响应字段。

---

## 10. 风险、回滚与已知残留

| 风险 | 影响 | 处置 |
|---|---|---|
| 审计列表响应结构变更 | 外部脚本读 `data[]` 会失效 | 仓库内无真实调用方；发布说明写迁移方式；保留 `requirementId` 参数 |
| 新审计页被视作「新功能」违反本轮约束 | 范围失控 | **Chief 已批准**（仅列表 + 分页 + 按需求筛选，不做详情/编辑/导出）；按 §5.3 硬约束实施 |
| ⑫⑬ 退回仍不过 ④ 门禁 | 同类绕过残留 | §3.3.4，建议同批 1 行修复；不修则记入 PROGRESS 残留清单 |
| Hikari 20 超出生产库配额 | 连接被拒/库端告警 | 环境变量 `DB_POOL_MAX` 可按库调整，部署手册写明 |
| `IN` 查询参数过多（GoldenDB） | SQL 报错或变慢 | 本轮 L 档 1000/2 万可通过；下一轮按 500 分片 |
| 前端无单测框架 | 时间/文案回归靠人眼 | 全部走 Playwright 25ms 采样；时间函数可用浏览器 console 断言 |
| 需求列表未来分页 | 「已完成」内存过滤失效 | 已在 §3.1 登记；届时迁服务端参数，UI 不变 |

**回滚**：
- 代码回滚按文件粒度，P0#3/P1 互不耦合；Flyway V21 只加索引，回滚脚本可 `DROP INDEX`（`docs/rollback/` 补一份）。
- 审计分页若线上异常，可临时回退到旧接口实现（保留旧 service 方法 1 个版本周期）。
- Hikari 改配置即回滚（10），无需发版数据库变更。

**已知残留（本轮不做）**：
1. 需求列表、提测列表仍全量返回，未做数据库分页（属新功能/交互改造）。
2. 审计导出未流式，超 5 万条需按需求分批。
3. ⑫⑬ 退回门禁（待拍板）。
4. 真实 AI 模型接入（按拍板不做）。

---

## 11. 待定事项（阶段 2 前只剩两件）

1. **④ 门禁措辞**：`PROGRESS` 现写「后端只认涉及仓库非空」，与代码（非空 + 人工确认）不符。本方案已按「前端阻断只认非空；后端判据维持非空 + 人工确认」定稿（§3.2）。建议 `PROGRESS` 同步这一句，避免前后端按错口径实现；**不需要改代码判据**。
2. **⑫⑬ `BACK_TO_SPEC_GEN`** 是否同批补 ④ 门禁：建议同批（1 行 + 1 用例），否则「阻断路径已补门禁」不完整；若不同批，记入已知残留。

已定（不再占位）：
- 审计日志页签：Chief 已批准，范围按 §5.3 收紧。
- P1-4 人工重试失败注入：无真实路径，采用 Playwright 网络层模拟（§4.1）。
- P1-7 播种数据：现有种子已覆盖转账/开户/贷款三个主题；仅「支付」缺，由后端改 R7 标题补齐（§4.4）。
- P1-8 缺时间分支：按产品口径可降级为前端缺省渲染验证（本方案用真实 v1/v2 数据 + 历史空值双覆盖）。

---

*本文所有 file:line 均基于 `main` @ `3980b58` 的实测代码；实施后行号会漂移，以文件与方法名为准。*
