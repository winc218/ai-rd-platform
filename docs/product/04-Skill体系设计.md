# 需求端到端 AI 研发交付平台 — Skill 体系设计

> 编写人：高见远（软件架构师）　|　文档版本：**v3.1**　|　关联文档：`01-PRD.md`(**v4.0**)、`02-架构设计.md`(**v9.3**)、`03-AI模型服务接入规范样例.md`、**`05-在线编辑与文档导出设计.md`（在线编辑与导出权威设计）**
> 项目名称：`ai_rd_delivery_platform`
> **v3.1 变更（本次，执行器口径同步）**：依据**客户 2026-11-15 11:36 答复「就按改 PRD（选 A）」**，平台**不执行代码与测试、不产出覆盖率、不内置 Maven/JaCoCo 执行器**；覆盖率与测试结论的唯一来源是**客户既有 CICD 或开发人员本机产出的报告**，平台只做「**接收 → 校验 → 展示**」。判定为**三态** `NOT_VERIFIED`/`FAIL`/`PASS`——**报告缺失 ≠ 测试没通过**（流水线 fail-fast，失败时后续步骤不执行、报告压根不产生，缺失只能记「未验证」）。本版改动四处：① **口径性断言（A 类）**：§0 定位表第 2 行、§A3 说明、§A4 全章、§B2 任务 T09、文末交付物中的「平台内置轻量执行器跑 `mvn test`」改为上述口径；② **历史变更行（B 类）**：文首 v1.x/v2.0/v3.0 历史行**原文保留**，仅在行尾追加「（已被 v3.1 变更取代，见 §A4 当前口径）」；③ **字段与类名（C 类）**：`requiresExecution`、`exec_result_json`、`{{execResult}}`、`executor/*` 类名**一律不改名**（改名会砸实现），只改语义注释——`requiresExecution` 由「是否需要执行器跑测试」改为「该阶段是否需要校验外部测试报告」；④ **时序图（D 类）**：`EXEC` 参与者保留，职责改为「报告接收与校验」，`JaCoCo 解析`能力**保留**（确实解析 `jacoco.xml`，只是不再自己跑）。**仍待确认的三件事**：报告如何送到平台（仓库回读 / 人工上传 / 接口推送）、报告格式是否固定为 JUnit XML + JaCoCo XML + `build-info.json`、覆盖率门槛（行 ≥90% / 分支 100%）沿用 PRD 还是交 CICD 判定。
> **v3.0 变更（本次，依客户 7 项调整含 RBAC 权限模型 + `02-架构设计.md` v9.0）**：**Skill 配置侧的 `stage` 字段枚举「保持 11 阶段」（不随流程合并为 8）**，以便**区分「生成 Skill」与「评审 Skill」**（如 `code_gen` 生成 vs `code_review` 评审）；新增 **§A3.1.1「流程 8 阶段（展示）↔ Skill 11 阶段（配置）」映射表**，明确**编排引擎如何对应**（如流程⑤`code_gen_review` → 依次调用 `stage=代码生成` 与 `stage=代码评审` 两个 Skill）；**Skill 管理接口按 11 阶段分组返回**（§A2.6）；新增 **「同一阶段仅允许一个默认启用 Skill」唯一约束**（§A2.7，`(stage, is_default)` / GoldenDB 唯一虚拟列方案）；新增 **Skill 管理增强接口：删除 Skill（校验引用）、修改 Skill 绑定阶段（含拖拽调整）、设为默认启用、同阶段排序**（§A2.8）；Part B 任务清单同步新增 **T31（Skill 管理增删改 + 11 阶段分组/唯一默认 + 阶段拖拽绑定）**。**本版与 `02-架构设计.md` v9.0 的 RBAC 权限模型对齐**：`Skill 管理`/`模板管理`/`系统管理` 菜单**仅平台管理员可见**，Skill 管理相关接口权限点统一挂 `@PreAuthorize`（见 §A2.8 权限点列 + §B4）。
> **v2.0 变更（历史）**：依客户重大流程调整（PRD v4.0）与 `02-架构设计.md` v8.0，需求级流程由 **11 阶段合并为 8 阶段**——**三组合并 + AI 自闭环编排**：⑤ 代码生成+代码评审、⑥ 单测生成+单测评审、⑦ 接口用例生成+接口测试 三组各合并为一个「**生成→自动评审/执行→判定→失败自动修复重试→仍失败阻断**」的自闭环阶段（原 8/9/10 序号重排）；§A3.1 映射表更新为 **8 阶段**（合并阶段含**成对 skillCode**）并标注**特性级阶段 12/13**（提测 / UAT 完成）；新增 §A3.4 **AutoLoopOrchestrator 自闭环编排器**（重试可配置、`BLOCKED` 阻断 + 人工 `FORCE_PASS`/`RETRY`/`TERMINATE`）；人工卡点由 5 处**减为 3 处**（需求评审确认、需规评审、特性与用户故事确认），代码评审/单测评审改为 **AI 自动**。对应 `MergedStageEnum`、`ArtifactResult` 文件级结果、`StageBlockRecord` 阻断留痕（详见 `02` §4/§5.6）。　（已被 v3.1 变更取代，见 §A4：⑥⑦ 的「执行」已移出平台，现为「AI 自动评审 + 校验外部报告」）
> **v1.2 变更（历史）**：依客户 9 项反馈与 `02-架构设计.md` v5.0，流程由 **12 阶段调整为 11 阶段**——**移除「需求上传」作为独立流程阶段**（它是需求的**前置动作/入口**，非阶段；解析成功即进入「需求评审」）；§A3.1 映射表同步更新为 **11 阶段**（原阶段编号整体前移 1 位）；`StageEnum` 删除 `requirement_upload`；新增「**在线编辑与文档导出**」能力对 Skill 体系的影响说明（`spec_writing` 产出可在线编辑为富文本、`feasibility_review` 人工评审内容可富文本编辑并导出，详见 `05`）。
> **v1.1 变更（历史）**：依 PRD v2.0 与 `02-架构设计.md` v4.0，流程由 **11 阶段扩为 12 阶段**——在「需规评审通过」后、原「代码生成」前**插入「特性与用户故事生成」阶段**（AI 生成「特性清单」+「用户故事清单」两张独立清单 + **人工确认卡点**）；新增 Skill **`feature_story_generation`**；术语「批次」全面替换为「需求计划」。

> 📌 **v3.0 核心口径（先读，避免混淆）**：
> | 维度 | 口径 | 说明 |
> | --- | --- | --- |
> | **流程阶段（展示/编排）** | **8 阶段**（`MergedStageEnum`） | 需求级流程步骤条；三组合并为自闭环阶段（⑤⑥⑦） |
> | **Skill 配置阶段（`Skill.stage`）** | **11 阶段**（`SkillStageEnum`） | **不合并**；用于**区分生成/评审 Skill**（如 `代码生成` vs `代码评审`） |
> | **映射** | 合并阶段 1→N 个配置阶段 | 由 **`SkillOrchestrator` / `AutoLoopOrchestrator`** 承载（见 §A3.1.1） |
> | **唯一默认** | **同阶段（11 阶段粒度）仅一个默认启用** | 唯一约束 `(stage, is_default)`，见 §A2.7 |

---

## 0. 定位与边界（先读）

客户三项确认，本设计严格遵循：

| # | 客户确认 | 对本设计的约束 |
| --- | --- | --- |
| 1 | 平台**不做研发流水线**（客户已有 CICD），只做「**AI 能力调度 + 人工卡点管控 + 阶段门禁推进**」 | 平台**不建构建/部署/发布流水线**，不接管客户 CICD；只负责 **8 阶段**状态推进、AI 能力调用、人工卡点、质量门禁 |
| 2 | 执行方式 = **平台不执行代码与测试**；执行归**客户既有 CICD 或开发人员本机**，平台只做报告的**接收 → 校验 → 展示**（v3.1 当前口径，依据客户 2026-11-15 11:36 答复「就按改 PRD（选 A）」） | 平台**不内置任何执行器**（Maven/JaCoCo/newman 均不跑），只接收外部产出的 `jacoco.xml` + `junit.xml` + `build-info.json`，校验归属后解析出覆盖率与通过率，判定为 `PASS`/`FAIL`/`NOT_VERIFIED` 三态 |
| 3 | Skill 包格式 = **Markdown 技能包**（`SKILL.md` 为主文件，含 Prompt 模板 + 流程说明 + 参数 Schema；可选附件），上传后存 **OBS**，**全公司共用同一套 Skill** | Skill 的唯一真实来源是 OBS 上的 `SKILL.md` 包；平台**改 Prompt 不发版**；支持版本/灰度/回滚 |

> **一句话定位**：平台 = **调度器（编排 + 门禁 + 卡点）**；Skill = **可运营的能力资产（存 OBS，改即生效）**；测试结论 = **外部报告（客户 CICD / 开发人员本机产出，平台只接收校验）**。三者职责清晰、互不越界。

---

# Part A：Skill 体系设计

## A1. Skill 定义与元数据模型

### A1.1 `SKILL.md` 规范定义

一个 Skill 包是一个「**Markdown 技能包**」，主文件必须是 `SKILL.md`（大小写敏感）。`SKILL.md` = **YAML front-matter（元数据 + 参数 Schema）** + **Markdown 正文（Prompt 模板）** + **可选附件目录**。

**包结构（zip 上传时）**：

```
<技能包根>
├── SKILL.md                 # 必需：主文件（front-matter + Prompt 正文）
├── attachments/             # 可选：附件目录（参考文档、示例、规则清单）
│   ├── example_output.json
│   └── rubric.md
└── README.md                # 可选：给人看的流程说明（不影响平台解析）
```

**`SKILL.md` 的 front-matter 字段规范**：

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `skillCode` | string | ✅ | 技能唯一编码，`^[a-z][a-z0-9_]{2,63}$`；与阶段绑定键一致 |
| `name` | string | ✅ | 技能中文名（如「需求可行性评审」） |
| `version` | string | ✅ | 语义化版本 `^\d+\.\d+\.\d+$`（如 `1.2.0`） |
| `stage` | enum | ✅ | 所属阶段，对应 **11 阶段**枚举（`SkillStageEnum`，见 §A3.1.1 / `02` §5.7.1），**一 Skill 对一阶段**；**v3.0 口径：Skill 配置侧保持 11 阶段（不合并）**，以区分「生成 Skill」与「评审 Skill」；流程展示侧的 8 阶段由编排引擎映射（§A3.1.1） |
| `description` | string | ✅ | 一句话说明，用于 Skill 管理页展示 |
| `modelParams` | object | ✅ | 模型调用参数：`temperature`、`maxTokens`、`topP`、`timeoutSec`、`modelHint` |
| `inputSchema` | object | ✅ | 输入参数的 **JSON Schema**（draft-07），声明可用变量（如 `requirementContent`） |
| `outputSchema` | object | ✅ | AI 输出的 **JSON Schema**（draft-07），供网关结构化校验 |
| `requiresExecution` | boolean | ✅ | **字段名不变，v3.1 起语义变更**：该阶段是否需要**校验外部测试报告**（true=需接收并校验客户 CICD / 开发人员本机产出的 jacoco.xml + junit.xml；**不是**「平台跑 mvn test」） |
| `humanGate` | boolean | ✅ | 该阶段是否为**人工卡点**（true=必须人工放行/打回） |
| `attachments` | string[] | ❌ | 附件相对路径列表 |
| `tags` | string[] | ❌ | 检索标签 |
| `author` | string | ❌ | 维护人/团队 |

**Markdown 正文 = Prompt 模板**，支持 `{{变量}}` 占位符（Mustache 语法，由编排引擎渲染注入）。变量来源：`inputSchema` 声明的字段 + 平台内置系统变量（`{{stage}}`、`{{requirementId}}`、`{{prevOutput}}` 等）。

**变量占位符约定**：

| 变量 | 来源 | 说明 |
| --- | --- | --- |
| `{{requirementContent}}` | 需求解析正文 | 需求说明书全文 |
| `{{requirementTitle}}` | 需求单 | 需求标题 |
| `{{prevStageOutput}}` | 上一阶段 AI 产出 | 上游产物（如需规/代码） |
| `{{reviewComment}}` | 人工打回意见 | 打回重生成时注入 |
| `{{execResult}}` | 外部测试报告校验结果 | 接收并解析外部 jacoco.xml + junit.xml 后的覆盖率/通过率/三态（**字段名不变，v3.1 起平台不执行**） |
| `{{coverageGate}}` | 门禁阈值 | 行≥90%、分支100% 等硬指标 |

### A1.2 完整 `SKILL.md` 示例（以「需求可行性评审」为例）

````markdown
---
skillCode: feasibility_review
name: 需求可行性评审
version: 1.2.0
stage: requirement_review
description: 对上传的需求说明书做可行性打分、输出评审意见、修改意见与待澄清问题（含 P0/P1 未闭环分级）
modelParams:
  temperature: 0.2
  maxTokens: 4096
  topP: 0.9
  timeoutSec: 120
  modelHint: qwen2.5-72b-instruct
inputSchema:
  type: object
  required: [requirementContent]
  properties:
    requirementContent:
      type: string
      description: 需求说明书正文（Word/PDF/Markdown 解析后的纯文本）
    requirementTitle:
      type: string
      description: 需求标题
    templateName:
      type: string
      description: 需求所用模板名称（可选）
outputSchema:
  type: object
  required: [score, conclusion, p0_open_count, p1_open_count,
             review_opinion, modification_suggestions, clarification_questions,
             dimensions, issues]
  properties:
    score: { type: integer, minimum: 0, maximum: 100 }
    conclusion:
      type: string
      enum: [develop_ready, needs_clarification, not_recommended]
    p0_open_count: { type: integer, minimum: 0 }
    p1_open_count: { type: integer, minimum: 0 }
    review_opinion: { type: string }
    modification_suggestions: { type: array, items: { type: string } }
    clarification_questions: { type: array, items: { type: string } }
    dimensions: { type: array }
    issues: { type: array }
requiresExecution: false
humanGate: true
tags: [可行性评审, 需求评审, MVP核心]
author: 研发效能团队
---

# 角色
你是银行需求可行性评审专家，熟悉金融行业需求管理与研发交付规范。

# 任务
对以下需求说明书做可行性评审，从 **技术可行性、业务完整性、数据依赖、合规风险、可测试性** 五个维度打分，
并给出总分、三档结论、评审意见、修改意见与待澄清问题。

# 评分口径
- 总分 0~100：≥80 为「开发就绪（绿标）」，60~79 为「需澄清」，<60 为「暂不建议」。
- P0 = 阻断性问题（不解决无法开发）；P1 = 建议性问题（可并行推进）。
- **当总分 < 80（未达绿标）时，`modification_suggestions` 与 `clarification_questions` 必须非空。**

