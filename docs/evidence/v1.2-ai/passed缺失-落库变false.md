# 「评审没提这个文件」落库后变成「未达标」——真值在写入那一行被 `Boolean.TRUE.equals` 吃掉

**一句话**：AI 评审漏评某个文件、或给了不可判读的 `passed` 时，上游代码**明确保留了「无此结论」这个状态并打了 WARN**，但落库那一行用 `Boolean.TRUE.equals(...)` 把「不知道」压成 `false`，页面上于是显示红叉「未达标」——**一个关于文件质量的断言，我们其实没有依据**。

这是本轮「值算出来了没人接」的第 10 处。前 9 处见 `docs/v1.2.1-变更纪要-2026-11-15.md` §1.12 与 `gate6-failopen-六天前就被写下.md`。

---

## 1. 事实链（行号取自同一 sha，见 §4）

### 1.1 上游：很小心地保留了「缺失」

`backend/src/main/java/com/bank/aird/ai/SkillOutputAdapter.java`

```java
// :339-345
if (review == null) {
    // 保留 passed 缺失状态：上游继续 fail-closed，不替模型做决定
    log.warn("评审未涉及文件 {}，保持 passed 缺失（该文件不会被判为通过）", name);
    out.add(merged);
    index++;
    continue;
}
// :347-352
Boolean passed = boolOfValue(review.get("passed"));
if (passed == null) {
    log.warn("评审里文件 {} 没有可判读的 passed，保持缺失（按未通过处理）", name);
} else {
    merged.put("passed", passed);
}
```

两条路径都**不写** `passed` 键。注释写得很明白：「不替模型做决定」。

这条路径在真实模式下可达：`backend/src/main/java/com/bank/aird/ai/RealAiGateway.java:358` `files = SkillOutputAdapter.mergeFileVerdicts(files, verdict);`——只要模型评审结果里没列出某个生成出来的文件，就会走进 `:339`。

### 1.2 落库：这一行把缺失压成 false

`backend/src/main/java/com/bank/aird/service/ArtifactResultService.java:74`

```java
ar.setPassed(Boolean.TRUE.equals(fr.get("passed")));
```

`Boolean.TRUE.equals(null)` = `false`。**缺失与「评审判了不通过」在这里合流，此后不可分辨。**

表结构把它钉死，`backend/src/main/resources/db/migration/V1__init.sql:375`：

```sql
passed         BOOLEAN      NOT NULL DEFAULT FALSE,
```

`NOT NULL` —— 这个字段**结构上装不下第三态**。全仓无迁移把它放开（`V23__ai_real_gateway.sql`、`V31__test_report_ingest.sql` 均未涉及 `passed`）。

### 1.3 读回：两处二元

`backend/src/main/java/com/bank/aird/service/ArtifactResultService.java`

```java
// :114
boolean storyPassed = entry.getValue().stream().allMatch(ArtifactResult::getPassed);
// :120
group.put("storyStatusText", storyPassed ? "达标" : "未达标");
// :126
f.put("passed", ar.getPassed());
```

`frontend/src/pages/detail/AutoLoopPanel.tsx`

```tsx
// :258
{g.storyPassed ? <Tag color="green" icon={<CheckCircleFilled />}>达标</Tag>
               : <Tag color="red" icon={<CloseCircleFilled />}>未达标</Tag>}
// :271
{f.passed ? <CheckCircleFilled style={{ color: '#3f8600', marginLeft: 8 }} />
          : <CloseCircleFilled style={{ color: '#cf1322', marginLeft: 8 }} />}
```

两处都是二元，没有 null 分支。

---

## 2. 门禁那一侧是对的，坏的是展示

`backend/src/main/java/com/bank/aird/service/StageGate.java:79`

```java
if (!Boolean.TRUE.equals(fr.get("passed"))) {
```

它读的是 **`AutoLoopOrchestrator.java:132` 传进来的内存态 `fileResults`**（键仍缺失），所以 `!Boolean.TRUE.equals(null)` = `true` → 判「未达标」→ 不放行。**fail-closed 正确。**

也就是说：**放行判定没被这个问题影响，被影响的是「用户看到的那个结论」。**

这正是 AC-37 那句「显示说 A、判定说 B」的另一副面孔，只是方向相反——
AC-37 是「显示说没采集、判定走了另一条」；这里是「判定什么都没说、显示替它说了『未达标』」。

---

## 2.5 已实测（不是读代码推出来的）：两条来路落库后完全同值

探针走真实 Hibernate + H2 + `V1__init.sql` 的 DDL（不是 mock 的 repository），跑 `ArtifactResultService.upsertAll` 再回读：

```
[PROBE] 来路1 输入含 passed 键 = false → 落库 false
[PROBE] 来路2 输入含 passed 键 = true，值 = false → 落库 false
[PROBE] 两行落库值相等？= true
[PROBE] 从库里能不能分出哪一行没有依据？= 不能
```

来路 1 = `Map` 里根本没有 `passed` 键（`SkillOutputAdapter.java:339-345` 的「保持缺失」分支）。
来路 2 = 键在、值是 `Boolean.FALSE`（`SkillOutputAdapter.java:351` 的「评审明确判不通过」分支）。

**两条来路在库里都是 `false`，一行都分不出来。** 这就是「真值被销毁」——不是「可能丢」，是实测丢了。
探针未入库（临时文件，取证后删除），`Tests run: 1, Failures: 0` —— **绿的是这个缺陷本身**，两条断言都在断言「缺陷成立」。

