# 第二次独立复验报告（卡点 B 合并修复 `ee6fe86`，含 `c0e1d82` 双键补充）

- 复验人：测试（只读，未改代码、未动 git）
- 复验对象：commit **`ee6fe86`** `fix(ai): 评审逐文件结论合并回生成侧 files（修卡点 B 漏合）`；追加验 **`c0e1d82`** `fix(ai): 文件结论合并按 fileName/path 双键匹配`（见 §5.1）
- 复验时间：2026-11-14 04:15 前后
- 方法：`git show ee6fe86:` 抽出源码单独编译到 `out-head/`，排 classpath **最前**后再跑独立程序（放仓库外 `<workspace>/tmp/r2-verify/`）

> **版本锁定说明（必须写进结论）**
> 工作树的 `SkillOutputAdapter.java` 当时处于**已修改未提交**状态（后端在改 `explicitNameOf`），而
> `backend/target/classes` 里编译进去的是**那份未提交版**，不是 `ee6fe86`。
> 我第一次直接跑 `target/classes` 得到「path-only 也能合上 passed」的反常结果，就是这么来的。
> 之后改为抽 `ee6fe86` 源码单独编译，并用 `javap -p -cp out-head ... | grep -c explicitNameOf` = **0** 自证版本正确。
> **本报告所有结论都只对 `ee6fe86` 负责，不对后端未提交的后续改动负责。**

---

## 一、五件要求逐条结果：22 条断言 PASS / 0 FAIL

### 1. 真实 SKILL 形状端到端 —— 卡点 B 真考题 ✅

生成侧按 `e2e_code_generate/SKILL.md` 原样构造（`fileName/changeType/content/storyRefs/taskRefs`，**无 passed**），
评审侧按 `e2e_code_review/SKILL.md` 原样构造（`overallPassed:true` + `files:[{fileName,score,passed:true,...}]`），
走完整 `RealAiGateway.fileResults(...)`。

```
  返回 files 条数 = 1
  keys = [fileName, changeType, content, storyRefs, taskRefs, passed, score, detailText, issues]
  [PASS] 端到端：files[0].passed  => true
  [PASS] 端到端：复刻 AutoLoop 判据 allPassed  => true
         reason = ""
```

**这是卡点 B 的答案：现在 `passed=true`，`AutoLoop` 的判据 `Boolean.TRUE.equals(fr.get("passed"))` 会放行。**
上一轮这里是 `passed=null`、`allPassed=false`、reason 显示「…未达标；」。

### 2. 漏评的文件没被补成 true ✅

评审只评 A.java / B.java，生成侧有 3 个文件：

```
  [PASS] 条数（3 个文件一个不少）  => 3
  [PASS] A.java passed  => true
  [PASS] B.java passed  => true
  [PASS] C.java 漏评 -> passed 必须是 null（不是 false、更不是 true）  => null
  [PASS] C.java 不存在被补上的 score  => false
  [PASS] 复刻 AutoLoop 判据：整体必须不放行  => false
```

`null` 而非 `false` —— 与后端「不替模型做决定」的声明一致：整体仍然阻断（`allPassed=false`），
但没有伪造「该文件未达标」这个结论。

### 3. 反向：评审判不通过时合并后是 false ✅

```
  [PASS] 不通过时 passed  => false
  [PASS] 复刻 AutoLoop 判据：必须阻断  => false
  [PASS] 字符串 "false" 的 passed 也要合成为 false  => false
```

### 4. `score` / `detailText` / `issues` 一并合过来了 ✅（这部分后端做全了）

```
  合并后整行 = {fileName=Y.java, changeType=CREATE, content=class Y {},
               storyRefs=[S9], taskRefs=[T9],
               passed=true, score=95,
               detailText=结构清楚，建议补充边界用例,
               issues=[缺少 Y.java 的空输入分支]}
  [PASS] score 合并  => 95
  [PASS] detailText 合并  => 结构清楚，建议补充边界用例
  [PASS] issues 合并（应为 List 且非空）  => true
  [PASS] content 未被评审覆盖（生成侧原文还在）  => class Y {}
  [PASS] changeType 未被评审覆盖  => CREATE
  [PASS] storyRefs 未丢  => true
```

四个键都合过来了，而且**生成侧的字段没有被评审侧覆盖**（`content`/`changeType`/`storyRefs`/`taskRefs` 原样保留）。
这点很重要：如果合并实现是「整行替换」，文件内容会被评审的瘦身结构冲掉，那比不合还糟。

### 5. `fileName` 兜底交叉情形 ✅（前提条件必须写清）

生成侧只有 `path`（旧 schema）、评审侧用 `fileName`（新 schema）：

```
  生成侧只有 path，归一化后 = src/main/java/Legacy.java
  [PASS] 交叉：归一化出的 fileName  => src/main/java/Legacy.java
  [PASS] 交叉：能匹配上并合并 passed  => true
  [PASS] 交叉反向：评审侧只有 path 也能匹配  => true
```