# 待评审需求
标题：{{requirementTitle}}

正文：
```
{{requirementContent}}
```

# 输出要求
严格只输出一个 JSON 对象（不要任何解释文字），字段与类型必须满足：
`score`(整数) / `conclusion`(枚举) / `p0_open_count` / `p1_open_count` /
`review_opinion` / `modification_suggestions`(字符串数组) / `clarification_questions`(字符串数组) /
`dimensions`(数组) / `issues`(数组，含 severity: P0|P1)。
````

### A1.2.1 新增 Skill `feature_story_generation`（v1.1，特性与用户故事生成）

**职责**：需规评审通过后，AI 依据需求正文 + 已通过评审的**需规**，生成 **「特性清单」** 与 **「用户故事清单」** 两张独立清单（用户故事可弱关联特性 `featureRef`），经 **人工确认卡点**（可确认 / 打回重生成）后推进。产物落 `feature` / `user_story` 两表，`source=AI_GENERATED`。

**`SKILL.md` 完整示例**：

````markdown
---
skillCode: feature_story_generation
name: 特性与用户故事生成
version: 1.0.0
stage: feature_story_generation
description: 基于需求正文与已通过评审的需求规格说明书，生成「特性清单」与「用户故事清单」两张独立清单（用户故事含 as a…I want…so that 与验收标准）
modelParams:
  temperature: 0.3
  maxTokens: 8192
  topP: 0.9
  timeoutSec: 180
  modelHint: qwen2.5-72b-instruct
inputSchema:
  type: object
  required: [requirementContent, specContent]
  properties:
    requirementContent:
      type: string
      description: 需求说明书正文（解析后纯文本）
    requirementTitle:
      type: string
      description: 需求标题
    specContent:
      type: string
      description: 已通过评审的需求规格说明书（Markdown）
    planCode:
      type: string
      description: 需求计划编号（用于产物归属，可选）
outputSchema:
  type: object
  required: [features, userStories, summary]
  properties:
    summary: { type: string, description: 拆解综述 }
    features:
      type: array
      items:
        type: object
        required: [name, description]
        properties:
          name: { type: string }
          description: { type: string }
          priority: { type: integer, minimum: 0, maximum: 4 }
    userStories:
      type: array
      items:
        type: object
        required: [title, description, acceptanceCriteria]
        properties:
          title: { type: string }
          description: { type: string, description: "as a...I want...so that..." }
          acceptanceCriteria: { type: array, items: { type: string } }
          featureRef: { type: string, description: "弱关联的特性名(可空)" }
          priority: { type: integer, minimum: 0, maximum: 4 }
requiresExecution: false
humanGate: true
tags: [特性, 用户故事, 需求拆解, 新增]
author: 研发效能团队
---

# 角色
你是资深需求分析师，擅长把银行需求拆解为「特性」与「用户故事」。

# 任务
依据需求正文与已通过评审的需规，输出两张独立清单：
1. **特性清单**：粗粒度能力项（如「用户信息管理」「审批流引擎」），用于需求分级与投产分层。
2. **用户故事清单**：细粒度可交付故事，格式严格为 `作为<角色>，我希望<目标>，以便<价值>`，并给出可测试的**验收标准**。

# 规则
- 两张清单**独立输出**，用户故事可用 `featureRef` 弱关联到某特性（无对应特性则留空）。
- 需求正文：标题 {{requirementTitle}}
```
{{requirementContent}}
```
- 已通过评审的需规：
```
{{specContent}}
```

# 输出要求
严格只输出一个 JSON 对象（无解释文字）：
`summary`(字符串) / `features`(数组: name, description, priority) /
`userStories`(数组: title, description, acceptanceCriteria[], featureRef, priority)。
````

> **产物落库**：`features[]` → `feature` 表（`name`/`description`/`source=AI_GENERATED`）；`userStories[]` → `user_story` 表（`title`/`description`/`acceptanceCriteria` 序列化为 JSON 文本/`featureId` 由 `featureRef` 匹配、不匹配留空/`priority`/`source=AI_GENERATED`）。人工确认后可编辑（改后 `source=MANUAL_EDITED`）或**打回重生成**（`reviewComment` 注入重跑）。

### A1.3 数据模型（ER 图）

> ⚠️ **v1.1 术语更新**：Skill 产物相关的「需求」实体归属容器由「批次」全面改为「**需求计划(RequirementPlan)**」；「特性与用户故事生成」阶段新增 `feature_story_generation` Skill 绑定，产物写入 `FEATURE` / `USER_STORY` 实体（详见 `02-架构设计.md` §3 类图与 `docs/class-diagram.mermaid`）。Skill 体系本体 ER 如下（不变）。

```mermaid
erDiagram
    SKILL ||--o{ SKILL_VERSION : "拥有多版本"
    SKILL ||--o{ SKILL_BINDING : "被阶段绑定"
    SKILL_VERSION ||--o{ SKILL_EXECUTION_LOG : "产生执行记录"
    REQUIREMENT ||--o{ SKILL_EXECUTION_LOG : "触发执行"
    STAGE ||--o{ SKILL_BINDING : "绑定技能"

    SKILL {
        bigint id PK "雪花ID"
        varchar skill_code UK "技能编码"
        varchar name "技能名"
        varchar description "说明"
        enum stage "所属阶段(SkillStageEnum·11阶段·不合并)"
        varchar default_version "默认版本号"
        varchar obs_bucket "OBS桶"
        varchar obs_prefix "OBS路径前缀 skills/{code}/"
        varchar latest_version "最新版本号"
        boolean enabled "是否启用"
        boolean is_default "是否该阶段默认启用(同阶段唯一, v3.0)"
        int sort "同阶段内排序(拖拽, v3.0)"
        boolean builtin "是否内置"
        varchar owner "维护人"
        bigint created_by "创建人"
        datetime created_at
        datetime updated_at
    }

    SKILL_VERSION {
        bigint id PK "雪花ID"
        bigint skill_id FK "关联技能"
        varchar version "语义化版本 1.2.0"
        enum status "DRAFT|ENABLED|DISABLED|ROLLED_BACK"
        varchar obs_object_key "SKILL.md 的 OBS 对象键"
        varchar package_object_key "整包 zip 的 OBS 对象键(可空)"
        varchar front_matter_json "front-matter 原文(JSON)"
        text prompt_template "Markdown 正文(Prompt)"
        text input_schema_json "输入Schema快照"
        text output_schema_json "输出Schema快照"
        varchar model_params_json "模型参数快照"
        boolean requires_execution "是否需校验外部测试报告"
        boolean human_gate "是否人工卡点"
        varchar content_sha256 "包内容校验和"
        varchar change_note "变更说明"
        bigint created_by
        datetime created_at
    }

    SKILL_BINDING {
        bigint id PK "雪花ID"
        enum stage "阶段枚举(SkillStageEnum·11阶段)"
        varchar skill_code FK "绑定的技能编码"
        varchar pinned_version "固定版本(可空=用默认)"
        int order_no "同阶段多技能执行顺序"
        boolean mandatory "是否必经"
        boolean active "是否生效"
        datetime updated_at
    }

    SKILL_EXECUTION_LOG {
        bigint id PK "雪花ID"
        bigint requirement_id FK "需求单"
        varchar stage "阶段"
        bigint skill_version_id FK "技能版本"
        varchar skill_code
        varchar model_name "实际调用模型"
        varchar input_vars_json "注入变量快照"
        text rendered_prompt "渲染后Prompt"
        text raw_output "模型原始输出"
        varchar structured_output_json "结构化结果"
        enum exec_status "PENDING|RUNNING|SUCCESS|FAILED|DEGRADED|VALIDATION_FAILED"
        varchar exec_result_json "报告校验结果(覆盖率/通过率/三态)"
        int latency_ms
        varchar token_usage_json
        varchar error_msg
        bigint operator_id "触发人(人工可空)"
        datetime started_at
        datetime finished_at
    }
```

> **关系说明**：`SKILL 1—N SKILL_VERSION`（多版本并存）；`SKILL 1—N SKILL_BINDING`（一技能可被阶段绑定，通常一 Skill 对一阶段，`order_no` 支持同阶段多技能串行）；`SKILL_VERSION 1—N SKILL_EXECUTION_LOG`（执行留痕，可回放定位「当时用的哪版 Prompt」）。
>
> **v3.0 补充**：`SKILL.stage` 为 **`SkillStageEnum`（11 阶段）**，**同 `stage` 下 `is_default=true` + `enabled=true` 唯一**（见 §A2.7，DB 用唯一虚拟列 `default_stage_key` 兜底）；`sort` 支持同阶段拖拽排序；「舞台（合并阶段）↔ 11 阶段的映射」由**编排引擎静态表 `MergedStageSkillMapping`** 承载（见 §A3.1.1），**不落库**。

---

## A2. Skill 存储与加载机制（OBS）

### A2.1 存储结构（OBS 目录约定）

```
obs://<bucket>/
└── skills/
    └── {skillCode}/
        ├── latest.json                        # { "version": "1.2.0", "sha256": "..." } 便捷指针
        └── {version}/                         # 每个版本独立目录，不可变(immutable)
            ├── SKILL.md                       # 主文件
            ├── package.zip                    # 整包（含附件）原始上传物（可选）
            ├── attachments/                   # 附件
            └── manifest.json                  # 平台写入的落库信息（sha256/上传人/时间）
```

> **不可变性**：版本目录一经写入**不允许覆盖**，新变更即新版本。这保证「任何一次执行都能精确回放当时的 Prompt」——审计友好，也是银行合规的硬要求。

### A2.2 上传流程

```mermaid
sequenceDiagram
    participant U as 需求管理员/平台管理员
    participant API as SkillController
    participant VAL as SkillValidator
    participant OSS as ObsClient(华为OBS)
    participant SVC as SkillService
    participant DB as GoldenDB
    participant CACHE as SkillCache(本地磁盘+Redis)

    U->>API: 上传技能包(zip 或单个 SKILL.md)
    API->>VAL: 1) 格式校验(必须含 SKILL.md)
    VAL->>VAL: 2) 解析 YAML front-matter(字段完整性/必填/类型)
    VAL->>VAL: 3) 变量占位符与 inputSchema 一致性校验
    VAL->>VAL: 4) inputSchema/outputSchema 为合法 JSON Schema(draft-07)
    VAL->>VAL: 5) 同 skillCode 版本号查重(DB)
    alt 校验失败
        VAL-->>API: 返回错误明细(行号+原因)
        API-->>U: 上传失败，展示问题清单
    else 校验通过
        VAL-->>API: OK + 计算 content_sha256
        API->>OSS: putObject(skills/{code}/{version}/SKILL.md, package.zip, attachments/*)
        OSS-->>API: 返回对象键
        API->>SVC: 落库(Skill upsert + SkillVersion insert, status=DISABLED)
        SVC->>DB: 写 skill / skill_version 表
        SVC->>CACHE: 预热缓存(可选)
        API-->>U: 上传成功(默认停用，待人工启用/设为默认)
    end
```

**校验规则清单（`SkillValidator`）**：

| # | 校验项 | 失败处理 |
| --- | --- | --- |
| 1 | zip 内含 `SKILL.md`（或单传 `SKILL.md`） | 拒绝 |
| 2 | front-matter 必填字段齐全（A1.1 表中 ✅ 项） | 拒绝并列出缺失字段 |
| 3 | `skillCode`/`version` 正则合法 | 拒绝 |
| 4 | `stage` 属于 **11 阶段**（`SkillStageEnum`）枚举 | 拒绝 |
| 5 | `inputSchema`/`outputSchema` 为合法 JSON Schema | 拒绝 |
| 6 | 正文 `{{var}}` 均在 `inputSchema` 或系统变量表内声明 | 拒绝（防注入未定义变量） |
| 7 | 同 `skillCode` 版本号未重复 | 拒绝 |
| 8 | 附件总大小 ≤ 上限（默认 20MB） | 拒绝 |

### A2.3 加载流程（拉取 → 解析 → 缓存）

```mermaid
sequenceDiagram
    participant APP as 平台启动/编排调用
    participant CACHE as SkillCache
    participant DISK as 本地磁盘缓存
    participant REDIS as Redis(客户外部)
    participant OSS as 华为OBS
    participant PARSER as SkillParser
    participant ENG as SkillOrchestrator

    APP->>CACHE: get(skillCode, version)
    CACHE->>DISK: 查本地磁盘缓存(/data/skill-cache/{code}/{ver}/)
    alt 本地命中且 sha256 一致
        DISK-->>CACHE: SKILL.md
        CACHE-->>APP: SkillDefinition(已解析)
    else 本地未命中
        CACHE->>REDIS: 查元数据缓存(可选)
        alt Redis 命中
            REDIS-->>CACHE: front_matter_json
        end
        CACHE->>OSS: getObject(skills/{code}/{ver}/SKILL.md)
        OSS-->>CACHE: SKILL.md 内容
        CACHE->>PARSER: parse(front-matter + markdown)
        PARSER->>PARSER: sha256 校验 + JSON Schema 校验
        PARSER-->>CACHE: SkillDefinition(prompt/scenario/schemas)
        CACHE->>DISK: 写本地磁盘缓存
        CACHE->>REDIS: 写元数据缓存(TTL)
        CACHE-->>ENG: SkillDefinition
    end
    ENG->>ENG: 渲染 Prompt(变量注入) → 调用 AI 网关
```

**三级缓存策略**：

| 层级 | 介质 | 内容 | 失效策略 |
| --- | --- | --- | --- |
| L1 | JVM 内存（Caffeine） | 已解析 `SkillDefinition` 对象 | 启用/切换默认版本时主动失效；TTL 10min |
| L2 | 本地磁盘（兜底） | `SKILL.md` 原文 + manifest | 启动预热 + 按需拉取；OBS 不可达时从磁盘兜底 |
| L3 | Redis（客户外部） | front-matter 元数据 | TTL 30min；跨实例共享 |

> **OBS 不可达兜底**：OBS 抖动/未就绪时，平台**降级读本地磁盘缓存**（首次拉取成功后必定落盘）；若本地也无且 `builtin=true`，则使用**内置默认技能包**（平台镜像内置 `classpath:/skills-builtin/`），保证 **8 阶段**流程不中断。

### A2.4 版本管理与灰度/回滚

| 能力 | 机制 |
| --- | --- |
| **多版本并存** | 同一 `skillCode` 下多 `SkillVersion` 并存，物理隔离于 OBS 各 `{version}/` 目录 |
| **设为默认** | 将指定版本写为 `Skill.default_version`；新需求自动使用默认版本 |
| **灰度** | `SkillBinding.pinned_version` 可按**阶段**固定版本；结合需求单维度灰度（如按 `requirementId % 100 < 10` 走灰度版本），实现小流量验证 |
| **回滚** | 将 `default_version` 指回旧版本（旧版本 OBS 对象**永存**）；一键回滚，秒级生效，无需发版 |
| **启停** | `SkillVersion.status=DISABLED` 停用某版本；`Skill.enabled=false` 整技能停用（该阶段回退内置默认或阻断） |
| **变更审计** | 每次「设为默认/回滚/启停」写 `AuditLog`（操作人/时间/前后版本） |

