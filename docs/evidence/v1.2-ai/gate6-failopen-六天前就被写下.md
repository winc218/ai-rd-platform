# ⑥ 单测门禁 fail-open：一条六天前就被写下、但当时被定性成「口径问题」的缺陷

> 记录：管理员 Chief　|　实测时间：2026-11-21 01:33　|　基线：`e91543b5e6822d4cf1ee37906261af6025b873dc`

## 一句话

`hasFailedCases()` 这个判定里塞了 `passRate.collected() &&`，于是「有没有失败用例」要求「通过率能算出来」。一份 `cases=12 / skipped=12 / failures=3` 的报告会得到 `executed=0` → 通过率未采集 → 判「没有失败」→ ⑥ 放行。**产品经理 11-16 09:05 在 `docs/项目简报-2026-11-16.md` 里已经写对了这个机制，但当时把它定性成「需求口径不一致」，没人把它当成一个可以放行的门禁缺口，于是活了六天。**

## 事实链

```
backend/src/main/java/com/bank/aird/service/CoverageSummary.java:96-97（改前）
    public boolean hasFailedCases() {
        return passRate.collected() && failedCases > 0;
    }

backend/src/main/java/com/bank/aird/service/CoverageAggregator.java:235-238
    int executed() { if (caseCount == null) return 0; return Math.max(0, caseCount - nz(skipped)); }

backend/src/main/java/com/bank/aird/service/CoverageAggregator.java:65-75
    CoverageSample passRate = CoverageSample.notCollected();
    ...
    if (executed > 0) { passRate = CoverageSample.of(...); }
    即通过率只在 executed > 0 时才采集，否则留 notCollected()

backend/src/main/java/com/bank/aird/service/StageGate.java:124（改前）
    } else if (summary.hasFailedCases()) {
        // ⑥ 沿用既有语义（通过率采到且失败数 > 0）：这一支不在本笔改动范围内。
```

`cases=12 / skipped=12 / failures=3` 是 junit 允许的属性组合，解析器不校验自洽，所以不是凭空构造。

## 产品经理六天前写下的原话

`docs/项目简报-2026-11-16.md` §二·偏差二第 2 点（该文件至今未提交，基线 `bfc8d3e`）：

> **⑥ 的判据是「通过率采到」才生效。** 如果报告只有覆盖率没有用例结果（或 `caseCount - skipped == 0`），`passRate` 未采集 → `hasFailedCases()` 返回 false → ⑥ 直接跳过失败判定，进入覆盖率判定。**这意味着一份「跑都没跑、只有覆盖率」的报告能过 ⑥ 的失败检查。**

它把这段定性成「三层不一致」的第二层，建议处置走 A/B/C 三选一（改 PRD / 补阈值 / 写明条件），**没有把它当成缺陷报**。

## 为什么这件事值得单独记

同一个 fail-open，⑦ 在 `72ecdac` / `70a971b` 那批已经修掉了（`StageGate.java:116` 直接看 `failedCases() > 0`，注释 `:111-115` 把路径写得很清楚），**⑥ 那一侧留着一句「这一支不在本笔改动范围内」**。修 ⑦ 的人和写那句注释的人，都不是故意放水——是「范围」这个词把两个同型的分支切开了。

而产品经理的文档里明明写了这个机制，却因为被框进「口径不一致」的叙述里，失去了「这是一个会让不合格报告通过的缺口」的重量。

**教训：定性会决定一个缺陷活多久。** 同一个事实，写成「口径不一致」是文档问题，写成「能过检查」是门禁问题；前者排在待排期，后者当晚就修。以后拿到一份「A 与 B 不一致」的报告，先问一句：**这个不一致会不会让某个本该被挡住的东西通过？**

## 现在的状态

- `StageGate.java:124`：`} else if (summary.failedCases() > 0) {`，注释 `:125-130` 写明「失败计数是直接读数，不需要『能算通过率』才生效」并把这条 fail-open 的来历写进去。
- `backend/src/test/java/com/bank/aird/service/UnitTestStageFailOpenTest.java`：1 条，构造 `passRate = notCollected / failedCases = 3 / 行与分支覆盖率都达标`，断言 `judgeCoverage(UNIT_TEST_VERIFY)` 必须是 `FAIL` / `TESTS_FAILED`。
- 变异证据：`> 0` → `>= 0` → `StageGateTest Tests run: 13, Failures: 4`；还原后 `sha256 2b1d3d62ace375a5f92959bc3385bae19c969d0e94e20d63d8443265defb5c7d`、`grep -c MUTANT` = 0、`StageGateTest 13/0/0` + `UnitTestStageFailOpenTest 1/0/0`。
- 回归：`com.bank.aird.service.**` → `Tests run: 621, Failures: 0, Errors: 0, Skipped: 1`。
- 提交：`e91543b`，`git merge-base --is-ancestor e91543b origin/main` = YES。

## 遗留：`hasFailedCases()` 现在没有生产调用方

改完之后 `grep -rn "\.hasFailedCases()" backend/src/main/java/` = **0**。它只剩定义（`CoverageSummary.java:96`）和两处测试断言（`CoverageAggregatorReportPriorityTest.java:135/:148`），以及若干注释里的历史引用。

**没有删它，理由如下**：它现在测的是 `CoverageSummary` 的一个组合读数（「采到了通过率并且有失败数」），这个组合本身有测试价值；而 `CoverageAggregatorReportPriorityTest` 那两条断言（`assertTrue(cov.hasFailedCases())` / `assertFalse(...)`）是**归属校验的行为守卫**——一条验「成立报告的失败数进得来」，一条验「不成立报告里的失败数不进判断」。删掉这个方法会连带删掉这两条守卫，而它们守的是另一件事（报告归属），比这个方法本身重要。

**但风险要说清**：一个没有生产调用方、名字又在暗示「判定」的方法，最容易被下一个人当成门禁判据捡起来用，而它里面那个 `passRate.collected() &&` 正是这次要治的东西。所以它的 javadoc 必须写上这个坑——这是下一次碰这个文件时要补的，不是现在（现在改会让本笔提交混进无关改动）。

## 自验路径

```bash
cd ai-rd-platform
git rev-parse HEAD        # e91543b5e6822d4cf1ee37906261af6025b873dc

# ① 确认 ⑥ 已不挂在 hasFailedCases 上（`StageGate.java:124`）
sed -n '124,132p' backend/src/main/java/com/bank/aird/service/StageGate.java

# ② 确认生产代码已无调用方（应输出 0）
grep -rn "\.hasFailedCases()" backend/src/main/java/ | wc -l

# ③ 确认那两条归属守卫仍在
grep -n "hasFailedCases" backend/src/test/java/com/bank/aird/service/CoverageAggregatorReportPriorityTest.java
```
