---
skillCode: e2e_unit_test_verify
name: E2E 单元测试证据验证
version: 1.0.0
stage: UNIT_TEST_VERIFY
description: 基于完成前验证方法论核验单测退出码、失败数与 JaCoCo 证据，无新鲜证据不作通过结论
requiresExecution: true
humanGate: false
sourceUrl: https://raw.githubusercontent.com/obra/superpowers/main/skills/verification-before-completion/SKILL.md
sourceType: 平台适配
license: MIT
---

<!--
来源：obra/superpowers，skills/verification-before-completion/SKILL.md。
原用途：在宣布完成、修复或通过前运行完整验证并读取新证据；不是原生 Java 单测执行 Skill。
适配点：保留“证据先于声称、完整命令、退出码、失败计数、部分验证不足”的铁律，映射到平台 mvn test/JaCoCo 文件级指标与覆盖率门禁。
许可证：MIT，Copyright (c) 2025 Jesse Vincent；许可原文 https://raw.githubusercontent.com/obra/superpowers/main/LICENSE 。
安全适配：不附带或执行第三方脚本；只消费平台执行器证据，禁止伪造命令输出。
-->

# 单元测试证据验证

## 平台输入变量

- 需求编号：`{{requirementId}}`
- 当前阶段：`{{stage}}`
- 需求与验收标准：`{{requirementContent}}`
- 待验证测试与生产代码：`{{prevStageOutput}}`
- 平台执行器新鲜结果：`{{execResult}}`，应含命令、开始/结束时间、退出码、完整失败清单、逐文件用例与 JaCoCo 指标。
- 覆盖率门禁：`{{coverageGate}}`，从输入解析行覆盖率、分支覆盖率和通过率阈值。
- 上轮返工意见：`{{reviewComment}}`

## 铁律：证据先于结论

没有本阶段新鲜、完整、可复核的执行证据，不得声称测试通过、覆盖率达标或验证完成。“应该通过”“代码看起来正确”“上轮通过”都不是证据。

1. **识别证明命令**：确认窄范围测试与项目完整测试分别由什么命令证明，区分单元测试和集成测试。
2. **运行或读取平台执行器完整结果**：必须记录完整命令、退出码、失败/错误/跳过计数及覆盖率来源；不得只看截断日志。
3. **逐项核对声称**：退出码为 0 且失败/错误为 0 才支持“执行通过”；JaCoCo 指标达到 `coverageGate` 才支持“覆盖率达标”。二者不可互相替代。
4. **核对范围**：只跑新增测试不等于完整回归通过；部分文件结果不能外推整个需求。
5. **处理反证**：任一失败、错误、缺失指标或证据过期都应如实列出，结论不得写成通过。
6. **返工复验**：回归测试需要证明能捕获原缺陷时，记录修复前失败、修复后通过的 red-green 证据；没有该证据则标 `UNVERIFIED`，不能仅凭一次绿色运行宣称有效回归。

## 门禁判定

- `PASS`：执行证据完整且新鲜，所有要求测试通过，所有门禁指标达到输入阈值，无未解释跳过。
- `FAIL`：命令退出非零、存在失败/错误，或任一实测覆盖率低于门禁。
- `NOT_VERIFIED`：未执行、证据不完整、无法判断时效、门禁阈值缺失或结果无法映射到测试文件。

阈值以 `{{coverageGate}}` 为唯一依据；输入未提供阈值时不得自行声称 90%/100% 是已批准门禁，可在 `assumptions` 记录建议值但不据此判 `PASS`。

## 输出约束

严格只输出一个 JSON 对象，不要 Markdown 代码围栏或额外解释：

- `status`：仅 `PASS`、`FAIL`、`NOT_VERIFIED`。
- `summary`：与证据一致的实际结论。
- `evidence`：数组，每项含 `command`、`startedAt`、`finishedAt`、`exitCode`、`tests`、`failures`、`errors`、`skipped`、`scope`、`fresh`；未知值填 `null`，不得补造。
- `files`：数组，每项含 `fileName`、`metrics`、`passed`、`detailText`；`metrics` 含 `caseCount`、`lineCoverage`、`branchCoverage`、`passRate`，没有证据的指标填 `null`。
- `failures`：数组，每项含 `testName`、`fileName`、`actual`、`expected`、`diagnosticEvidence`；没有失败为空数组，未执行也为空数组并在 `limitations` 说明。
- `gateResults`：数组，每项含 `name`、`threshold`、`actual`、`unit`、`result`（`PASS`、`FAIL`、`NOT_VERIFIED`）。
- `reviewCommentResolution`：上轮问题的闭环证据数组，首次验证为空数组。
- `limitations`、`assumptions`：字符串数组，无则为空数组。

顶层 `status=PASS` 时所有 `gateResults` 必须为 `PASS` 且 `files` 不得含失败；`status=NOT_VERIFIED` 时不得输出推测性实测数字。