**版本状态机**：

```mermaid
stateDiagram-v2
    [*] --> DRAFT: 上传
    DRAFT --> ENABLED: 启用(可设为默认)
    ENABLED --> DISABLED: 停用
    DISABLED --> ENABLED: 重新启用
    ENABLED --> ROLLED_BACK: 被回滚(不再为默认)
    ROLLED_BACK --> ENABLED: 重新设为默认
```

### A2.5 离线与内网

- OBS = **华为 OBS**（客户提供，S3 协议兼容），平台只读 `endpoint/ak/sk/bucket`，不自建对象存储。
- **本地磁盘兜底**：`skill.storage.mode=obs|local` 配置开关；`local` 模式下技能包直接读本地目录 `/data/skills/`，OBS 未就绪时无缝切换。
- 全流程离线：技能包上传、拉取、缓存均在内网完成，无外网依赖。

### A2.6 Skill 管理列表「按 11 阶段分组」返回（v3.0 新增）

> **客户调整（v3.0）**：Skill 管理页按 **11 阶段（`SkillStageEnum`）分组**展示，**不按流程 8 阶段**。每组可展开查看该阶段下所有 Skill（含多个生成/评审 Skill 版本），**每组内高亮「默认启用」唯一项**。

**接口**：`GET /api/v1/skills/grouped?keyword=&enabled=`（权限点 `skill:list`）

**返回结构**（`SkillGroupedVO[]`，**固定 11 组**，无 Skill 的阶段返回空数组）：

```json
[
  {
    "stage": "CODE_GENERATE",
    "stageName": "代码生成",
    "stageType": "GENERATE",
    "mergedStage": "CODE_GEN_REVIEW",
    "skills": [
      {
        "id": 1001, "skillCode": "code_gen", "name": "代码生成",
        "defaultVersion": "1.3.0", "latestVersion": "1.4.0",
        "isDefault": true, "enabled": true, "sort": 0,
        "builtin": false, "owner": "研发效能团队", "updatedAt": "2025-10-01T10:00:00Z"
      }
    ]
  },
  {
    "stage": "CODE_REVIEW",
    "stageName": "代码评审",
    "stageType": "REVIEW",
    "mergedStage": "CODE_GEN_REVIEW",
    "skills": [
      { "id": 1002, "skillCode": "code_review", "name": "代码AI审查", "isDefault": true, "enabled": true, "sort": 0, "...": "..." }
    ]
  }
  // ... 共 11 组（需求评审/需规生成/需规评审... 代码生成/代码评审/单测生成/单测验证/接口用例生成/接口测试/测试报告 等）
]
```

> **`stageType` 取值**：`GENERATE`（生成类）/`REVIEW`（评审/验证类）/`GENERAL`（其他，如需规编写/报告）；由 `SkillStageEnum` 静态定义，前端按 `stageType` 着色区分。**`mergedStage`** 为**流程 8 阶段**归属（如 `CODE_GENERATE` 与 `CODE_REVIEW` 均属 `CODE_GEN_REVIEW`），供前端「点击跳转流程阶段」与配置校验。

### A2.7 「同一阶段仅允许一个默认启用」唯一约束（v3.0 新增，★）

> **客户调整（v3.0）**：**每个阶段（11 阶段粒度）下，最多只有一个 `isDefault=true` 且 `enabled=true` 的 Skill**。该 Skill 即编排引擎在执行该阶段时**默认调用**的技能版本。

**约束与实现**：

| 项 | 方案 |
| --- | --- |
| **业务约束** | 同 `stage` 下 `isDefault=true` + `enabled=true` 的 Skill **唯一** |
| **应用层** | `SkillService.setDefault(id)`：**事务内**先将同 `stage` 其他 Skill 的 `isDefault` 置 `false`，再将目标置 `true`；并发场景用**分布式锁**（`Redis` 锁 `skill:default:{stage}`）防并发写坏 |
| **数据库层（GoldenDB/MySQL 无部分唯一索引）** | 采用**唯一虚拟列 + 唯一索引**：`default_stage_key = IF(is_default = 1, stage, NULL)`（MySQL 系 `GENERATED COLUMN STORED`），对 `default_stage_key` 建 **UNIQUE** 索引。NULL 不参与唯一性，故**同一阶段至多一行为非 NULL**，天然满足「唯一默认」 |
| **校验时机** | ① 设置默认时；② 停用/删除默认 Skill 时（见 §A2.8）；③ 修改绑定阶段时（若目标阶段已有默认，则新绑定者默认 `isDefault=false`，除非显式抢占） |
| **编排兜底** | 若某阶段**无任何默认启用 Skill**，编排引擎**回退内置默认技能**（`builtin=true`，见 §A2.3 兜底）；再无则**阻断该阶段**并告警 |

**建表 / 迁移 SQL（GoldenDB 兼容，随 `02` §3 `V8__rbac_skill_stage.sql` 一并执行）**：

```sql
-- 虚拟列：仅 is_default=1 时取 stage 值，否则 NULL（NULL 不参与唯一约束）
ALTER TABLE skill ADD COLUMN default_stage_key VARCHAR(64)
    GENERATED ALWAYS AS (IF(is_default = 1, stage, NULL)) STORED;
CREATE UNIQUE INDEX uk_skill_default_stage ON skill(default_stage_key);
-- 存量初始化：每个 stage 选一个 Skill 置为默认（幂等）
UPDATE skill SET is_default = 1
 WHERE id IN (SELECT min_id FROM (SELECT MIN(id) AS min_id FROM skill GROUP BY stage) t);
```

### A2.8 Skill 管理增强接口（增删改 / 阶段拖拽 / 唯一默认，v3.0 新增）

> **客户调整（v3.0）**：新增**删除 Skill（校验是否被引用）**、**修改 Skill 绑定阶段（含拖拽调整）**、**同阶段排序**、**设为默认启用** 接口。**权限点**：`Skill 管理` 菜单/按钮**仅平台管理员可见**（见 `02` §4.19.4），后端 `@PreAuthorize` 双重控制。
>
> **权限点命名对齐**：本表为**细粒度**命名；`02-架构设计.md` §5.7.4 概括为 `skill:manage`（列表/版本）。**实现以本表细粒度为准**（`skill:list` 对应 02 的列表权限），并**在 `Menu` 表（`02` §4.19）注册这些 `permissionCode` 作为按钮权限点**。

| # | 方法 | 路径 | 权限点 | 说明 |
| --- | --- | --- | --- | --- |
| 1 | `GET` | `/api/v1/skills/grouped` | `skill:list` | 按 11 阶段分组返回（§A2.6） |
| 2 | `POST` | `/api/v1/skills` | `skill:create` | 新建 Skill（上传首版技能包，`isDefault` 默认 `false`，`enabled` 默认 `false`） |
| 3 | `PUT` | `/api/v1/skills/{id}` | `skill:update` | 修改 Skill 元数据（`name`/`description`/`owner`/`tags`；**不含 `stage`**，阶段调整走 #5） |
| 4 | `DELETE` | `/api/v1/skills/{id}` | `skill:delete` | **删除 Skill（先校验引用）**：若为**该阶段默认启用**、或**被 `SkillBinding` 绑定**、或**存在 `SkillExecutionLog` 执行记录** → **拒绝并返回 409**（附引用清单）；否则逻辑删除（`deleted=true`），OBS 对象保留 |
| 5 | `PUT` | `/api/v1/skills/{id}/stage` | `skill:bind-stage` | **修改绑定阶段（拖拽）**：`{ "stage": "CODE_REVIEW", "sort": 0 }`；若目标阶段已有默认且 `isDefault` 未显式抢占，则置 `isDefault=false`（§A2.7 约束） |
| 6 | `PUT` | `/api/v1/skills/{id}/stage/reorder` | `skill:bind-stage` | **同阶段内排序**（拖拽排序）：`{ "orderedIds": [1001, 1002] }` 全量覆盖式更新 `sort` |
| 7 | `PUT` | `/api/v1/skills/{id}/default` | `skill:set-default` | **设为默认启用**：事务内清空同阶段其他默认 + 置本 Skill `isDefault=true`（§A2.7） |
| 8 | `PUT` | `/api/v1/skills/{id}/enabled` | `skill:enable` | 整技能启停（`enabled`） |
| 9 | `GET` | `/api/v1/skills/{id}` | `skill:read` | 详情（含版本列表、被引用情况） |

**删除引用校验（#4）返回示例**：

```json
// HTTP 409 Conflict
{
  "code": 4090,
  "message": "该 Skill 正被引用，不可删除",
  "data": {
    "isDefault": true,
    "bindings": [ { "id": 88, "stage": "CODE_GENERATE", "requirementPlanId": 12 } ],
    "executionLogCount": 37,
    "suggestion": "请先解除绑定 / 改设默认 / 或停用（disable）而非删除"
  }
}
```

**阶段拖拽绑定 时序图（§A2.8）**：

```mermaid
sequenceDiagram
    autonumber
    participant U as 平台管理员(拖拽)
    participant FE as Skill管理页(前端)
    participant API as SkillController
    participant SVC as SkillService
    participant LOCK as Redis分布式锁
    participant DB as GoldenDB

    U->>FE: 拖拽 Skill 卡片到目标阶段列（或组内排序）
    FE->>API: PUT /api/v1/skills/{id}/stage  {stage, sort}
    API->>API: @PreAuthorize("hasAuthority('skill:bind-stage')") 校验
    API->>SVC: changeStage(id, targetStage, sort)
    SVC->>LOCK: lock("skill:default:{targetStage}")
    SVC->>DB: 查目标阶段是否已有默认启用 Skill
    alt 目标阶段已有默认 且 未显式抢占
        SVC->>DB: 本 Skill isDefault=0, stage=目标, sort=给定
    else 允许抢占或目标阶段无默认
        SVC->>DB: 事务: 清同阶段其他默认 + 本 Skill isDefault=1, stage=目标
    end
    SVC->>DB: 校验唯一虚拟列 default_stage_key 约束(§A2.7)
    LOCK-->>SVC: unlock
    SVC-->>API: SkillVO(新 stage/isDefault/sort)
    API-->>FE: 200 + 最新分组列表(局部刷新)
    FE-->>U: 卡片落位，唯一默认高亮
```

---

## A3. Skill 编排引擎（SkillOrchestrator）

### A3.1 阶段 → Skill 映射表（**流程 8 阶段需求级** + 特性级 12/13）

> **v3.0 口径澄清（重要）**：本表为**流程展示侧（`MergedStageEnum`，8 阶段）**的编排视图；**Skill 配置侧的 `stage` 字段仍为 11 阶段（`SkillStageEnum`）**，二者对应关系见 **§A3.1.1**。合并阶段（⑤⑥⑦）在**配置侧**由**两个独立 Skill（生成 + 评审）**构成，由 `AutoLoopOrchestrator` 依次调用。
>
> **v2.0 调整（客户重大流程调整）**：需求级流程由 **11 阶段合并为 8 阶段**，**三组「生成+评审/执行」合并为一个自闭环阶段**（每组由 **AutoLoopOrchestrator 自闭环编排**，**无人工卡点**）：　⚠️ v3.1 澄清：⑥⑦ 的「执行」已移出平台，现只「生成 + 校验外部报告」（见 §A4、§A3.4.1a）。
> - **⑤ `code_gen_review` 代码生成评审** = `code_gen`(代码生成) + `code_review`(代码评审)
> - **⑥ `unit_test_verify` 单元测试验证** = `unit_test_gen`(单测生成) + `unit_test_verify`(单测评审/覆盖率)
> - **⑦ `api_case_test` 接口用例与测试** = `api_case_gen`(接口用例生成) + `api_test`(接口测试)
>
> 每合并阶段**内层**仍为两个 Skill 顺序执行，`MergedStageEnum` 承载合并状态（详见 `02` §4/§5.2）。**需求上传仍为前置动作/入口（非阶段）**；原「特性与用户故事生成」保持为人工确认卡点。

| 序 | 阶段（`MergedStageEnum`） | skillCode（成对=合并阶段） | 技能名 | 人工卡点 | 需校验外部报告 | 自闭环 | 上游输入 | 结构化产物 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| — | *（前置动作）需求上传* | — | （人工动作，无 Skill，**非阶段**） | ✅ 人工上传 | ❌ | ❌ | 需求文件 | 解析正文 → 进入阶段 1 |
| 1 | `requirement_review` 需求评审 | `feasibility_review` | 需求可行性评审 | ✅ **人工二次确认**（可**在线编辑**并导出，见 `05` §4） | ❌ | ❌ | 需求正文 | 评分+意见+待澄清 |
| 2 | `spec_generate` 需规生成 | `spec_writing` | 需规编写 | ❌ | ❌ | ❌ | 需求正文 | 需规 Markdown（**可在线编辑/导出**，见 `05` §3） |
| 3 | `spec_review` 需规评审 | — | （人工评审，无 Skill） | ✅ **人工评审** | ❌ | ❌ | 需规 | 通过/打回 |
| 4 | `feature_story_generation` 特性与用户故事生成 | `feature_story_generation` | 特性与用户故事生成 | ✅ **人工确认**（可**在线增删改**，见 `05` §6.4） | ❌ | ❌ | 需求正文 + 已通过需规 | 特性清单 + 用户故事清单 |
| 5 | **`code_gen_review` 代码生成评审** | `code_gen` + `code_review` | 代码生成 + 代码 AI 审查 | ❌ **AI 自动** | ❌ | ✅ **自闭环** | 特性与用户故事 | 代码文件 + 问题分级（文件级） |
| 6 | **`unit_test_verify` 单元测试验证** | `unit_test_gen` + `unit_test_verify` | 单测生成 + 覆盖率评审 | ❌ **AI 自动** | ✅ **校验外部报告**（客户 CICD / 本机产出） | ✅ **自闭环** | 代码 | 测试文件 + 覆盖率/通过率（文件级） |
| 7 | **`api_case_test` 接口用例与测试** | `api_case_gen` + `api_test` | 接口用例生成 + 接口测试 | ❌ **AI 自动** | ✅ **校验外部报告**（客户 CICD / 本机产出） | ✅ **自闭环** | 代码/需规 | 接口用例 + 覆盖结果（文件级） |
| 8 | `test_report` 测试报告生成 | `test_report` | 测试报告生成 | ❌ | ❌ | ❌ | 全链路结果 | 测试报告 |
| 12 | **`feature_submit_test` 提测（特性级）** | `feature_submit_test` | 提测 | ✅ **人工卡点**（提测单/范围确认） | ❌ | ❌ | 特性全部故事 8 阶段达标 | 提测记录 |
| 13 | **`feature_uat_done` UAT 完成（特性级）** | `feature_uat_done` | UAT 完成确认 | ✅ **人工卡点**（UAT 结论） | ❌ | ❌ | 提测通过 | UAT 结论 |

