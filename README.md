# 需求端到端 AI 研发交付平台（v1.2）

> 面向银行/金融机构研发部门的「需求端到端 AI 研发交付平台」：需求从上传、AI 评审、需规、特性故事拆解、代码/单测/接口自闭环、测试报告，到提测（特性级 12/13 阶段）、迭代、投产归档的**全生命周期 AI 化流转与质量门禁管控**。平台定位 = **AI 能力调度 + 人工卡点管控**，不替代客户既有 CICD（仅清单导出/导入衔接）。

> **本轮（v1.2.1，截至 2026-11-21 06:09）的账**：`3a01dc3..622a591` 共 **243 个提交、295 个文件、+44948 −1193**（180 新增 / 114 修改 / 1 删除）。这一轮的主题不是「加功能」，而是**把「算出来了没人接」的值接上、把门禁的侧门堵掉**：17 处同型缺陷（值被 `||`、默认值、类型装不下、不存在的配置键扔掉），后端全量 **1009 run / 0 failures / 6 skipped**，前端 11 个契约脚本 **995 条断言 0 失败**。
> 逐条落点见 [`docs/v1.2.1-更新列表-2026-11-15.md`](docs/v1.2.1-更新列表-2026-11-15.md)（154 行），问题项与教训见 [`docs/v1.2.1-变更纪要-2026-11-15.md`](docs/v1.2.1-变更纪要-2026-11-15.md)（529 行）。**两份文档里每个数字都带复核时点，引用时必须连时点一起引。**

## 技术栈

| 层 | 选型 |
| --- | --- |
| 后端 | Java 17 + Spring Boot 3.2.x + Maven（pom `maven.compiler.release=17`） |
| 前端 | React 18 + Vite + TypeScript + Ant Design 5 + npm（`package-lock.json` 锁定） |
| 数据库 | 默认 **H2（MySQL 兼容模式）** 开箱即跑；GoldenDB/MySQL profile 切换；Flyway（MySQL 语法） |
| 缓存 | Redis 6.x 外部化，未配置降级内存缓存 |
| 对象存储 | 三选一：**local**（默认，本地磁盘兜底）/ **obs**（华为 OBS，**原生 SDK `esdk-obs-java`，与行内一致**）/ **s3**（标准 S3 兼容端点，OkHttp + SigV4，零 SDK） |
| AI 网关 | 双模式：**Mock（默认，全链路拟真）** / **OpenAI 兼容真实模型**（v1.2，DeepSeek 等）；按阶段路由见 `AiStagePolicy` |
| 认证授权 | JWT + BCrypt + **RBAC（菜单级 + 按钮级，预设 5 角色 + 自定义角色）** |
| 文档导出 | Apache POI（Excel 9 列 / docx 占位符填充）、Freemarker（投产 HTML 双版本） |

## 项目共识（2026-11-14 确立，移交必读）

> 以下三条是团队与业务方共同确认的**长期约定**，不是某一轮的实施细节。跨 Agent/跨人交接时，这三条优先级高于任何单轮计划。

### 共识一：正式发布前，H2 数据必须可持久化

> ⚠️ **2026-11-21 实测更正（先读这段，再读下面的原文）**：下面这段 2026-11-14 的结论在**这台机器上不成立**。同一台机器上实测：全新的 H2 file 库**第一次打开能写**，**第二次打开同一文件必报 `The database is read only ... [90097-224]`**，`ACCESS_MODE_DATA=rw`、`FILE_LOCK=NO/NONE`、拷到别的目录全部无效；而 Java 层 `RandomAccessFile(rw)`、`FileChannel.open(WRITE)`、`tryLock()`、实际写字节+truncate **全部成功**，H2 自身 trace 显示 `database: opened` 之后直接抛只读、**没有任何 IOException** —— 所以**不是文件权限，也不是库文件损坏**。
>
> 直接后果：把 `spring.datasource.url` 改成 `file:` 模式后 `java -jar` **直接从 8080 起不来**（Flyway 写 `flyway_schema_history` 失败 → `flywayInitializer` → Tomcat 不启动）。也就是说，**「改配置换持久化」这条路在本机是把『重启丢配置』换成了『重启根本起不来』**。
>
> **本机当前口径（唯一可用）**：命令行覆盖回内存库 +
> `DB_CLOSE_DELAY=-1`，代价是每次重启手工重建模型配置（脚本见 `tools/tmp/bootstrap8080.ps1`）：
> ```
> --spring.datasource.url=jdbc:h2:mem:aird;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1
> ```
> 换到客户环境（正式发布）仍按下面的 GoldenDB/MySQL profile 走；**H2 file 这一条在换机器前不要依赖**。

**背景**：仓库默认 `spring.datasource.url` 是 `jdbc:h2:mem:aird`（内存库），进程退出即清空。演示方便，但**每次重启模型配置、上传的 Skill、登录 token、跑过的需求全部丢失**，验收和试用都得重建环境。

**结论（已实测，2026-11-14）**：本平台**可以用 H2 file 模式持久化，无需改一行代码**，只靠 `SPRING_DATASOURCE_URL` 环境变量指向文件即可。

```bash
# 已验证可用的启动方式（Windows）
set SPRING_DATASOURCE_URL=jdbc:h2:file:C:/path/to/data/aird;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE
set AI_DEFAULT_MOCK=false
java -Djava.io.tmpdir=<工作区>/tmp -jar ai-rd-platform-1.0.0.jar
```

实测记录（final15 jar，md5 `5df49f39dde94e0c34a390586c1b5f91`）：

| 步骤 | 结果 |
|---|---|
| 首次启动 | 生成 `aird.mv.db`（610,304 B），Flyway 迁移 + DataInitializer 灌种子（5 用户 / 2 计划 / 10 需求 / 11 Skill） |
| 写入标记数据 | `POST /api/v1/model-configs` 建 `PERSIST-MARKER`（id `370800009465856`） |
| 杀进程后**用同一 db 文件**重启 | 登录 200；`/model-configs` 仍为 `['Mock 内置模型（演示）', 'PERSIST-MARKER']`；`/requirements` 8 条；`/skills` 11 个 |
| DataInitializer 二次执行 | 日志「仓库数 3 -> 3，需求数 0，新增仓库 0」，**空库守卫生效，没有重复插种子** |

关键实现事实（改这块前必读）：

- 空库守卫在 `backend/src/main/java/com/bank/aird/init/DataInitializer.java:215`：`if (userRepository.count() > 0) return;` —— 有用户就跳过全量种子，只跑幂等补齐（演示用户 Git 身份、演示仓库、ReqRepoLink）。所以**file 模式下重启不会重复灌数据**。
- `DB_CLOSE_DELAY=-1` 只对 `mem` 模式有意义（保持内存库不随最后一个连接关闭），file 模式**不要带**这个参数。
- 库类型判定在 `backend/src/main/java/com/bank/aird/service/SystemConfigService.java:125`（`lower.contains("jdbc:h2")`），file 与 mem 走同一分支，行为一致。
- 测试侧 `backend/src/test/resources/application-test.yml` **不含 jdbc 配置**，继承主 `application.yml` 的内存库，所以单测的行为不受影响（2026-11-14 全量 691 条）。

**上线口径**：正式发布（生产/预生产）仍按《切换到 GoldenDB》一节走 MySQL/GoldenDB profile，H2 file 只是**试用/演示/验收**期的持久化方案。选 H2 file 时注意：

- **单实例独占**：同一 db 文件不能被两个 JVM 同时打开（未开 `AUTO_SERVER`）。多实例会报文件锁。
- **数据目录必须落在持久盘或容器卷上**：容器内可写层随容器销毁。把 `file:` 指到容器临时层，等于换了个地方重演「重启就丢」。K8s 用 PVC，`docker run` 用 `-v aird-data:/var/lib/aird`，虚拟机用独立数据盘；目录要预建并给运行用户写权限。那条 `MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE` 必须与内存库那串一字不差，少一个 Flyway 建表的大小写语义就变，启动直接失败。
- **备份**：停机后直接拷 `aird.mv.db` 即可；热备需 `BACKUP TO` 语句。
- **忘记密码的代价**：用户表在库里，`DataInitializer` 只在空库时灌种子，**库非空时不会重置 admin 密码**。需要清库重来时手动删 `aird.mv.db`。

### 共识二：真实验证固定使用 `winc218/ai-rd-e2e-trial-20261109`

**背景**：真实端到端验证需要一个可写的、隔离的代码仓库作为 ④「关联仓库」/⑤ 代码生成 / ⑪ 提测的落点。用平台自身的仓库做验证会污染历史。

**约定**：凡用户要求「真实验证 / 端到端跑一遍 / 实测平台全流程」，**一律使用**：

```
https://github.com/winc218/ai-rd-e2e-trial-20261109
```

不要临时新建仓库、不要用 `ai-rd-platform` 自身、不要用其他历史仓库。

该仓库现状（2026-11-14 核对）：**public**，默认分支 `main`，内含隔离测试项目骨架 —— Java 17 + Spring Boot 3.2.5 + Maven + JUnit 5 / MockMvc / JaCoCo，`curl http://localhost:8080/api/health` 应返回 `{"status":"UP"}`。仓库 README 明确声明「仅用于 E2E 测试与平台能力验证，不得用于生产环境，不含真实客户数据/凭据」。

本地也有同源材料：`docs/e2e-trial-20261109/`（需求原文、11 个阶段 Skill、上一轮试用报告）。

### 共识三：真实验证要跑「真需求、真仓库、真代码、真报告」

**背景**：历史验证里最容易出问题的一环，是用 Mock 或手工伪造的数据把流程「走通」，看起来全绿，实际没验证到真实链路。

**约定**：用户要求真实验证时，按下面口径执行。

1. **自行创造一个银行内需求**——真实的银行业务场景（不是 `test-001` 这类占位），能落进仓库骨架的业务范围。写清业务背景、角色、流程、异常分支、验收标准。
2. **完成全流程验证**，至少覆盖：
   - **真实挂载仓库**：④ 门禁关联上述 e2e 仓库（不是 `mock://`）
   - **真实生成代码**：⑤ 代码生成产出落到仓库路径，能编译
   - **真实生产案例**：需求 → 需规 → 特性/故事 → 代码/单测/接口 → 测试报告，链路各阶段产物齐全且可追溯
   - 各阶段走**真实模型**（`mode=REAL`），Mock 阶段必须如实标注，不得笼统说「已真实接入」
3. **配置缺失时的处理顺序**：
   - 第一步：自己寻找可用的真实场景或数据补齐（例如缺测试数据就从公开脱敏数据构造、缺仓库就在 e2e 仓库里创建）
   - 第二步：**确实找不到**，向用户明确说明缺什么、需要他提供什么
   - **红线**：不得擅自用 Mock / 硬编码 / 伪造数据把流程「跑通」后声称验证完成

这条是**防自欺**条款：宁可报告「第 X 阶段因缺少 Y 无法真实验证」，也不能交付一份看起来完整、实则模拟的报告。

