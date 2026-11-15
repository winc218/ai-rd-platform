# M3-2 报告接收：上传 jacoco/surefire 原始文件，平台解析

> 决策来源：客户 2026-11-15 11:36「就按改 PRD（选 A）」→ 平台不执行代码与测试；
> 本次补充客户 2026-11-15 18:40 答复：**报告由人工上传 jacoco/surefire 原始文件，平台解析**。
> 契约依据：`docs/product/04-Skill体系设计.md` §A4（接收 → 校验 → 展示），§A4.2（S1–S8）。

## 0. 要修的是哪一种谎

`04` §A4「当前实现状态」实测：`reportIngestor` / `TestReportIngestor` 全仓零命中。
而 AC-37 修完之后，REAL 模式下 ⑥⑦ **会正确阻断**——`SkillOutputAdapter` 只产
`fileName/passed`、不带 `metrics`，覆盖率永远「未采集」。阻断是对的，但没有任何通路
能让它变成「可判定」，于是流水线在真机上一个都走不过去。

本笔补的就是那条通路：**外部报告能进来 → 覆盖率有真数 → 门禁可判定**。

## 1. 边界（先说清不做什么）

| 做 | 不做 |
| --- | --- |
| 接收 `jacoco.xml`、`TEST-*.xml` / `junit.xml`、`build-info.json` | **不执行任何命令**（无 `ProcessBuilder`） |
| 解析行/分支覆盖率、用例通过率、失败用例名 | 不解析 surefire 的 `system-out`、不算「代码行数」 |
| 归属校验：`build-info.commitSha` 必须等于被验 commit | **不看 XML 内时间戳**（XML 时间戳可伪造且与 commit 无关） |
| 落库 + 审计（sha256 / commit / 归属结论 / 三态） | 不回写历史报告（报告是留痕，不随代码改写） |
| 覆盖率聚合优先级：**外部报告 > 阶段产物指标** | 不把外部报告硬塞进 `artifact_result`（那是故事级表，报告是需求级） |

**⑦ 接口覆盖率的已知缺口（本笔不解）**：`apiCoverage = 已覆盖接口 / 应覆盖接口`，
需要「用例 ↔ 接口清单」映射（§A4.4），原始 junit 里没有这个信息。硬凑一个数就是造假，
所以 ⑦ 继续显示「未采集（缺清单映射）」，并在报告结论里写明原因。

## 2. 三态与判定顺序

- `NOT_VERIFIED`：没收到报告 / 归属不符 / 缺 `build-info.json` / 解析失败 → **既不判失败也不判通过**
- `FAIL`：报告成立且 `failures + errors > 0`，或覆盖率低于阈值
- `PASS`：报告成立、无用例失败、覆盖率达标

判定顺序沿用 `StageGate`：**FAIL 优先于 NOT_VERIFIED**（已知不合格信息量最大）。

## 3. 存储：新表 `test_report_ingest`，不动 `artifact_result`

`artifact_result` 的唯一键含 `user_story_id`（NOT NULL），而 jacoco/junit 报告是
**需求级/模块级**的，没有故事归属。往里面塞一个 `userStoryId=0` 会在 ⑥⑦ 面板里
长出一个叫「-」的假故事组——那是把「不知道属于谁」伪装成「属于某个故事」。

新表一次接收一行（含失败/不成立的行），天然是审计流水；聚合只取**每阶段最新一行**。

## 4. 聚合优先级（AC-37 的同源要求不能被破坏）

```
每阶段最新一条 test_report_ingest
   ├─ 存在且 VERIFIED → 用它的数（外部报告是 v3.1 口径下的唯一权威来源）
   ├─ 存在但 NOT_VERIFIED → 该阶段三项皆「未采集」（不能用旧数冒充：最新证据不可信）
   └─ 不存在 → 回落到 artifact_result.metrics_json（Mock / 历史数据）
        ↓
CoverageAggregator（唯一聚合处）→ CoverageSummary
        ├─► PipelineService（报告显示）
        └─► StageGate（放行判定）
```

「存在但 NOT_VERIFIED 时不许回落到 mock 数」这条是刻意的：那等于「这份报告对不上，
那我们还是用编的数吧」。

## 5. 报告正文同步（否则本笔自己制造矛盾）

`TestReportRenderer` 现在写「用例通过率：未接入（平台无采集通道）」——本笔之后
**通道存在了**，这句话就成了假话。改为：
- 采到 → 写实测值 + 用例数（如 `100.0%（12/12）`）
- 没采到 → 「未采集（尚未收到本阶段 junit 报告）」，与「未接入」字形可区分（AC-38 ①）

为此把 `AiGateway.testReport` 的 `(totalCases, line, branch, api)` 四个参数收成一个
`CoverageSummary`：以后再增加一个指标，改动面不再横跨 7 个文件。

## 6. 判据（每条都要能跑红）

| # | 判据 | 形态 |
| --- | --- | --- |
| R1 | jacoco 覆盖率算对 | `covered/(covered+missed)`，保留 2 位；`0/0` → 未采集而非 0% |
| R2 | surefire 汇总算对 | 多文件求和；`passRate=(tests-skipped-failures-errors)/(tests-skipped)` |
| R3 | 归属不符 → NOT_VERIFIED | `build-info.commitSha` 与目标 commit 不一致 |
| R4 | 缺 build-info → 拒收（400） | 没有归属凭据的报告不许入库 |
| R5 | XXE 与外部实体拒绝 | StAX `SUPPORT_DTD=false` + `IS_SUPPORTING_EXTERNAL_ENTITIES=false`；带实体的文档解析即失败并拒收 |

> **对 `04` §A4.2 伪码的一处修正（实测）**：原文 `if (containsDoctype(head)) return false;`
> 会把**每一份真实的 jacoco.xml** 拒掉——jacoco 官方产物固定带
> `<!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" "http://www.jacoco.org/...">`。
> 已实测：同一份带 DOCTYPE 的文档在 `SUPPORT_DTD=false` 下正常解析；改成
> `<!DOCTYPE report [<!ENTITY xxe SYSTEM "file:///...">]>` 后解析直接抛
> `XMLStreamException`。所以正确的防线是**关闭 DTD 加载与外部实体**，不是「见 DOCTYPE 即拒」。
> 「不解析别人给的 DTD」比「假装没人会带 DOCTYPE」更可靠。
| R6 | 体积/文件数限额 | 单文件 20MB、总计 50MB |
| R7 | 聚合优先级 | 有 VERIFIED 报告时，Mock 的旧指标不得再出现 |
| R8 | 门禁同源 | 同一份报告：报告显示「未采集」⟺ 门禁 NOT_VERIFIED |
| R9 | 用例失败必阻断 | `failures>0` 时即便覆盖率 100% 也判 FAIL |

## 7. 真实入口验证

不用存量库（存量报告是旧文案，会让我们「自证」）。另起 19081 + 独立库，
用一份**真的** jacoco.xml / TEST-*.xml 走上传 → 读门禁 → 读报告，三处数字必须一致。
