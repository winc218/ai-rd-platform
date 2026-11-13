# E2E 基线：SKILL 原样输出走完整 `parseStage` → `ReviewOutput`（当前 HEAD `c0e1d82`）

- 复验人：测试（只读，未改代码、未动 git）
- 目的：为第 3 步（容错 mapper + `@JsonAlias`）建立**改动前基线**，改完后同一条断言转绿即证明修复有效
- 时间：2026-11-14 04:24
- 程序：`<workspace>/tmp/r2-verify/headsrc-c0/E2EStageProbe.java`（仓库外）

---

## 一、实测结果（重要：与预期机制不同）

输入：按 `docs/e2e-trial-20261109/skills/e2e_requirement_review/SKILL.md` 的「输出约束」逐字段构造的**完全合规** JSON（962 字符），
字段为 `score` / `conclusion` / `p0_open_count` / `p1_open_count` / `review_opinion` / `modification_suggestions` /
`clarification_questions` / `dimensions` / `issues` / `assumptions` / `alternatives`。

调用：`AiStructuredOutputService.parseStage("REQUIREMENT_REVIEW", 1L, "fake-model", json, ReviewOutput.class, null, false)`

```
========== SKILL 原样输出 -> parseStage -> ReviewOutput ==========
输入长度 = 962 字符
  parseLevel  = 4
  degraded    = true
  value       = ReviewOutput[score=78, decision=null, p0Open=0, p1Open=0,
                    dimensions=[{name=业务完整性, score=75, comment=缺少补偿分支说明},
                                {name=可测性, score=82, comment=验收标准基本可量化}],
                    p0Issues=null, p1Issues=null, reviewOpinion=null,
                    modificationSuggestions=null, clarificationQuestions=null]

  [FAIL] 被判死：level=L4，value=ReviewOutput[...]
```

## 二、机制与预估的差异（必须纠正）

Chief 的预估是：`FAIL_ON_UNKNOWN_PROPERTIES` 抛 `UnrecognizedPropertyException` → `bind()` 吞掉 → 返回 `null` → 上层看到 L5。

**实测不是这样，实际更糟。** 原因链：

1. **L4 字段级正则抽取先把 JSON 重组成「只含目标字段」的形状**。`ResilientJsonParser` 的 L4 按 `ReviewOutput` 的
   记录组件名（`score`/`decision`/`p0Open`/`dimensions`/...）逐字段正则抽取，抽不到的组合成另一个 JSON。
   于是 `conclusion`/`issue`（对象数组）这些「不认识的键」**在进入 Jackson 之前就被丢掉了**——
   `FAIL_ON_UNKNOWN_PROPERTIES` 根本没机会触发。
2. 所以 `bind()` **没有失败**，反而成功绑定了一个**残缺对象**：`score=78` 与 `dimensions` 抽到了，
   `decision`/`p0Issues`/`reviewOpinion` 等**全部为 null / 0**。
3. `parseStage` 返回 `value != null` → `requireParsedRecorded`（`parsed.value() == null` 才报错）**不会拦**！
4. 最终 `parseLevel=4`（`degraded=true`），但**流程被当成「解析成功、降级」继续往下走**。

### 为什么这比「返回 null」更危险

| | 预估（返回 null） | 实测（L4 残缺对象） |
|---|---|---|
| 用户看到 | 502 + 「模型输出无法解析为约定的结构（解析级别 L5）」 | **无错误**，评审记录正常入库 |
| 落库内容 | 无 | `score=78` 有值、`decision=null`、`p0Open=0`、`p1Open=0`、意见/建议/问题**全 null** |
| 页面表现 | 明确报错 | 评审分 78 分、**决策标签显示「-」**、P0/P1 未闭环 **0 / 0** |
| 后续 | 用户知道要重试 | **用户以为评审通过了**，P0=0 看起来「零问题」 |

也就是说：**真实模型的合法输出被静默降级成「78 分、零 P0、零 P1、无意见」**。

### 但留痕层是诚实的（我核过，不能把这条也算成假绿）

`RealAiGateway.recordSuccess`（:300-310）：
```java
String status = needsHumanConfirm ? AiRunRecorder.STATUS_HUMAN_CONFIRM
        : (parseLevel >= 3 ? AiRunRecorder.STATUS_DEGRADED : AiRunRecorder.STATUS_SUCCESS);
```
`parseLevel=4` 且 `needsHumanConfirm=true`（`humanConfirmMinLevel` 默认 4）→ 落库状态是 **`VALIDATION_FAILED`**，
前端 `AiExecutionsCard.tsx:29` 显示为 **「需人工核对」（橙色）**。

所以准确的说法是：**AI 执行留痕层如实标了「需人工核对」，但评审产物层是一份残缺空壳**。
两层不一致——用户如果只看评审面板（78 分、决策「-」、P0/P1 都是 0），不会知道要去执行留痕里看「需人工核对」。
这才是真正的问题形态：不是「全都假」，而是**诚实标记藏在一个用户不一定会看的角落**。

### `decision=null` 的下游影响（已查）

- `ReviewService:88` `record.setDecision(out.decision())` → 落库 null；
- `ReviewService:105` `requirement.setDecision(out.decision())` → 需求表 null；
- `RequirementDetail.tsx:456` / `PlanManage.tsx:171` → `DecisionTag`（`Common.tsx:53`）`if (!decision) return <Tag>-</Tag>`，
  页面显示一个**灰色的「-」**，既不报错也不提示异常；