## 快速启动（本地开发）

> 本节是速查版；**完整的启动与部署口径（含前置环境、8080 出页面原理、服务器部署、故障排查）见下文《启动与部署（Maven）》**。

前置：JDK 17+（17/21 均可）、Maven 3.9+、Node 18+、npm 9+（随 Node 自带）。

> **想直接访问 `http://localhost:8080/` 看完整页面**（单端口同时提供前端与接口）时，必须先构建前端产物，
> 否则 `static/` 为空、访问 8080 是 404 或白页：
> `cd frontend && npm ci --include=dev && npm run build`。详见《启动与部署（Maven）》第 2、3 节。
> 若只是开发前端，可跳过这一步，用下面的「启动前端」跑 5173 热更新。

**1. 启动后端（零配置，不需要任何环境变量）**

```bash
cd backend
mvn spring-boot:run          # 默认 8080 端口（SERVER_PORT 可覆盖），直接可跑
```

已打包好的 jar 同样零配置：

```bash
java -jar aird-app-1.0.0.jar   # 或 backend/target/ai-rd-platform-1.0.0.jar
```

> **无需 `SPRING_PROFILES_ACTIVE=dev`、无需任何 `AES_KEY_REF`**：`application.yml` 里配了
> `spring.profiles.default: dev`，未显式指定 profile 时后端自动按 `dev` 运行（内置开发密钥）。
> 这是「默认值」而非「强制值」——一旦你显式设置 `SPRING_PROFILES_ACTIVE`（如 `prod`、`mysql`），
> 默认值立即失效，不会被覆盖。
>
> - **本地自用 / POC / 内部演示**：就这样跑，不用管密钥（详见《（可选）凭据加密密钥 AES_KEY_REF》）。
> - **生产/内网**：**必须显式** `SPRING_PROFILES_ACTIVE=prod`（或其他非 `dev`/`test`/`local` 值）并注入
>   `CREDENTIAL_AES_KEY_REF` + `AES_KEY_REF`；否则按安全设计 **fail-closed 拒绝启动**——这是刻意设计，不要改代码绕过。
> - 想看 `dev` profile 是否生效：启动日志里会有
>   `凭据加密当前使用内置开发兜底密钥（非生产！profile=dev）`。
>
> ⚠️ **安全提示**：`dev` 内置密钥是**硬编码在源码里的公开字符串**，拿到源码的人都能解开用它加密的密文。
> 「自用能跑」与「安全存储真实 GitLab PAT」是两件事——真要放真实 PAT，请按《（可选）凭据加密密钥》自己生成一把。

- 默认 **H2（MySQL mode）**，Flyway 自动建表（V1 全量 Schema + V2 RBAC 初始化 + V3 测试报告表 + **V11 仓库/代码生成增量（18 表 + RBAC 权限点）** + **V12 MR approve 去重** + **V13 AI 解析质量字段** + V14 Skill 时间戳 + V15 系统管理菜单扁平化 + V16 打回流程与生成版本化 + V17 打回权限点与状态列宽 + V18 报告确认权归 QA + V19 菜单按业务顺流排序 + V20 数据清除 + V21 审计日志分页索引 + **V22 审计动作检索索引**；**当前版本 v22，共 15 个脚本**），`DataInitializer` 自动写入演示数据，零外部依赖。
- H2 控制台：**已默认关闭**（`spring.h2.console.enabled=false` + SecurityConfig `requestMatchers("/h2-console/**").denyAll()` 双保险；匿名访问返回 404、已登录返回 403）。需要本地排查数据时，**只在本机**把 `application-dev.yml` 的 `enabled` 临时改为 `true`，仅用 `127.0.0.1` 访问，用完立即改回 `false`；**严禁**在对外入口（反代端口/容器映射端口）上开启。

**2. 启动前端**

```bash
cd frontend
npm ci --include=dev         # 按 package-lock.json 精确安装（推荐）；无 lock 时用 npm install
npm run dev                  # 默认 5173，代理 /api → 8080（VITE_API_TARGET 可覆盖）
```

访问 `http://localhost:5173`。

**3. 编译 / 测试 / 构建**

```bash
cd backend && mvn test    # 1009 个单测（2026-11-21 06:09 实测：1009 run / 0 failures / 0 errors / 6 skipped / BUILD SUCCESS，Total time 01:09 min）

# 本机（Windows + 受限环境）必须加 -Dmaven.repo.local 与 -DargLine，否则跑不起来：
#   mvn -B test -Dmaven.repo.local=<工作区>\.m2\repository \
#       "-DargLine=-javaagent:<工作区>\.m2\repository\net\bytebuddy\byte-buddy-agent\1.14.13\byte-buddy-agent-1.14.13.jar"
# 加 argLine 的原因：不加时 226 个用例报 MockMaker 初始化失败。
cd frontend && npm run typecheck && npm run build
```

## v1.2 版本说明（2026-11-13）：真实 AI 接入

> **一句话**：把 v1.1 的「Mock 拟真全链路」换成**可切换的真实模型链路**，并且**真实/演示必须一眼可辨、可事后核验**。
> 验收结论见 [`docs/v1.2-验收报告.md`](docs/v1.2-验收报告.md)，部署口径见 [`docs/v1.2-部署手册.md`](docs/v1.2-部署手册.md)，本轮改动清单见 [`docs/v1.2-本轮更新清单.md`](docs/v1.2-本轮更新清单.md)。

**双模式网关（`AiGateway` 门面 + `AiClient` 协议客户端）**

| 层 | 说明 |
|---|---|
| `AiGateway` | 5 个业务方法（`review` / `spec` / `specReview` / `featureStories` / `fileResults` / `testReport`），签名与 `MockAiService` 对齐；调用方只改类型名 |
| `AiGatewayRouter` | `@Primary`，运行时按 `AiMode` 路由，管理员停用模型配置**即时生效、不重启** |
| `AiStagePolicy` | **阶段白名单 = 路由 + 徽标唯一真源**。本批真实：①②③④⑪；⑤⑥⑦⑧⑨⑩ 仍走 Mock 并在页面如实标注 |
| `AiRunRecorder` | 每次调用落 `skill_execution_log`：模型名、prompt/completion tokens、耗时、finishReason、parseLevel、aiMode、errorCode |
| `AiErrorSanitizer` | 回包与日志脱敏（`sk-*`、`Bearer *`、`api_key` 键值、超 1200 字截断），**脱敏后仍保留 `HTTP 503` 这类状态码** |

**为什么 ⑤⑥⑦⑧⑨⑩ 还是 Mock（有意为之，不是遗漏）**

`RealAiGateway.fileResults` 的**评审步骤解析契约未完成**——模型返回的文件级结果里 `passed` 字段不稳定，解析链会降到 L5 并 fail-closed 抛异常，任务直接失败。此阶段真实化属第三批。按本名单路由后这些阶段在 REAL 模式下走 `MockAiGateway`，**可用**，且徽标会如实标注。

**三个「一眼可见」的位置**

1. **页头徽标**：真实 = `真实 AI · deepseek-flash`（中性蓝）；混合 = `真实 AI（部分阶段仍为演示：⑤⑥⑦⑧⑨⑩）`（警示色，编号动态）；Mock = `演示生成器 · 当前全链路为拟真产出`（灰）。值只认后端 `aiMode`，前端不硬编码。
2. **产物签名条**：评审 / 需规 / 特性故事 / 测试报告四处面板顶部，真实模式固定五要素 `模型 · 耗时 · 输入/输出 token · Skill@版本 · 时间`；Mock 时同一位置写明「内容为拟真产出，非真实模型生成」。
3. **执行留痕卡**：需求详情内按阶段列出上述字段 + 状态 + 错误码；`GET /api/v1/ai/executions?requirementId=…` 可查，审计日志可按动作筛到 AI 真实调用。

**失败不伪造成功（三条硬规则，实测成立）**

| 规则 | 实现 |
|---|---|
| 失败不写成成功 | 真实调用异常一律抛错（502 解析失败 / 503 不可用），任务置 `FAILED`，需求状态**不推进** |
| 失败不静默回落 Mock | 无自动降级路径；模式仍是 `REAL`，徽标不变 |
| 失败需人工介入 | 页面给出可重试入口 + 错误文案（含 `HTTP xxx` 原文） |

**解析失败也留痕（本轮修复）**：`RealAiGateway` 的解析失败分支改为**先写入失败留痕、再抛异常**，写入走 `REQUIRES_NEW` 独立事务，外层业务事务回滚不会连带撤销。修复前「接口报 502，但 `/ai/executions` 查不到这次调用」，事后无从排查。

**AI 多级容错解析链（沿用 v1.1）**：L1 直接解析 → L2 代码块 → L3 首尾截取 → L4 字段级正则 → L5 人工校验；**L4/L5 必须在确认前勾选「已人工复核」**（前端先拦一次，后端 409 兜底）。

**验收数字**：`mvn clean test` **406/0/0**（v1.1.1 基线 307，v1.2 首轮 393，修正轮 +13）；12 条 DoD 11 通过 + 1 部分覆盖（八类失败场景**实测 7 类全 PASS、103 条断言 0 失败**，第 7 类源码无对应文案判为不可构造）；三档布局 **113/113**；G0 密钥边界通过（`apiKeyEnc` 不再出网，页面只显示 `已配置/未配置`）。

**修正轮（2026-11-14）：留痕可核验、分页口径修正**

首轮验收后补测八类失败场景时，暴露出四个「测得出来但看不出来」的问题，已修：

| 问题 | 现象 | 修法 |
|---|---|---|
| 失败留痕缺四列 | 解析失败的行 `modelName` / `promptTokens` / `completionTokens` / `finishReason` 全为 null，事后无法判断是哪次调用、花了多少 token | `AiRunRecorder` 加可空 `AiRunMeta` 入参，解析失败分支把已有响应元信息带进去 |
| 失败原因读不到 | 错误原文只躺在 `execResultJson` 里，卡片上只能看到枚举名 | `AiExecutionVO` 加 `errorMessage`（additive，不改既有字段语义） |
| `total` 不是本页条件口径 | `stage=REQUIREMENT_REVIEW` 查出 2 条却 `total=25`，翻到第 2 页是空的 | 过滤下沉到仓库层 `findByRequirementIdAndStageAndAiMode`，`total` 与 `records` 同口径 |
| 部分错误文案不含状态码 | 401/403/404/429/400 的文案查不到原始 HTTP 状态码，只在服务端日志里 | `classify()` 四组分支文案补 `（HTTP <status>）`；`AiErrorCode` 不动，`AiErrorSanitizer` 一行不改 |

