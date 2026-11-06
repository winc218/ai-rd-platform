# 11 阶段 AI Skill 开源资源清单与选型评价

> 适用范围：需求端到端 AI 研发交付平台（内网部署 / 银行研发部门）
> 检索来源：GitHub 公开仓库 + skills 聚合站（skills.rest / claudskills / skillselion 等）
> 检索时间：2026-10-06
> 结论先行：**开源社区已有可直接复用的成熟 Skill，但没有任何一个"端到端 11 阶段全覆盖"的现成方案**。建议策略是「**Per-stage 精选 + 统一改造为平台 SKILL.md 规范**」，而不是整包引入。

---

## 0. 结论速览（TL;DR）

| 判定 | 说明 |
|------|------|
| **最推荐整包参考** | `obra/superpowers`（24.7w★，MIT，SDLC 全流程方法论，可拆解出多个阶段的可复用 Prompt） |
| **最推荐单点复用** | `CodiumAI cover-agent`（覆盖率驱动单测生成）、`guanqiao/ut-agent`（Java 单测 + JaCoCo 迭代）、`anthropics/claude-code` code-review（官方代码评审） |
| **Coverage 空白区** | **需求可行性评审打分**、**接口测试报告生成**——无现成高质量 Skill，需自研 |
| **License 合规** | 主力候选均为 MIT/Apache-2.0，商用 OK；须逐仓库核对，避免引入 GPL 传染 |
| **内网可用性** | 全部为纯 Prompt/Markdown 包，零外部运行时依赖，**天然适合内网离线部署**（仅需把 prompt 中的模型 API 换成客户内网模型） |
| **改造工作量** | 每个 Skill 需做 3 件事：① 抽出 Prompt 模板 ② 加 YAML front-matter（skillCode/version/stage）③ 输出改为平台 JSON Schema |

**11 阶段资源丰度热力图**：

```
①需求可行性评审    ░░░░░░░░░░  空白（0 个对口 Skill）→ 自研
②需求规格生成      ████████░░  丰富（4+ 个 SRS Skill）
③需求规格评审      ████░░░░░░  偏少（多为通用 checklist）
④特性/用户故事生成  █████████░  极丰富（5+ 个）
⑤代码生成          █████████░  极丰富（superpowers 系）
⑥代码评审          ████████░░  丰富（官方 + 社区）
⑦单元测试生成      ██████████  极丰富（覆盖率驱动型最成熟）
⑧单元测试评审      ███░░░░░░░  偏少（并入 ⑦ 的产出评审）
⑨接口案例生成      ███████░░░  较丰富（OpenAPI 驱动）
⑩接口测试          ██████░░░░  中等（多为 TS/Python 框架）
⑪测试报告生成      ████░░░░░░  偏少（多为 CI 质量门禁报告）
```

---

## 1. ① 需求可行性评审（Feasibility Review）

**平台定位**：业务上传需求说明书 → AI 输出「总分 / P0未闭环 / P1未闭环 + 三档结论（≥80可研发 / 60-79可研发介入 / <60暂不建议）」。

### 检索结果

| 资源 | 仓库 | 星标 | 评价 |
|------|------|------|------|
| *（无直接对口）* | — | — | 社区没有"银行式评分卡"评审 Skill |

### 评价

> **❗ 这是 11 个阶段中唯一完全空白的环节，必须自研。**

社区的评审类 Skill 全部聚焦**代码评审**（PR Review），没有任何一个面向"**需求说明书质量打分**"。原因：评分卡（80/60 三档、P0/P1 未闭环项）是**银行内部强业务规则**，不具备通用性，开源社区自然不会产出。

**自研建议**：
- 直接复用平台上已实现的 `FeasibilityReviewSkill.java` 结构（`AiGateway.feasibilityReview()` + `buildPrompt()` 拼装 SYSTEM_PROMPT + 评分规则 + JSON 结构约束）。
- 可借鉴 `srs-documenter` 的 **gap analysis 清单法**（用 checklist 识别缺失输入/输出/边界/接口不确定性），把「未闭环项」自动映射为 P0/P1。
- 评分维度的 Prompt 参考：完整性 / 可测试性 / 边界清晰度 / 非功能需求(性能安全) / 依赖明确性。

---

## 2. ② 需求规格说明书生成（SRS Generation）

**平台定位**：需求通过后调用「需规编写 Skill」生成 Markdown 需规（有模板按模板，无则默认）。

### 检索结果