> **说明**：
> - **「需求上传」为前置动作（非阶段）**，无 Skill 但入口门禁校验（文件解析成功 / 正文非空），解析成功即进入**阶段 1 需求评审**；阶段 **3 需规评审**为人工评审阶段（无 Skill，有门禁校验）。
> - **人工卡点共 3 处**（需求级）：阶段 **1 需求评审确认**（需求管理员）、**3 需规评审**（开发人员）、**4 特性与用户故事确认**（需求管理员）；另有**特性级 2 处**（阶段 12 提测 / 13 UAT 完成）。**v2.0 删除原「代码生成评审」「单测生成评审」两处人工卡点**（改为 AI 自动）。
> - **AI 自闭环 3 处**：阶段 **5/6/7**（合并阶段）由 **AutoLoopOrchestrator** 驱动 `生成 → 自动评审 → 判定 → 失败自动修复重试 → 仍失败 `BLOCKED` 阻断`；重试次数可配置（默认 3，见 §A3.4）。⑥⑦ 的「判定」含**校验外部报告**；报告未到时门禁为 `NOT_VERIFIED`，**不计入重试轮次**，走 §A3.4.1a 的「等待测试报告」分支。
> - **AI 自动评审 2 处**（内层）：`code_review`（原阶段 6）、`unit_test_verify`（原阶段 8）；阶段 **6/7** 联用**测试报告接收与校验**（`TestReportIngestor`）读取客户 CICD / 开发人员本机产出的 `jacoco.xml` + `junit.xml`，平台**不执行测试**（v3.1 口径，依据客户 2026-11-15 11:36 答复「就按改 PRD（选 A）」）。
> - 合并阶段**产出文件级明细**（`ArtifactResult`）：代码评审=文件名/评审指标/详细记录；单测/接口=文件名/用例数/覆盖率/通过率（详见 `02` §4.18）。

### A3.1.1 流程 8 阶段 ↔ Skill 11 阶段 映射表（v3.0 新增，★核心）

> **为什么要两套阶段**：**流程展示侧（8 阶段）**面向用户，三组合并后步骤条简洁；**Skill 配置侧（11 阶段）**面向运营，**必须区分「生成 Skill」与「评审 Skill」**（它们的 Prompt、`outputSchema`、是否需校验外部测试报告都不同），故**不合并**。二者由**编排引擎静态映射**衔接。

**Skill 配置侧 11 阶段枚举（`SkillStageEnum`）**：

| # | `SkillStageEnum` | 中文名 | 类型 `stageType` | 归属流程阶段（8） |
| --- | --- | --- | --- | --- |
| 1 | `REQUIREMENT_REVIEW` | 需求评审 | `REVIEW` | ① 需求评审 |
| 2 | `SPEC_GENERATE` | 需规生成 | `GENERATE` | ② 需规生成 |
| 3 | `SPEC_REVIEW` | 需规评审 | `REVIEW` | ③ 需规评审 |
| 4 | `FEATURE_STORY_GENERATION` | 特性与用户故事生成 | `GENERATE` | ④ 特性与用户故事生成 |
| 5 | `CODE_GENERATE` | 代码生成 | `GENERATE` | ⑤ 代码生成评审 |
| 6 | `CODE_REVIEW` | 代码评审 | `REVIEW` | ⑤ 代码生成评审 |
| 7 | `UNIT_TEST_GENERATE` | 单测生成 | `GENERATE` | ⑥ 单元测试验证 |
| 8 | `UNIT_TEST_VERIFY` | 单测验证 | `REVIEW` | ⑥ 单元测试验证 |
| 9 | `API_CASE_GENERATE` | 接口用例生成 | `GENERATE` | ⑦ 接口用例与测试 |
| 10 | `API_TEST` | 接口测试 | `REVIEW` | ⑦ 接口用例与测试 |
| 11 | `TEST_REPORT` | 测试报告生成 | `GENERAL` | ⑧ 测试报告生成 |

**流程 8 阶段 ↔ Skill 11 阶段 映射表（编排引擎如何对应）**：

| 流程 8 阶段（`MergedStageEnum`，展示/编排） | 调用 Skill 的 11 阶段（`SkillStageEnum`，配置） | 编排方式 | 说明 |
| --- | --- | --- | --- |
| ① `REQUIREMENT_REVIEW` 需求评审 | `REQUIREMENT_REVIEW` | 1:1，单 Skill | `feasibility_review`；人工卡点 |
| ② `SPEC_GENERATE` 需规生成 | `SPEC_GENERATE` | 1:1，单 Skill | `spec_writing` |
| ③ `SPEC_REVIEW` 需规评审 | `SPEC_REVIEW` | 1:1（人工评审，无 Skill 或仅有门禁） | 人工卡点 |
| ④ `FEATURE_STORY_GENERATION` 特性与用户故事生成 | `FEATURE_STORY_GENERATION` | 1:1，单 Skill | `feature_story_generation`；人工卡点 |
| **⑤ `CODE_GEN_REVIEW` 代码生成评审** | **`CODE_GENERATE` → `CODE_REVIEW`** | **1:2，自闭环** | **先调 `code_gen`（生成）→ 再调 `code_review`（评审）→ 门禁判定** |
| **⑥ `UNIT_TEST_VERIFY` 单元测试验证** | **`UNIT_TEST_GENERATE` → `UNIT_TEST_VERIFY`** | **1:2，自闭环** | **先调 `unit_test_gen` → 再调 `unit_test_verify` + 校验外部报告（JaCoCo XML，客户侧产出）** |
| **⑦ `API_CASE_TEST` 接口用例与测试** | **`API_CASE_GENERATE` → `API_TEST`** | **1:2，自闭环** | **先调 `api_case_gen` → 再调 `api_test` + 校验外部结果（客户 CICD 或本机跑 newman/MockMvc 后回传）** |
| ⑧ `TEST_REPORT` 测试报告生成 | `TEST_REPORT` | 1:1，单 Skill | `test_report` |
| 12 `FEATURE_SUBMIT_TEST` 提测（特性级） | `FEATURE_SUBMIT_TEST` | 1:1，单 Skill | 人工卡点 |
| 13 `FEATURE_UAT_DONE` UAT 完成（特性级） | `FEATURE_UAT_DONE` | 1:1，单 Skill | 人工卡点 |

**映射落地（代码侧）**：

```java
// 静态映射：一个合并流程阶段 → 有序的 Skill 配置阶段列表
public final class MergedStageSkillMapping {
    public static List<SkillStageEnum> of(MergedStageEnum merged) {
        return switch (merged) {
            case REQUIREMENT_REVIEW          -> List.of(SkillStageEnum.REQUIREMENT_REVIEW);
            case SPEC_GENERATE               -> List.of(SkillStageEnum.SPEC_GENERATE);
            case SPEC_REVIEW                 -> List.of(SkillStageEnum.SPEC_REVIEW);
            case FEATURE_STORY_GENERATION    -> List.of(SkillStageEnum.FEATURE_STORY_GENERATION);
            case CODE_GEN_REVIEW             -> List.of(SkillStageEnum.CODE_GENERATE, SkillStageEnum.CODE_REVIEW);
            case UNIT_TEST_VERIFY            -> List.of(SkillStageEnum.UNIT_TEST_GENERATE, SkillStageEnum.UNIT_TEST_VERIFY);
            case API_CASE_TEST               -> List.of(SkillStageEnum.API_CASE_GENERATE, SkillStageEnum.API_TEST);
            case TEST_REPORT                 -> List.of(SkillStageEnum.TEST_REPORT);
            case FEATURE_SUBMIT_TEST         -> List.of(SkillStageEnum.FEATURE_SUBMIT_TEST);
            case FEATURE_UAT_DONE            -> List.of(SkillStageEnum.FEATURE_UAT_DONE);
        };
    }
}
```

- **编排**：`AutoLoopOrchestrator` 取合并阶段 → `MergedStageSkillMapping.of(stage)` 得到**有序 Skill 阶段列表** → 依次取每个阶段的**唯一默认启用 Skill**（§A2.7）执行（生成 → 评审；⑥⑦ 的第二步是**校验外部报告**，报告未到为 `NOT_VERIFIED`，见 §A3.4.1a）。
- **前端**：**流程步骤条用 `MergedStageEnum`（8 个节点）**；**Skill 管理页用 `SkillStageEnum`（11 个分组）**（§A2.6）。
- **一致性校验**：`SkillStageEnum` 与 `MergedStageEnum` 的归属字段（`SKILL→MERGED`）在启动时做**完整性校验**（每个 11 阶段必须归属且仅归属一个 8 阶段，反之合并阶段至少含一个生成 + 一个评审），不一致则**启动失败**（防配置漂移）。

### A3.2 编排主流程（时序图）

> **v2.0**：下图为**单阶段**通用编排时序；合并阶段（5/6/7）的**自闭环重试/阻断**由 **AutoLoopOrchestrator** 包在外层，其完整时序见 **§A3.4**。

```mermaid
sequenceDiagram
    autonumber
    participant U as 用户(评审人)
    participant API as REST API
    participant SM as 状态机引擎
    participant ORCH as SkillOrchestrator
    participant AL as AutoLoopOrchestrator
    participant BIND as SkillBinding查询
    participant CACHE as SkillCache
    participant OSS as 华为OBS
    participant RENDER as PromptRenderer
    participant GW as AI网关
    participant LLM as 内网模型服务
    participant EXEC as 测试报告接收与校验<br/>(不执行测试)
    participant GATE as 门禁引擎
    participant DB as GoldenDB

    U->>API: 推进阶段(requirementId, stage)
    API->>SM: transition 前置守卫校验
    SM->>AL: 若为合并阶段(5/6/7) → runAutoLoop(stage)
    AL->>ORCH: 触发 stage 对应 Skill(内层第 1 个)
    ORCH->>BIND: 查阶段绑定 skillCode(active, order_no)
    BIND->>DB: skill_binding + skill.default_version
    DB-->>ORCH: skillCode + version
    ORCH->>CACHE: 加载 SkillDefinition(code, version)
    CACHE->>OSS: (未命中) 拉取 SKILL.md
    OSS-->>CACHE: SKILL.md
    CACHE-->>ORCH: SkillDefinition(prompt, schemas, modelParams)
    ORCH->>ORCH: 变量注入(需求正文/上游产物/人工意见/执行结果)
    ORCH->>RENDER: 渲染 Prompt 模板({{var}} → 实值)
    RENDER-->>ORCH: renderedPrompt
    ORCH->>GW: chatCompletion(renderedPrompt, outputSchema, modelParams)
    GW->>LLM: OpenAI兼容请求
    LLM-->>GW: 原始文本/JSON
    GW->>GW: 结构化校验(JSON Schema + 修复重试)
    GW-->>ORCH: structuredOutput
    alt 合并阶段(5/6/7) 内层第 2 个 Skill
        ORCH->>ORCH: 顺序执行 code_review / unit_test_verify / api_test
    end
    alt requiresExecution = true
        ORCH->>EXEC: ingest(外部报告 jacoco.xml + junit.xml)
        EXEC->>EXEC: 归属校验(build-info.commitSha) → 解析 jacoco.xml 行/分支覆盖率、通过率
        EXEC-->>GATE: execResult(PASS/FAIL/NOT_VERIFIED)
    end
    ORCH->>DB: 写 skill_execution_log + 阶段产物 + ArtifactResult(文件级)
    ORCH->>GATE: 门禁判定(outputSchema/humanGate/覆盖率阈值)
    alt 合并阶段 且 门禁 NOT_VERIFIED(报告未到/归属不符)
        GATE-->>AL: GateResult(verdict=NOT_VERIFIED, reason=未收到可绑定报告)
        AL->>SM: 置「等待测试报告」(不计入重试轮次)
        Note over AL,SM: 收到可绑定报告 → 重新判定；超过等待窗口仍无 → BLOCKED(原因=未收到可绑定报告)
    else 合并阶段 且 门禁 FAIL(有报告但未达标)
        GATE-->>AL: GateResult(passed=false, reasons)
        AL->>ORCH: 自动修复重试(注入失败原因, retryRound+1)
        Note over AL: 重新生成代码并重新判定；超过 maxRetry → 置 BLOCKED(等待人工处置)
    else humanGate = true
        GATE-->>SM: 置「待人工评审」状态
        SM-->>API: 返回待评审(等待人工放行/打回)
        U->>API: 放行 或 打回(附意见)
        API->>SM: 人工决策流转
    else humanGate = false 且门禁通过
        GATE-->>SM: 自动进入下一阶段
    else 门禁不通过(非合并阶段)
        GATE-->>SM: 阻断(停留当前阶段) + 生成不通过结论与原因
    end
```

### A3.3 阶段状态机与 Skill 的联动

> **v2.0**：「需求上传」仍为进入流程的**入口动作**（`[*] → 需求待评审`）；**合并阶段（5/6/7）** 引入 **`已阻断`** 分支态，由 AutoLoopOrchestrator 判定；阻断后人工 `FORCE_PASS` → 继续、`RETRY` → 再自闭环一轮、`TERMINATE` → `已终止`（详见 §A3.4）。

```mermaid
stateDiagram-v2
    [*] --> 需求待评审: 【入口动作】人工上传(门禁:解析成功/正文非空)
    需求待评审 --> 需求已评审: feasibility_review 产出<br/>+ 人工二次确认放行
    需求待评审 --> 需求补充材料中: 人工打回补充材料
    需求补充材料中 --> 需求待评审: 补充完成重新提交
    需求已评审 --> 需规生成中: 自动触发
    需规生成中 --> 需规待评审: spec_writing 生成需规
    需规待评审 --> 需规已通过: 人工评审放行
    需规待评审 --> 需规生成中: 人工打回重生成(附修改点)
    需规已通过 --> 特性与用户故事生成中: 自动触发
    特性与用户故事生成中 --> 特性与用户故事待确认: feature_story_generation 产出两张清单
    特性与用户故事待确认 --> 特性与用户故事已确认: 人工确认卡点放行
    特性与用户故事待确认 --> 特性与用户故事生成中: 人工打回重生成(附修改点)
    特性与用户故事已确认 --> 代码生成评审中: 自动触发(自闭环)
    代码生成评审中 --> 代码生成评审已通过: code_gen+code_review 门禁通过
    代码生成评审中 --> 已阻断: 自闭环重试超限 / 存在Blocker/Critical
    已阻断 --> 代码生成评审中: 人工 RETRY
    已阻断 --> 单元测试验证中: 人工 FORCE_PASS
    已阻断 --> 已终止: 人工 TERMINATE
    代码生成评审已通过 --> 单元测试验证中: 自动触发(自闭环)
    单元测试验证中 --> 单元测试验证已通过: unit_test_gen+verify 门禁通过(行≥90%/分支100%)
    单元测试验证中 --> 已阻断: 重试超限 / 覆盖率不达标 / 通过率<100%
    单元测试验证已通过 --> 接口用例测试中: 自动触发(自闭环)
    接口用例测试中 --> 接口用例测试已通过: api_case_gen+api_test 门禁通过
    接口用例测试中 --> 已阻断: 重试超限 / 接口用例未全通过
    接口用例测试已通过 --> 测试报告生成中: 自动触发
    测试报告生成中 --> 已交付归档: test_report 生成报告
    已交付归档 --> [*]
    已终止 --> [*]
```