**四列口径按三档验收，不能笼统写「都验了」**：`prose-l5`（模型回合法信封但正文不是约定结构）四列**有值**，是唯一验证点；`empty-output`（正文为空）四列 **null 属已知实现缺口**——响应体里有 `model`/`usage`/`finish_reason`，但 `parseSuccess` 在 `content` 为空时先抛异常、没构造 `AiResponse`，要补得让异常携带元信息，记第三批；其余 5 类（鉴权/限流/上游 5xx/超时/响应非 JSON）异常抛出时还没有响应对象，**按设计为 null**。脚本已把三档固化成断言，未来补上缺口时 `empty-output` 那条会从「必须全 null」变红，提醒改回「必须有值」。

**演示账号与演示数据不变**，见下节。真实模型接入步骤见 [`docs/v1.2-部署手册.md`](docs/v1.2-部署手册.md)。

## v1.1 版本说明（2026-11-08）

> **版本与产物命名**：源码 `pom.xml` 仍为 `1.0.0`，`build-all` 产物是 `backend/target/ai-rd-platform-1.0.0.jar`；对外交付包重命名为 `_delivery/ai-rd-platform-1.1.0.jar`（版本/构建时间以 `manifest` 为准），两者是同一份代码。

**界面与交互（B 方案 + 可折叠侧边栏）**

- **左侧导航可折叠**：展开 224 px（图标 + 文字）/ 收起 64 px（仅图标），**默认展开**；用户选择记入 `localStorage`，路由切换不丢失；**≤1280 自动收起**；收起态图标带 tooltip，Tab/Enter 可操作。
- **顶栏**：面包屑 + 全局搜索；筛选区收敛为单行。
- **需求详情**：左侧竖向阶段轨（210 px）+ 主内容 + 右侧上下文栏（260/300 px）；阶段流转完成后内容自动跟随（手动点阶段轨可锁定查看历史，下次流转自动恢复跟随）。
- **工作台**：待办按角色/阶段分组；**提测管理**支持批量操作；**审计日志**支持需求编号/名称、动作、时间范围三条件检索。
- **④ 门禁**：详情页内「快速关联仓库」右侧抽屉，人工指定即自动确认，无需跳转「仓库与交付设定」。

**分辨率与缩放适配**

| 视口 | 布局行为 |
|---|---|
| 2560×1440 | 内容壳 1920 居中，横向 padding 40；表格宽 **1840**；表头 44 / 行高 60；详情右栏 300 |
| 2048×1152（2K 125% 等效） | 表格宽 **1760**；表头 44 / 行高 60；右栏 300 |
| 1920×1080 | 表格宽 **1632**；表头 37 / 行高 55；右栏 260 |
| 1440×900 / 1280×720 | padding 20；表格按内容自适应，**无横向溢出** |

- 上表为**侧栏展开（默认）**下的实测；收起 64 px 后内容区加宽，2048 档表格由 1760 → 1920（+160 px），2560 档仍受 1920 内容壳约束。
- ≥1920 起：正文/表单/代码生成配置卡最大宽 **1400** 居中，表格铺满；**字号不随分辨率放大**。
- **推荐 2560×1440（2K）100% 缩放**，或 **1920×1080 100% 缩放**；125% 缩放等效 2048，可用但表格比 2K 少 80 px；不建议低于 1280 宽或高于 125% 缩放（表格会出现横向滚动）。

**验收结论**（详见 [`docs/v1.1-验收报告.md`](docs/v1.1-验收报告.md)）：`mvn clean test` **307/0/0**、Flyway **V22**、五档布局 **114/114**、断点 25ms 采样 0 次滚动条闪、E2E **25/25**、A1/A2 **18/18**、A3/B1/B2 **11/11**、折叠菜单 **8/8**。部署见 [`docs/v1.1-部署手册.md`](docs/v1.1-部署手册.md)。

## 演示账号（密码均为 `123456`）

| 账号 | 姓名 | 角色 | 关键权限 |
| --- | --- | --- | --- |
| `admin` | 安平台 | 平台管理员 | 全部权限（Skill/模板/系统管理仅其可见） |
| `reqm` | 许清楚 | 需求管理员 | ①④卡点确认、阻断放行/终止、投产/迭代/提测 |
| `dev` | 张开发 | 开发人员 | ③卡点确认、需规评审、故事编辑 |
| `qa` | 王测试 | QA | ⑧报告确认、提测/UAT、阻断重试 |
| `biz` | 李业务 | 业务需求提出人 | 上传需求、更新说明书、补充材料 |

## 演示路径（推荐顺序）

1. **登录** → 各角色登录后菜单按权限渲染（`admin` 可见 Skill/模板/系统管理，其他人不可见）；左侧导航可折叠（224/64），顶栏有面包屑与全局搜索。
2. **我的待办**：按角色/阶段分组聚合卡点待办（需求管理员看到 ①④ 确认 + 阻断处置，开发看到 ③；QA 看到 ⑧ 报告确认）。
3. **需求管理**：在办/已归档标签页、按需求计划分组/平铺切换（视图记忆）、里程碑 <5 天红色预警、「上传需求」。
4. **需求详情**（核心）：左侧竖向阶段轨（210 px，节点点击联动、卡点标记、内容自动跟随）+ 主内容 + 右侧上下文栏；右上角 4 个确认按钮（角色不符置灰，越权 403）；① AI 评审（评分/P0P1/三档/意见/建议/澄清问题）+ 人工评审富文本 + 导出评审文档；③ 需规在线编辑 + 导出（有 docx 模板→占位符填充，无→Markdown）；④ 特性/故事两张清单 + 牵头人下拉 + 故事点/任务模板ID 编辑 + AC 澄清 + 导出 Excel 9 列，未关联仓库时页内「快速关联仓库」抽屉补链并自动确认；⑤⑥⑦ 自闭环文件级结果（指标同行左右对齐、⑤ 点击文件名展开详情且只展开一个、故事「达标」聚合）；阻断后可 放行（必填原因）/重试/终止；⑧ 测试报告 Markdown 在线查看，确认完成全流程 → 自动跳提测管理页。
5. **提测管理**：特性级列表 + 待提测/已提测/UAT完成筛选 + 支持批量提测；固定操作列（提测常显、「更多」收其余动作）。
6. **迭代管理**：新建迭代、产品 Backlog 拉入（留痕）、故事清单 7 列、点「当前所处阶段」跳需求详情、点名称展开 AC 验收确认（未全澄清置灰）。
7. **投产计划**：三层级勾选加入（级联+置灰规则、故事全局唯一）、逐项 × 移除（hover 显示）、状态列直接推进、导出 HTML 双版本（草稿=开发确认版 / 已确认=业务确认版「实施单元」术语）。
8. **Skill 管理**（admin）：11 阶段分组看板、上传 SKILL.md、设默认（同组唯一）、拖拽/下拉改绑定阶段、删除引用校验。
9. **模板管理**（admin）：两类分页签上传、设默认。
10. **系统管理**（admin）：用户管理（分配角色/启停/重置密码）、角色管理（预设 5 + 自定义 + 权限树勾选）、菜单权限树、AI 模型配置、**审计日志**（三条件检索）、数据维护、数据库状态。

## 演示数据

2 个需求计划（PLAN2026001/002）、10 条需求覆盖全部阶段（卡点①③④⑧、阻断示例「小微企业贷款线上审批」2 轮重试后阻断、已完成×2、已归档×2）、里程碑预警示例（1/2/3 天后）、2 个迭代（含 Backlog 与迁移留痕）、2 个投产计划（草稿 + 已确认，验证双版本导出）、11 个内置默认 Skill、2 个内置默认模板、Mock 模型配置。

## 启动与部署（Maven）

### 0. 打包方式对比（先选定一条命令）

**产物形态（下面四种方式完全一致）**：**单个 jar**（约 94MB），内含 `BOOT-INF/classes/static/`；`java -jar` 起来后**单进程、单端口 8080** 同时提供页面与接口——**前端后端不再分开部署**。

| 方式 | 命令 | 需要 node | 适用 |
| --- | --- | --- | --- |
| **一键脚本（推荐）** | `./build-all.sh` / `build-all.bat` | 是 | 有 node 的构建机/开发机；带前置检查（JDK/node 版本）与**产物自检**（jar 内是否有页面、hash 是否一致） |
| **纯 Maven 一体化** | `mvn clean package -Pwith-frontend` | 是（用系统 node，**不下载**） | 只想要一条 maven 命令，不想记脚本 |
| **预构建 dist** | `npm run build` 后 `mvn clean package` | 是（分两步） | 前端已由独立流水线构建好 `frontend/dist` |
| **下载 node 版** | `mvn clean package -Pwith-frontend-dl` | 否（自动下载 node，**需外网**） | 构建机没有 node 但能访问 nodejs.org |

- **只改了后端时更快**：`./build-all.sh --skip-frontend`（Windows：`build-all.bat -SkipFrontend`）跳过前端构建，直接复用现成的 `frontend/dist` 打包。
- **离线机器友好**：`build-all.sh` / `build-all.bat` 在安装依赖前会先判断——若 `node_modules` 已存在且 `npm ls --depth=0` 通过（exit 0），则**直接复用、跳过安装**（打印「复用已有依赖」）；否则才走 `npm ci` → 失败回退 `npm install`。这样完全离线、只靠预置 `node_modules` 的机器不会因为 `npm ci` 先删依赖而把可用环境弄坏。
- `-Pwith-frontend` 只是**调用系统已安装的 node/npm**（绝不下载 node），因此适配「已装 node、但不能上外网」的行内构建机与开发机；`-Pwith-frontend-dl` 会去 nodejs.org **下载 node 发行版**，**行内无外网时不要用**。
- 不带任何 profile 时行为不变：只把现成的 `../frontend/dist` 拷进 jar，完全不碰 node/npm；`-Dskip.frontend.copy=true` 仍可整体跳过拷贝。

> 运行方式统一为「本机用 Maven 启动」：前端构建产物（`frontend/dist`）在构建期被 `maven-resources-plugin` 拷进 `target/classes/static`，由 Spring Boot 在 **8080 单端口**同时对外提供页面与接口。`axios` 的 `baseURL='/api/v1'` 本就是相对路径，天然同源，因此**不需要任何跨域配置**。

### 1. 前置环境

| 依赖 | 版本要求 | 何时需要 |
| --- | --- | --- |
| JDK | **17 或 21（必须）** | 编译与运行都要（`pom.xml` 中 `maven.compiler.release=17`） |
| Maven | 3.9+ | 编译、打包、`mvn spring-boot:run` |
| Node.js / npm | Node 18+（建议 20，npm 随 Node 自带） | **仅构建前端产物时需要**；只运行已有 jar 时不需要 |
| 浏览器 | Chrome / Edge 近两年版本 | 访问页面 |

#### 1.1 先跑一次环境自检（强烈建议）

```bash
./check-env.sh       # Linux / macOS
```
```bat
check-env.bat        rem Windows（双击或 cmd 中执行）
```

自检输出 `[OK] / [WARN] / [FAIL]` 三类结论，最后给汇总与退出码（有 `FAIL` 返回 1）。检查项：