| # | 资源 | 仓库 / 来源 | 核心能力 | 评价 |
|---|------|------------|---------|------|
| 1 | **srs** (ejoongseok) | `ejoongseok/claude-settings` → `skills/srs` | PRD→SRS，含 gap analysis + 针对新功能/变更需求两种模式（变更含 AS-IS 上下文） | ⭐⭐⭐⭐ **最贴近平台需求**。明确支持"变更需求 AS-IS 上下文"，与平台"存量项目辅助"定位完全吻合；有迭代追问机制 |
| 2 | **srs-documenter** | `dnsnamdang/hrm-claude-config` | 从代码/设计文档/业务规则反推 SRS | ⭐⭐⭐ 适合"存量项目反推需规"场景，含 scripts 资源 |
| 3 | **srs-documentation** (ComeOnOliver) | `ComeOnOliver/skillshub` | 遵循 **IEEE 830** 标准的规范 SRS 文档 | ⭐⭐⭐ 标准 compliant 是亮点，适合追求规范性；单 SKILL.md，改造轻 |
| 4 | **srs-generation** (ClaudSkills) | `claudskills.com/skills/srs-generation` | 遵循 **IEEE 830 + ISO/IEC/IEEE 29148 + Amazon 技术规范**，输出唯一 ID / 验收标准 / 用例 / CRUD 矩阵 / **需求追溯矩阵** | ⭐⭐⭐⭐⭐ **最强候选**。唯一自带「追溯矩阵 + 唯一 ID + 可测试性」的 Skill，与平台 §4.4 编号规则、§4C 追溯矩阵设计**天然对齐** |

### 评价

> **✅ 该阶段资源丰富，可直接引入并改造。**

**选型建议**：以 **#4 srs-generation** 为主（追溯矩阵 + 唯一 ID 是刚需），**#1 srs** 为辅（补"变更需求 AS-IS"能力），融合二者 Prompt。

**改造点**：
- 注入平台编号规则 `REQ-{planCode}-{seq}` 强制约束（覆盖原 Skill 的 ID 生成逻辑）。
- 输出目标改为 **平台 Markdown 需规模板**；有上传模板时走占位符填充分支（复用 `05-在线编辑与文档导出设计.md` 中 POI/Apache POI 方案）。
- 追加 JSON Schema 校验层，保证结构化输出可被 `SkillOrchestrator` 消费。

---

## 3. ③ 需求规格评审（SRS Review）

**平台定位**：开发人员评审需规 → 通过则进入下一阶段，不通过则**打回重新生成**。

### 检索结果

| 资源 | 来源 | 核心能力 | 评价 |
|------|------|---------|------|
| **review-or-optimize-agent-skill** | `eugenelim/agent-ready-repo` | 评审 agent skill 本身的 checklist 方法论（激活条件/输出/边界/依赖/脚本） | ⭐⭐ 方法可借鉴，但对象是"Skill"不是"需规" |
| **quality-gate** (terraphim) | `terraphim/terraphim-skills` | **需求追溯性 + 验收标准**的证据链评审，映射每个需求到验证证据 | ⭐⭐⭐ **思路最可复用**。它把"需求 → 验证证据"做映射，正是需规评审要的"是否可测试/可追溯" |
| 通用 PR-Review checklist 类 | 多来源 | 「unhappy path 优先」「测试当声明不当证明」等评审心法 | ⭐⭐ 可提炼为评审 Prompt 的 system 提示 |

### 评价

> **⚠️ 社区无"需规评审专用 Skill"，但可快速拼装。** 原因：需规评审是"文档质量 + 可测试性 + 可追溯性"三合一判断，社区更倾向做代码 PR 评审。

**自研建议**（工作量小，1~2 天）：
- Reviewer Prompt = ②阶段 SRS 的「逆向校验」：检查是否含唯一 ID、验收标准是否可测（Given-When-Then）、是否存在未澄清项。
- 复用 **quality-gate** 的"需求↔证据映射"思想：逐条判断"该需求能否被单测/接口测试覆盖"。
- 复用平台 `AutoLoopOrchestrator`：评审不通过 → 自动携评审意见回到 ② 重生成（最多 N 轮）→ 超限 `BLOCKED` 人工介入。

---

## 4. ④ 特性与用户故事生成（Feature / User Story Generation）

**平台定位**：需求 → AI 生成特性清单 + 用户故事（含验收条件 AC）。

### 检索结果