- `ReviewService:140` 生成 markdown 时 `record.getDecision() == null ? "-" : ...`，同样是「-」；
- `p0Open=0` / `p1Open=0` 写进 `requirement.p0Unclosed=0`，前端 `PlanManage.tsx:167`「P0 未闭环」列显示 **0**。

## 三、这解释了 11-13 23:49 那次 L4

`parseLevel=4` 与当时留痕里的「解析级别 L4」完全吻合，而且解释了为什么**没有错误日志、没有 502**——
L4 在代码里是「成功降级」，不是失败。

## 四、修复后判据（第 3 步落地后重跑同一条）

改完 `FAIL_ON_UNKNOWN_PROPERTIES=false` + `@JsonAlias` 后，这条程序必须变成：

```
  parseLevel  = 1   （或 2，取决于有无围栏）
  degraded    = false
  value       = ReviewOutput[score=78, decision=READY 或映射值,
                    p0Open=1, p1Open=2,
                    dimensions=[...2 项...], p0Issues=[P0-1], p1Issues=[P1-1],
                    reviewOpinion=需求主体清晰...,
                    modificationSuggestions=[2 项], clarificationQuestions=[2 项]]
  [PASS] 合法输出未掉 L5/未被降级
```

**断言要点（三条都要）**：
1. `level == 1`（或 ≤2），不是 4；
2. `value != null`；
3. **`decision != null` 且 `p0Open == 1` 且 `p1Open == 2` 且 `reviewOpinion != null`** ——
   光断言 `value != null` 会漏掉「成功绑定了残缺对象」这种情形，而它正是本轮基线暴露出来的真实形态。

> 这条判据我建议同时加进后端的单测：只断言「不抛异常」或 `assertNotNull` 都挡不住残缺绑定。

## 五、附带确认（Chief 问到、我核过的事实）

- `ReviewOutput` 是**零注解** record，10 个组件：`score`(BigDecimal) / `decision`(DecisionEnum) / `p0Open`(int) /
  `p1Open`(int) / `dimensions`(List<Map>) / `p0Issues`(List<String>) / `p1Issues`(List<String>) / `reviewOpinion`(String) /
  `modificationSuggestions`(List<String>) / `clarificationQuestions`(List<String>)。
  类注释写明「字段名与顺序与 `MockAiService.ReviewOutput` 完全一致，不得改动」——所以 `@JsonAlias` 是对的方向。
- `decision` 的枚举只有 `READY` / `CONDITIONAL` / `NOT_READY`（`DecisionEnum`），SKILL 给的是
  `develop_ready` / `needs_clarification` / `not_recommended`，**三个都对不上**，必须做映射，属口径问题（Chief 已要求后端先回报）。
- `AiStructuredOutputService.java:43` 确认是 `private final ObjectMapper mapper = new ObjectMapper();`；
  `bind()`（:178）与 `bindList()`（:190）都是 `catch (Exception e) { return null; }`。

---

## 六、加严判据探针已就绪（2026-11-14 04:30 补）

Chief 在群里定了新判据后，我把探针升级成**逐字段断言**，并在**当前 HEAD `c0e1d82`** 上先跑了一次，
确认它确实会红 —— 这样 commit 落地后能直接对照，不用重写。

程序：`tmp/r2-verify/headsrc-c0/E2EStageProbeStrict.java`（仓库外，不进工作树）。

### 六条判据（全部满足才算 PASS）

| # | 判据 | 当前实测 | 结果 |
|---|---|---|---|
| 1 | `parseLevel <= 2` | `level=4` | **FAIL** |
| 2 | `value != null` | 非空 | PASS |
| 3 | `decision != null` | `null` | **FAIL** |
| 4 | `p0Open == 1` | `0` | **FAIL** |
| 5 | `p1Open == 2` | `0` | **FAIL** |
| 6 | `reviewOpinion != null` | `null` | **FAIL** |

**PASS=1 FAIL=5**，退出码 1。

### 原探针为什么漏掉这一层（改进记录）

原 `E2EStageProbe.java` 只断言 `value != null && level <= 2`，两个条件里 `value != null` 是**通过**的
（L4 重组后确实绑出了对象），所以原探针只会因为 `level=4` 红一条 —— 一眼看像「只是解析级别不理想」，
而看不出**对象是残缺的**。这正是本轮基线最关键的形态：不是没绑上，是绑上了半截。

新探针把「残缺」变成显式断言：`decision` / `p0Open` / `p1Open` / `reviewOpinion` 四个字段各一条。
即使将来 `level` 修好了（比如降到 2），只要字段还空着，仍然会红。

### 复现命令（本机）

```bash
export JAVA_HOME='C:\...\tools\jdk-17.0.13+11'
cd tmp/r2-verify
"$JAVA_HOME/bin/javac" @sargs.txt headsrc-c0/E2EStageProbeStrict.java
"$JAVA_HOME/bin/java"  @srun.txt E2EStageProbeStrict
```
（`sargs.txt` / `srun.txt` 是 argfile，classpath 里 `strict-out;out-c0;out;backend/target/classes` 顺序即版本优先级；
`out-c0` 是从 `c0e1d82` 抽出来单独编译的 `RealAiGateway`/`SkillOutputAdapter`，`javap` 自证 `explicitNameOf` 命中 1 次。）

### 后端 commit 落地后我要做的

1. 用同一个输入、同一个探针重跑，六条必须全绿；
2. **若 `level` 仍是 4，就是 alias / issues 派生没覆盖全，直接驳回**（Chief 已明确这条口径）；
3. 若 `level` 降下来了但 `decision` / `p0Open` / `p1Open` 仍有空值，同样是驳回 —— 说明映射做了但没做全。