| 检查 | 为什么重要 |
| --- | --- |
| `java` 主版本 ≥ 17 | 低于 17 会报「无效的目标发行版: -release」 |
| **`mvn -v` 里实际生效的 JDK** | **最容易踩的坑**：`java -version` 是 21，但 `mvn` 可能因为 `JAVA_HOME`、`~/.mavenrc` 或 IDE 内置 Maven 而仍用 JDK 8，编译照样失败 |
| Maven 版本 | 建议 3.9+ |
| node / npm 版本与 registry | 只影响前端构建；离线机器靠预置 `node_modules` 时也会提示 |
| 端口 8080 / 5173 | 被占用会导致启动失败，脚本会列出占用进程 PID |
| `frontend/dist`、`backend/target/*.jar`、`node_modules` | 判断能否直接跑、还是需要先构建 |
| 磁盘可用空间 | 构建约需 1.5GB |

> 只跑现成 jar 的接收方，只需关注第 1、2 项和端口 8080；node 相关项出现 `[WARN]` 属正常。

### 2. 首次启动（三步）

> 只想要「一条命令出内含前端的单个 jar」：见上面 §0（`./build-all.sh` 或 `mvn clean package -Pwith-frontend`）。下面三步是手动 / 开发态的分步方式。

```bash
# ① 构建前端产物（只需首次，或前端代码变更后重跑）
cd frontend && npm ci --include=dev && npm run build && cd ..

# ② 启动后端（零配置，直接跑；无需 SPRING_PROFILES_ACTIVE=dev）
cd backend && mvn spring-boot:run

# ③ 浏览器访问
http://localhost:8080/
```

- 默认 **H2（MySQL 兼容模式）**，Flyway 自动建表（V1 全量 Schema 起至 V22，共 15 个脚本），`DataInitializer` 自动写入演示数据，**零外部依赖**。
- H2 控制台：**已默认关闭**（`spring.h2.console.enabled=false` + `/h2-console/**` denyAll 双保险）。需要本地排查时**只在本机**临时开启并仅用 `127.0.0.1` 访问，用完立刻改回 `false`，**严禁**在对外入口上开启。
- 也可用一键脚本完成「构建前端 + 打包后端」：`./build-all.sh`（Linux/macOS）或 `build-all.bat`（Windows），产物为 `backend/target/ai-rd-platform-1.0.0.jar`。

### 3. 为什么访问 8080 就有页面

三个环节各管一段，缺一不可：

1. **产物进 jar**：`backend/pom.xml` 的 `maven-resources-plugin` 绑定 `generate-resources` 阶段，把 `../frontend/dist` 拷贝进 `target/classes/static`。所以 `mvn package` 出来的 jar 里自带页面（`BOOT-INF/classes/static/index.html`）。
2. **静态资源不被 401 拦截**：`SecurityConfig` 只对 `/api/**` 要求 `authenticated()`，`anyRequest()` 为 `permitAll()`，因此 `/`、`/assets/*.js` 等静态资源可匿名访问。
3. **刷新子路由不 404**：前端是 `BrowserRouter`（history 模式），`WebMvcConfig` 的 `PathResourceResolver` 把「无扩展名且非 `/api/**` 的 GET 请求」回退到 `classpath:/static/index.html`，因此直接刷新 `/requirements/123` 仍能正常打开。

> ⚠️ **最常见的坑**：**首次启动前若跳过第 ① 步**，`frontend/dist` 不存在 → jar 内 `static/` 为空 → 访问 8080 返回 **404 或空白页**。此时不要怀疑后端，先确认 `frontend/dist/index.html` 存在，再 `mvn clean package` 重来。

### 4. 前端开发模式（可选，热更新）

```bash
cd frontend && npm run dev     # 5173，vite 代理 /api → 8080（VITE_API_TARGET 可覆盖）
```

改前端时用这个更快（改完即刷新，无需重新打包）；**改完记得 `npm run build`**，让 8080 上的页面同步生效——8080 只认 `frontend/dist` 里的产物。

### 5. 服务器部署

- **开发 / 内网试用**：`mvn spring-boot:run` 即可，最省事（零配置，不需要任何环境变量）。
- **一条命令出交付物（含前端）**：`./build-all.sh`（Windows `build-all.bat`）或 `mvn clean package -Pwith-frontend`，产物 `backend/target/ai-rd-platform-1.0.0.jar` 已内含前端，`java -jar` 即完整系统（单进程单端口 8080，无需单独部署前端）。
- **正式一点**：先 `mvn clean package -DskipTests`，再 `java -jar target/ai-rd-platform-1.0.0.jar`。
- **照实说明局限**：`mvn spring-boot:run` 会 fork 一个子 JVM，不利于做系统服务托管（信号传递、日志收集、开机自启都不好管），**长期运行建议用 `java -jar` + systemd**：

```ini
# /etc/systemd/system/aird.service
[Unit]
Description=AI RD Platform
After=network.target

[Service]
Type=simple
User=aird
WorkingDirectory=/opt/aird
EnvironmentFile=/opt/aird/.env
Environment=SPRING_PROFILES_ACTIVE=mysql
Environment=CREDENTIAL_AES_KEY_REF=AES_KEY_REF
ExecStart=/usr/lib/jvm/jdk-17/bin/java -jar /opt/aird/ai-rd-platform-1.0.0.jar
Restart=on-failure
RestartSec=5
SuccessExitStatus=143

[Install]
WantedBy=multi-user.target
```

```bash
systemctl daemon-reload && systemctl enable --now aird
journalctl -u aird -f          # 看日志
```

- **生产环境变量**：沿用 `.env.example`。生产下这三项**必须注入/显式设置**——
  - `CREDENTIAL_AES_KEY_REF` + `AES_KEY_REF`（凭据加密密钥；缺失则按设计拒绝启动，fail-closed）
  - `GITLAB_WEBHOOK_SECRET`（缺失则 webhook 一律 403）
  - 连接 GoldenDB 时：`SPRING_PROFILES_ACTIVE=mysql` + `DB_HOST/DB_PORT/DB_NAME/DB_USERNAME/DB_PASSWORD`

### 6. 故障排查

| 现象 | 排查动作 |
| --- | --- |
| 访问 8080 是 404 / 白屏 | 前端产物没进 `target`：① 确认 `frontend/dist/index.html` 存在；② 确认 `mvn package` 时未加 `-Dskip.frontend.copy=true`；③ 执行 `mvn clean` 后重来（旧的 `target/classes` 会残留）。 |
| 启动报 `必须通过 AES_KEY_REF…` | 只会在**显式指定了非 dev/test/local profile** 时出现（安全 fail-closed，**不要改后端代码**）：本地去掉 `SPRING_PROFILES_ACTIVE` 即按默认 `dev` 运行；生产注入 `CREDENTIAL_AES_KEY_REF` + `AES_KEY_REF`。 |
| 刷新子路由 404（如 `/requirements/REQ-...`） | 检查 `WebMvcConfig` 的 `PathResourceResolver` fallback 是否生效（无扩展名且非 `/api/**` 的 GET 应回退到 `index.html`）。 |
| 接口 401 vs 403 | **未登录 / token 失效 = 401**（`SecurityConfig` 的 `authenticationEntryPoint` 统一输出 `{code:401,...}`，前端清 token 跳登录页）；**已登录但角色权限不足 = 403**。先看状态码再定位，另检查 `JWT_SECRET` 是否与签发时一致。 |
| 前端 5173 请求 502 | 后端没起来（8080 不通），或 `VITE_API_TARGET` 指向了错误地址。 |
| 启动报 `Migration of schema "public" ... failed` + `The database is read only; SQL statement: INSERT INTO "public"."flyway_schema_history" ... [90097-224]` | H2 **file** 模式在本机只读（见「共识一」的 2026-11-21 更正）。先把 `spring.datasource.url` 覆盖回内存库再启动；不要去改文件权限，实测那不是权限问题。 |
| 打包报 `Unable to rename '...ai-rd-platform-1.0.0.jar' to '...jar.original'` | **8080 还在跑、锁着 jar**。先停进程（`Stop-Process` 报 not running 但 `Get-Process` 仍能看到时，用 `taskkill /F /PID <pid>`）→ 备份旧 jar → 再打包 → 最后起新 jar。 |
| 打包成功但页面还是旧的 | 三个位置各查一遍 bundle 名：`frontend/dist/index.html`、jar 内 `BOOT-INF/classes/static/index.html`、`curl http://127.0.0.1:8080/` 实际下发。三处必须同一个 `index-XXXX.js`。**看 jar 的 mtime 不算证据**——本机验证过 `javap -p -c` 反编译 jar 内 class 才是硬判据。 |
| `mvn -Pwith-frontend` 报 `Cannot run program "npm"` | **分两种情况**：① 先确认 `npm -v` 能否执行——**Linux/macOS 报此错 = 没装 node 或 npm 不在 PATH**，装 Node 18+ 即可（此时加 `npm.cmd` 无效）；② **仅 Windows**：exec 有时找不到 `npm.cmd`，加参数 `-Dfrontend.npm.executable=npm.cmd`（即 `mvn clean package -Pwith-frontend -Dfrontend.npm.executable=npm.cmd`），或直接用 `build-all.bat`。<br>另：该错误前面会有较多 Java 堆栈，直接看最后的 `[ERROR] Failed to execute goal ...` 行即可 |
| `-Pwith-frontend` 卡在下载 node 发行版 | 你用错 profile 了：`with-frontend-dl` 才会下载 node（需外网）；行内请用 `with-frontend`（用系统 node）或 `./build-all.sh`。 |

## 交付包（瘦身打包）

开发工作区含 `node_modules`（211M）、`target`（94M）、验收截图、历史归档，整目录拷给对方既慢又脏——更严重的是会**夹带 `.env` 里的真实凭据**。用 `make-delivery` 一键裁出干净交付包。

### 包内容

只出一种包（**源码包**）：不含已构建的 jar——一体化打包已是一条 maven 命令（见上一章），让对方在行内自己构建，避免 jar 与源码版本不一致。

| 类型 | 内容 | 体积 | 适用 |
| --- | --- | --- | --- |
| **源码包** | 后端/前端源码 + 构建脚本（`build-all.sh/.bat`、`make-delivery.*`）+ 环境变量模板 | **tar.gz ≈ 500K / zip ≈ 800K** | 对方有构建能力（行内构建机，一条 `./build-all.sh` 或 `mvn clean package -Pwith-frontend` 出内含前端的单 jar） |

> 体积口径：**已完成构建的工作区 ≈ 300M**（`du -sh .`，含 `target` 的 94M fat jar、`node_modules` 的 4K 块对齐开销）→ 交付包 **tar.gz ≈ 500K、zip ≈ 800K**（两者内容完全一致，仅压缩格式不同）。

### 命令

```bash
# Linux / macOS
./make-delivery.sh                # 生成源码包
./make-delivery.sh --out /tmp/pkg # 自定义输出目录（默认 ./_delivery）
```

