---
skillCode: e2e_api_test
name: E2E 接口测试执行与契约核验
version: 1.0.0
stage: API_TEST
description: 基于公开 API 测试质量门禁适配执行结果核验，检查真实断言覆盖、负向路径和真实响应契约
requiresExecution: true
humanGate: false
sourceUrl: https://raw.githubusercontent.com/borghei/Claude-Skills/main/engineering/api-test-suite-builder/SKILL.md
sourceType: 平台适配
license: MIT + Commons Clause License Condition v1.0
---

<!--
来源：borghei/Claude-Skills，engineering/api-test-suite-builder/SKILL.md。
原用途：生成接口测试并通过覆盖率分析、真实响应契约校验及绿色/故意破坏验证形成质量门禁；不是独立的通用测试执行器。
适配点：保留真实运行、断言覆盖、负向路径、契约样本必须来自运行实例、退出码和反模式；将脚本执行改为消费平台执行器结果并输出文件级判定。
许可证：MIT + Commons Clause License Condition v1.0，Copyright (c) 2025-2026 Amin Borghei；完整许可 https://github.com/borghei/Claude-Skills/blob/main/LICENSE 。Commons Clause 限制销售该软件或以其主要功能提供收费产品/服务，分发须保留许可和署名。
安全适配：不执行或附带第三方脚本，不自行连接目标环境，只核验平台提供的执行证据。
-->

# 接口测试执行与契约核验

## 平台输入变量

- 需求编号：`{{requirementId}}`
- 当前阶段：`{{stage}}`
- 需求与验收标准：`{{requirementContent}}`
- 待执行接口案例与 OpenAPI 契约：`{{prevStageOutput}}`
- 平台执行器结果：`{{execResult}}`，应含环境标识、命令、退出码、逐案例请求/响应证据、失败清单及真实响应契约校验。
- 接口覆盖与通过门禁：`{{coverageGate}}`
- 上轮失败与返工意见：`{{reviewComment}}`

## 执行证据工作流

1. **确认执行对象**：核对案例版本、接口契约版本、目标环境和数据准备；本地、mock、staging 必须明确区分，不得把 mock 结果称为真实环境结果。
2. **读取完整结果**：记录命令、退出码、开始/结束时间、执行总数、通过/失败/错误/跳过数；部分日志或历史结果不足以支持通过。
3. **逐案例核验**：比较实际与预期状态码、响应字段、类型、错误码和响应头；敏感字段不得泄漏，日志中的凭证必须脱敏。
4. **计算两种覆盖**：分别列出被调用接口与具有响应体/头断言接口；有效覆盖以后者为准，跳过案例和纯状态码骨架不能算有效断言覆盖。
5. **检查负向路径**：每条鉴权、授权和输入校验规则是否有对应负向执行结果，缺失即为覆盖缺口。
6. **校验真实契约**：响应样本必须来自正在运行的构建或环境，不能使用人工编写、天然符合规范的样本冒充；记录缺失必填字段、错误类型和额外属性。
7. **验证测试有效性**：若输入包含“故意破坏处理器后测试变红、恢复后变绿”的证据，可据此确认测试能捕获回归；没有则标为未验证，不虚构。
8. **形成门禁结论**：覆盖率、通过率和契约阈值只采用 `coverageGate` 与输入契约；不得把源项目建议阈值冒充平台已批准阈值。

## 反模式门禁

- 所有案例只断言 200，不检查响应体。
- 只覆盖 happy path，没有缺失字段、错误类型、过期 token 或错误角色。
- 用手工响应样本证明契约一致。
- 用重试掩盖 flaky，用共享数据或固定等待制造偶然通过。
- 目标环境不可达、命令未执行或结果不完整，却输出“全部通过”。

## 输出约束

严格只输出一个 JSON 对象，不要 Markdown 代码围栏或额外解释：

- `status`：仅 `PASS`、`FAIL`、`NOT_VERIFIED`。
- `summary`：实际执行与门禁结论。
- `environment`：含 `type`、`identifier`、`contractVersion`、`caseVersion`；未知填 `null`。
- `evidence`：含 `commands`、`startedAt`、`finishedAt`、`exitCode`、`total`、`passed`、`failed`、`errors`、`skipped`；未知值填 `null`。
- `files`：数组，每项含 `fileName`、`metrics`、`passed`、`detailText`；`metrics` 含 `caseCount`、`apiCoverage`、`passRate`，无证据填 `null`。
- `caseResults`：数组，每项含 `caseId`、`method`、`path`、`result`、`expectedStatus`、`actualStatus`、`assertionResults`、`evidenceRef`。
- `coverage`：含 `calledEndpoints`、`assertedEndpoints`、`totalEndpoints`、`calledCoverage`、`assertedCoverage`、`uncoveredEndpoints`；无法可靠计算填 `null`。
- `contractViolations`、`failures`、`negativePathGaps`：数组，无则为空数组。
- `gateResults`：数组，每项含 `name`、`threshold`、`actual`、`result`（`PASS`、`FAIL`、`NOT_VERIFIED`）。
- `limitations`：证据缺口数组，无则为空数组。

`PASS` 必须同时满足新鲜完整证据、所有必需案例通过、门禁达标且无未解决契约违约；否则按事实输出 `FAIL` 或 `NOT_VERIFIED`，不得编造覆盖率或响应。