**但有一个前提必须交代**：能匹配上是因为管线里 `parseFiles` 会先做 `normalizeFileNames` 兜底。
直接调 `mergeFileVerdicts` 喂未归一化的 path-only 行，是**匹配不上**的：

```
  直接喂 path-only 的生成行 -> {path=src/main/java/Direct.java, content=class Direct {}}
  [观测·不计分] 直接调用（未经 normalizeFileNames、生成侧只有 path）时 passed => null
```

即 **`mergeFileVerdicts` 的生成侧只认 `fileName`，不自己兜底**。当前调用顺序是对的（`fileResults` 里先
`parseFiles` 归一化、再 `mergeFileVerdicts`），所以生产路径不受影响。**这不是缺陷，是耦合约束**——
记在这里是防止以后有人调整调用顺序时踩坑。后端「未提交版」新增的 `explicitNameOf()` 正是在解这个耦合，方向是对的。

### 5.1 补充复验：`c0e1d82`（双键匹配）已消除上述耦合 ✅

验完 `ee6fe86` 后，后端又提交了 `c0e1d82 fix(ai): 文件结论合并按 fileName/path 双键匹配，修新旧 SKILL 混用漏配`。
我把这个版本也抽出来单编（`out-c0/`，`javap ... | grep -c explicitNameOf` = **1** 自证版本正确）重跑同一套 22 条断言：

```
  直接喂 path-only 的生成行 -> {path=src/main/java/Direct.java, content=class Direct {}, passed=true, score=70}
  [观测·不计分] 直接调用（未经 normalizeFileNames、生成侧只有 path）时 passed => true

================================================================
 合计 PASS=22  FAIL=0
================================================================
```

**对比**：`ee6fe86` 下同样输入得到 `passed=null`，`c0e1d82` 下得到 `passed=true` 且 `score=70` 一并带上。
即双键匹配让 `mergeFileVerdicts` 不再依赖「调用方必须先归一化」，这条耦合约束**已被消除**。
其余 21 条断言在 `c0e1d82` 上同样全绿，无回归。

---

## 二、本轮新发现的第三条缺口：`metrics` 从头到尾没人给 ⚠️

`ArtifactResultService.upsertAll`（:72-74）落库读的键是 **`fileName` / `metrics` / `detailText` / `passed`**。

我逐份核了 SKILL 的输出约束：

```
=== 生成侧 SKILL 有没有 metrics ===
0
=== 评审侧 SKILL 有没有 metrics ===
0
```

**两份 SKILL 都不产出 `metrics`。** 后果链：

1. `upsertAll` → `ar.setMetricsJson(JsonUtil.toJson(fr.get("metrics")))`，而 `JsonUtil.toJson(null)` 返回字符串 `"null"`（不抛异常）；
2. `artifact_result.metrics_json` 恒为 `"null"`；
3. `PipelineService.generateTestReport`（:213-232）聚合时 `Object metrics = f.get("metrics")` 不是 `Map` → 全部跳过；
4. `lineCount/branchCount/apiCount` 全 0 → `avgLine = 0.0` / `avgBranch = 0.0` / `apiCoverage = 0.0` / `totalCases = 0`。

**这不是假绿，是「如实表达没有执行结果」**（代码注释本来就写着「缺失就不计入，绝不补一个好看的数字」）。
但要让用户明白这意味着什么：⑤⑥⑦ 真跑通之后，⑧ 测试报告会显示**覆盖率全 0、用例数 0**，
因为**根本没有执行器**（全仓 `ProcessBuilder`/`Runtime.exec` 零命中），没有人能填这三个数。

这条属于**第 2 步范围**（⑧⑨⑩ metrics 数据源），不是 `ee6fe86` 的问题。我把它记在这里，
是提醒「卡点 B 修好 ≠ ⑤–⑩ 链路齐了」，还差执行器这一整块。

---

## 三、`verifySchema()` 与 ⑧⑩ SKILL 的 5 处不对齐（精简版，给 Chief 定下一批范围用）

`AiOutputSchemas.verifySchema()` 声明：
`{status,summary,environment,evidence,files,caseResults,coverage,gateResults,contractViolations,failures,limitations,assumptions}`