```bat
rem Windows（make-delivery.bat 只是入口，逻辑在 make-delivery.ps1）
make-delivery.bat
make-delivery.bat -Out D:\pkg
```

### 排除清单（与「为什么排除」）

| 排除项 | 理由 |
| --- | --- |
| `frontend/node_modules` | 211M，`npm ci` 可完整重建 |
| `backend/target` | 构建产物，`mvn package` 可完整重建 |
| `frontend/dist` | 构建时自动生成，且已打进 jar |
| `data/`、`backend/data/` | 运行期对象存储（含自动生成的 `SKILL.md`），启动时重建 |
| `screenshots/`、`_archive/` | 开发过程产物 |
| `.env` | **本地实际配置，含真实凭据，绝不外发**（`.env.example` 与 `.gitignore` 均保留） |
| `*.log`、`*.bak-*`、`*.tmp` | 临时/备份文件 |

### 交付前后自检

- **`make-delivery` 做「复制 + 排除 + 压缩 + 打包后断言」**，打包完成后会重新打开产物逐个校验必需项：`.env.example`、`.gitignore`、`README.md`、`build-all.sh`、`backend/pom.xml`、`frontend/package.json`。**缺任何一项 → 打印 `[ERROR] 交付包校验失败：缺少 xxx`、`exit 1`，并删除不完整包**（避免误发）。
  - 这项断言是必需的：Windows 侧早期用 `Compress-Archive -Path <dir>\*` 压缩时会**静默丢掉 dotfile**（Linux/macOS 上 `.` 开头的文件被标记为 Hidden，通配展开跳过），表现为「脚本 exit 0 但包里没有 `.env.example`」。现在改为用 .NET `ZipArchive` 逐条写入 + `Get-ChildItem -Force` 枚举，dotfile 不再丢。
  - 版本号同样校验：取 `pom.xml` 中 `ai-rd-platform` 自身的 `<version>`，而非 `spring-boot-starter-parent` 的版本（取错会导致包名与 jar 名不一致）。
- **两个包的文件清单必须一致**：`make-delivery.sh`（tar.gz）与 `make-delivery.ps1`（zip）来自同一份源码 + 同一套排除规则，打包后各自打印「包内文件数」，两个数字必须相同。两者都只存「文件条目」（不带目录条目），因此可直接逐条比对：
  ```bash
  python3 - <<'PY'
  import tarfile, zipfile, glob
  t = set(n.split('/',1)[1] for n in tarfile.open(glob.glob('_delivery/*.tar.gz')[0]).getnames() if '/' in n and not n.endswith('/'))
  z = set(n.split('/',1)[1] for n in zipfile.ZipFile(glob.glob('_delivery/*.zip')[0]).namelist() if '/' in n and not n.endswith('/'))
  print('tar:', len(t), 'zip:', len(z)); print('tar-zip:', sorted(t-z)); print('zip-tar:', sorted(z-t))
  PY
  ```
- **打包成功后会清理 `_delivery/` 里的历史包**（只保留本次生成的那一个；zip 只删旧 zip、tar.gz 只删旧 tar.gz，两种包可共存），防止误发旧包。
- **「jar 里到底有没有前端」的校验放在构建侧**：`build-all.sh` / `build-all.bat` 打包后会自动做两项检查，不通过直接中止——① `jar tf` 里必须有 `BOOT-INF/classes/static/index.html`；② `index.html` 引用的 `assets/*.js|*.css`（带 hash）必须都能在 jar 内找到，防止 hash 不匹配白屏。

接收方拿到**源码包**后按 `PACKAGE-INFO.txt` 操作：一条命令 `./build-all.sh`（Windows `build-all.bat`）即可产出内含前端的单个 jar，再 `java -jar backend/target/ai-rd-platform-1.0.0.jar` 运行；也可分两步 `cd frontend && npm ci --include=dev && npm run build` → `cd ../backend && mvn clean package -DskipTests`，或用开发态 `mvn spring-boot:run`。

> 源码包已验证「自足」：解压 → `npm ci --include=dev` → `npm run build` → `mvn clean package -DskipTests` → jar 内含 `BOOT-INF/classes/static`（5 个条目）。

## 配置切换（生产/内网）

均通过环境变量覆盖（见 `.env.example`）：

- **GoldenDB/MySQL**：`SPRING_PROFILES_ACTIVE=mysql` + `DB_HOST/DB_PORT/DB_NAME/DB_USERNAME/DB_PASSWORD`。
  > ⚠️ `mysql` **不在**允许兜底密钥的 profile 名单内（仅 `dev`/`test`/`local`）。本地连 GoldenDB 联调时须**叠加**使用，例如 `SPRING_PROFILES_ACTIVE=dev,mysql`；正式环境只用 `mysql` 并注入 `AES_KEY_REF`。
- **Redis**：`REDIS_HOST/REDIS_PORT/REDIS_PASSWORD`（未配置自动内存缓存）。
- **对象存储**（三选一）：
  - `STORAGE_TYPE=local`（默认，本地磁盘，零依赖）
  - `STORAGE_TYPE=obs` → 华为 OBS（**原生 SDK**，OBS 私有云不支持 AWS SigV4）：`OBS_ENDPOINT/OBS_ACCESS_KEY/OBS_SECRET_KEY/OBS_BUCKET`，可选 `OBS_BASE_PATH`（对象键统一前缀，如 `ccrm-dgjsc/`）
  - `STORAGE_TYPE=s3` → 标准 S3 兼容端点（MinIO/Ceph）：`S3_ENDPOINT/S3_ACCESS_KEY/S3_SECRET_KEY/S3_BUCKET`，可选 `S3_REGION`（默认 `us-east-1`）、`S3_BASE_PATH`
- **自闭环重试上限**：`AUTOLOOP_MAX_RETRY`（默认 3，支持需求级字段覆盖）。
- **AI 真实模型**：系统管理 → AI 模型配置，录入 OpenAI 兼容 `base_url/api_key/model`。

## 切换到 GoldenDB（H2 演示库 → 生产库）

> **一句话结论**：默认的 **H2 只是演示库**（内存态，进程重启数据即丢）；**生产/性能场景请切 GoldenDB**。
> 切换动作**只有环境变量**——`SPRING_PROFILES_ACTIVE` + 5 个 `DB_*`，**不需要改一行代码、也不需要重新打包**
> （jar 内已含 `mysql-connector-j 8.3.0` 与 `flyway-mysql`，配置见 `backend/src/main/resources/application-mysql.yml`）。

### 0. 切换前后对比

| | 默认（H2，演示） | 切换后（GoldenDB / MySQL 协议） |
| --- | --- | --- |
| 数据持久化 | ❌ 内存库，重启即清空 | ✅ 落盘，可备份/扩容 |
| 需要的环境变量 | **一个都不用**（默认 `dev` profile） | `SPRING_PROFILES_ACTIVE` + `DB_HOST/DB_PORT/DB_NAME/DB_USERNAME/DB_PASSWORD`（生产再加 `AES_KEY_REF`） |
| 建表方式 | Flyway 自动建表 | **同样是 Flyway 自动建表**，无需手工执行 DDL |
| 是否重打包 | — | ❌ 不需要，同一个 jar |

### 1. 前置条件（缺一不可）

1. **GoldenDB 实例已开通**：拿到 `host`、`port`（行内常见 3306 或分配端口），且本机到该地址**网络可达**（防火墙/白名单放通）。
2. **数据库已创建**：`DB_NAME`（默认 `ai_rd_delivery`）对应的库**必须已存在**，见第 2 节 SQL。
3. **账号具备 DDL 权限**：`CREATE / ALTER / INDEX / DROP / REFERENCES` 等。**Flyway 需要建表建索引**——
   只给 DML 权限会直接卡在 `V1__init.sql`（报 `CREATE command denied`）。
4. **账号具备 DML 权限** 与目标库的 `SELECT/INSERT/UPDATE/DELETE`（业务读写）。
5. 不需要改 `pom.xml`、不需要联网下载驱动。

> 说明：GoldenDB 走 **MySQL 协议**，因此驱动仍是 `com.mysql.cj.jdbc.Driver`，
> 页面「数据库状态」里 `databaseProduct` 会显示 `MySQL`（GoldenDB 的协议自述），这属于**正常现象**。

### 2. 建库（字符集必须 `utf8mb4`）

```sql
-- 在 GoldenDB / MySQL 上以有权限的账号执行一次
CREATE DATABASE ai_rd_delivery DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
```

- 排序规则若与行内规范不一致，以**行内 DBA 规范**为准，但字符集必须是 `utf8mb4`（否则中文/emoji 会报
  `Incorrect string value: '\xF0\x9F...'`）。
- **只建空库**：不要手工建任何业务表。库里有手工表会导致 Flyway 报
  `Found non-empty schema ... without schema history table`（见第 7 节）。

### 3. 三平台启动命令（5 个 `DB_*` 全给，勿漏 `DB_PASSWORD`）

> 生产必须用 `prod,mysql`（见第 4 节）；本地联调把 `prod` 换成 `dev` 即可。
> `prod` 下还需 `CREDENTIAL_AES_KEY_REF` + `AES_KEY_REF`（密钥生成见《（可选）凭据加密密钥 AES_KEY_REF》）。

**Linux / macOS（bash）**

```bash
export SPRING_PROFILES_ACTIVE=prod,mysql
export DB_HOST=10.0.0.10
export DB_PORT=3306
export DB_NAME=ai_rd_delivery
export DB_USERNAME=ai_rd
export DB_PASSWORD='ChangeMe_123'
# 生产凭据加密密钥（两层变量，都要导出；详见《凭据加密密钥 AES_KEY_REF》）
export CREDENTIAL_AES_KEY_REF=AES_KEY_REF
export AES_KEY_REF="$(openssl rand -base64 32)"

java -jar backend/target/ai-rd-platform-1.0.0.jar
```

**Windows（cmd）**

```bat
set SPRING_PROFILES_ACTIVE=prod,mysql
set DB_HOST=10.0.0.10
set DB_PORT=3306
set DB_NAME=ai_rd_delivery
set DB_USERNAME=ai_rd
set DB_PASSWORD=ChangeMe_123
set CREDENTIAL_AES_KEY_REF=AES_KEY_REF
set AES_KEY_REF=<32 字节强随机密钥>

java -jar backend\target\ai-rd-platform-1.0.0.jar
```

**Windows（PowerShell）**

```powershell
$env:SPRING_PROFILES_ACTIVE = 'prod,mysql'
$env:DB_HOST     = '10.0.0.10'
$env:DB_PORT     = '3306'
$env:DB_NAME     = 'ai_rd_delivery'
$env:DB_USERNAME = 'ai_rd'
$env:DB_PASSWORD = 'ChangeMe_123'
$env:CREDENTIAL_AES_KEY_REF = 'AES_KEY_REF'
$env:AES_KEY_REF = '<32 字节强随机密钥>'

java -jar backend\target\ai-rd-platform-1.0.0.jar
```

