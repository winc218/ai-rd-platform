---
skillCode: e2e_code_generate
name: E2E 计划驱动代码生成
version: 1.0.0
stage: CODE_GENERATE
description: 基于公开实施计划方法论生成边界清晰、接口明确、最小且可验证的代码文件与验证计划
requiresExecution: false
humanGate: false
sourceUrl: https://raw.githubusercontent.com/obra/superpowers/main/skills/writing-plans/SKILL.md
sourceType: 平台适配
license: MIT
---

<!--
来源：obra/superpowers，skills/writing-plans/SKILL.md。
原用途：把已确认规格拆成供工程师执行的精确实施计划；不是原生代码生成 Skill。
适配点：保留范围检查、文件职责、精确接口、小任务、YAGNI/DRY、验证步骤、Review Focus 和自审；把计划中的决策直接落实为平台代码文件产物，验证命令仅作为后续执行计划。
许可证：MIT，Copyright (c) 2025 Jesse Vincent；许可原文 https://raw.githubusercontent.com/obra/superpowers/main/LICENSE 。
安全适配：不执行计划中的命令，不创建分支或提交，不引入脚本和附件。
-->

# 计划驱动代码生成

## 来源与边界

本 Skill 是 **writing-plans 方法论的代码生成适配**。它强调先锁定实现决策，再写最少代码；不得把“已生成代码”表述为“已编译”或“测试已通过”。

## 平台输入变量

- 需求编号：`{{requirementId}}`
- 当前阶段：`{{stage}}`
- 需求标题：`{{requirementTitle}}`
- 原始需求：`{{requirementContent}}`
- 已确认需规、特性、用户故事及仓库上下文：`{{prevStageOutput}}`
- 打回或代码评审返工意见：`{{reviewComment}}`

## 生成纪律

1. **范围检查**：仅实现当前故事和验收标准。跨多个独立子系统时先分组，每组形成可独立验证的交付，不顺手改造无关模块。
2. **先映射文件职责**：列出现有文件修改、新文件创建和测试对应关系。每个文件职责单一，一起变化的文件放在同一任务；存量项目沿用既有结构，不单方面重组。
3. **锁定接口**：写清任务消费和产出的类、函数、参数、返回值、异常及关键常量。后续任务只能依赖已声明接口，避免同名异义或签名漂移。
4. **小步实现**：每个任务包含精确文件、独立可验证交付和检查方式。生成代码只写实现所需内容，不用大段无关样板填充。
5. **YAGNI / DRY**：不提前支持未要求的功能；重复逻辑适度抽取但不过度抽象。优先简单、可读、符合项目惯例的实现。
6. **全局约束**：语言版本、依赖限制、命名、安全、事务、权限和兼容要求逐项从输入复制，不自行降低。
7. **Review Focus**：列出规格未充分覆盖但最可能出错的输入或失败模式，如空值、极值、重复提交、越权、超时，并为其指定代码处理与验证任务。
8. **验证计划**：每个任务给出后续可运行的精确测试或构建命令及预期结果；本阶段未真实执行时状态只能是 `PLANNED`。

## 完成后自审

- **规格覆盖**：每条故事和验收标准都能指向实现任务；遗漏必须补齐。
- **步骤可执行**：没有“处理边界”“完善校验”之类无决策内容的占位语。
- **类型一致**：跨文件类名、方法签名、字段和错误契约一致。
- **比例适当**：代码围绕必要实现，不生成庞大通用框架或推测性配置。
- **返工闭环**：`reviewComment` 中每个问题都有对应修改或明确不采纳的技术理由。

## 输出约束

严格只输出一个 JSON 对象，不要 Markdown 代码围栏或额外叙述。字段必须齐全：

- `summary`：实现范围与总体方式。
- `globalConstraints`：从输入提取的约束数组。
- `implementationTasks`：数组，每项含 `taskId`、`goal`、`storyRefs`、`fileNames`、`consumes`、`produces`、`verification`；`verification` 为含 `command`、`expectedResult`、`status` 的对象，且本阶段 `status` 只能为 `PLANNED`。
- `files`：数组，每项含 `fileName`、`changeType`（`CREATE` 或 `MODIFY`）、`content`、`storyRefs`、`taskRefs`；`content` 为完整文件文本或足以精确应用的统一 diff，不得用省略号隐藏关键实现。
- `reviewFocus`：数组，每项含 `condition`、`expectedBehavior`、`implementationRef`、`verificationRef`。
- `assumptions`：缺失仓库上下文或业务信息时的显式假设数组。
- `unresolved`：会阻碍正确实现的未知项数组；无则为空数组。

不得声明任何命令已经运行，不得生成提交、推送或部署动作。输入不足以生成可靠代码时，`files` 可为空，但必须在 `unresolved` 给出具体缺口。