| # | 资源 | 仓库 | 核心能力 | 评价 |
|---|------|------|---------|------|
| 1 | **user-stories** (stefanomartiradonna) | `stefanomartiradonna/claude-skills` | **3C 框架 + INVEST 校验**，输出 title/role description/design link + 4-6 条可测 AC | ⭐⭐⭐⭐ AC 数量与质量好 |
| 2 | **user-story-generator** | `majiayu000/claude-skill-registry` | 交互式 Q&A 抽取 + **2-8 故事拆解 + INVEST 自动校验(<50分自动修复)** + **故事点自动估算** + YAML/MD 双输出 + GitHub 集成 | ⭐⭐⭐⭐⭐ **最强候选**。自带「故事点估算」——与平台"故事点 AI 估后计划会修改"**完全对齐**；163★，含脚本 |
| 3 | **x-story-create** | `edercnj/ia-dev-environment` | Feature markdown → 1-N Story，用 `--epic-id` 绑定，**继承 RNF（非功能需求）** | ⭐⭐⭐⭐ "特性→故事"的层级绑定 + RNF 继承，与平台"特性/故事编号关联"强相关 |
| 4 | **agile-product-owner** | `davila7/claude-code-templates` | Python `UserStoryGenerator`，INVEST + 4 personas + **sprint 容量规划 + velocity 追踪** | ⭐⭐⭐⭐ 有代码脚本，工程化程度高（30.5k★ 母仓库） |
| 5 | **user-stories-skill** (felipereisdev) | `felipereisdev/user-stories-skill` | 分析代码库 → 2-4 小时原子故事 + 依赖排序 + JSON/Gherkin 双输出 | ⭐⭐⭐⭐ **依赖排序**对"实现顺序"有用 |

### 评价

> **✅✅ 本阶段资源最丰富、成熟度最高，可直接引入。**

**选型建议**：**#2 user-story-generator** 为主干（含故事点估算 + 自动校验修复），**#3 x-story-create** 补"特性→故事层级 + RNF 继承"，**#1 user-stories** 补 3C/INVEST 的 Prompt 措辞。

**改造点**：
- 强制平台编号：特性 `F-{reqCode}-{seq}`、故事 `US-{featureCode}-{seq}`。
- AC 输出改为**只保留「澄清确认」两态**（对齐平台 §4.5 最新设计，取消原验收状态流转）。
- 故事点估算结果输出为**建议值**（默认 3 点），标注"计划会可修改"。
- 输出需含 `任务模板 ID`（平台设计要求），需扩展 Prompt。

---

## 5. ⑤ 代码生成（Code Generation）

**平台定位**：开发评审通过后调用代码开发 Skill（存量 Java + Spring 项目）。

### 检索结果

| 资源 | 仓库 | 星标 | 核心能力 | 评价 |
|------|------|------|---------|------|
| **superpowers** | `obra/superpowers` | ~247K | **完整 SDLC 方法论**：brainstorming → writing-plans(2-5min 粒度任务) → subagent-driven-development → TDD(RED-GREEN-REFACTOR 铁律) → code-review → finishing-branch。14 个 SKILL.md，MIT | ⭐⭐⭐⭐⭐ **事实标准**。""writing-plans" 输出"精确文件路径 + 验证步骤"，正是平台"任务列表 → 代码"的中间层 |
| **claude-code-templates** | `davila7/claude-code-templates` | 30.5K | 大量开发类 Skill 模板合集 | ⭐⭐⭐⭐ 可作 Prompt 素材库 |
| **jeffallan/claude-skills** | `jeffallan/claude-skills` | — | 65 个 fullstack skills（含 Jira/Confluence 集成） | ⭐⭐⭐ 技术栈覆盖广 |
| **ComposioHQ/awesome-claude-skills** | `ComposioHQ/awesome-claude-skills` | — | 精选高质量合集 | ⭐⭐⭐ 索引型资源，用于找漏 |
| **superpowers-zh** | `jnMetaCode/superpowers-zh` | — | superpowers **全中文翻译** + 本地化增强，MIT | ⭐⭐⭐⭐ **中文团队直接可用**，降低改造量 |

### 评价

> **✅ 资源极丰富，但需注意：代码生成≠直接套用**。

**关键判断**：superpowers 面向 **Claude Code / Cursor 等本地 Agent**，其"代码生成"依赖 Agent 能**读写文件系统 + 执行 shell**。平台若走「**AI 网关 + Skill 编排**」路线（仅调 Chat Completions），无法直接复用其执行能力，**只能抽取其方法论与 Prompt**。