可选项：`DB_SSL=true` 开启 SSL（默认 false，内网通常关闭）。

### 4. ⚠️ 最容易踩的坑：`mysql` 必须**叠加**，不能单独用

`mysql` **不在**允许兜底密钥的 profile 名单（仅 `dev` / `test` / `local`）。`LocalAesKeyProvider` 在
`@PostConstruct` 阶段做 **fail-closed** 校验：只要激活的 profile 里**没有任何** `dev/test/local`，
又拿不到外部密钥，就**拒绝启动**并抛出：

```
生产环境必须通过 AES_KEY_REF 环境变量提供凭据加密密钥（app.credential.aes-key-ref 指向该环境变量），
当前未提供且回落到<未配置任何密钥>（profile=mysql）。拒绝使用非生产密钥加密真实凭据（fail-closed）。
```

**两种正确写法**：

| 场景 | `SPRING_PROFILES_ACTIVE` | 还需要什么 | 说明 |
| --- | --- | --- | --- |
| **本地联调**（本机连测试 GoldenDB） | `dev,mysql` | 什么都不用再加 | `dev` 提供兜底密钥（打 WARN），`mysql` 提供数据源；**推荐**，最省事 |
| **生产 / 内网部署** | `prod,mysql` | `CREDENTIAL_AES_KEY_REF=AES_KEY_REF` + `AES_KEY_REF=<32 字节密钥>` | 生产必须显式 `prod`，且**必须**注入真实密钥 |

> ❌ 只写 `SPRING_PROFILES_ACTIVE=mysql` → 被当作生产环境 → 无密钥 → **启动失败**（刻意设计，不要改代码绕过）。
> ✅ profile 顺序无所谓（`mysql,dev` 与 `dev,mysql` 等价），习惯写 `dev,mysql` / `prod,mysql`。

### 5. 首次启动会发生什么（不用手工建表）

1. Spring Boot 用 `application-mysql.yml` 覆盖数据源（`jdbc:mysql://$DB_HOST:$DB_PORT/$DB_NAME?...`）；
2. Flyway 连库后发现无 `flyway_schema_history`，**按版本号顺序自动执行全部迁移脚本**：
   `V1`（全量 Schema）→ `V2`（RBAC 种子）→ `V3`（测试报告）→ `V11`（仓库/代码生成增量）→ `V12`（MR approve 去重）
   → `V13`（AI 解析质量）→ `V14`（Skill 时间戳）→ `V15`（系统管理菜单扁平化）→ `V16`（打回流程与生成版本化）
   → `V17`（打回权限点与状态列宽）→ `V18`（报告确认权归 QA）→ `V19`（菜单按业务顺流排序）→ `V20`（数据清除）
   → `V21`（审计日志分页索引）→ `V22`（审计动作检索索引），**共 15 个脚本**。
   > 版本号不连续（缺 V4～V10）是历史增量的正常结果：业务增量统一并入 V11，不是漏了文件。
   > 迁移数量与「当前版本」是两回事——**已应用 15 个，当前版本 v22**。
3. 首次启动日志输出：

```
Successfully applied 15 migrations to schema `ai_rd_delivery`, now at version v22
```

4. 后续再次启动只做校验，输出：

```
Schema `ai_rd_delivery` is up to date. No migration necessary.
```

5. `DataInitializer` 在库为空时写入演示数据（`DEMO_SEED_ENABLED=false` 可关闭）。

> 备注：`db/migration` 下还有 `U11/U12/U13__*.sql`（**回滚脚本**）。Flyway 社区版不执行 undo 迁移，
> 它们不参与版本推进，不会影响 `V*` 的顺序与数量。

### 6. 连接池参数（需要调优时才改）

**现在不用改**。默认 HikariCP 参数对演示足够；生产如需调优，在 `application-mysql.yml` 的
`spring.datasource` 下**追加**（不覆盖 `url/username/password`），或直接用环境变量（推荐，免改包）：

```yaml
spring:
  datasource:
    hikari:
      maximum-pool-size: 20          # 池上限（默认 10）
      minimum-idle: 5                # 最小空闲（默认 = maximum-pool-size）
      connection-timeout: 30000      # 取连接超时 ms（默认 30000）
      idle-timeout: 600000           # 空闲回收 ms（默认 600000）
      max-lifetime: 1800000          # 连接最大存活 ms（默认 1800000，须小于 DB 侧 wait_timeout）
      pool-name: aird-goldendb
```

等价的**环境变量**写法（无需改包）：

```bash
export SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=20
export SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE=5
export SPRING_DATASOURCE_HIKARI_MAX_LIFETIME=1800000
```

> 调完可在「系统管理 → 数据库状态」页直接看到 `pool.active/idle/total/max/waiting` 是否生效。

### 7. 常见报错对照表

| 报错关键字 | 根因 | 处置 |
| --- | --- | --- |
| `Access denied for user 'ai_rd'@'10.x.x.x' (using password: YES)` | 账号/密码错，或该账号**没有**从本机 IP 访问的授权 | 核对 `DB_USERNAME`/`DB_PASSWORD`；让 DBA 授权 `'ai_rd'@'%'` 或指定网段；确认库级 `GRANT` |
| `Unknown database 'ai_rd_delivery'` | 库没建（或 `DB_NAME` 拼错） | 执行第 2 节 `CREATE DATABASE ... utf8mb4` |
| `Public Key Retrieval is not allowed` | MySQL 8 默认认证插件要求取公钥，URL 却没带 `allowPublicKeyRetrieval=true` | `application-mysql.yml` 里**已带** `allowPublicKeyRetrieval=true`；若报错说明 `spring.datasource.url` 被**外部整体覆盖**（如 `SPRING_DATASOURCE_URL`），去掉覆盖或自行补全该参数 |
| `生产环境必须通过 AES_KEY_REF 环境变量提供凭据加密密钥…（profile=mysql）` | profile 写错：只写了 `mysql`，被当作生产环境且无密钥 | 本地改 `dev,mysql`；生产改 `prod,mysql` 并导出 `CREDENTIAL_AES_KEY_REF` + `AES_KEY_REF` |
| `Flyway ... found non-empty schema "ai_rd_delivery" without schema history table` | 库里已有**手工建的表**（或从旧环境导过数据） | 二选一：① 清空库后重启（推荐，全新环境）；② 先 `baseline` 再迁移：`spring.flyway.baseline-on-migrate=true` + `spring.flyway.baseline-version=1`（仅当确认已有表结构等价于 V1 时） |
| `CREATE command denied to user ...` / `Table 'xxx' doesn't exist`（迁移阶段） | 账号只有 DML 权限，Flyway 无法建表 | 给账号补 DDL 权限（`CREATE/ALTER/INDEX/DROP/REFERENCES`） |
| 时间显示偏移 8 小时 / 中文乱码 | 时区或字符集不一致 | URL 已带 `serverTimezone=UTC`（平台内部统一 UTC 存储、前端本地化展示）；乱码需确认**库/表字符集**为 `utf8mb4`，且 URL 的 `characterEncoding=UTF-8` 未被覆盖（Connector/J 8 只认 `UTF-8`，内部映射 utf8mb4；v1.0 已修正） |

### 8. 如何确认「已经切成功」

任选其一（建议全看）：

1. **启动日志**：出现 `HikariPool-1 - Start completed.`，且连接信息里的 `jdbcUrl` 是目标地址：

```
HikariPool-1 - Added connection com.mysql.cj.jdbc.ConnectionImpl@...
HikariPool-1 - Start completed.
```

2. **系统管理 → 数据库状态**（仅平台管理员）：`数据库产品` 不再是 `H2`（应为 `MySQL`），
   `连接串（已脱敏）` 为 `jdbc:mysql://10.0.0.10:3306/ai_rd_delivery`，`Flyway 当前版本 = 22`、
   `待执行 = 0`。
3. **接口直查**：

```bash
TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"123456"}' | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["token"])')
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/v1/system/db-status
```

4. **反向验证**：H2 控制台已默认关闭（`/h2-console` 返回 404/403），请改用
   `GET /api/v1/system/data-purge/scope` 核对各域行数应为 0；如确实需要看库，只在本机临时开启控制台
   并用 `127.0.0.1` 访问 `jdbc:h2:mem:aird`，用完立即改回 `enabled: false`。

## （可选）凭据加密密钥 AES_KEY_REF：从哪来、配在哪

> **三行结论（先看这个，绝大多数人到此为止）**
>
> - 本地自用 / POC / 内部演示：**不用管**，默认走 `dev` 内置密钥，无需任何配置。
> - 只有当你要在「仓库管理」里填写**真实 GitLab PAT**、并且希望**密文不被同事解开**时，才需要自己生成一把。
> - 生产部署：**必须**显式 `SPRING_PROFILES_ACTIVE=prod` 并注入 `AES_KEY_REF`，否则启动失败（fail-closed 是刻意设计）。
>
> ⚠️ **安全提示（必读）**：`dev` 内置密钥是**硬编码在代码里的公开字符串**（`ai-rd-platform-dev-only-key-0000`），
> 任何拿到源码的人都能解密用它加密的 PAT。所以「自用能跑」与「安全存储真实凭据」是两件事——
> 真要存真实 PAT，请按下面第 2 节自己生成密钥。
>
> 本节其余内容为**进阶**：密钥来源表、生成命令、两层变量关系图、常见报错对照。**不配也完全不影响启动。**

> 一句话结论：**LOCAL 模式下密钥不是「申请」来的，是自己生成的**——本地/开发/测试环境下后端自带兜底密钥，零配置即可启动；生产环境由部署者自己生成一串强随机密钥并注入环境变量；**只有 `CREDENTIAL_ENCRYPTION_MODE=KMS` 时，才需要向行内密钥管理平台申请密钥 ID（`CREDENTIAL_KMS_KEY_ID`）**（提示：本版本 KMS 仅保留接入位、尚未实现，生产请用 LOCAL）。

### 1. 密钥从哪来（按环境对号入座）

| 场景 | 密钥来源 | 是否需要申请 | 需要做什么 |
| --- | --- | --- | --- |
| 本地开发 / 演示（**不设 profile，默认即 dev**） | 内置开发兜底常量（启动打 WARN，`profile=dev`） | ❌ 不需要 | **零配置**：直接 `mvn spring-boot:run` 或 `java -jar`，无需任何环境变量 |
| 本地联调（`dev`/`test`/`local` 任一 profile） | 可用 `CREDENTIAL_DEFAULT_AES_KEY` 覆盖兜底 | ❌ 不需要 | 想自定义就自己生成一串填进去 |
| 生产 / 内网（显式 `prod` 等非 `dev`/`test`/`local`） | **必须**由环境变量注入 | ❌ 不需要（自己生成） | 自己生成 32 字节密钥 → 注入 `CREDENTIAL_AES_KEY_REF` + `AES_KEY_REF` |
| 生产走 KMS（`CREDENTIAL_ENCRYPTION_MODE=KMS`） | 行内密钥管理平台托管（**当前版本未接入**） | ✅ **需要申请** | 向行内密钥平台申请主密钥 ID，填 `CREDENTIAL_KMS_KEY_ID`。**注意**：选中 KMS 后**启动不再被 LOCAL 密钥校验拦住**（`LocalAesKeyProvider.validateOnStartup()` 在 KMS 模式下直接跳过），但 `KmsAesKeyProvider` 当前**只保留接入位**——任何凭据加密/解密都会立即报「KMS 托管密钥未接入」。**因此本版本生产请走 LOCAL + `AES_KEY_REF`**，等行内 KMS 接入后再切 KMS |