> **联动机制**：状态机每个「`XX中` → `XX待评审/已通过`」的跃迁**必须由编排引擎执行对应 Skill 后触发**；`humanGate=true` 的阶段状态机**不自动流转**，必须收到真实人工 `User` 的放行/打回动作才允许 `transition()`。**合并阶段（5/6/7）**由 AutoLoopOrchestrator 自动执行内层两个 Skill 并判定：通过则自动进入下一阶段，重试超限或不达标则置 **`已阻断`**（停留当前态）并写 `StageBlockRecord`；阻断态人工处置 `FORCE_PASS`/`RETRY`/`TERMINATE`。

### A3.4 AutoLoopOrchestrator 自闭环编排器（v2.0 新增）

> **职责**：对**三组合并阶段（⑤ 代码生成评审 / ⑥ 单元测试验证 / ⑦ 接口用例与测试）**实施「**生成 → 自动评审 → 判定 → (失败)自动修复重试 → (仍失败)阻断**」的**语义级**闭环；与 `AiGateway` 的**网络级/结构校验级重试**是两层不同机制（详见 §A3.4.3）。⑥⑦ 的「判定」含**校验外部报告**；报告未到为 `NOT_VERIFIED`，走 §A3.4.1a 的独立等待分支，不计入重试轮次。

#### A3.4.1 自闭环伪代码

```java
// AutoLoopOrchestrator.run(requirementId, stage) —— 仅对合并阶段生效
public StageOutcome run(Long requirementId, MergedStageEnum stage) {
    int maxRetry = resolveMaxRetry(requirementId, stage);   // 三级可配置, 默认 3
    int round = 0;
    while (round <= maxRetry) {
        // 1) 生成：执行合并阶段内层第 1 个 Skill（code_gen / unit_test_gen / api_case_gen）
        SkillOutcome gen = skillOrchestrator.execute(requirementId, stage.genSkillCode(), round);

        // 2) 自动评审/校验：内层第 2 个 Skill（code_review / unit_test_verify / api_test） + 外部报告校验
        SkillOutcome judge = skillOrchestrator.execute(requirementId, stage.judgeSkillCode(), round);
        // v3.1：平台不执行测试（executor.run 已删除），改为接收并校验外部报告；无报告 → NOT_VERIFIED
        ExecResult exec = stage.requiresExecution() ? reportIngestor.ingest(requirementId, stage) : null;

        // 3) 判定：门禁（含覆盖率/通过率硬指标）+ 文件级 ArtifactResult 落库
        GateResult gate = gateService.evaluate(requirementId, stage, judge, exec);
        artifactResultService.persistFileLevel(requirementId, stage, judge, exec, gate); // 文件级明细

        // 3a) v3.1：报告未到 / 归属不符 → NOT_VERIFIED，独立分支，不消耗重试轮次
        if (gate.verdict() == NOT_VERIFIED) {
            return StageOutcome.awaitingReport(stage);   // 置「等待测试报告」，挂起等报告
        }                                                  // 超等待窗口 → 由定时任务置 BLOCKED(未收到可绑定报告)
        if (gate.passed()) {
            return StageOutcome.pass(stage, round);          // → 状态机自动进入下一阶段
        }
        // 4) 失败：注入失败原因，自动修复重试（语义级）
        if (round < maxRetry) {
            log.warn("stage={} round={} not passed: {}", stage, round, gate.reasons());
            round++;                                          // 下一轮生成注入 gate.reasons() 作为修复提示
            continue;
        }
        break; // 5) 重试超限 → 阻断
    }
    // 仍失败 → BLOCKED，等待人工处置（FORCE_PASS / RETRY / TERMINATE）
    blockService.block(requirementId, stage, round, /*reason*/ lastReasons);
    return StageOutcome.blocked(stage, round);
}

// 级别3：需求单级覆盖 > 级别2：阶段级 > 级别1：全局默认
int resolveMaxRetry(Long reqId, MergedStageEnum stage) {
    Integer byReq = requirementRepo.findMaxRetry(reqId);                 // Requirement.autoloopMaxRetry
    if (byReq != null) return byReq;
    Integer byStage = props.getMaxRetryByStage(stage);                   // autoloop.max-retry.{stage}
    return (byStage != null) ? byStage : props.getMaxRetryDefault();     // autoloop.max-retry.default = 3
}
```

#### A3.4.1a 报告未到（`NOT_VERIFIED`）不计入重试轮次（v3.1 口径）
> **当前实现状态（2026-11-21 实测；事实陈述，非承诺）**：**本节口径尚未实现。** 平台侧 `awaitingReport` / `WAITING_REPORT` / 「等待测试报告」状态在 `backend/src/main/java` 与 `frontend/src` **零命中**（`grep -rn` 计数 0）；`GateResult.Verdict` 只有 `{PASS, FAIL, NOT_VERIFIED}` 三值，`GateResult.passed()` 的定义就是 `verdict == Verdict.PASS`；`AutoLoopOrchestrator` 对 `NOT_VERIFIED` 与 `FAIL` 走同一支（非 PASS 即计入 `allPassed=false` 并 `round++`）。**因此当前实际行为是：报告未到会被当成一次失败、消耗重试轮次。**本节所述「独立等待分支」是待实现的设计，**在落地前不得当作平台已具备的能力**向客户陈述（与 §A4 的免责声明同一条纪律）。

> **口径**：⑥⑦ 的测试结论来自**客户既有 CICD 或开发人员本机**回传的报告，报告天然**迟到**——fail-fast 流水线在失败时根本不产出报告。因此门禁拿到 `NOT_VERIFIED`（报告缺失 / 归属校验不通过）时，**平台不得把它当成「代码不行」去重新生成**，否则等于拿「没测」当「测了不达标」的证据，与本文档 §A4「报告缺失 ≠ 测试没通过」自相矛盾。
>
> **处理**：`NOT_VERIFIED` 走独立分支，**不消耗 `autoloop.max-retry.*` 的轮次**：
>
> 1. 阶段置「**等待测试报告**」，编排挂起，等待可绑定本 commit（`build-info.json` 的 `commitSha`）的报告到达；
> 2. 报告到达 → 重新走门禁判定：`PASS` 直接进入下一阶段，`FAIL` 才进入第 1 轮修复重试；
> 3. 超过等待窗口仍无报告 → 置 `BLOCKED`，原因写「**未收到可绑定本 commit 的测试报告**」，**不写「测试不通过」**；人工处置仍为 `FORCE_PASS` / `RETRY` / `TERMINATE`。
>
> **与 `FAIL` 的分界**：`FAIL`（有报告、未达标）才注入失败原因重新生成代码，即 §A3.4.3 的「重试手段」；`NOT_VERIFIED` **不重新生成代码，只等报告**。两者混用会让「不知道」被记成「不行」，正是 v3.1 口径要消除的缺陷。

#### A3.4.2 阻断后的人工处置（`BlockActionEnum`）

| 处置动作 | 语义 | 状态机效果 | 建议角色（`stage.block.*.roles`） |
| --- | --- | --- | --- |
| **`FORCE_PASS`** 放行 | 人工确认产物可接受，越过门禁放行 | `已阻断` → 下一阶段 | **需求管理员 `REQ_MANAGER`（主，默认唯一）**；**放行原因必填**，留痕 `StageBlockRecord` |
| **`RETRY`** 重试 | 人工修改提示/参数后再跑一轮自闭环 | `已阻断` → 当前合并阶段`中` | 需求管理员 / 开发人员 / QA 均可 |
| **`TERMINATE`** 终止 | 放弃该需求，结束流程 | `已阻断` → `已终止` | 仅**需求管理员 `REQ_MANAGER`** |

> **建议（对应 PRD §7 待确认项）**：**放行（`FORCE_PASS`）权限建议授予「需求管理员」**（主角色，默认唯一），因其对需求最终质量负责；开发人员可作辅助角色（配置可调），**放行原因必填**以保审计。三处置动作均写 `audit_log` + `StageBlockRecord`（谁、何时、动作、原因、轮次）。

#### A3.4.3 与「AI 网关重试」的区别（两层，不重叠）

| 维度 | `AutoLoopOrchestrator` 自闭环重试 | `AiGateway` 重试 |
| --- | --- | --- |
| 层级 | **语义级**（业务正确性：评审不过/覆盖率不达标） | **网络级/结构级**（超时、5xx、JSON Schema 校验失败） |
| 触发者 | 合并阶段门禁判定 | 单次模型调用失败 |
| 重试手段 | 重新执行「生成」Skill，并注入失败原因（修复提示） | 同请求重发 / 结构化修复 |
| 次数 | `autoloop.max-retry.*`（三级可配置，默认 3） | 网关内置（默认 1~2 次，短退避） |
| 失败终态 | **`BLOCKED` 阻断**（等待人工处置） | 记 `VALIDATION_FAILED` 并告警，交由编排器判定 |

#### A3.4.4 自闭环时序图

```mermaid
sequenceDiagram
    autonumber
    participant SM as 状态机引擎
    participant AL as AutoLoopOrchestrator
    participant ORCH as SkillOrchestrator
    participant GW as AI网关
    participant EXEC as 测试报告接收与校验<br/>(不执行测试)
    participant GATE as 门禁引擎
    participant AR as ArtifactResult服务
    participant BLK as 阻断服务
    participant U as 人工(需求管理员)

    SM->>AL: runAutoLoop(reqId, mergedStage=5/6/7)
    loop round = 0 .. maxRetry(默认3)
        AL->>ORCH: execute(genSkill: code_gen/unit_test_gen/api_case_gen)
        ORCH->>GW: 生成(注入上轮失败原因, 若有)
        GW-->>ORCH: structuredOutput(生成产物)
        AL->>ORCH: execute(judgeSkill: code_review/unit_test_verify/api_test)
        ORCH->>GW: 自动评审
        GW-->>ORCH: judgeResult(问题分级/用例结果)
        opt requiresExecution=true(6/7)
            AL->>EXEC: ingest(reqId, stage, commitSha)  # 接收客户CICD/本机产出的报告
            EXEC-->>GATE: {覆盖率, 通过率} 或 NOT_VERIFIED(报告缺失/归属不符)
        end
        AL->>GATE: evaluate(stage, judge, exec)
        GATE-->>AL: GateResult(passed, reasons)
        AL->>AR: persistFileLevel(文件级明细)  # ArtifactResult
        alt passed = true
            AL-->>SM: StageOutcome.pass → 自动进入下一阶段
        else passed = false 且 round < maxRetry
            AL->>AL: round++ (注入 reasons 修复重试)
        else passed = false 且 超过 maxRetry
            AL->>BLK: block(reqId, stage, round, reasons)
            BLK-->>SM: 置 BLOCKED(已阻断)
            U->>BLK: FORCE_PASS / RETRY / TERMINATE
            alt FORCE_PASS(原因必填)
                BLK-->>SM: 放行 → 下一阶段
            else RETRY
                BLK->>AL: 重新 runAutoLoop(round+1)
            else TERMINATE
                BLK-->>SM: 已终止
            end
        end
    end
```

---

## A4. 测试报告接收与校验设计（平台不执行代码与测试）