**两条路线**：
- **路线 A（推荐，轻）**：抽取 superpowers 的 `writing-plans` + `test-driven-development` 的**规则性 Prompt**（Iron Law + red flags 表），注入平台代码生成 Skill 的 system prompt，输出「代码文件清单 + 实现要点」供人工/CICD 落地。
- **路线 B（重）**：集成类似 opencode / Claude Code 的执行 Agent（客户已反馈"员工本机可装 opencode"），让它直连 GitLab 建分支提交 MR —— 与平台"内部 GitLab 自动建分支提交 MR"需求天然契合。

---

## 6. ⑥ 代码评审（Code Review）

**平台定位**：合并进「代码生成评审」（平台最新设计：⑤⑥⑦ 合并为 AI 自闭环 + 阻断）。

### 检索结果

| 资源 | 仓库 | 核心能力 | 评价 |
|------|------|---------|------|
| **anthropics/claude-code**（官方 plugin） | `anthropics/claude-code` | 官方 code-review plugin，含审查维度与严重度分级 | ⭐⭐⭐⭐⭐ **官方出品，质量最稳**，含"critical 阻断"分级思想 |
| **gjoranv/claude-review-skills** | `gjoranv/claude-review-skills` | 评审类 skills 集合 | ⭐⭐⭐⭐ 社区精选 |
| **EveryInc/compound-engineering-plugin** | `EveryInc/compound-engineering-plugin` | 工程化评审流程 | ⭐⭐⭐ 可参考 |
| **superpowers / requesting-code-review** | `obra/superpowers` | 独立 subagent 评审 + **两阶段审查（先规格符合性，再代码质量）+ 按严重度分级，critical 阻断** | ⭐⭐⭐⭐⭐ **与平台"阻断"机制完全对齐** |

### 评价

> **✅ 资源丰富，且"严重度分级 + 阻断"思想与平台 `AutoLoopOrchestrator` 的 `BLOCKED` 机制天然契合。**

**选型建议**：以 **superpowers 的 `requesting-code-review`** 为方法论主干（两阶段审查），叠加 **anthropic 官方 plugin** 的审查维度清单。

**改造点**：评审输出必须为平台 JSON Schema（issue 列表 + severity + 是否阻断），以驱动 `AutoLoopOrchestrator` 的自动修复重试 / 阻断判定。

---

## 7. ⑦ 单元测试生成（Unit Test Generation）★ 成熟度最高

**平台定位**：单测生成评审，门禁 **行覆盖率 ≥90%、分支覆盖率 100%**，JaCoCo 采集。

### 检索结果

| # | 资源 | 仓库 | 核心能力 | 评价 |
|---|------|------|---------|------|
| 1 | **cover-agent** (CodiumAI) | `CodiumAI/cover-agent`（`ThiagoBarradas/cover-agent` 为 fork） | **覆盖率驱动**单测生成：跑 JaCoCo → 找未覆盖行/分支 → 定向生成 → 复测迭代 | ⭐⭐⭐⭐⭐ **最对口**。原生支持 Java + JaCoCo，"覆盖率迭代"正是平台 90%/100% 门禁的实现范式 |
| 2 | **ut-agent** | `guanqiao/ut-agent` | Java 单测生成 + **JaCoCo 覆盖率迭代** + 自动修复编译错误 | ⭐⭐⭐⭐⭐ **Java 专精**，与平台技术栈（Java 17+Maven）完全一致 |
| 3 | **Code Coverage Agent** | `spring-ai-community/agent-client` | Spring Boot 项目：JaCoCo 基线 → AI 生成 → 复测，**三相执行（Setup/Execute/Evaluate）+ fail-fast 校验** | ⭐⭐⭐⭐⭐ **Spring 官方社区出品**，含 Maven/JaCoCo 插件配置与 Prompt 模板，架构可直接借鉴 |
| 4 | **JAIPilot CLI** | `JAIPilot/jaipilot-cli` | 本地 CLI：并行批量生成 + **干净全量套件校验 + JaCoCo 新鲜报告** + 默认 80% 阈值 + SonarQube 集成 | ⭐⭐⭐⭐⭐ **工程成熟度最高**，有"覆盖率敏感命令跑干净全量套件"的严谨设计 |
| 5 | **AutoTestLab** | `VassilisDrouzas/AutoTestLab` | LLM 生成 + **javac 编译校验 + 自动修复 + JaCoCo 覆盖率评估**，支持 few-shot/zero-shot | ⭐⭐⭐⭐ 研究型，评估框架完整 |
| 6 | **copilot 100% coverage 工作流** | `blog.tannerb.dev`（方法论） | 单 Prompt 让 Copilot 生成 JUnit5 测试 → 跑 → 看 JaCoCo 报告验证 100% | ⭐⭐⭐ 纯方法论，参考"业务语义测试优于覆盖率测试"的 Prompt 心法 |
| 7 | **GraalVM Oracle Labs 实践** | `ShiftMag` 报道 | 静态分析 + JaCoCo 反馈 + PGO 三反馈环，1000+ 库达 90% 覆盖率 | ⭐⭐⭐⭐⭐ **方法论天花板**：把"未覆盖调用点"喂回 Agent 迭代，logback 5.7%→100% |

