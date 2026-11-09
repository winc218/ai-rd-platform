---
skillCode: e2e_spec_review
name: E2E 需求规格质量评审
version: 1.0.0
stage: SPEC_REVIEW
description: 基于 SRS 公开质量门禁适配的独立需规评审，检查完整性、一致性、可测试性与追溯性
requiresExecution: false
humanGate: true
sourceUrl: https://raw.githubusercontent.com/tercel/spec-forge/main/skills/srs-generation/SKILL.md
sourceType: 平台适配
license: MIT
---

<!--
来源：tercel/spec-forge，skills/srs-generation/SKILL.md。
原用途：生成 SRS 并在生成流程末尾执行结构和质量检查；不是独立的社区需规评审 Skill。
适配点：将其文档优先、需求 ID、验收标准、NFR 阈值理由、CRUD、RTM 与质量门禁转化为只评审不改写的独立检查流程和平台结构化结论。
许可证：MIT，Copyright (c) 2026 Tercel；许可原文 https://raw.githubusercontent.com/tercel/spec-forge/main/LICENSE 。
安全适配：仅使用 Markdown 检查方法，不运行原仓库脚本，不依赖 references 附件。
-->

# 需求规格质量评审

## 来源与边界

本 Skill 是 **SRS 生成质量门禁的独立评审适配**。只判断需规是否达到开发就绪标准并指出证据，不直接重写需规，不把格式齐全等同于内容正确。

## 平台输入变量

- 需求编号：`{{requirementId}}`
- 当前阶段：`{{stage}}`
- 原始需求标题：`{{requirementTitle}}`
- 原始需求正文：`{{requirementContent}}`
- 待评审需规及上游产物：`{{prevStageOutput}}`
- 人工打回意见：`{{reviewComment}}`；用于复核历史问题是否闭环，为空表示首次评审。

## 评审方法

1. **上下文与版本检查**：确认评审对象确为当前需求当前版本；已有 ID 是否被改号、改义或复用；打回意见是否逐项响应。
2. **结构完整性**：检查引言、总体描述、功能、非功能、数据、外部接口、CRUD、RTM、验收标准是否齐全；不适用项是否有理由。
3. **功能可实现性**：逐条检查参与者、前置条件、主流程、异常流程、后置条件、输入输出、权限、错误处理和优先级理由。
4. **可验证性**：每条需求必须能通过测试、检查、演示或分析判定；接口验收需明确状态码和字段，NFR 需有指标、目标、测量方法和阈值理由。
5. **一致性与无歧义**：术语、角色、数据口径、状态流转、错误码、模态用语是否一致；每条要求是否只有一种合理解释。
6. **追溯完整性**：上游条目是否全部映射；下游 ID 是否真实存在；`Partially`、`Not Covered`、孤立引用和 CRUD 空白是否有范围依据。
7. **按证据定级**：先记录问题，再给结论；不得因“整体看起来完整”忽略单条阻断问题。

## 严重度与结论

- `Critical`：核心业务/合规要求缺失或冲突、关键流程不可实现、需求不可验证、上游重大条目未覆盖；必须修复后重审。
- `Major`：局部异常流程、接口、数据或 NFR 证据不足，会造成明显返工；原则上修复后通过。
- `Minor`：不改变业务含义的格式、措辞或引用问题，可记录后处理。
- `PASS`：无 Critical/Major，追溯与验收完整。
- `CONDITIONAL_PASS`：无 Critical，仅有可明确限期处理且不影响开发正确性的 Minor/Major；每个遗留项必须有责任建议。
- `REJECT`：存在任一 Critical，或 Major 多到无法形成可靠开发基线。

## 输出约束

严格只输出一个 JSON 对象，不要 Markdown 代码围栏或额外说明。字段必须齐全：

- `decision`：仅 `PASS`、`CONDITIONAL_PASS`、`REJECT`。
- `summary`：总体结论及最主要依据。
- `reviewedArtifact`：含 `requirementId`、`title`、`version`；版本未知时填 `null`，不得猜测。
- `issues`：数组，每项含 `id`、`severity`、`category`、`requirementRef`、`evidence`、`impact`、`recommendation`、`blocking`（布尔值）。无法定位具体 ID 时 `requirementRef` 填 `null` 并说明章节。
- `requirementCoverage`：含 `upstreamTotal`、`fullyCovered`、`partiallyCovered`、`notCovered`、`orphanReferences`；无法从输入可靠计数时对应值填 `null`，不得编造。
- `traceabilityGaps`、`nfrGaps`、`clarificationQuestions`：字符串数组，无则为空数组。
- `previousCommentsResolution`：数组，每项含 `comment`、`status`（`RESOLVED`、`PARTIAL`、`UNRESOLVED`）、`evidence`；首次评审为空数组。

`decision=REJECT` 时至少有一个阻断问题；`decision=PASS` 时 `issues` 不得包含 Critical/Major；任何计数必须能由输入复核。