**解析优先级**（`LocalAesKeyProvider#resolveKey`，自高到低）：

1. 环境变量：`app.credential.aes-key-ref` 指向的**变量名**（由 `CREDENTIAL_AES_KEY_REF` 配置）→ 该变量的**值**即密钥。**生产唯一合规来源。**
2. `app.credential.default-aes-key`（由 `CREDENTIAL_DEFAULT_AES_KEY` 配置）——**仅 `dev`/`test`/`local` 生效**，生产填了也会被拒绝使用。
3. 内置开发兜底常量（`ai-rd-platform-dev-only-key-0000`，32 字节）——**仅 `dev`/`test`/`local` 生效**，打 WARN。

显式指定了非 `dev`/`test`/`local` 的 profile（如 `prod`、单独 `mysql`）且拿不到外部密钥 → **启动直接失败（fail-closed）**，绝不用公开已知的弱占位密钥加密真实凭据。未显式指定 profile 时按 `spring.profiles.default` 取默认值 `dev`，**不触发 fail-closed**（零配置可启动）。

### 2. 生成密钥（三平台各一条，可直接复制）

密钥须为 **16 / 24 / 32 字节**（AES-128/192/256），推荐 32 字节；Base64 或原始 UTF-8 均可，**长度不合规直接拒绝启动，不会静默补零**。

```bash
# Linux（OpenSSL，最通用）
openssl rand -base64 32
```

```bash
# macOS（OpenSSL / urandom 二选一）
openssl rand -base64 32
# 或：head -c 32 /dev/urandom | base64
```

```powershell
# Windows PowerShell（加密安全随机，PS 5.1+）
$b=[byte[]]::new(32); [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b)
```

输出形如 `N+bSYYaIVpAvigzTkl2z/OsM69mRWjznpjc1p0KAFHs=`（**44 字符，末尾只有 1 个 `=`**——32 字节 ÷ 3 余 2，只补一个 padding；上面三条命令实跑输出均如此）。**同一条密钥在同一个环境的多个实例间必须保持一致**，否则 A 实例加密的凭据 B 实例解不开（密文解不开时表现为凭据「解密失败」，需重新绑定）。

### 3. 配在哪：三种方式对照

| 方式 | 写法 | 生效范围 | 适用 |
| --- | --- | --- | --- |
| **环境变量（推荐）** | `export CREDENTIAL_AES_KEY_REF=AES_KEY_REF`<br>`export AES_KEY_REF=<生成的密钥>` | 当前 shell 及其子进程（IDE、`mvn spring-boot:run`、`java -jar` 均继承） | **生产/内网唯一推荐**；也是唯一不会被误提交进仓库的方式 |
| `.env` 文件 | 在 `.env` 里写同样两行，**需自行显式加载**（仓库内**没有任何脚本**会 `source .env`）：systemd 用 `EnvironmentFile=/opt/aird/.env`，或在启动前手工执行 `set -a; . ./.env; set +a` | **只有主动加载它的那个进程**。`.env` 本身不会被 Spring Boot 自动读取 | 交付包/服务器部署；必须用 systemd `EnvironmentFile=` 或 `set -a; . ./.env; set +a` 显式加载 |
| 启动参数 | `java -jar app.jar --app.credential.aes-key-ref=AES_KEY_REF --app.credential.default-aes-key=<密钥>` | 仅本次进程 | 临时排查。`--app.credential.aes-key-ref` **推荐填变量名**；若填密钥本身也能启动（`LocalAesKeyProvider` 有兼容分支会把 ref 当密钥用），但**不推荐**——失去可替换性；生产用 `--app.credential.default-aes-key` 会被拒绝 |

> ⚠️ `.env` **不区分环境、且含真实密钥，绝不外发**（`make-delivery` 的排除清单已含 `.env`；仓库里只保留 `.env.example`）。

### 4. 最容易配错的地方：`CREDENTIAL_AES_KEY_REF` 和 `AES_KEY_REF` 是两层

```
  ┌─────────────────────────────────────────────────────────────────┐
  │ 第 1 层：变量「名」 —— 告诉程序"去读哪个环境变量"                 │
  │                                                                 │
  │   CREDENTIAL_AES_KEY_REF = AES_KEY_REF                          │
  │          │                                                      │
  │          │  被 application.yml 读成 app.credential.aes-key-ref   │
  │          ▼                                                      │
  │  ┌───────────────────────────────────────────────────────────┐  │
  │  │ 第 2 层：变量「值」 —— 真正的密钥（在 CREDENTIAL_AES_KEY_REF │  │
  │  │            所指的那个变量里）                               │  │
  │  │                                                           │  │
  │  │   AES_KEY_REF = N+bSYYaIVpA…=  （32 字节，1 个 =）         │  │
  │  └───────────────────────────────────────────────────────────┘  │
  └─────────────────────────────────────────────────────────────────┘
```

- 两个**都要**导出。只导出 `CREDENTIAL_AES_KEY_REF=AES_KEY_REF` 而不导出 `AES_KEY_REF` → 程序取不到该变量，会**把字符串 `"AES_KEY_REF"` 本身当密钥**（11 字节）→ 报「密钥长度非法」。
- 这层间接是**刻意设计**：应用只记住「变量名」，密钥值由部署环境（systemd / K8s Secret / 行内 KMS Agent）注入，日后换 KMS 或轮换密钥**不必改配置、不必重新打包**。
- `CREDENTIAL_AES_KEY_REF` 的值**不是密钥**；反过来，把密钥直接写进 `CREDENTIAL_AES_KEY_REF` 也能跑（兼容分支会把 ref 当密钥用），但**不推荐**——那样就失去了上面的可替换性。

### 5. 常见报错对照

| 报错 / 现象 | 根因 | 处理 |
| --- | --- | --- |
| `凭据加密密钥长度非法（来源=环境变量引用(AES_KEY_REF)，实际 11 字节）` | 只导出了 `CREDENTIAL_AES_KEY_REF=AES_KEY_REF`，忘了导出 `AES_KEY_REF`；程序把变量名 `"AES_KEY_REF"`（11 字节）当成了密钥 | 补上 `export AES_KEY_REF=<Base64 32 字节>` |
| `凭据加密密钥长度非法（…，实际 N 字节）` | 密钥被截断（复制时丢了末尾的 `=`，或引号丢失导致 shell 截断）、或用了 `openssl rand -hex 16` 之类的非预期格式 | 用第 2 节命令重新生成；赋值时**始终加引号**：`export AES_KEY_REF="…"` |
| `生产环境必须通过 AES_KEY_REF 环境变量提供凭据加密密钥…拒绝使用非生产密钥加密真实凭据（fail-closed）` | 显式指定了非 `dev`/`test`/`local` 的 profile（如 `prod`、单独 `mysql`），且没注入外部密钥。**这是安全设计，不是 bug，改代码无效** | 本地：**去掉** `SPRING_PROFILES_ACTIVE`（默认即 `dev`）或显式设为 `dev`；生产：按第 4 节导出两个变量 |
| **配了但不生效**（明明 export 过，仍报上面那条） | ①配到了 **Maven 自己的 JVM**：`MAVEN_OPTS="-Dspring.profiles.active=dev"` 只作用于 Maven 进程，**不会传给 `spring-boot:run` 派生的应用进程**；②IDE（IDEA/Eclipse）Run Configuration 里没配环境变量，与终端是两个环境；③`.env` 写了但进程没加载它（`java -jar` 不会自动读 `.env`）；④systemd 里忘了 `EnvironmentFile=/opt/aird/.env` 或 `Environment=`；⑤以 root 的 shell 导出、却用服务账号跑服务 | 用**系统环境变量**而非 `-D` 参数；`mvn` 场景改用 `mvn -Dspring-boot.run.profiles=dev spring-boot:run`（`-D` 必须在 goal **之前**）；systemd 场景核对 `EnvironmentFile` 路径与文件权限 |
| `CREDENTIAL_ENCRYPTION_MODE=KMS` 下绑定/使用凭据报「KMS 托管密钥未接入」 | 本版本 `KmsAesKeyProvider` 只保留接入位、尚未接入行内 KMS。**注意**：KMS 模式启动不会被 LOCAL 密钥校验拦截（`validateOnStartup()` 已按模式跳过），问题在真正加密/解密时才暴露 | 当前请改回 `CREDENTIAL_ENCRYPTION_MODE=LOCAL` 并按第 4 节注入 `CREDENTIAL_AES_KEY_REF` + `AES_KEY_REF`；待行内 KMS 接入后再填 `CREDENTIAL_KMS_KEY_ID` |
| 已绑定的 Git 凭据突然「解密失败」 | 换了密钥（或换了环境/实例），旧密文用新密钥解不开 | 密钥按环境固定一致；轮换需先迁移旧密文，或让用户**重新绑定**个人凭据 |

> 快速自检：`echo "${CREDENTIAL_AES_KEY_REF}"` 应输出 `AES_KEY_REF`；`echo "${AES_KEY_REF}" | base64 -d | wc -c` 在 Linux 上应输出 **32**。

## 关键业务规则速查