### 评价

> **✅✅✅ 本阶段是全 11 阶段中最成熟、最可直接落地的环节。**

**关键洞察**：单测生成已形成**成熟范式**——`跑覆盖率 → 定位未覆盖行/分支 → 定向生成 → 复测 → 迭代`。这恰好就是平台的需求（90%/100% 门禁）。

**选型建议（组合拳）**：
- **#2 ut-agent + #3 spring-ai-community Code Coverage Agent** 为直接复用主干（Java/Spring + JaCoCo 双语境一致）。
- **#1 cover-agent** 的迭代算法作参考。
- **#7 Oracle Labs 的"反馈环 + checkpoint"** 作方法论升级参考（尤其"覆盖不到时要求 Agent 说明原因"，与平台"阻断需人工放行"呼应）。

**⚠️ 内网注意**：这些工具多数以 **CLI/脚本**形态存在，需评估是"平台内 `mvn test`（客户反馈已接受）"还是"集成到内网 Agent"。平台的**轻量执行器（仅 `mvn test` + JaCoCo 采集，命令白名单/沙箱/超时/禁网）**设计与此高度匹配。

**100% 分支覆盖的可行性**：⚠️ 需在 PRD 中标注——分支覆盖率 100% 在含 `catch`/防御分支的代码上极难自动达成，建议保留"人工豁免 + 说明"通道（可借鉴 JAIPilot 的"不可覆盖说明"机制）。

---

## 8. ⑧ 单元测试评审（Unit Test Review）

**平台定位**：单测生成后的评审（平台设计为⑤⑥⑦ AI 自闭环的一环）。

### 检索结果

| 资源 | 来源 | 评价 |
|------|------|------|
| *（无专用 Skill）* | — | 社区无"单测评审"独立 Skill |
| **devagentstack 评审 checklist** | `devagentstack.com` | ⭐⭐⭐⭐ **"把测试当声明不当证明"**——识破"self-fulfilling test"（测试只是复述实现）的方法论，正是单测评审的核心痛点 |

### 评价

> **⚠️ 无现成 Skill，但方法论清晰，自研成本低。**

**自研 Prompt 核心**（从社区心法提炼）：
1. **是否自证式测试**（测试只是 mirror 实现，无边界/异常用例）；
2. **是否 mock 掉了真实风险**（如生产 bug 在重试逻辑，测试却 mock 了一个永远成功的响应）；
3. **是否只有 happy path**（缺边界/异常/权限/超时）；
4. **断言是否有意义**（`assertNotNull` ≠ 验证行为）。

与平台门禁的结合：评审除了覆盖率数字，还应校验"**测试是否真正保护了需求不变量**"，输出可并入 ⑦ 的评审报告。

---

## 9. ⑨ 接口案例生成（API Test Case Generation）

**平台定位**：接口案例生成 + 接口测试，门禁 **接口覆盖率 100%**。

### 检索结果