## 3. 为什么这条值得单列

1. **红叉是一个断言，不是一个未知。** 「未达标」读起来是「我们查过，这个文件不行」；真实情况可能是「模型评审漏了这个文件，我们没拿到结论」。**用户会据此去改代码**，而该改的是评审覆盖率。
2. **WARN 日志说「该文件不会被判为通过」，这句话在门禁上成立、在界面上不成立。** 门禁确实没让它过；界面却说它「未达标」——两者不是同一句话。
3. **真值已经销毁，改不回来。** 历史行里 `passed=false` 的那批，无法区分「明确不达标」与「从未被评审」。任何 backfill 只能二选一地撒谎（全部当 `DECIDED` 会凭空造出结论；全部当 `UNKNOWN` 会把真不达标说成不知道）。**所以这条只能对未来诚实，不能对过去诚实**——这是本轮九处缺陷里第一个「修了也只修一半」的。
4. **顺带一颗地雷**：`:114` `allMatch(ArtifactResult::getPassed)` 是 `Boolean` 自动拆箱。今天不会 NPE（因为 `:74` 兜住了 null）；一旦有人为了保留三态把 `:74` 改成 `setPassed(passed == null ? null : passed)`，**这一行立刻 NPE**。改的人如果在另一个文件里动手，他不会知道这里有一根拆箱线拉着。

---

## 4. 自验路径（可重复执行）

以下命令在仓库根目录执行。**先记下 sha**，行号会漂：

```bash
git rev-parse HEAD
```

```bash
# 1. 上游确实不写 passed
sed -n '339,352p' backend/src/main/java/com/bank/aird/ai/SkillOutputAdapter.java
# 期望：看到两处 log.warn 与「保持 passed 缺失」，且分支内没有 merged.put("passed", ...)

# 2. 落库这一行压平
sed -n '74p' backend/src/main/java/com/bank/aird/service/ArtifactResultService.java
# 期望：ar.setPassed(Boolean.TRUE.equals(fr.get("passed")));

# 3. 列结构装不下第三态
sed -n '375p' backend/src/main/resources/db/migration/V1__init.sql
# 期望：passed BOOLEAN NOT NULL DEFAULT FALSE,

# 4. 没有任何迁移放开它（注意：全仓 grep "passed" 会命中三处，其中两处是别的表）
grep -rn "passed" backend/src/main/resources/db/migration/*.sql
# 实际输出（HEAD 16ce97d 实测）：
#   V11__repo_codegen_increment.sql:239  passed BOOLEAN NOT NULL DEFAULT FALSE  ← 属 code_gen_verify_record，不是本表
#   V1__init.sql:375                     passed BOOLEAN NOT NULL DEFAULT FALSE  ← 本表
#   V28__codegen_task_stage_gate_bypass.sql:15  stage_gate_bypassed BOOLEAN    ← 另一个字段名
# 期望：artifact_result 这一处仍是 NOT NULL、无任何 ALTER 触及

# 5. 前端两处二元（注意：命中的是三元表达式的条件行，判定在下一行）
sed -n '258p;271p' frontend/src/pages/detail/AutoLoopPanel.tsx
# 实际输出：
#                   {g.storyPassed
#                           {f.passed
# 下一行（:259-260 / :272-273）才是两支：
#   ? <Tag color="green" icon={<CheckCircleFilled />}>达标</Tag> : <Tag color="red" ...>未达标</Tag>
#   ? <CheckCircleFilled style={{ color: '#3f8600' }} /> : <CloseCircleFilled style={{ color: '#cf1322' }} />
# 判据：这两处都只有两支，没有 `null` 分支、没有「未知」文案。

# 6. 门禁侧仍然是 fail-closed（这条是对的，别改）
sed -n '79p' backend/src/main/java/com/bank/aird/service/StageGate.java
# 期望：if (!Boolean.TRUE.equals(fr.get("passed"))) {

# 7. 拆箱地雷
sed -n '114p' backend/src/main/java/com/bank/aird/service/ArtifactResultService.java
# 期望：allMatch(ArtifactResult::getPassed)  —— Boolean 自动拆箱，null 会 NPE
```

---

## 5. 现在没有改，为什么

- **改它要动表结构**（`V33` 加一列 `passed_state VARCHAR`），而历史行无法诚实回填（见 §3.3）。这是今天唯一一处「修了也只对一半数据有效」的。
- **⑥/`CoverageSummary` 那块正在等用户拍板（甲/乙）**，同属编排层结构性改动，不该在这时另开第二个结构性战场。
- **门禁侧是对的**，所以不修不会放过任何坏东西——只会让界面继续把「不知道」说成「不达标」。这条按 AC-37 的判法属「撒谎」，但**撒的是保守方向的谎**（把未知说成坏，不是把未知说成好），风险等级低于前九处。

**建议**：登记为 AC-39「`artifact_result.passed` 必须能区分『评审判了不通过』与『评审没给结论』」，与 ⑥ 的 `executed` 那道检查同批做——两者都是「给 `CoverageSummary` / 结果表补第三态」，一次改完比重开两次省事。

---

## 6. 一句话记住它

> **上游打了两条 WARN 说「保持缺失」，下一行 `Boolean.TRUE.equals` 说「那就 false 吧」，页面上的红叉再说「未达标」。三句话越往下越肯定，依据越往下越少。**
