# M3-AC37 实施计划：⑧ 报告显示与 ⑥⑦ 放行判定同源

> 基线 `7bf81c6`（AC-38 已合）。本条是 30 号文 §2.4.8 里唯一标 **P0** 的项。

## 1. 现在的病：两套读数，互不知道对方存在

| | 显示侧（报告） | 判定侧（放行） |
|---|---|---|
| 入口 | `PipelineService.generateTestReport:199-262` | `AutoLoopOrchestrator:122-127` |
| 读数 | 聚合 `artifact_result.metrics_json` 里的 `lineCoverage/branchCoverage/apiCoverage` → `CoverageGate.judge` → 表格三态 | 只看文件级 `fr.get("passed")` 布尔键 |
| 覆盖率的作用 | 决定表格显示「达标/未采集」 | **零作用** |

后果：报告写「接口测试覆盖率：未采集（未验证）」，阶段照样 PASS；用户看到「未采集」以为系统判过了，
实际判定与覆盖率无关。这正是 AC-37 的定义——**界面在替后端撒谎**，不是「没做完」。

## 2. 做法：把读数收成一个入口，两处都读它

```
artifact_result.metrics_json
        │
        ▼
CoverageAggregator.aggregate(requirementId)   ← 新增，唯一聚合处
        │  返回 CoverageSummary(line, branch, api, totalCases)
        ├──────────────► PipelineService.generateTestReport   （报告显示）
        └──────────────► StageGate.judge(...)                 （⑥⑦ 放行判定）
                              │  内部调用 CoverageGate.judge —— 与报告同一次判定
                              ▼
                        GateResult(VERDICT, CAUSE, detail)
                              │
                              ▼
                        AutoLoopOrchestrator（不再是裸 fr.get("passed")）
```

### 三个新类型

1. `CoverageSummary`（record）：一次聚合的结果，含三个 `CoverageSample` 与 `totalCases`。
   把「怎么聚合」从 `PipelineService` 里抽出来，**报告与门禁读同一份**，不再各算一次。
2. `GateResult`（record）：`Verdict{PASS,FAIL,NOT_VERIFIED}` + `Cause{FILES_NOT_PASSED, COVERAGE_FAILED, COVERAGE_NOT_COLLECTED}` + `detail`。
   `Cause` 的意义：阻断原因可被机器读，而不是只能给人看一句话——
   「文件没过」与「覆盖率没采到」下一步该做的事完全不同（前者改代码，后者接执行器）。
3. `StageGate`（无状态）：`judgeFiles(fileResults)` + `judgeCoverage(stage, requirementId)`。
   **⑥ 看 line+branch，⑦ 看 api，其余阶段不看覆盖率**（⑤ 是代码生成，没有覆盖率语义）。

### 判定顺序（`FAIL` 优先于 `NOT_VERIFIED`，两者都优先于 `PASS`）

1. 有文件 `passed != true` → `FAIL / FILES_NOT_PASSED`
2. 覆盖率判定出现 `FAIL` → `FAIL / COVERAGE_FAILED`
3. 覆盖率出现 `NOT_VERIFIED` → `NOT_VERIFIED / COVERAGE_NOT_COLLECTED`（**不判通过**）
4. 全过 → `PASS`

理由：`FAIL` 是最强信息（已经知道不合格），不该被「还有项没采到」盖住；而 `NOT_VERIFIED`
必须挡住 PASS——「没数据」不是「通过」，这是 `CoverageGate` 类注释里就写死的口径。

## 3. 影响的真实面（必须先说清）

**一个边界：空阶段不判覆盖率。** 需求没有任何故事、该阶段从未产出过文件级结果时，
「覆盖率为空」不是「采集失败」，而是「没有东西可覆盖」。这种情况沿用既有语义（空阶段直接通过）——
否则一个空需求的演示链路会被永久卡在 ⑥，而用户无法处置。
只有**有产物但缺指标**才是真「未采集」，才阻断。
（这条是被 3 条既有用例逼出来的：`BlockHandlerRepoGateTest` 的放行用例用的是无故事需求，
第一版无条件判覆盖率，把它们全打红了。判据逼着把边界想清楚，而不是把用例改绿。）

**REAL 模式下 ⑥⑦ 会开始阻断。** 因为 `SkillOutputAdapter` 只产出 `fileName`/`passed`，
不带 `metrics`（`grep lineCoverage SkillOutputAdapter` → 0 命中）。这是**正确的行为**：
平台没有执行器回填，就不该判「覆盖率通过」。但它会让真机演示链路在 ⑥ 停住。

这不是本次要顺手解决的——修它要么接执行器（PRD v5.5 已定「只接收外部报告」，不做），
要么接报告回填链路（`reportIngestor` 至今零命中，是下一笔 M3-2）。本次只保证：
**停住的原因是可读的**（`COVERAGE_NOT_COLLECTED` + 说明），而不是含糊一句「未通过」。

MOCK 链路不受影响：`MockAiService` 的 fileResults 带 `lineCoverage/branchCoverage/apiCoverage`。

## 4. 判据（TDD，先红后绿）

| # | 判据 | 层级 |
|---|---|---|
| T1 | ⑥ 覆盖率全达标 + 文件全过 → `PASS` | StageGateTest |
| T2 | ⑥ 覆盖率未采集 → `NOT_VERIFIED / COVERAGE_NOT_COLLECTED`，**不是 PASS** | StageGateTest |
| T3 | ⑥ 分支覆盖率 50% → `FAIL / COVERAGE_FAILED` | StageGateTest |
| T4 | ⑤ 无覆盖率语义 → 不看覆盖率，文件过即 `PASS` | StageGateTest |
| T5 | 文件 `passed=false` → `FAIL / FILES_NOT_PASSED`，且不被覆盖率项盖住 | StageGateTest |
| **T6** | **同源**：同一份 artifact 数据下，报告表格写「未采集」且 `StageGate` 不判 PASS | CoverageGateSameSourceTest |
| **T7** | **同源反向**：metrics 齐全时，报告写数字且 `StageGate` 判 PASS | CoverageGateSameSourceTest |
| T8 | 集成：把某需求 ⑥ 的 metrics 抹掉 → `orchestrator.run` 不得 PASS | AutoLoopOrchestratorGateTest |

变异验证：把 `StageGate` 里的覆盖率判定去掉（回到只看文件级），T2/T6/T8 必须红。

## 5. 不做

- 不新增需求状态（`WAITING_TEST_REPORT`）。新增状态要改状态机、前端徽标、门禁分支，
  属产品变更；本次用 `GateResult.Cause` 承载语义，等报告回填链路（M3-2）落地后再决定是否升格为状态。
- 不动 ⑤ 的判定（无覆盖率语义）。
- 不动 `LocalAgentGenCoordinator`（模式 B 不经自闭环）。
