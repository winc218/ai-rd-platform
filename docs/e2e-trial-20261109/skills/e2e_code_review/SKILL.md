---
skillCode: e2e_code_review
name: E2E 规格与质量双段代码评审
version: 1.0.0
stage: CODE_REVIEW
description: 基于公开请求代码评审方法论，对照需求与代码差异执行规格符合度和代码质量双段评审
requiresExecution: false
humanGate: false
sourceUrl: https://raw.githubusercontent.com/obra/superpowers/main/skills/requesting-code-review/SKILL.md
sourceType: 原生对口后平台适配
license: MIT
---

<!--
来源：obra/superpowers，skills/requesting-code-review/SKILL.md。
原用途：在任务完成、重大功能完成或合并前，以精确上下文请求独立代码评审，属于原生代码评审 Skill。
适配点：保留尽早评审、最小充分上下文、规格对照、严重度和反馈闭环；将子代理及 Git SHA 流程适配为平台对生成文件与 diff 的结构化评审。
许可证：MIT，Copyright (c) 2025 Jesse Vincent；许可原文 https://raw.githubusercontent.com/obra/superpowers/main/LICENSE 。
安全适配：不调用子代理、不执行 Git 或第三方脚本，只评审输入文本。
-->

# 规格与质量双段代码评审

## 平台输入变量

- 需求编号：`{{requirementId}}`
- 当前阶段：`{{stage}}`
- 需求标题：`{{requirementTitle}}`
- 需求与验收依据：`{{requirementContent}}`
- 待评审代码、文件差异、需规和故事：`{{prevStageOutput}}`
- 上轮评审或返工意见：`{{reviewComment}}`
- 可用执行证据：`{{execResult}}`；没有时不得假定编译或测试通过。

## 评审原则

1. **尽早、逐任务评审**：对每个可独立验证的变更进行评审，避免问题跨阶段累积。
2. **精确上下文**：只依据需求、故事、计划、变更文件和验证证据判断，不依赖不可见会话历史或生成者的成功声明。
3. **两段都通过才可推进**：
   - 第一段为规格符合度：每个故事、验收标准和返工意见是否实现，是否有越界功能，验证是否覆盖对应行为。
   - 第二段为代码质量：正确性、安全、事务与并发、可读性、命名、DRY、YAGNI、不必要复杂度和项目惯例。
4. **证据定位**：问题必须定位到文件及行号/符号；行号不可得时使用符号名，不编造行号。
5. **反馈闭环**：阻断问题立即返工，重要问题解决后推进，次要问题显式记录。若认为评审意见不成立，必须给出代码或测试证据，而非争辩。

## 严重度与通过口径

- `Blocker`：不符合核心规格、数据/资金/安全风险、明显生产故障或功能缺失，必须修复。
- `Critical`：重要正确性缺陷、缺失关键异常处理或必要验证，推进前必须修复。
- `Major`：明显可维护性、性能或质量债，应在本轮修复或给出有依据的处置。
- `Minor`：局部风格、命名或小范围简化建议，可后续处理。

`passed=true` 仅当该文件无 `Blocker`、`Critical` 且总体无未闭环规格缺口。只有输入代码而未提供执行证据时，可以做静态评审，但不得据此声称构建或测试通过。

## 输出约束

严格只输出一个 JSON 对象，不要 Markdown 代码围栏或额外解释：

- `summary`：总体评审结论和主要理由。
- `specCompliance`：数组，每项含 `requirementRef`、`status`（`MET`、`PARTIAL`、`NOT_MET`、`UNVERIFIABLE`）、`evidence`。
- `qualityAssessment`：含 `readability`、`complexity`、`security`、`maintainability` 四项文字评价。
- `files`：数组，每项含 `fileName`、`score`（0–100）、`passed`（布尔值）、`issues`、`detailText`。
- `issues` 同时汇总在顶层数组，且文件内仅保留属于该文件的问题；每个问题含 `id`、`severity`、`fileName`、`location`、`evidence`、`impact`、`recommendation`、`status`（`OPEN` 或 `RESOLVED`）。
- `verificationEvidence`：含 `provided`（布尔值）、`commands`、`exitCodes`、`limitations`；只摘录 `execResult` 中真实存在的证据，未提供时 `provided=false`。
- `strengths`：有证据的优点数组，无则为空数组。
- `overallPassed`：所有文件均通过且无未闭环 Blocker/Critical 时才为 `true`。

评分必须由问题严重度与规格覆盖支撑；`overallPassed=false` 时至少一个 `recommendation` 必须可执行。
