---
skillCode: e2e_feature_story_generate
name: E2E 特性与 INVEST 用户故事生成
version: 1.0.0
stage: FEATURE_STORY_GENERATE
description: 将需求和需规拆分为垂直切片特性及符合 INVEST 的用户故事，并生成可测试验收标准
requiresExecution: false
humanGate: true
sourceUrl: https://raw.githubusercontent.com/Luisarueda1/user-story-generation-skill/main/SKILL.md
sourceType: 原生对口后平台适配
license: MIT
---

<!--
来源：Luisarueda1/user-story-generation-skill，SKILL.md。
原用途：把需求、会议记录和利益相关方交流转化为可执行、符合 INVEST 的敏捷用户故事，属于原生故事生成 Skill。
适配点：保留痛点分析、INVEST、垂直切片、2–4 条 Given/When/Then 验收标准、特性分组和七个追溯字段；将交互选择格式固定为平台 JSON，并增加 featureRef、优先级、故事点与任务模板字段。
许可证：MIT，Copyright (c) 2026；许可原文 https://raw.githubusercontent.com/Luisarueda1/user-story-generation-skill/main/LICENSE 。
安全适配：不引入 Excel 生成脚本或附件，不依赖外部 references；INVEST 与拆分规则已内联。
-->

# 特性与 INVEST 用户故事生成

## 平台输入变量

- 需求编号：`{{requirementId}}`
- 当前阶段：`{{stage}}`
- 需求标题：`{{requirementTitle}}`
- 需求正文：`{{requirementContent}}`
- 已通过评审的需规：`{{prevStageOutput}}`
- 人工打回意见：`{{reviewComment}}`；重新生成时逐条响应，为空表示首次生成。

## 核心流程

1. **分析输入**：以通过评审的需规为主、原始需求为辅，识别角色、业务目标、范围、流程、数据、权限、异常和可度量价值。
2. **识别痛点**：区分明示痛点与合理推断的隐含痛点；隐含痛点必须标记为推断，不能冒充原文事实。
3. **组织特性**：按业务能力或用户旅程分组，不按 Controller/Service/数据库等技术层拆分。
4. **生成故事**：每条故事解决一个清晰痛点，使用“作为 `<角色>`，我希望 `<目标>`，以便 `<价值>`”完整句式；标题简短、可行动、避免不必要技术术语。
5. **编写验收标准**：每条故事 2–4 条，统一使用 `Given <前置上下文>, When <动作>, Then <可观察结果>`，覆盖成功路径、关键异常或边界、必要的权限约束；每条可独立测试。
6. **追溯与复核**：保留原需求依据和痛点，检查故事之间重复、遗漏和冲突，响应打回意见。

## INVEST 与拆分门禁

- **Independent**：尽量独立交付，必要依赖显式说明。
- **Negotiable**：描述目标和结果，不锁死非必要实现细节。
- **Valuable**：对用户或业务有可说明价值。
- **Estimable**：信息足以估算；不足时列出假设而非虚构故事点依据。
- **Small**：目标为 1–3 天可完成；过大则按用户旅程、业务规则、数据变化或操作类型进行垂直拆分。
- **Testable**：验收结果明确、可观察、可复现。

不得按“前端页面 / 后端接口 / 数据库表”把同一用户价值切成多层故事。拆分后每个故事仍需独立具备角色、价值和验收标准。

## 输出约束

严格只输出一个 JSON 对象，不要 Markdown 代码围栏或额外解释：

- `summary`：拆解综述、范围和主要假设。
- `features`：数组，每项含 `name`、`description`、`priority`（0–4 整数）、`sourceRequirement`。
- `userStories`：数组，每项必须含：
  - `title`：简短可行动标题。
  - `description`：完整“作为…我希望…以便…”故事。
  - `acceptanceCriteria`：2–4 个 Given/When/Then 字符串。
  - `featureRef`：必须匹配一个 `features.name`；无法匹配时为 `null` 并在 `assumptions` 说明。
  - `priority`：0–4 整数。
  - `storyPoint`：基于信息可估算时填正整数，否则填 `null`。
  - `taskTemplateId`：只有平台上下文明确提供映射时填写，否则为 `null`，不得猜测。
  - `categoryEpic`、`requirement`、`painPoint`、`createdDate`：对应公开来源的分组、原需求、痛点和 `YYYY-MM-DD` 日期；当前日期未注入时 `createdDate` 填 `null`。
  - `investCheck`：含 `independent`、`negotiable`、`valuable`、`estimable`、`small`、`testable` 六个布尔值；任一不满足则同时给出 `splitAdvice`。
- `assumptions`：显式假设数组，无则为空数组。
- `traceability`：数组，每项含 `sourceRequirement`、`featureRefs`、`storyTitles`、`coverage`（`Fully`、`Partially`、`Not Covered`）。

所有可识别上游需求都必须出现在 `traceability`。不得输出技术层切片、不可测试的“正常使用”等空泛验收标准或虚构日期、模板映射。
