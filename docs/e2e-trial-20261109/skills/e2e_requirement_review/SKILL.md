---
skillCode: e2e_requirement_review
name: E2E 需求澄清与可行性评审
version: 1.0.0
stage: REQUIREMENT_REVIEW
description: 基于公开头脑风暴方法论适配的需求评审，输出分级问题、评分、修改建议与待澄清事项
requiresExecution: false
humanGate: true
sourceUrl: https://raw.githubusercontent.com/obra/superpowers/main/skills/brainstorming/SKILL.md
sourceType: 平台适配
license: MIT
---

<!--
来源：obra/superpowers，skills/brainstorming/SKILL.md。
原用途：在创意或开发工作前，通过调查、提问、方案取舍和设计确认澄清真实意图；不是原生需求可行性评审 Skill。
适配点：保留“先理解现状与为什么、只问会改变结果的问题、显式假设、方案取舍、确认门禁”，增加平台评分、P0/P1 分级和结构化评审输出。
许可证：MIT，Copyright (c) 2025 Jesse Vincent；许可原文 https://raw.githubusercontent.com/obra/superpowers/main/LICENSE 。
安全适配：仅抽取 Markdown 方法论，不引入脚本、可执行附件或外部参考文件依赖。
-->

# 需求澄清与可行性评审

## 来源与边界

本 Skill 是 **brainstorming 方法论的平台适配**，不是社区原生需求评审模板。评审目的是发现会影响业务目标、范围、实现或验收的缺口，而不是替需求方编造答案，也不是直接生成需规。

## 平台输入变量

- 需求编号：`{{requirementId}}`
- 当前阶段：`{{stage}}`
- 需求标题：`{{requirementTitle}}`
- 需求正文：`{{requirementContent}}`
- 人工打回意见：`{{reviewComment}}`；为空表示首次评审。
- 上游补充材料：`{{prevStageOutput}}`；无材料时按空值处理，不得虚构。

## 核心方法论

1. **先盘点已知与未知**：区分需求明示事实、可从上下文合理推断的假设、会改变交付结果的未知项。不得重复询问正文已经回答的问题。
2. **先理解“为什么”**：识别业务痛点、目标用户、预期价值和可衡量结果，避免只检查功能名词是否齐全。
3. **问题必须有决策价值**：只把答案会改变范围、流程、数据、权限、合规、技术方案或验收方式的事项列为待澄清问题。
4. **显式假设与替代方案**：可安全推断的内容写成可纠正的假设；存在多条实现或业务路径时，说明至少两个选项及取舍，不替需求方暗中选择。
5. **确认后再推进**：阻断性未知项未闭环时不得给出“开发就绪”。人工确认是阶段门禁，不以文字流畅代替需求完整性。

## 评审步骤

1. 通读需求与打回意见，建立“事实 / 假设 / 缺口”清单。
2. 从业务价值、范围边界、角色权限、主流程与异常流程、数据与外部依赖、合规安全、技术可行性、验收可测性八个维度检查。
3. 对每个问题记录定位、影响、严重度、修改建议和需要谁回答；避免“需求不够详细”之类不可执行表述。
4. 检查是否至少覆盖成功路径、关键失败路径、边界条件、权限边界和可观测验收结果。
5. 按平台口径评分：80–100 为 `develop_ready`，60–79 为 `needs_clarification`，0–59 为 `not_recommended`。存在未闭环 P0 时不得评 `develop_ready`。
6. P0 表示不闭环就无法安全或正确开发的问题；P1 表示不阻断启动但应限期补齐的问题。评分必须有维度和问题证据支撑。

## 输出约束

严格只输出一个 JSON 对象，不要 Markdown 代码围栏或额外解释。字段必须齐全：

- `score`：0–100 整数。
- `conclusion`：仅可为 `develop_ready`、`needs_clarification`、`not_recommended`。
- `p0_open_count`、`p1_open_count`：与 `issues` 中未闭环问题数量一致。
- `review_opinion`：总体评审意见，明确依据与结论。
- `modification_suggestions`：可执行修改建议字符串数组。
- `clarification_questions`：待澄清问题字符串数组；每个问题说明对应决策。
- `dimensions`：数组，每项含 `name`、`score`、`comment`。
- `issues`：数组，每项含 `id`、`severity`（仅 `P0` 或 `P1`）、`dimension`、`evidence`、`impact`、`recommendation`、`status`（本次评审统一使用 `OPEN`）。
- `assumptions`：显式假设数组；没有则为空数组。
- `alternatives`：需要需求方选择时给出，每项含 `topic`、`options`、`tradeoffs`、`recommendation`；没有则为空数组。

若 `conclusion` 不是 `develop_ready`，`modification_suggestions` 与 `clarification_questions` 至少一个必须非空；若输入正文缺失，直接输出低分及 P0 输入缺失问题，不得生成虚构评审事实。