| # | 资源 | 仓库 | 核心能力 | 评价 |
|---|------|------|---------|------|
| 1 | **automated-test-case-generation** | `ductoanoxo/Agent_SQL` | **OpenAPI/Swagger + 源码** → Happy/Edge/Negative 三类用例，输出 Markdown/JSON，可转 pytest+httpx | ⭐⭐⭐⭐ **用例分类法（Happy/Edge/Negative）最标准**，正好覆盖接口覆盖率所需的路径枚举 |
| 2 | **api-automation-agent** | `TestCraft-App/api-automation-agent`（fork `shonsukee`/`jai2033shankar`） | OpenAPI/Postman → **TypeScript+Mocha 自动化框架**，含"框架状态增量生成" | ⭐⭐⭐⭐ 工程完整（可执行框架），但技术栈是 TS，与平台 Java 后端需转换 |
| 3 | **A40QAIAgent** | `enginSacan/A40QAIAgent` | Swagger 解析 → AI 生成用例 → **转 Rest Assured (Java) 可执行测试 + 运行报告** | ⭐⭐⭐⭐⭐ **Java 栈！Rest Assured + JUnit5**，与平台技术栈完全匹配，含"仅生成/仅运行/限端点"开关 |
| 4 | **Agent_SQL** 等 | — | 从 DB schema 推导接口用例 | ⭐⭐⭐ 参考 |

### 评价

> **✅ 资源较丰富，且 #3 填补了"Java 栈"的关键缺口。**

**选型建议**：
- **用例生成层**：**#1 automated-test-case-generation** 的三分类法（Happy/Edge/Negative）作为 Prompt 骨架，保证接口覆盖率路径枚举完整。
- **执行层**：**#3 A40QAIAgent** 的 **Rest Assured (Java)** 路线 —— 与平台"Java 后端 + 内网 `mvn`"一致，避免引入 TS 栈。

**关键结合点**：接口覆盖率 100% 需要"**端点全覆盖 + 参数组合覆盖**"。建议用 OpenAPI spec 自动枚举端点（#1/#2 均支持），再用三分类法为每端点生成用例，形成"接口覆盖率"度量口径。

---

## 10. ⑩ 接口测试（API Testing）

**平台定位**：接口测试执行 + 覆盖率采集。

### 检索结果

| 资源 | 仓库 | 评价 |
|------|------|------|
| **api-automation-agent** | `TestCraft-App/api-automation-agent` | ⭐⭐⭐⭐ 生成即执行，含详细报告与断言 |
| **A40QAIAgent** | `enginSacan/A40QAIAgent` | ⭐⭐⭐⭐⭐ Java 栈，Rest Assured 执行 + 结果报告 |
| **llm-eval-agent-app** | `K11-Software-Solutions/llm-eval-agent-app` | ⭐⭐⭐ PR 级质量门禁 + **置信度评分 + 只追加审计日志**，审计思路可借鉴 |

### 评价

> **✅ 与 ⑨ 高度重叠，通常共用同一套 Skill（生成即执行）。**

**注意点**：
- 接口测试的"覆盖率"定义需明确：是**端点覆盖率**（多少 API 被调用）还是**响应分支覆盖率**？平台 PRD 需固化口径。
- 报告需输出 **JUnit XML / JSON** 便于平台解析入库（社区工具多支持 JUnit 格式，#3 原生支持）。

---

## 11. ⑪ 测试报告生成（Test Report Generation）

**平台定位**：汇总生成测试案例 + 测试报告。

### 检索结果

| # | 资源 | 仓库 | 核心能力 | 评价 |
|---|------|------|---------|------|
| 1 | **quality-gate** (terraphim) | `terraphim/terraphim-skills` | **把变更/PR 转为 go/no-go 决策**，汇总 code review + 静态分析 + 安全 + 性能 + **需求追溯性 + 验收测试**证据链 | ⭐⭐⭐⭐⭐ **最对口**。它是唯一把"需求↔证据"和"多源质量信号"汇总成报告+改进行动的 Skill |
| 2 | **quality-gate-agent** | `sharonyao1127/quality-gate-agent` | 风险评分 + 影响面 + 回归范围 + **PR-ready 质量门禁评论** + **LLM-as-a-Judge 评分报告质量** | ⭐⭐⭐⭐⭐ **技术最先进**：确定性规则 + LLM 混合决策、可解释性、**离线 fallback**（无 API key 时走确定性 mock）——与平台"Mock 兜底"设计高度一致 |
| 3 | **AI Quality Pilot** | `siriChiu/quality-assurance-AI-system-testing` | **确定性优先**的 QA 闭环：证据优先报告（契约哈希/断言结果/stdout/时长），四轴真值模型（workflow/outcome/gate/health） | ⭐⭐⭐⭐⭐ **架构思想顶级**："LLM 产出候选，确定性引擎掌握真值"，完美契合银行"AI 不能直接判 PASS"的合规诉求 |
| 4 | **LLM 质量门禁论文/CI 集成** | `ijecs.in` / TestMu | CI 层质量门禁 + JUnit 输出 + **阈值校准（高于噪声底）** | ⭐⭐⭐ 方法论参考（如何避免门禁 flaky） |