- **编号**：需求 `REQ-{计划编号}-{seq}`、特性 `F-{需求编号}-{seq}`、故事 `US-{需求编号}-{seq}`（系统生成不可改）。
- **需求级 4 个人工确认卡点**（口径以 `MergedStageEnum.getConfirmRole()` 为准）：①需求评审=**需求管理员**、③需规评审=**开发人员**、④特性故事=**需求管理员**、⑧测试报告=**QA**；**②需规生成与 ⑤⑥⑦ 三组合并阶段为 AI 自动流转，无人工确认**（⑤⑥⑦ 失败时走「阻断 → 放行/重试/终止」，不是确认卡点）。
- **特性级两处人工动作**：⑤模式B 本地代码生成确认（`LOCAL_CODE_GEN_CONFIRM`）、⑥代码评审 approve 认领（`CODE_REVIEW_APPROVE`，由**牵头人在 GitLab approve**、平台回查感知，**平台不设 approve 按钮**）。
- **④ 前置门禁**：本需求至少 1 个涉及仓库且已人工确认，否则 ④ 确认与 ⑤ 代码生成阻断；详情页内「快速关联仓库」抽屉选仓库→关联并确认，**人工指定即视为已确认**（提示「已自动确认（人工指定即视为确认）」，审计写 `REPO_LINK_CONFIRM`）。
- **审计日志**：系统管理 → 审计日志为**只读列表**，服务端分页 + 三条件检索（`GET /api/v1/audit-logs?page=1&size=20&requirementKeyword=&action=&from=&to=&requirementId=`）：`requirementKeyword` 需求编号/名称模糊（纯数字同时精确匹配 ID）、`action` 动作码精确、`from/to` 为 ISO-8601 **闭区间**；响应 `PageVO{records,total,page,size}`，行内带 `requirementCode/requirementTitle`。页面默认**近 30 天**、需求空、动作全部、页码 1；`size` 默认 20、上限 100；导出 JSON 上限 **5 万条**，超限返回 400。
- **门禁**：单测行覆盖率 ≥90% 且分支 100%、接口覆盖率 100%、代码无 Blocker/Critical；失败自动修复重试（默认 3 次）→ 仍失败阻断（放行必填原因/重试/终止）。
- **AC**：状态仅「未澄清/已澄清」；验收确认独立记录（验收人/时间），不改澄清态；故事全澄清 → 「已澄清确认」。
- **提测**：特性下所有故事完成 8 阶段方可提测；已提测方可标记 UAT 完成。
- **投产**：仅 8 阶段全过的对象可加入；故事全局唯一；导出 HTML 按状态自动选 开发确认版（dev）/ 业务确认版（business）。
- **牵头人**：导出「指派人」三级回退 = 故事牵头人 → 特性牵头人 → 「未指派」。

## 增量能力（代码生成与仓库管理，2026-10 交付）

> 在多阶段主干之上新增「代码生成与仓库管理」能力链，落地于 ⑤ 阶段；**不改变 8 阶段主干**。

| 能力 | 说明 |
| --- | --- |
| **代码生成双模式** | **模式A**（平台容器内自动生成）／**模式B**（本地 Agent 生成 + 主流程阻断 + 登记分支 + 手动确认 + **GitLab 回查**）；**模式B 唯一放行依据 = `gitlabVerified=true`**，用户"我传好了"不作放行依据 |
| **GitLab 集成** | 建分支 `feature/REQ-{planCode}-{seq}`、提交、建 MR（描述注入**冲突预检** + 跨仓库关联）、**状态回查**、**push webhook**（fail-closed token 校验）；支持 **Mock 模式**（`app.gitlab.mock=true`，无真实 GitLab 亦可全链路跑通） |
| **仓库注册与档案** | 仓库/模块注册（Git 凭据**仅存引用**）、**AI 草拟档案 → 人工确认固化**（`repo:profile-confirm`）、需求/故事 ↔ 仓库**AI 推测 + 人工指定 + 留痕** |
| **仓库记忆三层** | 全量索引 → 持久化（GoldenDB 元数据 + OBS 向量/大文件）→ **增量更新**（只处理变化文件）；**可插拔检索**：无 embedding 时自动降级为**关键词 + 模块路径匹配** |
| **提交身份（三路径）** | **路径A（默认）**：**牵头人本人凭据 push** → push 账号 = author = committer = 本人（OkHttp Commits API + 个人 PAT，**无需 JGit**）；**路径B**：服务账号 + 身份注入（**需特例授权 + 授权留痕**，需引入 JGit）；**路径C**：**半自动 · 形态1 已支持**（平台导出**补丁包**→ 本机 apply/commit/push → 回查**逐文件 sha256 对账**；**平台不代 push**、不做自动 apply、二进制不进包、**对账只覆盖包内文件**）。**未绑定凭据默认阻断**（fail-closed，不静默降级）；邮箱域 + `gitEmailVerified` **强校验不可跳过** |
| **个人 Git 凭据托管** | 「我的 Git 凭据」自助绑定 PAT/OAuth；**AES-256-GCM 加密**（密钥经环境变量，生产未配置**启动即失败**）；**接口只返指纹、绝不明文回显** |
| **认领机制（⑥卡点）** | 牵头人**在 GitLab approve** → 平台 **webhook 优先 + 轮询兜底**（10min、指数退避、限流）感知；**归属强校验 approve 人=牵头人**；**`ClaimGate`** 拦截进入⑥；**多仓库默认全认领才放行**（#59=A）；**催办**（默认 2 天、24h 重复、站内+邮件、抄送管理员、幂等）；**一致性巡检**检出"未认领却已合并" |
| **AI 多级容错解析链** | 内网模型**不支持结构化 JSON** → **L1 直接解析 → L2 代码块 → L3 首尾截取 → L4 字段级正则 → L5 人工校验**；**L4/L5 前端标记「⚠️ 需人工确认」**；重试按阶段可配（默认 3） |
| **路径C 形态1（补丁包）** | 未绑个人凭据 → 任务终态 **`FAILED`**（**设计，不是故障**：**生成本身成功、产物已落库**，失败的只是"平台代你 push"这一步；所以**不要去重试生成**——重试会重新生成并按「整任务替换」覆盖这一版产物）→ 界面**下载补丁包**（`POST /code-gen/tasks/{id}/patch-bundle`，zip 内含 `README.md`/`COMMIT_MSG.txt`/`manifest.json`/`files/<path>`/`patches/<path>.patch`）→ 本机 apply+commit+push → 回来登记分支 → **回查逐文件比 sha256**（改一个字节、含 CRLF/LF 差异都阻断并点名路径；"改坏了"与"没推"分开报）。**边界**：平台不代 push、不做自动 apply、**二进制不进包（整包 409）**、**对账只覆盖包内这些文件**、不判质量。用法见 [`docs/v1.3-路径C补丁包-使用说明.md`](docs/v1.3-路径C补丁包-使用说明.md) |

**新增页面**：仓库管理 / 仓库详情（模块·牵头人·索引）/ 档案确认（草稿 diff）/ 仓库记忆 / **「仓库与交付设定」独立页**（三分区，确认后只读，重设需二次确认）/ **「我的 Git 凭据」** / 代码生成配置 / ⑤ 阶段面板（模式选择·登记分支·回查·身份预览·Trailer·认领）。

> **强制力边界（须告知客户）**：CE 14.10.5 **无 required approvals、无 Push Rules**，且 60-4 **无统一 CI 规范** → 平台侧 `ClaimGate` 能保证「**走平台流程的需求未经认领不推进到⑥**」，但**无法阻止有人绕过平台直接在 GitLab 合并 MR**；建议以**分支保护 + 审计核查**协同治理。

## 已知限制

> v1.0 交付内容见 [`docs/PROGRESS.md`](docs/PROGRESS.md)「八、v1.0 交付说明」；v1.1 验收结论与限制见 [`docs/v1.1-验收报告.md`](docs/v1.1-验收报告.md) 与 PROGRESS「十、v1.1 交付说明」。

- **A2 共享数据源（v1.1 已知限制）**：查看历史阶段时，生成状态 banner 与右栏「最近打回」仍按当前阶段统计；主操作（确认/打回）已按所查看阶段正确。
- **路径C 形态1 的修正已全部落地**（不再是"在途"）：读前凭据门禁与二进制不锁死 `95cb2fb`、README 补 `git -c core.autocrlf=false apply`（同批修零字节补丁、`..` 误判）`8f0ef0b`、补丁包端点权限 `d8e06f3`、**基线读取三态（读不到 → 整包 502，不再把"没读到"写成"文件不存在"）与 `diffKind=absent` `63c7329`**、**包外变更差额 `unmatched` `0a0b4ed`+`752af90`**。⚠️ 「404 = 该文件不存在」依赖**目标平台无文件级权限**（GitLab/GitHub 成立的假设）；接入文件级鉴权平台或代理改写 404 时必须重审。
- **补丁包下载权限**（`POST /code-gen/tasks/{id}/patch-bundle`，`codegen:run` 或 `codegen:verify-branch` 任一）：平台管理员（`V11` 全量授权 80~97，含 89/91）、需求管理员（89）、开发人员（89+91）可下载；**QA 与业务需求提出人不持有这两个权限点**，故不能下载——与「能发起生成的人必须能把自己那次生成拿走」的设计一致。
- **2559→2560 表宽单步收窄（v1.1 已知限制）**：表格从 2271 px 单步收到 1840 px，是 1920 内容壳居中的必然结果；无闪烁、无横滚。
- **演示库不含审计种子（v1.1 已知限制）**：审计页初始为空，需先做确认/打回/关联仓库等真实动作产生留痕；验收时造了 31 条后复验。
- **真实 AI 已接入但分批**（v1.2）：①②③④⑪ 走真实模型；⑤⑥⑦⑧⑨⑩ 仍为 Mock 拟真，页面徽标与签名条如实标注「演示中」，不得用「真实 AI」笼统描述。第三批范围见 `docs/ARCH-v1.2-AI接入方案.md` §9。
- **H2 默认内存库重启即清空（但可切文件库持久化）**（v1.2）：默认 `jdbc:h2:mem:aird`，重启后模型配置、上传的 Skill、登录 token、跑过的需求全部丢失（种子需求会重建）。**试用/验收期建议切 H2 file 模式持久化**（零代码改动，见上文《项目共识一》，已实测重启不丢数据）；生产按《切换到 GoldenDB》走 MySQL/GoldenDB profile。
- **⑧ 测试报告数字取自实际执行**（v1.2）：Mock 下曾硬编码 93.5/100/100，真实接入后改为读本轮执行结果；Mock 模式仍为拟真常量，已由签名条标注来源。
- `selectable-tree` 在 L 档（1000 需求 / 2 万故事）返回 **4.1 MB、P95 ≈12 s**：既有「一次性返回全部候选」业务契约（SQL 已优化到 5 条，非 N+1），**不触发 OOM**；懒加载列 v1.2 候选。
- H2 上审计日志全局排序仍走 tableScan（30 万行热态 P95 **176 ms**，偶发 Max 1.9~3.1 s）；MySQL/GoldenDB 部署须按部署手册对 `audit_log(created_at)` 做 `EXPLAIN` 确认走索引。
- 审计日志**导出上限 5 万条**，超限返回 400，要求按需求筛选分批导出（在线列表分页不受此限）。
- 同机多实例（>2 个 JVM）会放大审计长尾（P95 可劣化到 3 s）；交付按**单实例单进程**部署。
- 轻量执行器（mvn test + JaCoCo）当前由 Mock 产物模拟，`executor` 目录与安全约束见设计文档 04 §A4。
- 卡点确认**已异步化**（v1.2 D4）：确认接口只做状态流转 + 落任务，AI 编排异步执行，实测 ①71ms / ②85ms / ③69ms / ④73ms，均远低于 3s 上限。⑤⑥⑦ 的自闭环仍是同步执行（Mock 秒级），真实化时同步改 @Async + 轮询/SSE。
- `api_key` 以 Base64 存储（演示级），生产建议 KMS/AES-GCM。