| # | 差异 | 影响面 | 建议 |
|---|---|---|---|
| 1 | **`evidence` 类型冲突**：⑧ 是**数组**（每项 `command/startedAt/finishedAt/exitCode/tests/failures/errors/skipped/scope/fresh`），⑩ 是**对象**；schema 写 `"type":"object"` | 对 ⑩ 对、**对 ⑧ 错** | ⑧ 当前没有独立 schema，需拆 `verifySchema(stage)` 或让 evidence 类型可按阶段变 |
| 2 | ⑧ 的 `reviewCommentResolution` 在 schema 里**没有** | ⑧ 独有字段会丢 | 并入 ⑧ 的 schema |
| 3 | ⑩ 的 `negativePathGaps` 在 schema 里**没有** | ⑩ 独有字段会丢 | 并入 ⑩ 的 schema |
| 4 | schema 的 `assumptions` 只有 ⑧ 有，⑩ 输出约束无此项 | 对 ⑩ 多了一个不存在的要求 | 按阶段裁剪 |
| 5 | schema 的 `gateResults.unit` 只有 ⑧ 有，⑩ 的 `gateResults` 无 `unit` | 对 ⑩ 多了一个不存在的要求 | 按阶段裁剪 |

附带：`AiOutputSchemasContractTest.verifyStagesUseOwnSchema()`（:48-61）只断言 schema 字符串包含
`"status"` / `NOT_VERIFIED` / `gateResults` / `caseResults` / `coverage`，**不测字段级对齐**，
所以这 5 处它一个都测不出来。**建议补一条字段级对比测试**（拿 SKILL.md 的字段清单做基准），否则以后还会漂。

---

## 四、关于 `status` / `NOT_VERIFIED` 的准确原话（可直接引用进 PR 描述）

我上一轮报告里的原话是这样写的：

> 另外要点明机制差异：`toReviewVerdict` 只读 `overallPassed` / `passed`，而 ⑧⑩ 的结论字段是 **`status`**
> （`PASS/FAIL/NOT_VERIFIED`）；`SkillOutputAdapter` 里 grep `"status"` **0 命中**，适配器根本不读 `status`。
> **放开 ⑧⑩ 真跑之前必须补这一层映射，否则会 502。**

要引用进 PR 描述的话，我建议用下面这段更精确的表述（把「会 502」的机制也写清）：

> `SkillOutputAdapter.toReviewVerdict` 只识别 `overallPassed` / `passed` 两个键，不读 `status`（在 `SkillOutputAdapter` 中
> 检索 `"status"` 零命中）。而 ⑧ `UNIT_TEST_VERIFY`、⑩ `API_TEST` 两份 SKILL 的输出契约里，阶段结论字段恰恰是
> `status`（取值 `PASS` / `FAIL` / `NOT_VERIFIED`），没有 `overallPassed`。因此 ⑧⑩ 的 SKILL 原样输出喂进
> `toReviewVerdict` 会返回 `null`，经 `RealAiGateway.requireParsedRecorded` 后变成 `AI_OUTPUT_INVALID` → HTTP 502。
> 当前 `AiStagePolicy.REAL_STAGES` 不含 ⑧⑩，故不触发；**放开真跑前必须先补 `status` → `passed`（或三态）的映射**。
> 同时约束：`NOT_VERIFIED` **不得**映射成通过——它的语义是「未验证」，若映射为 `passed=true`，
> 等于把「没验」记成「验过了」，正是本轮要防的那类假绿；应映射为 `null`（保持缺失、阻断放行）或独立的第三态。

---

## 五、结论

| 复验项 | 结果 | 证据 |
|---|---|---|
| 1. SKILL 形状端到端 `passed==true` | ✅ | 端到端 + 复刻 AutoLoop 判据双断言 |
| 2. 漏评文件保持 `null` | ✅ | 3 文件、C.java `passed=null`、整体不放行 |
| 3. 评审判不通过 → `false` | ✅ | 含字符串 `"false"` 合成 |
| 4. `score`/`detailText`/`issues` 合并 | ✅ | 且生成侧字段未被覆盖 |
| 5. `fileName` 兜底交叉 | ✅ | 归一化后能匹配；**直接调用不兜底**（耦合约束，非缺陷） |
| 合计 | **22 PASS / 0 FAIL** | |

**卡点 B 已真实修复，可以验收。** 后端声明的三条判断我逐条核对过，都成立且行为与声明一致：
漏评保持缺失、顶层结论不摊到每文件、GitHub 未接入能力抛 400。

**但不能因此认为 ⑤–⑩ 链路打通**：`metrics` 无人产出（本文第二节），⑧⑩ 的 `status` 映射缺失（第四节），
外加重仓无执行器。这三件都归第 2 步，与 `ee6fe86` 无关。

---

## 附：复验环境

```
openjdk 17.0.13+11-LTS
classpath（按序）: out-head(ee6fe86 版 SkillOutputAdapter+RealAiGateway) ; out ; backend/target/classes ; 229 个 .m2 jar
版本自证: javap -p -cp out-head com.bank.aird.ai.SkillOutputAdapter | grep -c explicitNameOf  => 0
临时程序: <workspace>/tmp/r2-verify/BStepVerify.java（仓库外，22 断言）
工作树: 只有后端的 2 个未提交 java 改动 + 我的 docs/evidence/v1.2-ai/consensus3-audit/
```