> **边界（v3.1 当前口径，依据：客户 2026-11-15 11:36 答复「就按改 PRD（选 A）」）**：**平台不执行代码与测试，也不产出覆盖率，不内置也不调用 Maven/JaCoCo 等任何执行器。** 覆盖率与测试结论的**唯一来源**是**客户既有 CICD 或开发人员本机**执行产生的报告；平台只做「**接收 → 校验 → 展示**」，服务于合并阶段 **⑥ 单元测试验证** 与 **⑦ 接口用例与测试** 的门禁判定（由 AutoLoopOrchestrator 编排）。
>
> **判定三态**：`NOT_VERIFIED`（未收到可绑定报告）/ `FAIL`（报告存在且 `failures > 0`）/ `PASS`（报告存在、`failures = 0` 且归属校验成立）。**报告缺失 ≠ 测试没通过**——流水线多为 fail-fast，测试失败时后续步骤不执行、报告压根不产生，缺失只能记「未验证」，**既不得记失败也不得记通过**，前端覆盖率显示「未采集」而非 `0.0` 或 `0%`。
>
> **三件事的当前状态（2026-11-15 19:20 更新）**：① **已定**——人工上传（客户 2026-11-15 18:40 答复「上传 jacoco/surefire 原始文件由平台解析」），实现见 `TestReportIngestService`；② **已定**——`jacoco.xml` + `TEST-*.xml` / `junit.xml` + `build-info.json`（归属凭据，必传）；③ **仍未定**——阈值（行 ≥90% / 分支 100%）暂按 PRD 由平台判定（`CoverageGate`）；若客户 CICD 自己判定，平台应改为只展示。
>
> **当前实现状态（2026-11-15 22:40 实测；事实陈述，非承诺）**：报告接收链路**已落地**（本节此前记录的「`reportIngestor` 全仓零命中」已失效）。
> ① `TestReportIngestService` + `POST /api/v1/requirements/{id}/reports/ingest`（multipart）：文件类型白名单（`jacoco.xml` / `junit.xml` / `TEST-*.xml` / `build-info.json`）、单文件 20MB 与总量 50MB 限额、路径穿越与 XXE 防护（StAX 关闭 DTD 与外部实体）、归属校验（`build-info.commitSha` 对被验 commit，短 sha 按前缀比）。
> ② 落库 `test_report_ingest`（V31，一次接收一行，**失败行也留痕**）；聚合见 `CoverageAggregator`：**外部报告优先于阶段产物指标**，且「最新报告不成立」时**不回落到旧指标**（回落等于「这份证据不对，那就用编的数」）。
> ③ 判定已进编排：`StageGate` 读同一份聚合，`failures>0` 时判 `FAIL / TESTS_FAILED`（与覆盖率不达标分开——前者改代码，后者补用例）。
> ④ **上传权限已独立（2026-11-15 22:40，V32）**：`POST .../reports/ingest` 的权限点从暂借 `report:confirm` 收敛为 `report:ingest`，只授**平台管理员 / 开发人员 / QA**。两个动作分开是因为责任人不同：`report:ingest` 是**提交证据**（PRD 第 6/7 阶段：执行在开发本机或客户 CICD），`report:confirm` 是**⑧ 确认结论**（V18 已把它从开发手里收回，仅 QA 持有）。若继续复用 `report:confirm`，产出报告的人反而传不上来。缺附件时走**业务 400「未上传任何文件」并照常写审计**——这个端口收的是人手传的证据，漏附件是最常见的误操作，既不该落 500，也不该静默丢弃这次尝试。
> ⑤ **读数必须带来源（2026-11-15 22:40，V33）**：`ownership=VERIFIED` 有两种来路——与平台记录的提交**比对通过**，或平台**无记录**、只能拿上传人声明的值自证（两边同源，比对恒真）。二者可信度不同却共用同一个枚举值，下游无法区分。因此新增 `test_report_ingest.ownership_basis ∈ {PLATFORM, SELF_DECLARED}`，经 `CoverageSummary.selfDeclared` 透传到 ⑧ 报告：自证时在门禁表**之前**输出「读数来源：外部报告（自证）……不证明该提交就是待验代码」，非自证时**不输出任何来源行**（写「来源：平台比对通过」会把「没有自证」说成「验证过」）。**判定不因此降级**——要不要拦自证是产品口径（拦了会让无 codegen 记录的客户 CICD 场景全卡死），本期只补来源标签，符合 `26-证据分级与平台定位口径.md` §5.2。
> ⑥ **已降级（2026-11-15 客户拍板「本期不做，⑦ 门禁降级并改 PRD」）**：⑦ 的「接口覆盖率」需要「用例 ↔ 接口清单」映射（见 §A4.4），原始 junit 不含该信息，平台没有任何通道能产出它。此前按覆盖率判 ⑦ 的后果不是「误放行」，而是**永远判不了**（读数恒为未采集 → 恒 `NOT_VERIFIED`），同样使 ⑦ 不可用。现已改为：⑦ 的门禁要素见下条 ⑦（**有可判定证据 + 接口用例无阻断失败**，缺一不可）；接口覆盖率在 ⑧ 报告表里标为「未接入（平台无采集通道）」、**不参与判定**，结论段也逐项点名它不参与判定。平台不做推断，也不拿别的数顶替。
> ⑦ **⑦ 的判定要素 = 「有没有可判定的证据」（v3.2，2026-11-15 收口）**：降级后 ⑦ 不再判覆盖率，只剩一件事可判——**有没有可判定的接口用例执行结果**。三条同时成立才算有：**① 该阶段存在 `test_report_ingest` 行 ② `receipt_state != NOT_VERIFIED`（解析失败 / 归属不符 / 无法校验都不算）③ `case_count - skipped > 0`（跑了空集、或全 skipped，都等同于没跑）**。任一不成立 → `NOT_VERIFIED / API_REPORT_MISSING`（原因码与「覆盖率没采到」`COVERAGE_NOT_COLLECTED` 分开，下一步动作不同：补报告，不是接执行器）。**判据刻意不看 `ownership`**：解析失败的行 `ownership` 仍是 `VERIFIED`（归属确实对上了），但它是空壳，按 ownership 判会出现「⑥ 阻断、⑦ 通过」而面板写着「未验证」。报告缺失 / 不成立 **≠** 测试没通过，**也 ≠** 通过。**失败判定直接看计数**：报告里 `failures + errors > 0` 即判 `FAIL / TESTS_FAILED`，**不依赖通过率是否可算**——否则「12 个用例全 skipped、其中 3 个 failure」这种（junit 允许多属性并存）会因 `executed = 0` 导致通过率不采集，从而被漏判成「没有失败」。
> ⑧ **Mock 演示库的后果（务必先读）**：演示库**没有任何 `test_report_ingest` 行**，所以「⑫⑬ 退回开发重跑 / ⑧ 打回全链重跑」会**停在 ⑦ 阻断**（需求 `BLOCKED`，阻断记录 `stage=API_CASE_TEST`，原因写明「未收到 ⑦ 可判定的接口用例执行结果」并提示补交）。**这是规则生效的证据，不是故障**；演示前先在 ⑥⑦ 面板上传一份带 `build-info.json`、至少含 1 条用例的 ⑦ 报告，否则会当场卡住（验收步骤见 `v1.2-真实链路验收步骤.md` S5-4）。
> ⑨ **⑥ 与 ⑦ 的不对称是设计，不是遗留**：⑥ 的覆盖率允许来自阶段产物指标（`CoverageAggregator.fromArtifacts`：Mock / 历史数据能给行 / 分支，且有阈值可判）；⑦ 已无覆盖率可判，剩下的唯一事实是「执行过没有」，所以**只认外部报告**。把 ⑥ 的逻辑顺手复制到 ⑦，等于用 AI 自造的 `passed=true` 冒充「执行过」——正是这一笔要堵的口子。
> ⑩ **自证开关（运维要知道）**：`app.report.self-declared-policy`（环境变量 `REPORT_SELF_DECLARED_POLICY`），**默认 `ACCEPT`**（保持现网行为；`BLOCK` 会让无 codegen 记录的客户 CICD 场景全卡死，是客户的选择，不由平台默认替做）。取 `BLOCK` 时自证报告 `ownership` 判为 `UNVERIFIABLE`、`receipt_state=NOT_VERIFIED`、**不参与放行**，但**行照常落库留痕**且 `ownership_basis` 仍记 `SELF_DECLARED`（来源是事实，采信是策略）。值不可识别时**回落 ACCEPT**（不是判死所有报告），并在启动日志 `warn` 一次（最常见的原因是环境变量名拼错）。**生效值可在系统运行配置里查**：`GET /api/v1/system-config` 的 `report` 段给出 `selfDeclaredPolicyRaw / selfDeclaredPolicy / selfDeclaredBlocked`——配错时两个值不一致，一眼能看出。
> ⑪ 与本章无关但常被误读：平台**仍不执行任何命令**（无 `ProcessBuilder`、不跑 Maven、不产覆盖率）。

### A4.1 职责与接收校验流程

**核心职责**：**接收**外部报告 → **校验归属**（`build-info.json` 的 `commitSha` 必须等于被验 commit，**不接受 XML 内时间戳**）→ **解析** `jacoco.xml`（行/分支覆盖率）与 `junit.xml`（通过率）→ 输出门禁可消费的 `CoverageReport`。

```mermaid
sequenceDiagram
    participant ORCH as SkillOrchestrator
    participant EXEC as TestReportIngestor(报告接收与校验)
    participant SB as SandboxManager(报告落盘隔离)
    participant RD as ResourceGuard(体积/解压限额)
    participant SRC as 客户CICD/开发人员本机
    participant JX as JaCoCoParser
    participant STX as SurefireParser
    participant GATE as 门禁引擎
    participant AUDIT as 审计日志

    SRC-->>EXEC: 提交报告包(jacoco.xml + junit.xml + build-info.json)
    ORCH->>EXEC: ingest(requirementId, stage, commitSha)
    EXEC->>SB: 申请独立报告落盘目录 /reports/{reqId}/{uuid}
    SB->>SB: 写入报告(路径穿越校验, 禁止符号链接)
    EXEC->>RD: 体积/解压炸弹预检(单包上限, 条目数上限)
    EXEC->>EXEC: 归属校验 build-info.commitSha == 被验 commit
    alt 归属校验失败或报告缺失
        EXEC-->>GATE: NOT_VERIFIED(未验证, 不判失败也不判通过)
    else 归属成立
        JX->>JX: 解析 jacoco.xml 的 LINE/BRANCH covered/missed
        STX->>STX: 统计 junit.xml 的 tests/failures/errors
        EXEC-->>GATE: {lineCoverage, branchCoverage, passRate, state}
    end
    EXEC->>AUDIT: 写接收日志(来源/文件sha256/commitSha/归属结论)
    GATE->>GATE: 门禁判定(三态: PASS / FAIL / NOT_VERIFIED)
```

> 注：`LightweightExecutor`/`SandboxManager`/`CommandWhitelist`/`ResourceGuard`/`JaCoCoParser`/`SurefireParser` **类名保留**（改名会砸实现），职责从「沙箱内跑 `mvn test`」改为「报告接收、落盘隔离、体积限额、覆盖率与通过率解析」。`CommandWhitelist` 保留但**不再用于执行用户代码**（无外部命令可执行），其白名单校验改为报告包内文件类型白名单。

### A4.2 安全约束（银行内网重点，v3.1 报告接收口径）★

> **口径切换说明**：S1–S8 原为「平台沙箱内跑 `mvn test`」的执行安全约束。v3.1 平台**不再执行任何外部命令**，`ProcessBuilder`/命令白名单/`-Xmx`/`-o` 禁网等执行侧约束**已无适用对象**，下表按「报告接收与校验」重新定义；编号不变以便对照历史设计。

| # | 约束 | v3.1 实现 |
| --- | --- | --- |
| **S1** | **只在指定目录落盘** | 每次接收在**独立报告目录** `/reports/{reqId}/{uuid}`（不复用 `skill_execution_log` 目录）；文件名按白名单 + `canonicalPath` 前缀校验，**禁止符号链接与 `..`** |
| **S2** | **受理格式白名单** | 只受理 `jacoco.xml`、`junit.xml`（或 `TEST-*.xml`）、`build-info.json`；XML 解析**禁用 DTD 与外部实体**（`XMLConstants.FEATURE_SECURE_PROCESSING=true`、`disallow-doctype-decl`），防 XXE 与实体膨胀 |
| **S3** | **处理超时** | 单个报告包的解析硬超时（默认 120s）；超时中断解析并记 `NOT_VERIFIED` + 原因「解析超时」，**不判失败** |
| **S4** | **体积与解压限额** | 单包上限（默认 50 MB）、压缩包条目数上限、单条目解压上限与总解压上限（防解压炸弹）；超限直接拒收并记审计 |
| **S5** | **不出网** | 报告接收与解析全程无外呼；解析库只用 JDK 内置 `javax.xml`，不引入会联网的第三方解析组件 |
| **S6** | **接收日志审计** | 每次接收写 `skill_execution_log.exec_result_json`（**列名不变**）+ 独立审计：**报告来源**（CICD / 本机 / 上传人）、文件 `sha256`、`build-info.json` 的 `commitSha`、与目标 commit 的**归属比对结论**、解析耗时、三态结果 |
| **S7** | **最小权限落盘** | 报告目录以**低权限专用账号**归属，非 root；平台只读该目录、不执行其中任何文件 |
| **S8** | **路径穿越与符号链接防护** | 校验条目路径不逃逸报告根目录（`canonicalPath` 前缀校验），拒绝符号链接与硬链接、拒绝绝对路径条目 |

> **受理格式校验伪码**（原 `isAllowed(List<String> cmd)` 命令白名单已随之废弃，`CommandWhitelist` 类名保留、职责改为报告包内文件类型白名单）：
> ```
> boolean isAccepted(String entryName, byte[] head) {
>     if (entryName.contains("..") || entryName.startsWith("/") ) return false; // 路径穿越
>     String base = basename(entryName);
>     if (!ALLOWED_FILES.contains(base) && !base.matches("TEST-.*\\.xml")) return false;
>     if (!HEAD_BYTES.matcher(head).find()) return false;   // 只接受 XML / JSON 头，拒绝可执行与脚本
>     if (containsDoctype(head)) return false;              // 禁 DTD，防 XXE
>     return true;
> }
> ```

> **对上述伪码的一处修正（2026-11-15 实测）**：`if (containsDoctype(head)) return false;` 会把**每一份真实的 jacoco.xml** 拒掉——jacoco 官方产物固定带 `<!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" "http://www.jacoco.org/jacoco/trunk/coverage/report.dtd">`。实测（JDK 17 StAX）：同一份带 DOCTYPE 的文档在 `SUPPORT_DTD=false` 下**正常解析**；把内部子集换成 `<!ENTITY xxe SYSTEM "file:///...">` 后解析**直接抛异常**。因此实现采用「关闭 DTD 加载与外部实体」，而不是「见 DOCTYPE 即拒」——不解析别人给的 DTD，比假装没人会带 DOCTYPE 更可靠。

### A4.3 覆盖率门禁判定（三态）

```
GateResult evaluateCoverage(ReportResult r):
    // 三态优先：报告缺失/归属不符 → NOT_VERIFIED，既不判失败也不判通过
    if (r == null || r.state == NOT_VERIFIED):
        return GateResult.of(NOT_VERIFIED, "未收到可绑定本 commit 的测试报告(报告缺失≠测试没通过)")
    linePassed   = r.lineCoverage   >= 90.0    // 行覆盖率 ≥ 90%（阈值归属仍待确认，见 A4 开头）
    branchPassed = r.branchCoverage == 100.0   // 分支覆盖率 == 100%
    passed = linePassed && branchPassed
    if (!passed):
        结论 = "不通过"(FAIL)
        原因[] = 逐项列出未达标指标(实际值 vs 阈值)
        → 阶段 9 的 unit_test_review skill 将「门禁结果 + 原因」注入 {{execResult}}/{{coverageGate}}
        → AI 生成「不通过结论 + 具体原因 + 改进建议」
        → 状态机阻断(停留「单元测试待评审」)，禁止进入后续阶段
    else:
        结论 = "通过" → 允许流转
```

- 覆盖率保留 2 位小数比较，避免浮点误差（`89.96%` 判不达标）。
- 门禁判定**幂等**：同一执行任务只产出一条结果。
- 阈值集中在 `Constants`/配置单一来源（行 90 / 分支 100），禁止硬编码散落。

### A4.4 接口测试方案（v3.1：平台不执行，只接收结果）

**问题**：接口覆盖率不像行覆盖率有 JaCoCo 现成工具，需定义口径；且 v3.1 起**平台不执行任何用例**，只接收外部执行结果。

**方案（v3.1 当前口径）**：

```mermaid
flowchart LR
    A[需规/代码] --> B[api_test_gen skill: AI 生成接口用例]
    B --> C[用例交付到客户 CICD 或开发人员本机执行]
    C --> D[产出具执行结果(junit.xml 或 用例结果 JSON)]
    D --> E[平台接收并校验归属]
    E --> F[接口覆盖率汇总]
    F --> G[已覆盖接口数 / 应覆盖接口数 = 接口覆盖率]
    G --> H[门禁: 三态判定(PASS/FAIL/NOT_VERIFIED)]
```