### 评价

> **✅ 有一个宝藏 Skill (#1)，且 #2/#3 的架构思想**极具借鉴价值**。**

**选型建议**：
- **直接复用**：**#1 quality-gate** —— 它的"**需求→验证证据**映射 + 集中式质量门禁报告"就是平台 ⑪ 阶段要的东西，且天然衔接平台的**需求追溯矩阵**（§4C）。
- **架构借鉴**：**#3 AI Quality Pilot 的"确定性优先"四轴真值模型**——强烈建议平台采纳其**「AI 出候选 + 确定性引擎判真值 + 人工闸门」**分层。这直接回应银行最核心的合规担忧：*AI 不能凭"看起来对"就宣布通过*。
- **工程借鉴**：**#2 quality-gate-agent 的离线 fallback + LLM-as-a-Judge**——前者对齐平台 Mock 模式，后者可用于评估报告质量。

---

## 12. 综合选型矩阵（决策用）

| 阶段 | 首选资源 | 备选 | 改造工作量 | 成熟度 | 建议动作 |
|------|---------|------|-----------|--------|---------|
| ① 需求可行性评审 | **无（自研）** | — | 中（已有原型） | — | 沿用平台已有实现 + 借鉴 gap-analysis |
| ② 需规生成 | `claudskills/srs-generation` | `ejoongseok/srs` | 小 | 高 | **引入**，注入编号规则 + 模板分支 |
| ③ 需规评审 | 自研（借鉴 terraphim quality-gate） | — | 小 | 中 | **自研**，复用 AutoLoop 打回机制 |
| ④ 特性/故事生成 | `majiayu000/user-story-generator` | `edercnj/x-story-create` | 小 | 高 | **引入**，改 AC 双态 + 编号 |
| ⑤ 代码生成 | `obra/superpowers`（方法论） | opencode 集成 | 中 | 高 | **抽 Prompt**，视是否走执行 Agent 定路线 |
| ⑥ 代码评审 | `anthropics/claude-code` + superpowers | `gjoranv/claude-review-skills` | 小 | 高 | **引入**，输出 JSON 驱动阻断 |
| ⑦ 单测生成 | `guanqiao/ut-agent` + `spring-ai-community` | `CodiumAI/cover-agent`、JAIPilot | 中 | **极高** | **引入**，绑定平台执行器 |
| ⑧ 单测评审 | 自研（借鉴 devagentstack） | — | 小 | 低 | **自研**，并入 ⑦ 评审报告 |
| ⑨ 接口案例生成 | `ductoanoxo` 三分类 + `enginSacan/A40QAIAgent` | `TestCraft-App/api-automation-agent` | 中 | 中高 | **引入**，Java/Rest Assured 路线 |
| ⑩ 接口测试 | 同 ⑨（生成即执行） | — | 小 | 中 | **共用**，固化覆盖率口径 |
| ⑪ 测试报告生成 | `terraphim/terraphim-skills` quality-gate | `sharonyao1127/quality-gate-agent` | 中 | 中高 | **引入** + 采纳确定性引擎架构 |

---

## 13. 合规与内网部署评估（银行场景关键）

| 维度 | 结论 |
|------|------|
| **License** | 候选主力（superpowers、srs-generation、user-story-generator、quality-gate、cover-agent）均为 **MIT / Apache-2.0**，可商用、可修改、可内网私有化。⚠️ 引入前需逐仓库核对 LICENSE 文件，避免 GPL/AGPL 传染 |
| **网络依赖** | 全部为 **Markdown/SKILL.md + 少量 Python 脚本**，无强制 SaaS 依赖。**天然适配内网离线** |
| **模型依赖** | 多数默认走 OpenAI/Anthropic API → 内网需替换为**客户内网模型的 OpenAI 兼容端点**（平台 `AiGateway` 已抽象此层） |
| **执行依赖** | 涉及"执行"的（cover-agent/ut-agent/JAIPilot）需 Node/Python 运行时 → 内网需评估可安装性；平台轻量执行器方案（仅 `mvn test`）可规避 |
| **数据出境** | 纯本地 Skill 无数据出境风险；**但需审查 Skill 脚本是否含遥测/回传**（如 install.sh 的版本检查）——建议引入前做安全审计 |

**⚠️ 强制动作**：任何 Skill 引入前，走**安全审计流程**（审查 SKILL.md + scripts/ + assets/，排查外联、文件系统越权、凭据读取等）。

---

## 14. 平台落地建议（三步走）

### Step 1 — 立即可用（1~2 周）
引入**成熟度高、改造小**的 4 个：② srs-generation、④ user-story-generator、⑥ 官方 code-review、⑦ ut-agent/spring-ai Code Coverage Agent。
→ 直接产生可演示的价值。

### Step 2 — 补齐自研（1~2 周）
自研 ① 需求评审（平台已有）、③ 需规评审、⑧ 单测评审。
→ 这三个是**银行强业务规则**，开源无对口，反而**是平台的差异化壁垒**。

### Step 3 — 架构升级（持续）
采纳 **AI Quality Pilot 的"确定性优先"分层** + **quality-gate-agent 的离线 fallback**。
→ 把平台升级为「**AI 出候选 → 确定性引擎判真值 → 人工卡点放行**」，直接回应银行合规。

---

## 15. 统一的 Skill 改造规范（所有引入 Skill 执行此三步）

```
原始 Skill (社区)  →  平台 SKILL.md  →  OBS 存储
```

1. **抽出 Prompt 骨架**：把社区 Skill 的 SKILL.md 正文提炼为「SYSTEM_PROMPT 模板 + 变量占位」。
2. **加 YAML front-matter**：
   ```yaml
   ---
   skillCode: REQ_SPEC_GEN          # 唯一编码
   skillName: 需求规格说明书生成
   version: 1.0.0
   stage: 2                          # 绑定 11 阶段之一
   type: GENERATE                    # GENERATE | REVIEW
   outputSchema: ReqSpecResult       # 平台 JSON Schema 名
   sourceRepo: https://github.com/...
   license: MIT
   ---
   ```
3. **输出改为平台 JSON Schema**：所有 Skill 输出必须带 `{ "status": "...", "score": ..., "payload": {...}, "issues": [...] }` 结构，供 `SkillOrchestrator` / `AutoLoopOrchestrator` 消费。

最后上传至 OBS `skills/{skillCode}/{version}/SKILL.md`，在「Skill 管理」页绑定阶段 + 设为默认。

---

## 附录 A：核心仓库索引

| 仓库 | 星标 | License | 覆盖阶段 |
|------|------|---------|---------|
| `obra/superpowers` | ~247K | MIT | ⑤⑥（+全流程方法论） |
| `jnMetaCode/superpowers-zh` | — | MIT | ⑤⑥（中文版） |
| `anthropics/claude-code` | — | 官方 | ⑥ |
| `davila7/claude-code-templates` | 30.5K | — | ④⑤ |
| `guanqiao/ut-agent` | — | — | ⑦ |
| `CodiumAI/cover-agent` | — | — | ⑦ |
| `spring-ai-community/agent-client` | — | — | ⑦（Spring 官方社区） |
| `JAIPilot/jaipilot-cli` | — | — | ⑦ |
| `VassilisDrouzas/AutoTestLab` | — | — | ⑦ |
| `TestCraft-App/api-automation-agent` | — | — | ⑨⑩ |
| `enginSacan/A40QAIAgent` | — | — | ⑨⑩（Java） |
| `terraphim/terraphim-skills` | — | — | ⑪（+③） |
| `sharonyao1127/quality-gate-agent` | — | — | ⑪ |
| `siriChiu/quality-assurance-AI-system-testing` | — | MIT | ⑪（架构） |
| `ejoongseok/claude-settings` | — | — | ② |
| `majiayu000/claude-skill-registry` | 163★ | — | ④ |
| `edercnj/ia-dev-environment` | — | — | ④ |
| `stefanomartiradonna/claude-skills` | — | — | ④ |
| `felipereisdev/user-stories-skill` | — | MIT | ④ |
| `eugenelim/agent-ready-repo` | — | — | ③ |

## 附录 B：Skill 聚合站（找漏用）

- `ComposioHQ/awesome-claude-skills` — 精选合集
- `BehiSecc/awesome-claude-skills` — 社区贡献型
- `VoltAgent/awesome-claude-skills` — 自动化工具集成
- `travisvn/awesome-claude-skills` — 多领域适配
- `mrgoonie/claudekit-skills` — .claude/skills 集合
- `huggingface/skills` — AI 领域深度优化
- skills.rest / claudskills.com / skillselion.com / eliteai.tools — 在线索引（含 SKILL.md 全文预览）