| 方案 | 用例形式 | 执行方 | 覆盖率统计 | 适用性 |
| --- | --- | --- | --- | --- |
| **A（推荐）** | AI 生成 **Postman Collection v2.1 JSON**（含请求/断言） | **客户 CICD 或开发人员本机**跑 newman | 从**接口清单**（AI 从代码/需规抽取 `path+method` 全集）中统计「已被用例覆盖」的比例 | 通用，不绑定框架，与客户现有 Postman 资产兼容 |
| **B（备选）** | AI 生成 **JUnit/Spring MockMvc** 测试类 | **客户 CICD 或开发人员本机**跑（与单测同一条流水线） | 通过 JUnit 标签/命名约定做接口清单映射 | 与 Java 工程同栈，覆盖率可与单测共用 JaCoCo |

**接口覆盖率口径（v3.1）**：
```
接口覆盖率 = 已覆盖接口数 / 应覆盖接口数 × 100%
应覆盖接口 = AI 从代码(Controller 路由)或需规中抽取的 (method, path) 全集
已覆盖接口 = 外部执行结果中「断言通过」的唯一 (method, path) 集合
门禁（v3.2 降级后）:
      failures + errors > 0                                  → FAIL / TESTS_FAILED（直接看计数，不依赖通过率可算）
      有可判定证据（ingest 行 + receipt_state != NOT_VERIFIED
                    + case_count - skipped > 0）              → PASS
      无证据（未上传 / 解析失败 / 归属不符 / 零用例 / 全 skipped） → NOT_VERIFIED / API_REPORT_MISSING
      接口覆盖率本期未接入，不参与判定（不再是门禁项）
```

> **v3.1 策略变化**：原「AI 生成案例 + **平台内执行**（newman / mvn test）」已废止（依据：客户 2026-11-15 11:36 答复「就按改 PRD（选 A）」）。现在平台**只生成用例、只接收结果**；用例怎么跑、在哪跑由客户 CICD 或开发人员决定。接口覆盖率口径仍按**清单映射**设计（不做字节码插桩级接口覆盖），但**本期未接入**：客户 2026-11-15 拍板「本期不做」，⑦ 门禁随之降级为「接口用例无阻断失败」。

---

## A5. 人工卡点设计

### A5.1 卡点分类总览

| 阶段 | AI 产出 | 评审方式 | 评审角色 | 放行动作 | 打回动作 |
| --- | --- | --- | --- | --- | --- |
| 需求评审（1） | 评分+意见+待澄清 | ✅ **人工卡点**（可**在线编辑评审内容并导出**，见 `05` §4） | 需求管理员 | 二次确认放行 → 需规生成 | 打回 → 需求补充材料（重新提交） |
| 需规评审（3） | 需规文档 | ✅ **人工卡点**（可**在线编辑需规并导出 Word/Markdown**，见 `05` §3） | 开发人员 | 确认可推进 → 特性与用户故事生成 | 打回重生成 → 需规生成（附修改点，版本+1） |
| 特性与用户故事生成（4） | **特性清单 + 用户故事清单** | ✅ **人工确认卡点**（可**在线增删改**，见 `05` §6.4） | **需求管理员** | **确认放行 → 代码生成评审** | **打回重生成 → 特性与用户故事生成（附修改点）** |
| **代码生成评审（5，合并）** | 代码 + 代码审查问题分级 | ❌ **AI 自动**（自闭环） | — | 无 Blocker/Critical → 自动进入单元测试验证 | 有问题/重试超限 → **`BLOCKED` 阻断**（人工 FORCE_PASS/RETRY/TERMINATE） |
| **单元测试验证（6，合并）** | 单测代码 + 覆盖率/通过率 | ❌ **AI 自动**（自闭环） | — | 行≥90% 且 分支100% → 自动进入接口用例与测试 | 不达标/重试超限 → **`BLOCKED` 阻断** |
| **接口用例与测试（7，合并）** | 接口用例 + 覆盖结果 | ❌ **AI 自动**（自闭环） | — | 接口用例全通过 → 自动进入测试报告 | 不通过/重试超限 → **`BLOCKED` 阻断** |
| 提测（12，特性级） | 提测单 | ✅ **人工卡点** | 开发人员/需求管理员 | 确认提测 → UAT | 打回 |
| UAT 完成（13，特性级） | UAT 结论 | ✅ **人工卡点** | 需求管理员 | 确认 UAT 完成 | 打回 |

> **人工卡点三阶段（v2.0 更新为 8 阶段编号，客户重大调整）**：需求评审确认（1）、需规评审（3）、**特性与用户故事确认（4）**。**v2.0 删除原「代码生成人工评审」「单元测试生成人工评审」两处卡点**（改为合并阶段 AI 自闭环）。另有**特性级人工卡点 2 处**（提测 12 / UAT 完成 13）。
> **AI 自动评审/自闭环（客户确认）**：代码生成评审（5）、单元测试验证（6）、接口用例与测试（7）——均为**合并阶段自闭环**，由 AutoLoopOrchestrator 驱动，无人工卡点，失败自动重试（默认 3）后仍失败则 **`BLOCKED` 阻断**。
> **入口门禁（非阶段）**：需求上传（文件解析成功/正文非空 → 进入需求评审）。

### A5.2 卡点放行/打回动作与状态流转

```mermaid
sequenceDiagram
    participant REV as 评审人
    participant API as ReviewController
    participant SM as 状态机
    participant ORCH as SkillOrchestrator
    participant DB as GoldenDB

    Note over REV,DB: 卡点呈现：阶段产物就绪，状态=「待评审」
    API-->>REV: 待办: 需求X 等待<阶段>评审
    REV->>API: 查看产物(评分卡/需规/代码/测试)
    alt 放行动作(APPROVE)
        REV->>API: approve(requirementId, stage, comment)
        API->>SM: transition(当前 → 下一阶段, actor=真实User)
        SM->>SM: 校验: humanGate 必须人工 + 门禁通过
        SM->>DB: 写 review_record + audit_log
        SM->>ORCH: 自动触发下一阶段 Skill
        ORCH-->>REV: 流程推进
    else 打回动作(REJECT)
        REV->>API: reject(requirementId, stage, reason)
        API->>SM: transition(回退到目标阶段)
        SM->>SM: 校验回退目标(可配置)
        SM->>DB: 写 review_record + audit_log(打回原因)
        SM->>ORCH: 重新触发目标阶段 Skill(reason 注入 {{reviewComment}})
        ORCH-->>REV: 已打回并重生成
    end
```

**卡点约束（硬性）**：

1. `humanGate=true` 的阶段，状态机**拒绝**任何自动化流转；`transition()` 必须携带真实人工 `User` 的 `operatorId`。
2. 门禁未通过时，`approve` 动作被**守卫函数拦截**（即使人工也无法越过覆盖率硬指标）。
3. 每次放行/打回均写 `review_record` + `audit_log`（谁、何时、什么意见、从哪到哪）。
4. **打回回退目标可配置**（对应 PRD 待确认项 8）：默认「需规评审打回→需规生成」；**合并阶段（5/6/7）不达标 → 由 AutoLoopOrchestrator 自动重试（默认 3 次），超限置 `BLOCKED` 阻断**（不回退），由人工 `FORCE_PASS`/`RETRY`/`TERMINATE` 处置；回退节点可由管理员在系统参数配置。

---

## A6. 待明确事项（Unclear）

1. **代码生成 Skill 范围**：是从零生成新工程还是存量工程辅助？影响 `code_dev` 的 `inputSchema`（是否需要 `repoUrl/branch`）。（v3.1：平台不执行，故不再牵涉 `mvn compile`）
2. **报告如何送到平台（v3.1 待确认）**：仓库回读 / 人工上传 / 接口推送三选一或组合，直接决定 §A4.1 的接收通道与鉴权方式。当前设计：**平台不执行、不接管客户 CICD**，只接收外部报告；**报告回传路径未定**。
2b. **报告格式是否固定（v3.1 待确认）**：是否固定为 JUnit XML + JaCoCo XML + `build-info.json` 三件套？客户 CICD 若只给汇总数字，则归属校验与文件级覆盖率明细都退化。
2c. **覆盖率门槛归属（v3.1 待确认）**：行 ≥90% / 分支 100% 沿用 PRD 由平台判定，还是交给客户 CICD 判定、平台只展示？（§A4.3 暂按平台判定实现）
3. **接口覆盖率口径（已定 · 本期不做）**：客户 2026-11-15 拍板「本期不做，⑦ 门禁降级」。口径仍按「清单映射」设计（字节码级接口覆盖为 P2，且执行必在客户侧），但**本期不作为判定项**——⑦ 只看「接口用例无阻断失败」。
4. **Skill 包附件限制**：附件类型/大小上限暂定 20MB，待客户确认（PRD 待确认项 6）。
5. **灰度策略**：需求单维度灰度规则（按百分比/按需求计划）待客户确认是否第一版需要。
6. **模型能力边界**：内网模型是否支持 JSON mode/Function Calling，决定结构化输出降级路径（与 `03` 文档一致，按不支持设计兜底）。
7. **报告包体积上限与隔离强度（v3.1 改写）**：报告包单包上限（暂定 50 MB）、是否启用容器级隔离做解析沙箱，取决于客户 K8s/虚机环境是否允许容器运行时；**执行侧沙箱（network=none / 只读挂载）已不再需要**，因平台不执行外部命令。
8. **`feature_story_generation` 清单结构与关联（v1.1 新增）**：两张清单是否需强制「特性—用户故事」层级（当前为**弱关联** `featureRef` 可空）？导出格式（Excel/Markdown）？对应 PRD v2.0 待确认项 10。
9. **特性/用户故事人工编辑范围（v1.1 新增）**：人工确认卡点是否允许在页面上直接编辑清单（当前设计允许，编辑后 `source=MANUAL_EDITED`），还是仅可确认/打回？
10. **自闭环重试次数取值（v2.0 新增）**：默认 3 次是否合适？重试成本（token/时长）与需求规模的关系？是否按合并阶段分别配置（当前支持三级覆盖）？对应 PRD v4.0 待确认项。
11. **阻断放行权限（v2.0 新增）**：`FORCE_PASS` 放行建议授予**需求管理员**（主，默认唯一）是否需放开给开发人员？放行是否需双人复核？对应 PRD v4.0 §4.6 待确认项。
12. **自闭环修复质量（v2.0 新增）**：AI 注入失败原因后的「自动修复」是否总有助于收敛？若出现**同错误反复重试**，是否需提前阻断（如 2 次无进展即阻断）？
13. **Skill 11 阶段与流程 8 阶段的映射固化程度（v3.0 新增）**：当前 8↔11 映射为**代码静态表**（`MergedStageSkillMapping`）；是否需下沉为**可配置**（DB/yml，允许运营调整「某合并阶段调用哪些配置阶段」）？若可配置，需增加一致性校验与审计。对应 `02` §10.2 待确认项。
14. **同阶段「唯一默认」的抢占策略（v3.0 新增）**：由其他阶段**拖拽**一个 Skill 进入已有默认的阶段时，是否**自动抢占默认**，还是**保持原默认不变**（新入者 `isDefault=false`）？当前设计：**默认不抢占**（除非显式调「设为默认」接口），需客户确认。
15. **删除 vs 停用的边界（v3.0 新增）**：存在执行历史（`SkillExecutionLog`）的 Skill 当前**禁止物理删除**，仅可停用；是否允许**软删除**（`deleted=true` 保留审计）？OBS 对象是否随软删除清理？涉及银行审计留存要求，需客户确认。
16. **11 阶段中「评审类 Skill」的必要性（v3.0 新增）**：流程③需规评审当前为**纯人工评审（无 Skill）**，但配置侧仍保留 `SPEC_REVIEW` 阶段（可能挂「需规 AI 预审」Skill）。是否需为③提供可选 AI 预审 Skill？需客户确认。

---

# Part B：任务分解（Skill 体系相关，第二迭代）

> 本节为 04 文档范围内的任务细化；整体三迭代规划见 `02-架构设计.md` §9。**硬约束**：单块任务 ≤5 个、每任务 ≥3 文件、T01 为基础设施。

## B1. 所需依赖包（Skill 体系增量）

```
# 后端增量（Maven）
software.amazon.awssdk:s3:2.x                 # OBS 读写(S3 兼容)
com.github.ben-manes.caffeine:caffeine:3.x    # L1 内存缓存
org.springframework.boot:spring-boot-starter-data-redis  # L2/L3 缓存(已含)
org.yaml:snakeyaml:2.x                        # SKILL.md front-matter 解析(Spring Boot 自带)
com.networknt:json-schema-validator:1.x       # inputSchema/outputSchema 校验
com.github.spullara.mustache.java:compiler:0.9.x  # {{var}} 模板渲染(或自研轻量渲染)
org.jacoco:jacoco-maven-plugin:0.8.x          # 【v3.1：客户侧工程用】覆盖率由客户 CICD/本机构建产出，平台只解析 jacoco.xml
org.apache.maven.plugins:maven-surefire-plugin # 【v3.1：客户侧工程用】平台只解析 junit.xml
com.fasterxml.jackson.*                        # JSON(已含)

# v3.1：报告解析侧——只用 JDK 内置 javax.xml(禁 DTD/外部实体防 XXE)，无新增第三方解析依赖
# v3.1：平台不再需要 mvn/newman/Node 运行时；原「执行器侧（沙箱内/测试工程）」整块废止
```

## B2. 任务清单（Skill 体系第二迭代）

> **硬约束**：单块任务 ≤5 个、每任务 ≥3 文件。**v3.0 新增 T31**（Skill 管理增删改 + 11 阶段分组/唯一默认 + 阶段拖拽绑定）；与 `02-架构设计.md` §9 的 **T29/T30/T31** 编号对齐（T29=RBAC 数据模型、T30=用户/角色/菜单管理、T31=Skill 管理增强）。

| 任务ID | 任务名 | 源文件（主要） | 依赖 | 优先级 |
| --- | --- | --- | --- | --- |
| **T06** | Skill 包解析与存储底座（OBS + 缓存 + 校验） | `skill/SkillParser.java`、`skill/SkillValidator.java`、`skill/SkillCacheManager.java`、`infra/ObsClient.java`、`entity/{Skill,SkillVersion}.java`、`repository/{SkillRepository,SkillVersionRepository}.java`、`resources/db/migration/V*__skill.sql`、`config/OssConfig.java` | T05 | P1 |
| **T07** | Skill 管理模块（上传/版本/启停/默认/详情） | `service/SkillService.java`、`controller/SkillController.java`、`dto/skill/*`、`skill/SkillBindingService.java`、`entity/{SkillBinding}.java`、`repository/SkillBindingRepository.java`、前端 `pages/SkillManage.tsx`、`api/skill.ts` | T06 | P1 |
| **T08** | SkillOrchestrator 编排引擎 + Prompt 渲染 + 执行留痕 | `skill/SkillOrchestrator.java`、`skill/PromptRenderer.java`、`skill/SkillBindingResolver.java`、`service/StageSkillService.java`、`entity/SkillExecutionLog.java`、`repository/SkillExecutionLogRepository.java`、`ai/StructuredValidator.java`（对接） | T06,T07 | P1 |
| **T09** | **测试报告接收与校验**（v3.1 原「轻量执行器（Maven + JaCoCo + 沙箱安全）」，类名保留避免砸实现） | `executor/TestReportIngestor.java`（新增，接收入口）、`executor/LightweightExecutor.java`（类名保留，职责改为报告接收+归属校验）、`executor/SandboxManager.java`（改为报告落盘隔离）、`executor/CommandWhitelist.java`（改为文件类型白名单）、`executor/ResourceGuard.java`（改为体积/解压限额）、`executor/JaCoCoParser.java`、`executor/SurefireParser.java`、`executor/BuildInfoVerifier.java`（新增，`commitSha` 归属校验）、`service/CoverageGateService.java`（三态）、`entity/{ExecTask,CoverageReport}.java` | T06 | P1 |
| **T10** | **8 阶段流程** Skill 定义 + 人工卡点 + 前端流程页 | `resources/skills-builtin/*/SKILL.md`（**8 阶段技能包，含 `feature_story_generation/SKILL.md`**）、`service/HumanGateService.java`、`controller/ReviewController.java`（扩）、`service/StateMachineService.java`（**8 阶段/`MergedStageEnum`**）、前端 `pages/Pipeline.tsx`、`components/{GateBadge,PipelineSteps}.tsx` | T07,T08,T09,**T13** | P1 |
| **T18** | **（v2.0 新增）AutoLoopOrchestrator 自闭环编排 + 文件级结果 + 阻断处理** | `skill/AutoLoopOrchestrator.java`、`service/BlockService.java`、`service/ArtifactResultService.java`、`entity/{ArtifactResult,StageBlockRecord}.java`、`repository/{ArtifactResultRepository,StageBlockRepository}.java`、`dto/artifact/*`、`controller/ArtifactResultController.java`、枚举 `MergedStageEnum`/`BlockActionEnum`、前端 `components/{ArtifactDetailTable,BlockActionDialog}.tsx`、`api/artifact.ts`、`resources/db/migration/V7__autoloop_artifact_result_ac_accept.sql` | T08,T10,**T27** | P1 |
| **T17** | **（v1.2 新增）在线编辑与文档导出底座** | 见 `05` §6 与 `02` §9.2（`service/{SpecDocService,ReviewContentService}.java`、`doc/{HtmlToDocxConverter,PlaceholderReplacer,MarkdownExporter}.java`、`entity/SpecDocument.java`、前端 `components/RichTextEditor.tsx` 等） | T10,T13 | P1 |
| **T31** | **（v3.0 新增）Skill 管理增删改 + 11 阶段分组/唯一默认 + 阶段拖拽绑定** | 后端：`controller/SkillController.java`（增删改/分组/阶段拖拽/默认/排序接口）、`service/SkillService.java`（`delete` 引用校验、`changeStage`、`setDefault`、`reorder`、`listGrouped`）、`service/SkillReferenceChecker.java`（引用校验：默认/`SkillBinding`/`SkillExecutionLog`）、`enums/{SkillStageEnum,MergedStageEnum}`、`skill/MergedStageSkillMapping.java`（8↔11 静态映射 + 启动一致性校验）、`dto/skill/{SkillGroupedVO,SkillStageChangeReq,SkillReorderReq}.java`、`resources/db/migration/V8__rbac_skill_stage.sql`（`skill` 表 +`is_default`/`sort`/唯一虚拟列 `default_stage_key`）；前端：`pages/SkillManage.tsx`（11 阶段分组 + 拖拽）、`components/{SkillStageColumn,SkillCard,StageDragBoard,DefaultSkillBadge}.tsx`、`api/skill.ts` | T06,T07 | P1 |

## B3. 任务依赖图

```mermaid
graph LR
    T05[第一迭代 T05 MVP 前端集成] --> T06
    T05 --> T13[第二迭代 T13 数据模型重构<br/>需求计划/特性/用户故事]
    T06 --> T07
    T06 --> T08
    T06 --> T09
    T07 --> T08
    T07 --> T10
    T08 --> T10
    T09 --> T10
    T13 --> T10
    T08 --> T18[v2.0 T18 AutoLoopOrchestrator<br/>自闭环+文件级结果+阻断]
    T10 --> T18
    T27[02-架构设计 v8.0 T27<br/>ArtifactResult/达标聚合] --> T18
    T06 --> T31[v3.0 T31 Skill 管理增删改<br/>11分组/唯一默认/阶段拖拽]
    T07 --> T31
    T31 -.-> T18
    T29[02-架构设计 v9.0 T29<br/>RBAC 数据模型/菜单权限点] -.-> T31
```

> 注：**T13**（数据模型重构，详见 `02-架构设计.md` §9.2）为 v1.1 新增依赖——「特性与用户故事生成」阶段的产物落 `FEATURE`/`USER_STORY` 实体，故 T10 依赖 T13。**T18**（v2.0 新增，详见 `02-架构设计.md` §9 T27/T28）负责合并阶段自闭环编排、`ArtifactResult` 文件级结果与阻断处理，依赖 T08/T10 及 `02` 文档的 T27。**T31**（v3.0 新增，与 `02-架构设计.md` §9 的 **T29/T30/T31** 编号对齐）负责 Skill 管理增删改、11 阶段分组、唯一默认（唯一虚拟列）与阶段拖拽绑定，依赖 T06/T07（Skill 底座与管理模块），其 `Skill 管理` 菜单/按钮权限点依赖 `02` 的 **T29（RBAC 数据模型）/T30（用户角色菜单管理）**；T31 完成后为 T18 提供「按阶段取唯一默认 Skill」的解析能力（虚线=弱依赖/协作）。

## B4. Shared Knowledge（跨切面约定）

```
- Skill 唯一来源 = OBS 的 SKILL.md 包；平台不内嵌 Prompt，改 Prompt 不发版
- SKILL.md = YAML front-matter + Markdown 正文(Prompt)；变量占位符 {{var}} 必须已在 inputSchema 声明
- 技能包版本目录不可变(immutable)，回滚=改默认版本指针，旧版本永存
- 三级缓存：L1 Caffeine(Local) → L2 本地磁盘 → L3 Redis；OBS 不可达时降级本地磁盘，最终兜底内置技能
- 所有 AI 输出必须经 outputSchema(JSON Schema) 校验，失败触发一次修复重试，再失败记 VALIDATION_FAILED 并告警
- 【v3.1】**平台不执行代码与测试、不产出覆盖率**：只接收客户 CICD 或开发人员本机产出的 `jacoco.xml` + `junit.xml` + `build-info.json`，校验归属（`commitSha`）→ 解析 → 展示；**命令白名单/沙箱执行/cgroup 资源限制等执行侧约束全部废止**，改为报告落盘隔离 + 体积限额 + XXE 防护 + 归属审计
- 【v3.1】测试结论判定为**三态** `NOT_VERIFIED`/`FAIL`/`PASS`：报告缺失或归属不符一律 `NOT_VERIFIED`（**报告缺失 ≠ 测试没通过**，fail-fast 流水线失败时压根不产报告），前端覆盖率显示「未采集」而非 `0.0`
- 门禁阈值单一来源：行覆盖率 90%、分支覆盖率 100%，禁止散落硬编码（**v3.1 待确认**：门槛沿用 PRD 由平台判定，还是交 CICD 判定）。**接口覆盖率 100% 本期不作门禁**（未接入，见 §A4.4）
- humanGate=true 的阶段状态机不自动流转，必须真实人工 User 放行/打回
- 每次 Skill 执行写 skill_execution_log（含 skill_version_id / rendered_prompt / 结构化输出 / 执行结果），全链路可回放
- 平台不建流水线、**也不跑测试**：执行归客户 CICD 或开发人员本机；平台只做报告接收、归属校验、解析与展示，不做构建/部署/发布，不复用也不替代客户 CICD
- OBS 为华为 OBS(S3 兼容)，本地磁盘兜底(配置开关 skill.storage.mode=obs|local)
- 【v1.1】流程为 11 阶段（v2.0 合并为 8 阶段）：**「需求上传」为前置动作/入口（非阶段）**；「特性与用户故事生成」阶段(skillCode=feature_story_generation, humanGate=true)位于「需规评审」后
- 【v1.1】feature_story_generation 的 outputSchema 必含 features[] 与 userStories[]；产物落 feature/user_story 表，source∈{AI_GENERATED,MANUAL_EDITED}；支持**在线增删改**（见 `05` §6.4）
- 【v1.1】需求组织容器由「批次」改为「需求计划(RequirementPlan)」；需求计划 1—N 需求(增量填充)，需求状态独立流转
- 【v2.0】流程为 **8 阶段**（需求级）+ 特性级 12/13；合并阶段 `code_gen_review`/`unit_test_verify`/`api_case_test` 由 **AutoLoopOrchestrator** 自闭环编排（`生成→评审/执行→判定→重试→阻断`），**无人工卡点**　⚠️ v3.1 澄清：序列中的「执行」已移出平台，现为「生成 → 评审 → 校验外部报告 → 判定」，报告未到不计重试轮次（§A3.4.1a）。
- 【v2.0】合并阶段**内层两个 skillCode 成对**：`code_gen`+`code_review`、`unit_test_gen`+`unit_test_verify`、`api_case_gen`+`api_test`；`MergedStageEnum` 承载合并状态
- 【v2.0】自闭环重试上限三级可配置：`autoloop.max-retry.default=3` > `autoloop.max-retry.{stage}` > `Requirement.autoloopMaxRetry`（需求单级优先）
- 【v2.0】重试超限或门禁不通过 → **`BLOCKED` 阻断**（写 `StageBlockRecord`）；人工处置 `BlockActionEnum={FORCE_PASS,RETRY,TERMINATE}`；**FORCE_PASS 建议角色=需求管理员，放行原因必填**
- 【v2.0】合并阶段产出**文件级明细** `ArtifactResult`（文件名/指标/详情/用例数/覆盖率/通过率/passed/retryRound）；达标聚合=故事下所有文件 `passed=true` → 「达标」
- 【v2.0】`AutoLoopOrchestrator`（语义级修复重试）与 `AiGateway`（网络级/结构校验重试）为**两层**不同机制，互不重叠
- 【v1.2】「需求上传」为入口动作（非阶段），`StageEnum` 不含 `requirement_upload`；8 阶段编号见 A3.1
- 【v1.2】在线编辑与文档导出：`spec_writing` 的需规、`feasibility_review` 的人工评审内容支持**富文本在线编辑（HTML）**并导出 Word/Markdown（详见 `05`）
- 【v3.0】**Skill 配置侧 `stage` 保持 11 阶段（`SkillStageEnum`，不随流程合并为 8）**，以区分「生成 Skill」与「评审 Skill」；**流程展示侧为 8 阶段（`MergedStageEnum`）**，二者由 **`MergedStageSkillMapping` 静态映射**衔接（如 ⑤ → [`CODE_GENERATE`,`CODE_REVIEW`]），启动时**做一致性校验**（见 §A3.1.1）
- 【v3.0】**同阶段（11 阶段粒度）仅一个「默认启用」Skill**（`isDefault=true` + `enabled=true` 唯一）；DB 兜底用**唯一虚拟列** `default_stage_key = IF(is_default=1, stage, NULL)` + UNIQUE 索引（GoldenDB/MySQL 兼容）；设为默认时**事务内**清同阶段其他默认 + **Redis 分布式锁** `skill:default:{stage}`（见 §A2.7）
- 【v3.0】**Skill 删除前置校验引用**：若为阶段默认 / 被 `SkillBinding` 绑定 / 有 `SkillExecutionLog` → **拒绝（409 + 引用清单）**，引导改为「停用」而非删除（见 §A2.8）
- 【v3.0】**Skill 管理列表按 11 阶段分组返回**（`GET /skills/grouped`，固定 11 组，含 `stageType`（`GENERATE`/`REVIEW`/`GENERAL`）与 `mergedStage` 归属）；Skill **阶段拖拽**走 `PUT /skills/{id}/stage`、同阶段排序走 `PUT /skills/{id}/stage/reorder`
- 【v3.0】**Skill 管理相关接口权限点**（`skill:list/create/update/delete/bind-stage/set-default/enable/read`）统一 `@PreAuthorize` 校验，且 **`Skill 管理` 菜单仅平台管理员可见**（后端 + 前端双重控制，见 `02` §4.19）
- 【v3.0】`Skill` 实体新增 `isDefault`（同阶段唯一默认）与 `sort`（拖拽排序）；Flyway 迁移随 `02` **`V8__rbac_skill_stage.sql`**（幂等 + 回滚 `U8__*.sql`）
```

---

## 附：本文件交付物

| 交付物 | 状态 |
| --- | --- |
| Skill 定义与元数据模型（A1，含 feasibility_review + **feature_story_generation** 两个 SKILL.md 示例 + ER 图；**v3.0**：`stage` 保持 **11 阶段**/`+is_default`/`+sort`） | ✅ |
| Skill 存储与加载机制（A2，OBS 上传/加载/版本/离线 + **v3.0 §A2.6 按 11 阶段分组** + **§A2.7 同阶段唯一默认唯一约束** + **§A2.8 增删改/阶段拖拽接口**） | ✅ |
| Skill 编排引擎（A3，**流程 8 阶段**映射 + **§A3.1.1 8↔11 映射表（★）** + 特性级 12/13 + 时序图 + 状态机 + **§A3.4 AutoLoopOrchestrator 自闭环编排/阻断处置**） | ✅ |
| 测试报告接收与校验设计（A4，**v3.1 平台不执行**：报告接收+归属校验+JaCoCo/Surefire 解析+三态门禁 + 接收侧安全约束 S1–S8 + 接口测试方案改为「平台生成用例、客户侧执行、平台只接收结果」） | ✅ |
| 人工卡点设计（A5，**3 处人工卡点（需求级）+ 2 处特性级** + 流转 + 阻断处置） | ✅ |
| 任务分解（Part B，第二迭代 7 任务 + v1.2 依赖 T13/T17 + v2.0 T18 自闭环 + **v3.0 T31 Skill 管理增删改/11 阶段拖拽**） | ✅ |
| **关联：RBAC 权限模型（`02-架构设计.md` §4.19/§4.20 + §5.7 Skill 11 阶段）** | ✅ |
| **关联：在线编辑与文档导出（`05-在线编辑与文档导出设计.md`）** | ✅ |
