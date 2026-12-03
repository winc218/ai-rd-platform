# 项目进度与已知问题

> 最后更新：2026-11-14（v1.2 真实 AI 接入交付）
> 本文件面向「换平台协作」场景：让新的协作者（人或 AI）在 5 分钟内知道项目做到哪、哪里有问题、下一步该干什么。
>
> **2026-12-03 23:20 校准（路径A 切默认关闭：平台只生成，不代推送）**
> - **兑现用户决策的第三条**：`app.codegen.platform-push-enabled` **默认 `false`**（`application.yml`，环境变量 `CODEGEN_PLATFORM_PUSH_ENABLED`）。默认形态＝生成 → 产物落 `code_gen_file` → **到此为止**：不解析 Git 身份、不建分支、不提交、不 open outbox、不建 MR。人要的是导出补丁包 → 本机 apply/commit/push → 回平台核对。
> - ⚠️ **短路点的位置是这件事的全部**：必须在 `generatedFileStore.saveForTask(...)` **之后**。往前一步，默认路径导出的补丁包是**空包**，页面照样显示「已生成」、所有路径A 用例照样全绿——这个缺陷不会自己暴露。已用变异钉住（把落库挪到短路之后 → `PlatformPushDisabledTest` 立刻红在「必须有产物」那句上）。
> - **顺带解决了「未绑凭据被误挡」**：路径A 在生成后会解析提交身份并 fail-closed，默认路径压根不 push，用不着身份。短路点在身份解析之前，所以未绑个人凭据的开发**能正常生成**（`PlatformPushDisabledTest#unboundCredentialDoesNotBlockGeneration` 钉住；若短路点被挪到身份解析之后，这条会以 `IdentityUnresolvedException` 红）。
> - **后端全量**：**`Tests run: 1750, Failures: 0, Errors: 0, Skipped: 5` + BUILD SUCCESS**。较本轮上一步 1748 **+2**（`PlatformPushDisabledTest`）；**不是 +39**——39 条路径A 用例是「显式声明」而非删除，见下条。
> - **39 条红了怎么办：显式声明，不是改回默认**。12 个测试类（`PlatformGenCoordinatorTest` / `T10EndToEndIntegrationTest` / `CodeGenClaimServiceTest` / `PublishOutboxTransactionBoundaryTest` 等）加 `@TestPropertySource(properties = PlatformPush.ENABLED)`。理由写在该常量类的 javadoc 里：**那些能力没有消失，只是不再默认开启**；把默认值改回去会让「默认不推送」这条新产品行为永远没有回归。⚠️ 不要拿这个注解「让测试变绿」——测「只生成」的用例必须**不加**，两种形态各有一批，才是完整覆盖。
> - **变异验证 2/2 命中，其中一次是假变异教训**：① 把注解上的 `:false` 改成 `:true` → **全绿**。原因：`application.yml` 里有显式配置项，配置项优先于注解默认值。**同一个默认值写两处，就一定会有人在改错的那一处上「验证」通过**。改成 yml 的 `false`→`true` 才真红（2 条 Error）。② 把 `saveForTask` 挪到短路之后 → 红在「必须有产物」。已在注解注释里写明「改默认只改 yml」。
> - **真机对照（8080，新 jar）**：`POST /code-gen/tasks`（需求带着 1 条已确认故事、仓库已 link）→ `status=GENERATED`、`commitSha=null`、`mrIid=null`；`GET .../files` 返回 **3 个产物**；库里 `codegen_publish_outbox` 归零（**没有留下任何推送开单**，这是「真的没推」的结构性证据）；审计有 `CODEGEN_PUSH_SKIPPED`。补丁包导出在本机返回 502（**读不到基线**：本机没有真实 GitLab），该路径由 `PlatformPushDisabledTest` 用 mock 基线覆盖（`fileCount>0`、zip 非空）。验完数据已清（`code_gen_task`/`code_gen_file`/`outbox` 均归零），8080 恢复常驻。
> - **前端一句文案跟着改**（`codegenStatusCopy.ts`）：`GENERATED` 且无 sha 的那条从「代码已生成，尚未提交到仓库。」改成「代码已生成。平台不代推送，请导出补丁包在本机提交。」+ 三步指引。原因是**语义变了**：它原本是「还差一步、等平台继续」的中间态，现在是**正常终态**，读起来必须是「轮到你动手」。`tsc` 0 错误，26 个契约脚本全绿。
> - **仍未做**：`ClaimGate`「所有任务都要认领」（需产品定口径，见上一条校准）；`RepoReleaseGateVO` 新字段的前端展示（现在只有接口，页面还没用 `basis`/`artifactCount` 渲染）。
>
> **2026-12-03 22:55 校准（隔离后「按最新任务取」两处收口，基线 `828572a`）**
> - **修的是上一条登记的那个 P0 偏差**：`CrossRepoCoordinator.checkReleaseGate`（⑥ 放不放行）与 `EvidenceFactsCollector.pickTask`（证据挂谁的提交）各自写着「`filter(repoId).max(id)`」。单产物时碰巧对，多产物时两处会**静默各取一个不同的人**——门禁说就绪、证据挂别人 sha，都不报错。
> - **收口形态**：新增 `DeliveryBasisSelector`（`service/codegen/`，**纯函数、不注入仓储**），五档从硬到软：`VERIFIED_COMMIT`（人已提交且核对通过）/ `MR_OPENED`（平台已建 MR，路径A 保留）/ `LOCAL_VERIFIED`（模式B 回查通过）/ `COMMIT_DECLARED`（有 sha 无结论）/ `NONE`。**可放行的恰好前三档**（`Basis.releasable()`），第四档只让证据排序靠前、不放行。两处调用方一次取回候选任务与回查记录，交给它排序——**改判据只需要改一处，也只需要测一处**。
> - ⚠️ **顺带修掉一个与新决策正面冲突的真缺陷**：按「任务状态」判就绪时，**路径C 的产物永远不就绪**——平台不代 push，它的终态就是 `FAILED`，而 `isReady` 的模式A 白名单里没有 `FAILED`。也就是说「平台不推送」一旦成为默认，⑥ 的 STRICT 门槛会把每一份已交付的产物挡在外面。这是本次改动**唯一的行为变化**，不是重构副作用。
> - **后端全量**：**`Tests run: 1748, Failures: 0, Errors: 0, Skipped: 5` + BUILD SUCCESS**。较 V52 的 1731 **+17**（`DeliveryBasisSelectorTest` 12 + `CrossRepoCoordinatorTest` 2 + `EvidenceFactsCollectorTest` 1 + `ReleaseGateEndpointTest` 2）。
> - **顺带补了一个只读端点 `GET /requirements/{id}/code-gen/release-gate`**：门槛原本只作为「统一提交」的响应字段返回，于是「只想看一眼各仓库就绪没有」必须先真的发起一次生成与建 MR——一次读操作被绑上三件写动作。隔离之后这个问题更尖锐：多份产物时到底算哪一份，正是最该先看清的东西。**刻意不接收 `strategy` 参数**——`checkReleaseGate(id, strategy)` 的覆盖会写进进程内需求级配置，GET 带参数就等于「读一次顺手改了下次的判定口径」。
> - **真机对照（8080，同一份数据只动一处）**：造 `credit-loan-backend` 两份产物（A：`FAILED` + 已提交 + 已核对；B：id 更新 + `GENERATING` + 无提交）与 `mb-app` 一份 `MR_CREATED`。→ ① 全就绪：`pass=true`，A 那行 `taskStatus=FAILED` 却 `ready=true`、`basis=VERIFIED_COMMIT`、`basisLabel=已核对提交 aaaaaaa1`、`artifactCount=2`；② **只删掉那条回查记录**（别的都没动）：`pass` 翻 `false`、`basis` 翻 `COMMIT_DECLARED`、文案变「已声明提交 aaaaaaa1，未核对」、`notReadyRepos` 点名 `credit-loan-backend`；③ 记录插回 → 回到 `true`/`VERIFIED_COMMIT`。**判据读的是「核对结论」而不是「有没有 sha」，这一组三次查询就是证据。**验完数据已清（`code_gen_task`、`code_gen_verify_record` 均归零），8080 恢复常驻。
> - **界面上要能看出「这个仓库不止一份产物」**：`RepoReleaseGateVO.RepoReadinessItem` 新增 `basis` / `basisLabel` / `artifactCount`。`basisLabel` 由后端给整句（`已核对提交 aaaaaaa1`），**前端不许自己拼**——判定口径在 selector 里，前端再拼一份必然分叉。`artifactCount>1` 时 `message` 追加一句「存在多份产物并存，结论取自依据最强的一份」。
> - **一条声明了却从来没人用的查询被接上**：`CodeGenVerifyRecordRepository.findByCodeGenTaskIdInOrderByVerifyTimeDesc` 的注释写着「依据选择器用：按需求的所有任务一次取回，避免逐任务查询」，但选择器一直不存在（`grep` 只有声明本身）。现在它是两处调用方唯一的批量入口，**且必须批取**——门槛是每次打开详情都会调的读路径，逐任务查就是 N+1。
> - **变异验证 3/3 命中**：关掉 `VERIFIED_COMMIT` 判据 → **3 红**（selector 2 + 门禁 1）；`releasable()` 放宽到 `COMMIT_DECLARED` → **3 红**（selector 2 + 门禁 1）；`select()` 退回「一律取 id 最大」 → **3 红**（selector 1 + 证据 1 + 门禁 1）。
> - ⚠️ **第一版证据用例是假绿，这里记一次方法论**：它用 `task()`（LOCAL + VERIFIED）造 A、用「完全没有 sha」造 B。关掉 `VERIFIED_COMMIT` 后，A 靠 `LOCAL_VERIFIED` 仍然赢、B 靠 `NONE` 仍然输，**用例照样全绿**。两处一起改才真红：A 改 `PLATFORM + FAILED`（路径C 形态，只剩 `VERIFIED_COMMIT` 一条路可赢），B 也填一个**从未核对过**的 sha（让它落在 `COMMIT_DECLARED` 同档，只能靠「核对与否」区分）。失败信息随后如实点名「挂上了 `newsha2222`」——那句就是缺陷本身。**"用例跑绿"与"用例能红"是两件事**，与 §六 第 8 条同源。
> - **仍未处理（照实登记）**：`ClaimGate.assertClaimable` 要求**该需求下所有任务都被认领**。隔离后 B 的产物若没人认领，会挡住整个需求进 ⑥——而 B 可能已经离开、产物根本不该被采纳。这里需要产品先定口径（「每份产物都要认领」还是「每个仓库有一份被认领即可」），不是能顺手改的判据，故本轮不动。
> - **环境口径（本轮踩过两次，换机必读）**：① **JDK 不能放在含中文的路径下**——本轮先指到 `AI需求工作台\toolchain\jdk-17.0.2`，`java.home` 被解析成 `AI?求工作台`，mvn 直接 `UnsatisfiedLinkError: no jimage in system library path`，**连 `mvn -v` 都挂**，看起来像 Maven 坏了。环境自带 `tools\jdk-17.0.13+11`（无中文路径），用它。② **全量必须在 PATH 含 `git` 的 shell 里跑**——否则 `PatchBundleServiceTest` 有 2 条以 `Cannot run program "git"` 报错，那是环境缺口不是回归（带上 git 后该类 10/10 绿；可用 `C:\Program Files\WorkBuddy\resources\vendor\PortableGit\mingw64\bin`）。③ surefire fork 的 JVM 不继承 `MAVEN_OPTS` 的 `java.io.tmpdir`，要显式传 `-DargLine=-Djava.io.tmpdir=...`，否则满屏 MockMaker 假错误。
>
> **2026-12-03 22:20 校准（决策转向 + 代码产物按人隔离，基线 `ee176ec`）**
> - **决策（用户定，2026-12-03）**：**平台不再推送代码**。只生成代码与补丁包，开发下载到本地改、本地推，再回平台核对。代码产物**按人隔离**；需规/故事/验收共享；收敛方式是"各提各的 patch，GitLab 自然合并"。
> - **这条决策让三件难事直接消失**：不需要「产物第 n 版」语义、不需要推送带 `last_commit_id` 防覆盖、不需要 MR 级锁/任务乐观锁——平台不写分支，就不会覆盖别人。
> - **「平台不推送」不是新建**：路径C 三环节本已存在（`POST /code-gen/tasks/{id}/patch-bundle` 导出、人工提交、核对提交回平台），`CodeGenController:253` 明写"路径C 下平台不 push 是设计不是缺陷"。要做的是切默认、保留路径A 作为显式开关。
> - **后端全量**：**`Tests run: 1731, Failures: 0, Errors: 0, Skipped: 5` + BUILD SUCCESS**。较 A7 的 1723 **+8**（`CodeGenIsolationApiTest`）。
> - **Flyway 当前是 V52**（`code_gen_task` 加 `owner_id`/`owner_name` + 权限点 `codegen:view-all`，只授管理员）。
> - **前端契约脚本 28 个**，新增 `codegen-isolation-contract.test.mjs` **12 条**；`tsc` 0 错误。
> - **隔离落在三层，缺一层等于没做**：数据（V52 两列，历史按 `claimed_by`→`leader_id` 回填）/ 视图（列表默认 mine，要全部须 `scope=all` + 权限）/ 动作（**导出补丁包与详情都判归属**——原先 `PatchBundleService.export` 收了 actor 只写审计，知道 taskId 就能拿走别人的完整源码）。
> - ⚠️ **隔离后最危险的地方**：8 处 `findByRequirementId` 都在假定「一个需求+一个仓库=一个任务」，普遍写法是 `filter(repoId).max(id)` 取最新。已修其中最明确的一处：`markTaskFailed` 会取「该仓库最新任务」标失败，隔离后会把**别人的**任务标成 FAILED（不报错、不告警）。**仍未处理**：`CrossRepoCoordinator`（发布就绪判定）与 `EvidenceFactsCollector`（证据收集）仍按"最新任务"取——多份产物时"谁的算就绪/算证据"需要重新定义基准（改按"已核对的提交"判定），已列为下一轮。**→ 已于 22:55 收口（见上一条校准，`DeliveryBasisSelector`）；剩下的 `ClaimGate`「所有任务都要认领」仍挂着。**
> - **真机对照（8080，8/8 步）**：造两条不同归属任务 → 管理员 `scope=all` 见 2 条、默认只见 1 条；开发默认 1 条、`scope=all` **403**；开发看**别人的**详情 **403**（文案点名"这是 安平台 发起的产物"）；开发导出**别人的**补丁包 **403**；看自己的 **200** 且返回体带 `ownerId/ownerName`。验完数据已清理（`code_gen_task` 归零）。
> - **变异验证 4/4 命中**：列表不过滤 → 2 红；详情不校验 → 403 变 200；导出不校验 → **403 变 409**（进到业务逻辑了，防线确实失效）；`scope=all` 不校验权限 → 403 变 200。
>
> **2026-12-02 21:55 校准（A7 版本运维闭环落地，基线 `f2a5544`）**
> - **后端全量**：**`Tests run: 1723, Failures: 0, Errors: 0, Skipped: 5` + BUILD SUCCESS**。较同日 P0-2b 的 1694 **+29**（版本运维 23 + 追加版本 6）。
> - **Flyway 当前是 V51**（`V51__skill_version_ops_permission.sql`，权限点 `skill:version-ops`，只授管理员）。
> - **前端契约脚本 27 个**，新增 `skill-version-ops-contract.test.mjs` **44 条**；`tsc --noEmit` 0 错误。
> - **A7 是什么**：`PRD:75`——「固定版本被停用 → 阻断，文案给出换版/恢复版本两个动作」。改之前这三条路**全都不存在**：
>   `skill_version.status` 参与装配选版（`PromptAssembler#resolveVersion` 按 ENABLED 过滤）却**没有任何端点能改**；
>   `skill.default_version` 只有"上传新版本"会写，**上传 v2 后用不回 v1**；
>   而指定版本不可用时系统**静默回退最新版**，只把 `fallback` 写进 `ai_run` 留痕（`AiRunRecorder:243,336`）——用户在没选过的版本上跑完整个阶段，事后无从察觉。
> - **三项一起做才成立**（缺一条另两条是空话）：`PUT /skills/{id}/versions/{vid}/status`（启停，回执 `blockedNextRun`）、`PUT /skills/{id}/default-version`（换版，显式传版本号）、选版阻断替代静默回退。文案同时给【换版】与【恢复版本】，且这两个动作本次刚落地，所以路径真的走得通。
> - ⚠️ **最容易被忽略的前提**：`POST /skills` 对已存在编码一律 409（`SkillService:130-132`），它是唯一能新增版本的地方。于是**每条 Skill 永远只有 v1.0.0**（真机核对 11 条全部 `cnt=1`），换版没有可换的对象。已补 `POST /skills/{id}/versions`，并**刻意不动 `defaultVersion`**——上传不等于上线，否则用户没机会在新提示词生效前核对它。
> - **真机对照（8080 实跑，11/11 步 + 阻断闭环）**：初始 1 个版本 → 停用唯一版本得 **409**「只剩这一个启用版本」→ 追加 v1.1.0 得 **200** 且 `defaultVersion` 仍 1.0.0 → 停用默认版本得 **200** + `blockedNextRun=true` → 开发换版得 **403** → 管理员换版得 **200**（`1.0.0→1.1.0`）→ 恢复得 **200**。
>   然后切非 mock：`spec/pre-review` 得 **409**「要用的版本 v1.1.0 已停用…【换版】…【恢复版本】v1.1.0」——**此时 v1.0.0 还启用着，若仍静默回退这里会成功**，这是"不回退"最硬的证据；换版到 v1.0.0 后同一接口得 **503**（越过装配，卡上游 key）。验完数据已还原（`cnt=1`、`default=1.0.0`、模型地址回 `mock://local`）。
> - **权限刻意拆两个点**：`skill:version-ops`（换版+启停，只授管理员，因为直接决定下一个需求走哪版提示词）与 `skill:update`（追加版本，开发本就有）。合成一个会顺手把"改生产行为"授出去。
>
> **2026-12-02 20:45 校准（P0-2b 恢复入口落地，基线 `fd9f9ec`）**
> - **后端全量**：**`Tests run: 1694, Failures: 0, Errors: 0, Skipped: 5` + BUILD SUCCESS**。较 12-01 的 1684 **+10**（`SkillRebaselineTest` 6 + `SkillRebaselineApiTest` 4）。
> - **Flyway 当前是 V50**（`V50__skill_rebaseline_permission.sql`，只加权限点 `skill:rebaseline`，只授管理员）。
> - **前端契约脚本 26 个**（`*.test.mjs` 24 + `verify-*.mjs` 2），新增 `skill-rebaseline-contract.test.mjs` **21 条**；`tsc --noEmit` 0 错误。
> - **P0-2b 解决的是什么**：V48 的 A4 把"库内正文被改"变成 422 硬拦截，但在此之前**产品里没有任何动作能把基线更新成当前内容**，管理员只能直接改库。现在有 `POST /api/v1/skills/{id}/versions/{vid}/rebaseline`（仅管理员、记审计含**旧哈希**、已是当前正文时 `changed=false` 不写审计）。
> - **真机对照（18082→8080 实跑，四步命中）**：篡改 `spec_review` 正文 → `spec/pre-review` 得 **422** → 调 rebaseline 得 **200**（`previousSha256=63156c04…` → 新 `053a3e3d…`）→ 同一接口再调得 **503**（越过装配、卡在上游 key）；`dev` 账号调 rebaseline 得 **403**；`audit_log` 里能查到旧哈希。**重启不会洗白**：篡改后重启无任何回填日志，422 依旧（B3 真机验证）。
> - ⚠️ **验 A4/B3 必须两个条件同时满足**：`--app.ai.default-mock=false` **且** `model_config.base_url` 非 `mock://`。只满足一个仍走 MOCK，mock 不经过 `PromptAssembler`，永远看不到 422（本轮踩过：只加 flag 时 `aiMode` 仍是 MOCK）。
> - ⚠️ **H2 嵌入式库同一时刻只允许一个写者**：应用运行中无法用探针改库，必须先停实例。探针在 `tmp/p02probe/`（`Tamper2`/`SqlProbe`，需 `-cp classes;h2.jar;slf4j-api.jar`，且 Git Bash 下要 `MSYS2_ARG_CONV_EXCL='*'` 否则 `;` 被路径转换吃掉）。
> - **文案同步修正（`fd9f9ec`）**：422 文案原来只指"重新上传（需先解除默认绑定）"，而那条路要先换默认再删除再重传；恢复入口上线后文案改指【重建内容基线】，并压到 ≤80 字（前端 toast 单行会截断）。测试改为断言文案必须含【重建内容基线】。
>
> **2026-12-01 22:51 校准（P0-3 第一段「看见」落地，基线 `3fd86f1`）**
> - **后端全量**：**`Tests run: 1684, Failures: 0, Errors: 0, Skipped: 5` + BUILD SUCCESS**（QA 在独占环境独立跑，非工程师自报）。较 12-01 凌晨的 1631 **+53**。
> - **Flyway 当前是 V49**（`V49__mr_review_note.sql`）。V48 被 P0-2 的 Skill 模板基线占用，V49 是 MR 评审意见表 + 新权限点。
> - **前端契约脚本 24 个**（`*.test.mjs` 22 + `verify-*.mjs` 2），新增 `mr-review-note-contract.test.mjs` **118 条**；`tsc --noEmit` 0 错误。
> - **P0-3 第一段交付**：webhook 收 note/discussion → `mr_review_note` 落库 → 任务详情页「评审意见」面板（按文件/行号/作者/内容/是否已解决展示）+ 手工「同步一次」补齐。**零侵入**：不改任何既有写入路径、不新增任务状态、不向 GitLab 写任何东西。
> - ⚠️ **本段最大陷阱（已写进代码注释，勿踩）**：GitLab note 事件里 `object_attributes.iid` 是**这条 note 自己的 iid**，不是 MR 的 iid。既有 `resolveMrIid` 读的正是它，复用会把意见**静默挂到错误的 MR**、不报错不告警。取值顺序必须是 `merge_request.iid` → `object_attributes.noteable_iid` → 缺失判 MALFORMED（200 + WARN，不落库）。
> - ⚠️ **第二段（AI 响应评审意见）被 P0-2 护栏正面挡住**：`FileLevelRetryService` 只接受 `GENERATED/FAILED/BLOCKED/TERMINATED`（`:84-86`），已推进仓库的一律拒绝，理由见 `PUSHED_GUIDANCE`（`:110-113`）"不允许只改库不重推，否则两份真相"。要做"改完推回同一 MR"，必须先引入**同一任务第 n 版产物**的概念，不是接条链的事。
> - **并发写入的定案形态**：拉取（事务外）→ `writeWithRetry`（撞唯一键整批重试一次）→ 仍撞才 409。**刻意不加进程内锁**，依据是变异实验：把锁短路成"形同虚设"后全部用例仍绿，而 `tryLock` 5 秒超时会给大 MR 的慢同步新增一个 409。代码注释里写了"为什么没有锁"，防止后人好心加回来。
> - **防泄露守卫的正确形态**：409 文案只许引用**全大写常量**（`^[A-Z][A-Z0-9_]*$`），判据按**括号配对**取实参，出现 `+`/方法调用/`String.format`/多参即失败；且**守卫自带自检用例**（把泄露写法喂给判据必须判违规）。教训：早先版本靠"枚举坏变量名"（`getMessage`/`cause`），换个形参名（`again`）就绕过去了。
> - **未做 / 不可宣称**：**AC21 真机未验证**——需客户 GitLab CE 14.10.5 上写 1 条行内 + 1 条整体评论，确认 30 秒内落库、且**挂在正确的 MR 上**（同仓库第二条 MR 不串挂）。mock 全绿替代不了，因此当前状态是**可进联调、不可交付客户**。交付动作另有一步在客户端：GitLab webhook 勾上 `Comments`（URL 与 Secret 不改），漏勾等于功能没上线。
>
> **2026-12-01 01:30 校准（P0-2 完整性校验落地，本会话实跑，非引用）**
> - **后端全量**：`mvn -o -B clean test` → **`Tests run: 1631, Failures: 0, Errors: 0, Skipped: 5` + BUILD SUCCESS**。较 11-30 的 1622 **+9**（`SkillContentIntegrityTest` 7 条 + 回填 2 条）。
> - **Flyway 当前是 V48**（`V48__skill_template_sha256.sql`）。
> - **前端契约脚本 23 个**（`scripts/*.test.mjs` 21 + `verify-*.mjs` 2），新增 `skill-integrity-contract.test.mjs` **80 条**，全部 exit=0。
> - **P0-2 / A4 落地**：装配前用 `skill_version.template_sha256` 重算比对，不一致抛 `SkillIntegrityException`（**422**），文案单行且只给产品内真实路径。
>   ⚠️ **原判据复用 `content_sha256` 是错的**：它算的是含 front-matter 的整份 SKILL.md，而执行读的是剥掉 front-matter 的正文，重算必然全红——所以 V48 必须新增一列。
> - **真机（18082，REAL 模式）变异对照**：直接改库一个字段 → `http=422` + `「需规评审」v1.0.0 的模板内容与上传时记录不一致，已拒绝执行；…`；把正文改回 → `http=503`（越过装配、卡在上游 key）。两次同一接口，差别只在内容是否一致。
> - ⚠️ **真机发现一个单测抓不到的问题（已修）**：新数据目录启动时 `DataSourcePathBootstrap` 会把仓库自带的 `data/aird.mv.db` 迁过去，那是 11-08 的库、`template_sha256` 全 NULL，而 `DataInitializer` 在用户已存在时直接 return → **A4 在默认部署里等于没上线**。已加 `SkillBaselineBackfill`（启动时只给 NULL 行签名一次，已有基线一律不动，防止篡改被重启洗白）。真机复验：启动日志 `为 11 条未采集基线的历史 Skill 版本建立基线（V48 升级回填）`。
> - **真机界面**：Skill 详情抽屉版本卡片渲染出 `内容指纹 351e5628…`（8 位 + 省略号，无完整哈希、无「校验通过」）；历史 NULL 行显示 `内容指纹 未记录`。
> - ⚠️ **Mock 模式不走 `PromptAssembler`**：`app.ai.default-mock` 默认 true 时 `MockAiService` 直接返回占位结果，完整性校验不会被触发。要验 A4 必须 `--app.ai.default-mock=false` 且默认模型 `base_url` 非 `mock://`（见 `AiModeService.decide()`）。
>
> **2026-11-30 14:27 校准（基线 `e9c0f06`，本会话实跑，非引用）**
> - **后端全量**：`mvn -o -B clean test` → **`Tests run: 1622, Failures: 0, Errors: 0, Skipped: 5` + BUILD SUCCESS（2 分 10 秒）**。较 11-29 的 1597 **+25**（11-30 的 Skill manifest 落地贡献 `SkillManifestTest` 19 条 + `SkillManifestUploadTest` 3 条，余 3 条来自同批其他用例）。
> - **Flyway 当前是 V47**（`V47__codegen_change_plan.sql`），不是 §10.3 表里的 V22——那张表是 v1.1 的历史结论，见下方 §10.3 的提示。
> - **前端契约脚本 23 个**：`scripts/*.test.mjs` **21 个** + `verify-*.mjs` **2 个**。11-29 记的"21 个"是 20+1，11-30 新增 `skill-manifest-contract.test.mjs`（59 条断言）后为 21+2。
> - **跑法仍按 11-29 那条**（`MAVEN_OPTS` 必须设，否则 Mockito 起不来报上千条假错误），21 分钟前刚用过，绿。
> - **本轮唯一新事**：P0-3（MR 评审意见回流）的现状勘察完成，产出 `deliverables/mr-review-loop/00-现状地图.md`。**关键发现是这条路被 P0-2 的护栏正面挡住**——详见那个文件 §三，写 PRD 前必须先读，否则实现会退化成"改库不重推"。
>
> **2026-11-29 09:59 校准（PM 每日巡检，基线 `0bad8ab`）**
> - **后端全量**：`mvn -o -B clean test` → **`Tests run: 1597, Failures: 0, Errors: 0, Skipped: 5` + BUILD SUCCESS（1 分 50 秒）**，与 11-28 同数（这两天没有新增后端用例）。
> - ⚠️ **11-28 记的跑法不完整，按那个跑会得到 1082 个 errors**。`-DargLine=-Djava.io.tmpdir=…` **只影响被测 JVM**；surefire 自己的 `ForkStarter` 用的是 **Maven 进程**的 `java.io.tmpdir`，本机 `%TEMP%` 写不进去 → 症状有两层：
>   - `dumpstream`：`ForkStarter IOException: Unable to create temporary file …\AppData\Local\Temp\surefire-winc2\stdout-…_Ndeferred`
>   - 报告里：`Could not initialize plugin: interface org.mockito.plugins.MockMaker`（**满屏上千条，看起来像代码炸了，其实是临时目录**）
>   **正确跑法（本机实测绿）**：
>   ```bash
>   cd backend && export JAVA_HOME=<工作区>/tools/jdk-17.0.13+11
>   export MAVEN_OPTS="-Djava.io.tmpdir=<仓库>/tmp/mvn-test-tmp"      # ← 这一行是关键，11-28 漏了
>   <工作区>/tools/apache-maven-3.9.9/bin/mvn.cmd -o -B clean test \
>     -DargLine="-Djava.io.tmpdir=<仓库>/tmp/mvn-test-tmp"
>   ```
>   `tools/` 在**工作区级**（`…/default-workspace/tools`），不在仓库里；`mvn` / `java` 都不在 bash 的 PATH 里，必须全路径。
> - **前端契约脚本已 21 个**（11-28 记的"16 个 / 1194 条"过期）：`scripts/*.test.mjs` **20 个** + `verify-insights-format.mjs` 1 个，新增 `change-plan-contract`、`file-retry-contract`、`acceptance-gate-contract`、`visible-copy-contract`（48 条）等，**21/21 全部 exit=0**。
> - **真机新增验证**：⑤「改动计划」面板**页面侧首次验通**（21 行可勾选、取消 1 行后底部计数 `已保留 20 个 / 共 21 个`、确认/放弃按钮存在、面板外如实写着"该任务没有落库的产物"）——11-28 那条"页面侧算未验证"可以关掉。
> - **今日修的三个界面缺陷**（都不是后端问题）：D4 枚举名泄漏进正文、D5 看板三个数缺时态、D6 「还没回查」被写成「未通过」。判据脚本 `frontend/scripts/visible-copy-contract.test.mjs`（48 条，6 个变异全部实测变红）。
>
> **2026-11-28 17:56 校准（基线 `f16d18e`，PM 每日巡检实跑）**：本块只写"现在是什么"，不改下面的历史数字。
> - **后端全量**：`mvn -o -B test -DargLine="-Djava.io.tmpdir=$PWD/target/tmp"` → **`Tests run: 1597, Failures: 0, Errors: 0, Skipped: 5` + BUILD SUCCESS（1 分 45 秒）**。⚠️ 这台机器上 `mvn` 不在 bash 的 PATH 里，必须用 `tools/apache-maven-3.9.9/bin/mvn.cmd` 并显式 `export JAVA_HOME=tools/jdk-17.0.13+11`，否则报 `mvn: command not found`。
> - **这个数按对账法自核过**：261 份 `TEST-*.xml` 逐份求和 = 1597/0/0/5，与聚合行逐项相等。
> - ⚠️ **同一目录里曾躺着一份陈旧报告** `TEST-…TempRetryVerifyTest.xml`（7 条，时间是当天 11:41），**源码里没有这个类**（`git log --all` 无记录）——它是某次临时探针留下的。连带影响：不清目录时求和是 **1604**，与实跑的 1597 差 7，正好等于这份。**已删除**。教训与 §六 第 2 条同型：**"目录里有什么"不等于"这轮跑了什么"**。
> - **迁移到 V47**（`codegen_change_plan` + `_item`）；P0-1 改动计划层与 P0-2 文件级重做均已落地，默认关闭（`app.codegen.plan.enabled`）。
> - **真机**（`18082`，带 `--app.acceptance.gate.enabled=true --app.codegen.plan.enabled=true --app.ai.mock.file-retry-mode=OVERREACH`）：模式A 发起生成 → 任务停在 `PLAN_PENDING`「待确认改动计划」，计划 21 条、`code_gen_file` **0 行**——"先看计划再花 token"这一条成立。
>
> **2026-11-15 15:23 校准（基线 `72e6fc3`）**：11-15 单日新增 172 个提交，本文多处说法已过期。已在三处就地标注（真实接入范围、AI 生成表格行、8.3 第 4 条），**未改动 v1.2/v1.1/v1.0 的历史验收数字**——那是当时 commit 上的事实，不该被新的数覆盖。
>
> **当前基线（本机全量实跑，非转述）**：
> - 后端 `mvn clean test` → **846 run / 0 failures / 0 errors / 6 skipped / BUILD SUCCESS**（3 分 07 秒）
> - 前端 `tsc --noEmit` → exit 0；8 个契约脚本逐个实跑：53+30+112+6+25+25+20+575 = **846 条断言全绿**（与后端 846 同数，纯属巧合，别当成同一批计数）
> - 真实 AI：**7/11 技能阶段**（见下方校准）
> - CI：`.github/workflows/ci.yml` 已建立（后端测试 / 类型检查 / 契约断言 / 残留门禁 四个 job）
>
> ---
>
> **2026-11-24 校准（当前基线 `2c6e8e4`；测试数字由 QA 于 2026-11-25 在独立 worktree 实跑提供，并已按对账法独立复核）**：距上一份校准（`72e6fc3`）又过了 9 天、约 50 个提交。本块只补"**现在是什么**"，**不改上头 846 / 516 / 307 那几组历史数字**——它们是各自 commit 上的事实。
>
> **① 当前基线（口径写清楚，别把两种数混起来）**
> - **后端全量实跑**（QA 于 **2026-11-25** 在**独立 worktree**（`wt-qa-close-2c6e8e4`，精确 checkout 到 `2c6e8e4`）跑，非转述）：`cd backend && mvn -B -o clean test` → **`Tests run: 1304, Failures: 0, Errors: 0, Skipped: 6` + `BUILD SUCCESS`（1 分 55 秒）**。surefire 聚合 **213 个 `TEST-*.xml` = 213 个测试类**。
>   - **这个数是按 §六 第 2 条对账法自核过的，不是转抄聚合行**：213 个报告逐份求和 `tests=1304 / failures=0 / errors=0 / skipped=6`，与聚合行**逐项相等** ⇒ 报告目录没有被跨轮污染。**三次数字演变**（类数**始终 213**，增量全在已有类里，没有新增测试类）：`788ba56` **1302**（基线）→ `71f09e0` **1303**（关闭态 `OK` 的 hint 换掉默认那句 + 两侧断言）→ `2c6e8e4` **1304**（关闭态文案改**整句断言** + 补 A5「未验证仍拦住」）。
>   - **本机跑之前先读 §六 第 2 条**：这台 Windows 开发机有三个坑（`JAVA_HOME` 形式看入口、Mockito 要挂 `-javaagent`、`TEMP` 要指到工作区），`run-tests-merge.sh` 封装了三条——**但那个脚本在工作区级（不在仓库里、未跟踪，新克隆没有）**，所以 §六 第 2 条同时记了一组**等价手工路径**（QA 实测跑通，含 `mvn -v` 期望输出），拿不到脚本就用那组。⚠️ 控制台是 **GBK**，中文会显示成乱码（`AI???̨`），**那不是环境坏了**。**别在裸环境里直接敲 `mvn`。**
>   - **这次是零附加条件**：实跑目录是**独立 worktree**（精确 checkout 到 `2c6e8e4`），有自己的 `target/`，`git status --short` 为空 ⇒ 既没有"未提交文件的尾巴"，也不受主工作区构建节奏影响。（早前那几轮是在**主工作区**跑的，只能靠 `git diff --name-only <锚点>..HEAD -- backend/ frontend/` 为空来**间接**证明"代码等于锚点"——能用，但那是退而求其次，见下一条。）
>   - **三个锚点各自独立跑过，且互相自洽**：`788ba56` → 1302/0/0/6；`71f09e0` → 1303/0/0/6（两轮同数；后来在**隔离 worktree** `wt-baseline-71f09e0` 补跑一次仍是 1303，我在那份目录里复核到 213 份报告、逐份求和 1303/0/0/6）；`2c6e8e4` → **1304/0/0/6**。三者的"实跑数 − 静态用例数"**都是 15**（见下方静态附注）——**这个差值跨版本不变，是"三次测的是同一种口径、没有哪一次偷偷换了环境"的旁证。**
>   - **这个数什么时候还成立？自己跑一句就知道**：`git diff --name-only 2c6e8e4..HEAD -- backend/ frontend/` **输出为空**即表示基线之后没碰过代码，1304 仍然有效；**一旦有输出（说明代码动了），必须重跑本行**。撰写此刻该命令为空（`2c6e8e4` 之后只有 `3612e01`/`941ac2f` 两个纯文档提交）。
>   - ⚠️ **上述自检只覆盖「已提交」的历史**。若 `git status --short` 非空（有人正在改代码），那 1304 **不代表那个未提交状态**——本仓常年有在途改动，看到脏树时别把这行当现状。
>   - ⚠️ **「跑在哪个目录」「HEAD 指向谁」「被测代码是哪版」是三件事，别混成一件**：HEAD 与源码内容可以不同（`2c6e8e4` 之后 HEAD 已走到纯文档提交，源码仍是 `2c6e8e4`）；而**目录决定的是"会不会被别人 `clean` 掉"**，与前两者都无关。**代码版的判据**是 `git diff --name-only <锚点>..HEAD -- backend/ frontend/` 判空（不是 `git log` 头一行）；**目录的判据**是 `pwd` / `-Dmaven.multiModuleProjectDirectory`，外加 `<worktree>/backend/target` 是否真的出现。
>   - **6 个 skipped 不是同一个原因，别混成一句**（逐条核过 surefire XML；⚠️ **2026-11-25 已变为 5 条**，见下方校准块）**：
>     - **5 个是环境变量**：`AiLiveProbeTest` 4 条（`@EnabledIfEnvironmentVariable(AI_LIVE_PROBE)`，`:37`）+ `GitHubApiClientLiveProbeTest` 1 条（`GITHUB_LIVE_PROBE`，`:37`）。这类"没配 key 就整类不跑"是设计，不是失败。
>     - **1 个是数据依赖，属覆盖盲区**：`AiOrchestrationDispatcherTest.asyncDispatchAdvancesTaskState`（`:148`）用 `assumeTrue(req != null, …)`（`:153`）要一个 `SPEC_APPROVED` 状态的需求做合法起点，种子库里没有就静默跳过。⚠️ **这不是环境限制，是覆盖盲区**——"ASYNC 派发真的把任务推进状态"这条路径**当前没有自动化覆盖**（该用例要断言的正是"任务离开 PENDING"，作者刻意不看落库）。**补种子数据即可修好，但是否补由 lead/工程师定，测试本身先不动。**（**已闭合**：`673b3f2` 改为自造起点 + 录播派发器，不再依赖种子。）
>   - **静态数只作量级参考，别拿「实跑 − 静态」的差值当同树判据**：当前（`2c6e8e4`）= `@Test` **1287** + `@ParameterizedTest` 2 = **1289**，实跑 1304，差 15。**差值会随参数化展开、`@Nested`、`@TestFactory` 变化，它只是旁证不是判据**——判「两个数是不是同一棵树」唯一可靠的是 `git diff --name-only <基线>..HEAD -- backend/ frontend/` 判空，不是算术。
>     - **但「差值突变」是个有用的警报**：三个锚点 `788ba56` / `71f09e0` / `2c6e8e4` 的静态数是 1287 / 1288 / 1289，实跑是 1302 / 1303 / 1304，**三对差值都是 15**——因为三次都是"在已有类里 +1 条普通 `@Test`"，静态与实跑同步 +1，所以差值不动。**哪天它变了，说明新增的不是"一条普通用例"**（动态用例 / 参数化展开 / 或者两边根本不是同一棵树），值得停下来核一遍。
>     - ⚠️ **静态数与实跑数必须取自同一棵树**，否则差值会被算错。判据（`git grep` 的 ref 与跑测试的 checkout 要对上）：
>       ```bash
>       git grep -E "^\s*@Test\b" <ref> -- backend/src/test | wc -l   # @Test 行数
>       git grep -E "^\s*@ParameterizedTest\b" <ref> -- backend/src/test | wc -l
>       ```
>       `788ba56` → **1287**（1285+2）/ 实跑 1302；`71f09e0` → **1288**（1286+2）/ 实跑 1303；`2c6e8e4` → **1289**（1287+2）/ 实跑 1304。**三对差值都是 15。** 先前那句"1288 vs 1302 差 14"就是这么错的：静态数取自**含在途文件**的工作树（那条 +1 还没提交），实跑数取自干净的 `788ba56`——**同一棵树上应分别是 1287/1302 或 1288/1303，差值都是 15。**
>       - ⚠️ **必须带词边界（`\b` 或 `$`/`(`）**：朴素 `grep "@Test"` 会把 `@TestPropertySource` 当成一条用例——本仓实测多 1（`VerifyReasonPersistedTest.java:54` 的 `@TestPropertySource(properties = "app.gitlab.token=...")`），于是数出 **1288** 而不是 **1287**，下一个人复算就会以为文档写错了。（`@TestFactory` / `@TestTemplate` 本仓为 0 条，所以只差那 1。）
>       - ⚠️ **「差值恒定 15」的适用条件写死**：三次静态数必须**用同一条命令、在同一批树上取**。换命令（朴素 `grep "@Test"`）或换树，差值就不可比——**它是警报，不是"随便算算就能校验"的许可证**；判同树仍然只认 `git diff --name-only <锚点>..HEAD -- backend/ frontend/` 判空。
>   - ⚠️ **必须带 `clean`，而且 `clean` 自己也可能偶发失败**（下面几种症状都出自 `target/`，别去改源码）：
>     - **不带 `clean`** → `testCompile` 报「**找不到符号 X**」，**X 每次不同**（见过 `MrApprovalRecordRepository`、`AncestryProbeTest$Fixture`）：本质是 `target/` 里的半写/陈旧产物与源码不一致，**不是某棵树坏了**。
>     - **`mvn clean` 本身报 `Failed to delete …\target\classes`**：Windows 上的瞬时句柄/杀软扫描，**不是文件被锁死**（判据：`mv target/classes x` 能改名就说明没锁），**重试一次即过**。
>     - **另一个来源是并发，而且它不只毁编译、还毁整轮测试**：同一个 checkout 里两个 maven 进程会互相删中间产物。轻则报"找不到符号"；**重则 1 个 Spring 上下文加载失败连带 648 个 `errors`、只跑到 1131 条就中断**（2026-11-25 02:01–02:03 实测，见 §六 第 2 条）。**`backend/target/` 是独占资源，独占的单位是「目录」不是「worktree」**——两人落到同一个 checkout，隔离就是假的。**跑之前在群里说一句。**
>     - **统一处置**：`mvn -B -o clean test` 一次就好；`clean` 失败就再敲一次。**任何"找不到符号"都先怀疑 `target/`，别先怀疑代码。**
>     - **还有一层是"统计层"**：`target/surefire-reports/` 不清空时是**多次运行的叠加**，会把上一轮的（甚至别人正在跑的）算进来 → 数字虚高，或**把别人的失败算到自己头上**。**构建进行中不要从这个目录推任何数**（判据与对账法见 §六 第 2 条）。
> - **前端契约脚本**（同一批逐个实跑）：`frontend/scripts/*.test.mjs` 共 **16 个、16/16 exit=0、合计 1194 条断言**。逐脚本条数见下方折叠表；**`spec-pre-review-contract` 一个脚本就 637 条（占 53%）**，写总量时最容易漏它。
>   - 旧格式「53+30+112+…=846 条断言」**已过期，不要沿用**：实测 `codegen-status-copy-contract` 现为 **75**（旧串写 53）、合计现为 **1194**（旧串 846），**已不是同一批脚本的同一版本**。
>   - 两种措辞：15 个脚本打印「合计 N 条，失败 0」，`report-ingest-contract` 打印「N/M 条通过」；`node scripts/x.test.mjs` 直接跑，别走 `npm`。
>
> <details><summary>前端 16 个契约脚本逐项条数（合计 1194）</summary>
>
> | 脚本 | 条数 | 脚本 | 条数 |
> |---|---|---|---|
> | codegen-status-copy | 75 | patch-bundle | 38 |
> | codegen-task-order | 30 | provider | 25 |
> | codegen-template | 112 | real-call-guard | 20 |
> | delivery-copy | 6 | report-ingest | 15 |
> | evidence-copy | 32 | spec-pre-review | **637** |
> | identity-claim | 45 | spec-pre-review-persisted | 17 |
> | identity-domain-whitelist | 60 | unmatched-shown | 16 |
> | leader-git-identity | 50 | verify-reason-display | 16 |
>
> </details>
> - **迁移**：到 **V43**（以 `flyway_schema_history` 为准）。**真实 AI**：7 个技能阶段（见上方 11-15 校准，未变）。
>
> **② 这一轮新增的能力**
> | 能力 | 落地 | 说明 |
> |---|---|---|
> | **证据链 E0~E4 × A0~A1** | `9e46bba` / `ee6fdb8` / `8833d5e` / `af13ae5` | 两个**正交**维度（证据等级 / 身份锚），**永不合成"可信度百分比"**；`E5` 与 `A2` **结构上不可达**并由契约测试钉住；审计导出 **21 列**、CSV+JSON **同源渲染**；独立权限点 `evidence:export`（`evidence:export` 只授管理员/QA） |
> | **路径C 形态1（补丁包）** | `257834b`/`f93632a`/`2458d72`/`ac08855`/`74bfd5d`/`d8e06f3` | 流程＝平台生成 → 产物落库（**V42 `code_gen_file`**）→ 身份阻断 → 任务终态 `FAILED` → 人导出补丁包 → 本机 apply/commit/push → 回查**逐文件 sha256 对账**。包内 5 类：`README.md` / `COMMIT_MSG.txt` / `manifest.json` / `files/<path>` / `patches/<path>.patch` |
> | **回查内容对账（P3）** | `2458d72` | `matched` / `mismatched` / `missing` **三分类分开报**；改一个字节（含 CRLF/LF）即阻断并点名路径 |
> | **对账差额 `unmatched`（P7）** | `0a0b4ed` / `752af90` | "本次提交相对基线的变更集合 − 包内路径集合" 单列成差额，落 `unmatched_state`/`unmatched_files`（V43）；**四态** `KNOWN`/`UNKNOWN`/`TRUNCATED`/`NOT_APPLICABLE`，**不许压成两态**（`UNKNOWN` 不得渲染成"0 个"）；**不判失败**；界面、回查理由、审计导出件**三处可见** |
> | **P6/P8 一揽子修正** | `95cb2fb`/`8f0ef0b`/`63c7329`/`639ed63` | 读基线**三态**（`PRESENT`/`ABSENT`/`READ_FAILED`，读不到→整包 502，不再把"没读到"写成"文件不存在"）；`diffKind=absent`；二进制不再把任务锁死；README 补 `core.autocrlf=false`；端点补 `@PreAuthorize`；按钮按**权限 + 产物**渲染（不是按状态） |
> | **Git 身份判定收口** | `3ff90aa` / `71f09e0` / `2c6e8e4` | 邮箱域校验改为**开关**、默认关闭（内网统一后缀部署）；`LeaderGitIdentityResolver` 补**黑名单闸**（白名单误配含个人邮箱域时不再误报 `OK`，`LeaderGitIdentityResolver.java:91-92`），并把判定结果真正接进列表 VO（`RepoLeaderController` → `VO.git.state()/stateLabel()/hint()`）；`RepoLeaderGitIdentityTest` **11 → 15 条**，新增两条正是"白名单误配仍阻断"与"列表 VO 真的带上了判定"。`71f09e0` 再补一刀：**关闭态的 `OK` hint 自己说明"本次未校验邮箱域"**，不再用"通过"的标记盖住"没查过"的事；`2c6e8e4` 把关闭态文案改成**整句断言**（不再只断其中一句）、并补 A5「未验证仍拦住」，**同一变异从此变红**（在 `71f09e0` 上是 24 条全绿） |
>
> **同段必读的边界（优点与代价一起说）**：平台**不代 push**（60-3）、**不做自动 apply**、**二进制不进包**（整包 409 并点名路径）、**对账只覆盖包内这些文件**（包外变更已可查但仍不核内容）。**路径C 的任务终态是 `FAILED`**——失败的只是"平台代你 push"这一步，**生成本身成功、产物已落库**，所以该做的是导出补丁包，**不是点重试**（重试会按"整任务替换"覆盖这一版产物）。
>
> **③ 已知限制 / 未做（照实登记）**
> - **模式B 没有产物，所以没有补丁包**：截至本基线，`code_gen_file` 的唯一写入点是 `PlatformGenCoordinator.java:421`（模式A 执行器）。按钮判据挂在产物上，将来有了写入路径会自动出现——**不是按 mode 挡掉**。
> - **`FAILED` 会被误读成"产物失败"**：这是状态语义的固有代价（状态改不了也不该改），只能靠文案补救（已在 `01-PRD` / `README` / `07` / 使用说明四处写明）。
> - **「404 = 该文件不存在」依赖平台能力前提**：要求目标平台**无文件级权限**（GitLab/GitHub 读权限是仓库级，故成立）。**接入文件级鉴权平台或代理改写 404 时必须重审**。
> - **审计导出仍封顶 5 万条**（`Constants.AUDIT_EXPORT_MAX_ROWS`）；`selectable-tree` L 档仍约 12 s；GoldenDB 真实库**未压测**。
> - **GitHub 仓库仍未支持邮箱注册校验**：`GitLabSyncService.java:551` 仍 `requireGitLab(repo, "GitHub 用户邮箱映射校验")` 直接拒绝。
> - **Git 身份四态在默认配置下只有三档可达**（`3ff90aa`）：`app.git-identity.enforce-domain` **默认 `false`**，关闭时跳过黑名单与白名单两道闸，`LeaderGitIdentityResolver` **不再产出 `DOMAIN_NOT_ALLOWED`**，历史「域不合规」的数据会直接显示 `OK`（`domainAllowed` 字段仍如实为 `false`，只是不再据此判定）。**默认下实际可达 = `NOT_MAINTAINED` / `EMAIL_UNVERIFIED` / `OK` 三档**；`DOMAIN_NOT_ALLOWED` 只在开关打开时出现。**别把「四档默认都可达」写进任何材料**，也**别把那条映射当死代码删**——契约里留了断言要求它保留。同理：**平台从不验证提交人是谁**，邮箱域校验只是"配置写对了没有"（26 号文 §4.2，A1 仍是自述，不得升 A2）。
>   - ⚠️ **但它不是"硬编码关闭"，是环境变量可覆盖**：`enforce-domain: ${GIT_IDENTITY_ENFORCE_DOMAIN:false}`（`application.yml:256`），**部署时置 `GIT_IDENTITY_ENFORCE_DOMAIN=true` 即可打开，无需改代码重新构建**。防线还在，只是默认关——安全评审看到"默认关闭"会紧张，请连同这句一起给。
>   - **`71f09e0` 治的是"别拿一个『通过』的标记盖住一件『没查过』的事"**：关闭开关后，域不合规的历史用户回到 `OK`，而 `domainAllowed` 仍是 `false`——界面上就是「绿色 ✓ 一致」旁边挂着 `domainAllowed=false`，**人只会看那个 ✓**。默认 hint 原文「邮箱域在白名单内且已验证」在关闭态是**假话**（平台这次根本没看域）。现改为分支文案（`LeaderGitIdentityResolver.java:117`）：`邮箱已填写并已验证。域校验已关闭（app.git-identity.enforce-domain=false），本次未校验邮箱域`。**状态值没改**（仍是 `OK`），所以它**不能**当作"防线已开"的证据。
>     - **两侧都钉住才算测到**：关闭态断 `state==OK` 且 hint 含「域校验已关闭」「未校验」；开启态（白名单内）断 hint **不得**出现「域校验已关闭」。**只测关闭侧是不够的**——那样"无条件拼上这句话"也能全绿，而开启态会同时说"验证过了"和"没校验"，两句互相抵消。变异验证：去掉 `&& !enforceDomain` → 开启侧用例立刻红。
>     - **`2c6e8e4` 补的是"整句断言"，而且补完要再变异一次才算闭合**：关闭态原文案里那句「平台只校验配置，不验证提交人身份」**整句删掉，24 条用例仍全绿**——因为守着这句话的断言在开启态另一个字面量上。改成整句 `assertEquals` 后，**同一条变异才变红**。⚠️ **这条的教训是方法论层面的**：同一变异在 `71f09e0` 全绿、在 `2c6e8e4` 变红，说明**"补了断言"和"缺口闭合"是两件事，中间必须有一次变异**——只看"加了 `assertEquals`、测试还是全绿"是分辨不出来的，**全绿恰恰是缺口存在时的样子**。详见 §六 第 8 条。
>
> **④ 下一步候选（把已做掉的划掉，只留真待办）**
> - ~~真实 AI 模型接入~~ **已完成**（v1.2）。
> - 仍在：`selectable-tree` 懒加载 / 审计导出分批解除 5 万上限 / GoldenDB 真实库压测 + 批量 `IN` 分片 / v1.1 第二批 P2（提测二次确认、Git 身份标红收敛、技术黑话、QA 文案、重置密码裁切）。
> - **新增候选**：**B4** `IdentityCheckResult` 拆分——现有 5 个值（`OK`/`MISMATCH`/`NOT_MAINTAINED`/`CREDENTIAL_MISSING`/`CREDENTIAL_INVALID`）把「**身份是否一致**」与「**凭据是否可用**」两类问题混在一个枚举里，调用方要自己记住哪些值该读成"人不对"、哪些该读成"没法比"；**A2** GitHub 邮箱映射（同上面那条 `:551` 的拒绝）；**P7 差额进审计导出件**（现在只有界面与回查理由）；**GitLab 侧 E4**（`merge_base`，GitHub 已可达、GitLab 如实不可达）。
>
>> **2026-11-25 10:15 校准（锚点 `df16dc2`）**：只补"现在是什么"，不改上面任何历史数字。
>
> **① 基线**
> - 后端全量：`cd backend && mvn -B test` → **`Tests run: 1304, Failures: 0, Errors: 0, Skipped: 5` + `BUILD SUCCESS`（1 分 45 秒）**，surefire **213 个类**。
> - ⚠️ **这一轮没带 `clean`**：主树的 `backend/target` 被一个在跑的实例（`127.0.0.1:8080`，09:27 启动）占着，`clean` 会抽掉它的 classpath——正是 §六 第 2 条记过的那类事故。所以**用对账法补足**：213 个报告逐份求和 `tests=1304 / failures=0 / errors=0 / skipped=5`，与聚合行**逐项相等** ⇒ 目录没有被跨轮污染。**这条证据比带 `clean` 弱一档**（对账只能证明"目录与聚合行自洽"，不能证明"没有旧文件恰好抵消"），正式基线仍应在隔离 worktree 里 `clean` 重跑一次。
> - **判据**（不变）：`git diff --name-only df16dc2..HEAD -- backend/ frontend/` 判空。
>
> **② `Skipped` 6 → 5：那条"数据依赖型跳过"已闭合**
> - 剩下 5 条**全是环境变量型**：`AiLiveProbeTest` 4 条（`AI_LIVE_PROBE`）+ `GitHubApiClientLiveProbeTest` 1 条（`GITHUB_LIVE_PROBE`）——没配 key 就整类不跑，这是设计。
> - 原来第 6 条 `AiOrchestrationDispatcherTest.asyncDispatchAdvancesTaskState`（`assumeTrue(req != null)` 要一条 `SPEC_APPROVED` 种子）**已删除该跳过**（`673b3f2`）：改为用例内自造起点 + 录播派发器，断言"派发一次 / taskId 已落库为 PENDING / 上下文任务 ID 一致 / **派发那一刻**需求已是 `FEATURE_STORY_GENERATING`"。两处变异各自变红（去掉 `dispatch` → 派发次数 0；把 `markGenerating` 挪到派发之后 → 派发那一刻状态仍是 `SPEC_APPROVED`）。方法论见 §六 第 10 条。
>
> **③ 期望值与被测值同源时的 `equals` 盲区已补**（`a7bf8e0`）：新增字符集判据 `support/TextInvariants`，落在关闭态 OK hint、失败行 `errorMessage`、导出第 18 列三处；同时给两个域开关测试类补 `@DisplayName`，写清哪条是判据、哪条只是诊断。变异证明：两边同步把「本次」写成「æœ¬」→ `equals` 绿、字符集判据红。见 §六 第 11 条。
>
> **④ 409 后列表不刷新已修**（`df16dc2`，前端）：`selectMode` 的 `catch` 什么都不做，页面停在"还没选模式"，用户看不到那条 `FAILED` 任务与补丁包入口，而库里已有产物。改为 `finally` 里重取（成功失败都刷）。**证据边界：前端无测试框架，只有 `tsc --noEmit` 通过 + 代码级说明，没有 DOM 证据。**
>
> 详细历史见 `docs/session-logs/`，功能设计见 `README.md`、`docs/system_design.md`。
> **产品全貌（PRD、架构设计、交互原型、设计校验与开发验证报告）见 [`docs/product/`](product/README.md)**，内含阅读路径与已知偏差说明。
> **v1.2 交付**：[验收报告](v1.2-验收报告.md) · [部署手册](v1.2-部署手册.md) · [本轮更新清单](v1.2-本轮更新清单.md) · 证据 `docs/evidence/v1.2-acceptance/`、`docs/evidence/v1.2-ai/`；**v1.1 交付**：[验收报告](v1.1-验收报告.md) · [部署手册](v1.1-部署手册.md)；**v1.0 交付**：[验收报告](v1.0-验收报告.md) · [三档压测报告](v1.0-三档压测报告.md) · [部署手册](v1.0-部署手册.md)

## 一、当前状态

**v1.2 可交付**：在 v1.1 的单 Jar 一体化部署之上接入**真实 AI 模型**（OpenAI 兼容 / DeepSeek），**真实与演示一眼可辨、事后可核验、失败可追溯**。默认仍 H2 零外部依赖、Mock 模式开箱即跑。**尚未在客户生产环境上线**。

- **真实接入范围**：①②③④⑪ 走真实模型；⑤⑥⑦⑧⑨⑩ 仍走 Mock，**有意为之**（`RealAiGateway.fileResults` 评审解析契约未完成，属第三批），页面徽标与签名条如实标注「演示中」。
  > **2026-11-15 校准**：上面这句已过期。按 `AiStagePolicy.REAL_STAGES` 实测，真实名单现为 **7 个技能阶段**：需求评审 / 需规生成 / 需规评审 / 特性故事生成 / 代码生成 / 代码评审 / 测试报告。即 ①②③④ **和 ⑤（生成+评审）、⑧** 走真实；仍为 Mock 的是 **⑥ 单测生成+验证、⑦ 接口用例生成+测试**（4 个技能阶段），以及 ⑤ 内部之外的 ⑨⑩ 派生项。
- **三条硬规则实测成立**：真实失败不伪造成功、不静默回落 Mock、必须可重试可追溯。
- **2026-11-13/14 验收**：`mvn clean test` **516/0/0/5 skipped**（v1.1.1 基线 307；v1.2 首轮 393，修正轮 +13；合入 main 后复跑 516）、12 条 DoD **11 通过 + 1 部分覆盖**（八类失败场景**修正轮实测 7 类全 PASS / 103 条断言 0 失败**，第 7 类源码无对应文案判为不可构造）、三档布局 **113/113**、G0 密钥边界通过（`apiKeyEnc` 不出网）。
- **修正轮（11-14）**：补测八类失败场景时暴露四类「测得出来但看不出来」的问题——失败留痕缺四列、失败原因读不到、`total` 非本页条件口径、部分错误文案不含 HTTP 状态码，已全部修复并回归。四列验收口径按三档记录：`prose-l5` 有值（唯一验证点）、`empty-output` 属已知缺口（响应体有元信息但 `parseSuccess` 提前抛出未回填）、其余 5 类按设计 null。**注意 `total` 语义已变更**（旧 `total=25 / records=2` 是 bug，现 `total=2 / records=2`）。

```bash
./build-all.sh                                  # 前端构建 + 后端打包 + 自检
java -jar backend/target/ai-rd-platform-1.0.0.jar   # 源码 pom 版本仍为 1.0.0
# 浏览器打开 http://localhost:8080
```

演示账号：`admin` / `reqm` / `dev` / `qa` / `biz`，密码均为 `123456`。

## 二、已完成的关键能力

| 模块 | 状态 | 备注 |
|---|---|---|
| 八阶段流水线（① 需求评审 → ② 需规生成 → ③ 需规评审 → ④ 特性故事 → ⑤ 代码生成+评审 → ⑥ 单测生成+验证 → ⑦ 接口案例测试 → ⑧ 测试报告） | 完成 | 每阶段支持「通过 / 驳回 / 打回」多条路径；口径以 `MergedStageEnum` 为准 |
| RBAC（菜单级 + 按钮级，5 预设角色） | 完成 | 阶段确认权按枚举判定，非权限点 |
| 投产计划（三层级：需求 → 特性 → 故事） | 完成 | 候选过滤 + 全文检索 + 分层视觉 |
| 提测（特性级 12/13 阶段）与迭代 | 完成 | |
| 数据维护（管理员一键清除业务数据） | 完成 | 双因子校验 + 自动备份 + 播种封锁 |
| 仓库与代码记忆、Git 凭据 | 完成 | |
| AI 生成（Mock / OpenAI 兼容） | 完成 | **v1.2**：真实模型已接入 ①②③④⑪；⑤⑥⑦⑧⑨⑩ 仍 Mock 并如实标注。双模式可切换、模型配置即时生效（不重启）。**2026-11-15 校准**：本行「⑤⑥⑦⑧⑨⑩ 仍 Mock」已过期，现为 7/11 技能阶段走真实（含 ⑤ 生成+评审、⑧），仍 Mock 的只有 ⑥⑦；详见本文开头「真实接入范围」下的校准说明 |
| **真实 AI 接入（v1.2 新增）** | 完成 | `AiGateway` 门面 + `AiClient` 协议客户端 + `AiGatewayRouter` 运行时路由；`AiStagePolicy` 是路由与徽标的**唯一真源**；每次调用留痕（模型/token/耗时/Skill 版本/aiMode/错误码）；解析失败也留痕（`REQUIRES_NEW` 独立事务） |
| **三处「一眼可见」标注（v1.2 新增）** | 完成 | 页头三态徽标（真实/混合/Mock，阶段编号动态）、产物签名条五要素、执行留痕卡；值只认后端 `aiMode`，前端不硬编码 |
| **审计日志只读页（v1.0 新增）** | 完成 | 系统管理 → 审计日志：服务端分页 + 按需求筛选 + 导出封顶 5 万条；无详情/编辑 |
| **界面与布局（v1.1 新增）** | 完成 | B 方案视觉 + 可折叠侧边栏（224/64、默认展开、记忆、≤1280 自动收起）、面包屑 + 全局搜索、详情竖向阶段轨 + 右侧上下文栏、工作台分组、提测批量 |
| **五档分辨率适配（v1.1 新增）** | 完成 | 2560/2048/1920/1440/1280 无横裁；正文/表单 ≤1400 居中、表格铺满；表头 44/行高 60（≥1920 且高≥1100），1920×1080 为 37/55 |
| **P1 任务阻塞修复（v1.1 新增）** | 完成 | 提测操作列可见、详情阶段自动跟随（含 A2 锁定/同阶段不误触）、④ 门禁内联抽屉、审计三条件检索、交付设定预警按 mock 分级 |

## 三、近期修复记录（按时间倒序）

| 日期 | 问题 | 处理 |
|---|---|---|
| 11-14 | 失败留痕在真实解析失败时查不到（接口报 502，`/ai/executions` 却 total 不变） | `RealAiGateway` 的 `review` / `specReview` / `fileResults` 等解析失败分支改为**先写失败留痕再抛异常**，写入走 `REQUIRES_NEW` 独立事务；已用假上游复现并回归（503/502 + `FAILED` + `AI_OUTPUT_INVALID` 落库） |
| 11-14 | 失败留痕「有行没料」：`modelName` / `promptTokens` / `completionTokens` / `finishReason` 四列为 null，看不出是哪次调用、花了多少 token | `AiRunRecorder.recordFailure` 增加可空 `AiRunMeta` 入参（旧 6 参重载保留），`writeFailureRow` 从 meta 填四列；解析失败分支传 `out.meta`。`prose-l5` 实测 `fake-model / 1200 / 180 / stop` |
| 11-14 | 失败原因读不到：错误原文只在 `execResultJson`，卡片只能看到枚举名 | `AiExecutionVO` 加 `errorMessage`（additive）；`errorCode`（枚举）与 `errorMessage`（中文人话）语义分开 |
| 11-14 | `total` 不是本页查询条件口径：`stage=X` 查出 2 条却回 `total=25`，翻到第 2 页是空的 | 过滤下沉仓库层 `findByRequirementIdAndStageAndAiMode`，`total` 与 `records` 同口径。**行为变更**：`total` 改本阶段口径；反向用例 `stage=CODE_GENERATE` 等由 ≥1 变 0 |
| 11-14 | 401/403/404/429/400 的错误文案不含原始状态码，库里查不到、只能翻服务端日志 | `OpenAiCompatAiClient.classify()` 四组分支文案补 `（HTTP <status>）`；只动文案，`AiErrorCode` 与 `AiErrorSanitizer` 一行不改 |
| 11-14 | 徽标与行为必然不一致：路由看全局 `AiMode`，徽标另有一份 `REAL_STAGES` | 名单提到 `AiStagePolicy`，**路由与展示共用同一份**；补齐 ③。结构上不可能再对不上 |
| 11-14 | ①④ 确认接口同步跑完整条 AI 链，真实模型下必破前端 60s 超时，产生「页面说失败、库里其实成功」 | 卡点确认改**异步**：同步只做状态流转 + 落任务，AI 编排异步跑；实测 ①71ms / ②85ms / ③69ms / ④73ms |
| 11-14 | `ping` 只给 8 token，推理模型全被 `reasoning_content` 吃掉、`content` 为空 | `PING_MAX_TOKENS` 提到 256；连通性探测与业务生成分离 |
| 11-14 | ④ 特性故事阶段用 Mock 却标记为 `AI_GENERATED`（冒充真实） | 改为按实际 `aiMode` 标记；历史 Mock 数据一律 `MOCK` |
| 11-14 | 生成失败后状态卡在 `SPEC_GENERATING` / `FEATURE_STORY_GENERATING` 无出路 | `StateMachineService` 给两个生成中间态补回退边 |
| 11-08 | v1.1 界面与 P1 收口：B 方案视觉 + 可折叠侧边栏、2K/五档适配；修 5 个 P1 与 A2 两条逻辑缺口（D1–D5） | 全部通过验收：307 用例、五档 114/114、E2E 25/25、P1 全绿；详见第十节 |
| 11-07 | v1.0 稳定与性能收口（P0×3 / P1×5 / 性能处方×5） | 全部落地并通过端到端与三档压测，详见第八节 |
| 11-07 | 文档与代码口径不一致：`README.md` 写「Flyway 当前 v15 / 218 个单测」，`AGENTS.md` 与本节表格的八阶段措辞（含「交付设定」）与枚举不符，且卡点角色写成「① 需求负责人 ③④ 需求负责人 ⑤⑥⑦ 开发」 | 按代码实测校准：单测 **299**、迁移 **v21 / 14 个脚本**、八阶段以 `MergedStageEnum` 为准、卡点角色 **①④ 需求管理员 / ③ 开发 / ⑧ QA，②⑤⑥⑦ 无人工确认**；`AGENTS.md` 补「SSH 不通时 HTTPS + PAT」同步方式 |
| 11-06 | 投产项候选树三层视觉无区分 | 按层级加字号/字重/底色/竖条/分隔线，编号等宽对齐 |
| 11-06 | 数据清除并发互斥失效（锁在事务提交前释放） | 改 `TransactionLock` + `TransactionTemplate` 显式控制边界 |
| 11-06 | H2 Console 经对外端口可达（数据库控制台裸奔） | Security 层 `denyAll` + 关闭 console 双保险 |
| 11-05 | 需求管理 Tab 计数忽有忽无、数量错位 | 后端新增 `GET /requirements/counts`（DB COUNT 权威口径），前端两 Tab 同源恒定显示 |
| 11-05 | 投产项弹窗过长、已加入项仍展示 | 加宽 900px、默认折叠、一键展开、后端过滤、全文检索 |
| 11-04 | 投产清单故事行出现无效「+」展开图标 | 后端叶子节点不再输出空 `children`；前端 `showExpandColumn: false` |
| 11-04 | 「已完成」需求 ④ 门禁可被绕过 | 门禁前置到 `transition` 之前，409 不推进状态 |

## 四、已定口径（2026-11-07 拍板，已全部落地）

> 三项 P0 与五项 P1 已在 v1.0 实现并通过验收，落地结果与证据见第八节。

### P0 · 影响流程正确性

| # | 事项 | 定稿口径 | 依据 |
|---|---|---|---|
| 1 | 「已完成」需求何时离开在办 | **保持手动归档**；仅在「在办」页签增加「已完成」筛选（默认「全部」），不自动移出 | 自动移出会让用户以为需求丢失；已完成但未归档的需求仍需在办可见 |
| 2 | ④ 门禁「已确认」判据是否加严 | **维持现状**；前端阻断只认「涉及仓库为空」，提示改为中性「待确认」；后端判据「仓库非空且人工确认」不动（`RepoScopeResolver`） | 加严判据会阻断既有流程；刺眼提示的根因是前端把 localStorage 的 `confirmed` 当阻断条件，改展示即可 |
| 3 | 阻断处置路径绕过 ④ 门禁 | **放行前补同一道 ④ 门禁**，且必须放在 `stateMachine.transition` 之前；⑫⑬ 退回重跑同批补 | 铁律 5；否则「阻断 → 放行」可绕过 ④ 门禁 |

### P1 · 用户可见的错误

| # | 事项 | 现象 | 本轮验收口径 |
|---|---|---|---|
| 4 | 首次生成就写「本次为返工触发的重新生成」 | 无打回来源时仍无条件拼「返工」 | 首次生成文案不含「返工」；打回/退回/人工重试各有来源词 |
| 5 | 时间比本地慢 8 小时 | `formatTime` 直接截 UTC 字符串 | 全站按北京时间 `yyyy-MM-dd HH:mm` 展示，服务器时区为 UTC 时也正确 |
| 6 | counts 接口失败会弹英文原始报错 | `requirementApi.counts()` 未加 `silent` | 失败静默降级，不弹英文原文；页签退化为无数字，列表不受影响 |
| 7 | Mock 生成类名与需求语义无关 | 固定词池按 id 取模 | 类名词根取自需求标题关键词（播种数据已覆盖汇款/开户/贷款/支付） |
| 8 | 测试报告「生成时间」来源存疑 | `/test-report` 只返回 markdown | 接口返回真实生成时间与版本，前端显示真实时刻；缺时间显示「—」不伪造 |

## 五、性能：v1.0/v1.1 已优化并复测

> 基线（优化前）结论保留，用来说明「为什么改」；v1.0 复测与证据见 [`v1.0-三档压测报告.md`](v1.0-三档压测报告.md) 与 [`ARCH-性能复核报告-阶段3.md`](ARCH-性能复核报告-阶段3.md)。

### 5.1 基线（优化前，2026-11-06）

压测环境：4 vCPU / 8 GB / H2，独立库，三档数据（S 现状 / M 半年 / L 三年）。

| 场景 | 结论 |
|---|---|
| S 现状（10 需求） | 全部接口毫秒级，P95 ≤ 5ms |
| M 半年（200 需求 / 4000 故事 / 5 万审计） | 能用，但审计日志页单次 13.5 MB、并发 10 时 P95 1.8s 并出现 500 |
| L 三年（1000 需求 / 2 万故事 / 30 万审计） | **会垮**：审计日志接口单次 81.5 MB，并发 10 时 OOM（36.7% 请求 500）或 152s 超时 |

根因：零分页 + 四处 N+1（单请求 SQL 条数：`submit-tests` 9008、`todos` 4994、`selectable-tree` 3051、`requirements` 1003），以及 Hikari 连接池偏小。

### 5.2 v1.0 复测（L 档 30 万审计 / 并发 10）

复测环境：本机 8 核 / 7.9 GB，H2 **file** 库，单实例、未调堆；每档 200 请求、10 进程并发。

| 指标 | 基线 | v1.0 实测 | 结论 |
|---|---|---|---|
| 审计接口响应体（`page=1&size=20`） | 81.5 MB | **5.1 KB** | 降 99.99% |
| 审计接口 P95 | 152 s 超时 | **176 ~ 375 ms**（隔离两轮；M 档热态 109.8 ms） | < 1 s |
| 500 / OOM | 36.7% 请求 500 / OOM | **0 / 0**（进程 RSS 963 MB ~ 1.14 GB） | 通过 |

五项处方落地结果（业务 SQL 条数，架构师复核）：

| # | 处方 | 结果 |
|---|---|---|
| 1 | 审计日志 `Pageable` + `created_at` 索引（Flyway V21） | 81.5 MB → **5.1 KB**；单请求业务 SQL **2 条** |
| 2 | `selectableTree` 批量查询 | 3051 → **5 条**；但 L 档仍 4.1 MB / P95 ≈12 s（契约问题，见 5.3） |
| 3 | `RequirementService.list` 预取 plan 建 Map | 1003 → **2 条** |
| 4 | `submit-tests` / `todos` 批量化 | 9008 / 4994 → **4 / 7 条** |
| 5 | HikariCP 10 → 20 | 运行态 **20**（须在 2/3/4 之后） |

### 5.3 遗留（不构成本轮阻塞，建议 v1.1）

1. **`selectable-tree` 在 L 档 4.1 MB / P95 12 s**：既有「一次性返回全部候选（1000 需求 × 2 万故事）」业务契约，SQL 已优化到 5 条、不是 N+1；**远小于原故障 81.5 MB，且未触发 OOM**。懒加载列 v1.2 候选。
2. **H2 上审计全局排序仍 tableScan**：30 万行冷态 1.6~2 s、热态 P95 176~375 ms（不同轮次）；MySQL/GoldenDB 须在部署检查项对 `audit_log(created_at)` 做 `EXPLAIN` 确认走 `idx_al_created_at`。
3. **同机多实例会放大长尾**：L 档三 JVM 共存时审计 P95 可劣化到 3 s；交付按**单实例单进程**部署。
4. 批量 `IN` 列表（1000 需求 / 3000 特性）在 GoldenDB 的参数上限未在真实库验证；部署前用 L 档验一次，必要时按 500 分片。

> **注意**：加大堆内存**不能**解决审计日志问题，只会把「快速报错」变成「静默卡死 + 进程被内核杀掉」。根因是响应体无上限——已由分页解决。

### 5.4 v1.1 复核（M 档 5 万审计，同机同库 A/B 对照）

| 版本 | 热态 p95（并发 10） | 审计响应体 | 500 / OOM |
|---|---|---|---|
| v1.0 | 738 ms | 5.1 KB | 0 / 0 |
| v1.1 | **741 ms** | 7.0 KB | 0 / 0 |

结论：**不回退**。响应体 +1.9 KB 来自新增 `requirementCode/requirementTitle` 字段；冷轮次方差大（1865 vs 1073 ms）是同机多实例噪声，不作为判定。

## 六、工程约定（改动必读）

1. **构建必须走 `./build-all.sh`**，不要只 `mvn package`——前者才会把前端产物打进 jar 并做自检。只改源码不重新打包，用户看到的还是旧界面。
2. **测试计数必须用 `mvn clean test`**。`target/` 里残留的 surefire 报告会导致数字虚高（曾出现「266 全绿」实为 264 的情况）。
   - **本机（这台 Windows 开发机）不能直接 `mvn clean test`**，三个坑必须一起绕：① `JAVA_HOME` 要用 Windows 形式（`tools\jdk-17.0.13+11`），`mvn.cmd` 不认 MSYS 路径；② 必须挂 `-DargLine=-javaagent:...byte-buddy-agent-1.14.13.jar`，否则 Mockito 的 MockMaker 初始化失败，两百多个用例全红；③ 系统 `TEMP` 不可写，要指到工作区 `tools/tmp/surefire`，否则 surefire 建临时目录抛 `IOException`。三条都封装在 `run-tests-merge.sh` 里。
     - ⚠️ **那个脚本在「工作区」级、不在仓库里**：路径是 `<workspace>/tools/run-tests-merge.sh` 与 `<workspace>/tools/jdk-17.0.13+11`（本机即 `default-workspace/tools/…`），**未被 git 跟踪**——`ls ai-rd-platform/tools/` 只有 `tmp`。**新克隆/换机拿不到它**，别按文档里的相对路径去仓库里找，找不到不代表环境坏了。
   - **等价手工路径（QA 实测跑通，两条路并存、结果一致，不是矛盾）**——想看清每一步时用这组：
     ```bash
     cd backend
     export JAVA_HOME="/c/Users/winc2/WorkBuddy/AI需求工作台/toolchain/jdk-17.0.2"
     export PATH="$JAVA_HOME/bin:/c/Users/winc2/WorkBuddy/AI需求工作台/toolchain/apache-maven-3.9.9/bin:$PATH"
     mvn -v                 # 期望：Apache Maven 3.9.9 / Java version: 17.0.2
     mvn -B -o clean test
     ```
     - **`JAVA_HOME` 的形式取决于你调哪个入口**：走 **`mvn`（Git Bash 的 shell 脚本）→ 用 `/c/...`**；走 **`mvn.cmd`（Windows 批处理）→ 用 `C:\...`**。上面第 ① 条说的"Windows 形式"针对的是 `mvn.cmd`，两者不冲突。
     - **路径里有中文（`AI需求工作台`），必须加引号**，否则空格/编码会把 `JAVA_HOME` 切坏。
     - ⚠️ **`platform encoding: GBK` ⇒ surefire 控制台的中文会是乱码**（你会看到 `Maven home: C:\Users\...\AI???̨\...` 这种），**这不是环境坏了、也不是日志损坏**，只是控制台编码。**看到乱码别去查编码问题。**
   - **`backend/target/` 是独占资源**：同一时刻只允许一个 maven 进程。两个进程同时碰它（一个在 `clean`、一个在读 `target/classes`）会产生大批假失败——实测撞出过 `NoClassDefFoundError: CodeGenOutboxVO$ExpectedFileVO`、`PublishRecoveryJob$1`、`No qualifying bean of type 'GitLabApiClient'` 共 65 个 error，全是 `target/` 被半途删除导致的假象，代码一行没错。**跑之前先在群里说一句**，或者确认没有别的进程在用。
     - ⚠️ **独占的单位是「目录」，不是「worktree」**：只要两个人落在**同一个 checkout**，隔离就是假的。实测两次都发生在主 worktree（`ai-rd-platform`）里——一个人 `clean`，把另一个正在跑测试的 JVM 的 classpath 抽掉。**判据**：`mvn` 命令行里的 `-Dmaven.multiModuleProjectDirectory`（或你自己的 `pwd`）必须是你打算跑的那个目录；在隔离 worktree 里跑，开跑 5 秒后该 worktree 的 `backend/target` 必须存在，否则说明跑错地方了。
     - ⚠️ **它会毁掉整轮测试，不只是编译**：2026-11-25 02:01–02:03 实测，全量跑到一半被并发 `clean` 打断 → `Tests run: 1131, Failures: 13, Errors: 648`、`BUILD FAILURE`。648 个 error **全是 `ClassNotFoundException` 打在内部类/延迟加载类上**（`DataInitializer$1RepoDef`、`AiRunQueryService$1`、`ReviewOutput`），没有一个断言失败。**看起来像"代码大面积坏了"，实际代码一行没错。**
     - **指纹：先看异常类型，再看重跑，别看 `Failures` 多寡。**
       - **异常类型**：`ClassNotFoundException` / `NoClassDefFoundError`（尤其打在**内部类/延迟加载类**上，如 `Xxx$1`、`Xxx$Fixture`）或 `ApplicationContext failure threshold exceeded` ⇒ **先判环境，不是缺陷**。
       - **报告覆盖度**：真缺陷时 213 个测试类都该有报告；上下文崩塌时后面整片类被跳过（本次只跑到 1131 条就中断）。
       - **重跑一次**：消失 ⇒ 环境问题；稳定复现 ⇒ 才算缺陷。
       - ⚠️ **不要用 `Failures` 的比例当判据**：实测 `Failures: 13 / Errors: 648`，那 13 个 failure 全是"上下文没起来、断言拿不到数据"，**一个真缺陷都没有**；但 `Failures: 80 / Errors: 200` 这种形状也不该按比例去猜。**"很小"这种词没法复算，异常类型和重跑可以。**
     - **`-Dtest=` 定向跑也不安全**：它照样执行 `clean` + 全量重编译，一样会抽掉别人的 classpath。「只跑三个类」不是豁免理由。
     - **开跑前的判据（当场可验，别信任何人）**：
       ```bash
       n1=$(find backend/target/classes -name "*.class" | wc -l); sleep 2
       n2=$(find backend/target/classes -name "*.class" | wc -l)
       [ "$n1" = "$n2" ] || echo "有人在编译，别跑"
       ```
       两次不一致就等它结束；一致也不等于安全（别人可能刚开始），所以**仍要在群里占位**。
   - **`target/` 相关症状是同一个根因的两层，别当三件独立的事**：`target/` 是**跨次累积**的共享目录。
     - **编译层**（`target/classes` 半写）→ 报「找不到符号 X」，X 每次不同；`clean` 删不掉时也会出现。
     - **统计层**（`target/surefire-reports/` **不清空时是「多次运行的叠加」，不是「本次运行的记录」**）→ 数字虚高（266 实为 264），或**把别人的失败算到自己头上**。
   - ⚠️ **不要在构建进行中从 `target/surefire-reports/` 推任何数**（文件数、用例数、失败数都可能正在被重写；可能偏多也可能偏少）。**判据：隔几秒数两次 `TEST-*.xml` 文件数，不一致就说明有构建在跑**——等它结束再说。
   - **跑完立刻验一条不变量（对账法）**：`clean` 全量跑完后，**逐报告求和必须等于 Maven 聚合行**——
     ```bash
     grep -h -o 'tests="[0-9]*"' target/surefire-reports/TEST-*.xml | sed 's/[^0-9]//g' | awk '{s+=$1} END{print s}'
     ```
     结果必须等于 `[WARNING] Tests run: N, ...` 里的 **N**。**不等 = 报告目录被污染（跨次叠加），那个数不能用。**
     （`1304` 之所以可信，三条证据：① 带 `clean`，整个 `target/` 被删后才跑；② **213 个报告逐份求和 = `tests 1304 / failures 0 / errors 0 / skipped 6`，与聚合行逐项相等**；③ 在独立 worktree（精确 checkout 到 `2c6e8e4`）跑，与前两次同口径。**不要相信报告目录，让它自己跟聚合行对账。**）
3. **界面缺陷必须在真实入口用浏览器验证**，单元测试抓不到「数字闪一下」这类瞬时问题。建议用 25ms 间隔采样 DOM。
4. **阶段确认权按 `MergedStageEnum.getConfirmRole()` 判定**，只改数据库授权不生效。
5. **门禁类校验必须放在 `stateMachine.transition` 之前**，否则状态会先推进再报错。
6. **每次代码更新后必须同步到 GitHub**（见本文件第七节末尾）。无论在哪台机器、哪个平台开发，改完就推，不要攒。同步命令：`./sync.sh "说明"`。
7. **断言必须落在链路末端，不能停在"算值那一步"**。凡是「A 算 → B 组装 → C 展示」的链路，单测把 A 测成全绿也挡不住 B 里漏填一行——本仓已经栽过两次：`retryableState` 加了字段却没人填（恒 `null`）、`RepoLeaderVO.git` 判定算出来了但列表页没带出去。判据：**至少有一条用例经控制器/接口断言最终字段**（例：`controllerListFlowsResolverOutputIntoVO` 走 `RepoLeaderController.list()` 断 `VO.git.state()/stateLabel()/hint()`）。**这类缺陷的形态是"算得出来、没接上线"，而它单测永远抓不到。**
8. **同一句话在不同分支里有两份字面量时，两份都要有断言**。只守其中一份 ＝ 另一份可被随意删改而不报警。实测（2026-11-25）：关闭态 `OK` 的 hint（`LeaderGitIdentityResolver.java:117`）里那句「平台只校验配置，不验证提交人身份」，**整句删掉后 24 条用例全绿**——因为唯一守着这句话的断言在**开启态**用例（`okHintDeniesIdentityVerification`）里，而关闭态这段是另一份字面量、无人守；偏偏**默认配置下所有用户看到的正是关闭态这段**。**判据**：先把该文案的所有副本 grep 出来，逐个确认有用例断言；两份分别断，不能断一份然后指望另一份"顺带被覆盖"。**它和第 7 条是一对**：第 7 条治"只测算值、不测接线"，本条治"只守一份副本、以为守住了全部"。
   - **而"断言到底补没补上"，不能用"测试全绿"来判断——缺口存在时也是全绿。**判据：**把被测行为改坏一次，确认它变红；变不红 = 没有断言在守。**今晚的实证：同一条变异（删掉 hint 里的「平台只校验配置，不验证提交人身份」）在 `71f09e0` 是 **24 条全绿**、在 `2c6e8e4` 是**红**——两次只换了代码版本。所以**「补了断言」和「缺口闭合」是两件事，中间必须有一次变异**；只看"他加了 `assertEquals`、测试还是全绿"分辨不出来，**全绿恰恰是缺口存在时的样子**。**「绿」是一个状态，「能变红」才是一个能力。**
9. **凡是用来"代替"真判据的便宜指标，都要同时写出它在什么情况下会失效——写不出来 = 它还不是判据，只是线索。** 同一晚踩了四次同一个形状：**用一个便宜且通常相关的代理指标，代替了真判据。**

   | 代理指标 | 它真正代表的东西 | 它失效的那一次 |
   |---|---|---|
   | `grep "@Test"` 子串 | 用例注解 | `@TestPropertySource` 也叫 `@Test`（数出 1288 而非 1287） |
   | 代码注释 | 运行时行为 | 注释没跟上改动 |
   | `mvn -v` 的输出顺序 | 包装器是否可用 | 顺序不是契约 |
   | 工作树干净 | 你测的就是那棵 | HEAD 可能已前移（docs 提交），源码其实没变 |
   | `Failures` 很小 | 上下文崩塌 | 13 个 failure 也算"小"，80 就不算 |

   代理指标的共同点：**便宜、通常对、但没有契约**。所以写文档时除了结论，必须写"**这个指标在什么情况下会骗你**"——**有契约的才配叫判据**（例：`git diff --name-only <锚点>..HEAD -- backend/ frontend/` 判空、异常类型、重跑是否复现、把行为改坏能否变红）。**这条是第 7、8 条的上位规则**：那两条讲的都是"某个便宜指标（全绿 / 一份副本）代替了真判据（能变红 / 全部副本都有断言）"。
10. **`assumeTrue` 不是一个测试特性，是一个缺陷出口——它让"没测"和"测过且通过"在报告里长得一模一样。**
    - 实例（2026-11-25，`AiOrchestrationDispatcherTest.asyncDispatchAdvancesTaskState`）：用例的前提是"种子库里正好有一条 `SPEC_APPROVED` 需求"，种子变了 → `assumeTrue` 跳过 → 聚合行只体现为 `Skipped +1`。**ASYNC 派发链（确认后任务真的交给执行器）因此零覆盖，而报告全绿。**
    - **判据不是"看着像会跑到"，而是 `Skipped` 数**：基线 `1304 / 0 / 0 / 6` 里的那个 6 就藏着它。**每个 skip 都要能说出"它为什么可以不在本机跑"，说不出来就是缺口。**
    - **修法是造起点，不是补种子**：本用例改成自己把需求置 `SPEC_APPROVED`（`@Transactional` 回滚，不污染种子），再用**录播派发器**断言"派发一次、taskId 已落库为 PENDING、上下文任务 ID 一致、**派发那一刻**需求已是 `FEATURE_STORY_GENERATING`"。最后一条必须打在"派发那一刻"（在替身里读状态），打在"跑完之后"则把两行顺序调换也照样绿。
    - **不要把所有 `assumeTrue` 一刀切成 `fail`**：`AiSkillContractDriftTest` 那几处是在找 `docs/.../SKILL.md`，换台机器/换检出目录就找不到，切成 `fail` 会造出成片假失败——**判据一旦开始误报，就会被下一个人删掉**。判别标准是：**这个前提在本仓库里是否必然成立**（种子数据：不必然 → 自造；仓库内文件：成立 → 缺失就该红）。
11. **期望值与被测值同源时，`equals` 只能证明"两边一样"，不能证明"这句话是句话"。**
    - 同源包括：同一个文件里的两个字面量、同一次编码转换、同一个常量。最典型的失效是**源文件编码被改成 GBK 后按 UTF-8 编译**——生产文案与测试期望值一起变成乱码，`assertEquals` 仍然绿，用户看到的是 `æœ¬æ¬¡`。
    - **补法必须是"不依赖期望值"的判据**，不是再写一遍期望值。本仓落的是一条字符集判据（`support/TextInvariants`）：正常中文提示的非 ASCII 字符只会落在中文/中文标点/全角/通用标点/圈号/箭头这几个区块，乱码字符落不进去，与"期望值写的是什么"无关。**变异证明**：生产与测试字面量同步把「本次」写成「æœ¬」→ `equals` 绿、`assertReadable` 红（报"第 56 位是「æ」(U+E6)"）。
    - **它拦不住什么要一起写**：用词被改成另一个正常的词、整句换成语义相反的句子——那些仍靠 `equals` 与评审。**`equals` 守"是不是这一句"，字符集判据守"这是不是一句话"，两者不可互相替代。**
    - 顺带一条：句末终止符那种检查**只给契约上的整句用**（tooltip、导出列），别套在短消息上——「模型服务异常（HTTP 503），已自动重试仍失败」本来就不带句号，强加会造假失败。

## 七、代码仓库与协作方式

```bash
git clone git@github.com:winc218/ai-rd-platform.git   # private
```

- **远程**：`git@github.com:winc218/ai-rd-platform.git`，单分支 `main`，单人协作无 PR 流程。
- **认证**：SSH（ed25519）。`git remote -v` 中不含任何凭证；历史上用过的 PAT 已全部吊销，仓库地址已从 https 切为 SSH。
- **未入库内容**：`node_modules`、`backend/target`、`data/`、`_delivery/` 均由 `.gitignore` 排除。构建产物不随仓库分发，克隆后需自行执行 `./build-all.sh`。

### 同步约定（硬性）

**每次代码更新后必须同步到 GitHub**，无论在哪台机器、哪个平台开发。这是跨平台续接开发的前提——进度只存在于本地，换平台即丢失。

```bash
./sync.sh "说明这次改了什么"      # 提交 + 推送 + 一致性校验
```

`sync.sh` 的行为：无改动时仅推送已有提交 → 有改动且未给说明则拒绝 → 推送前检查远程是否领先（避免分叉）→ 推送后比对本地与远程 SHA。

新接入的协作者（人或 AI）请先读仓库根目录的 [`AGENTS.md`](../AGENTS.md)。

### 沟通记录快照（`docs/session-logs/`）

该目录是**某一时刻**的协作记录快照，会随对话推进而过期。更新时必须做三件事，缺一不可：

1. 剥离平台注入块：`<system-reminder>`、`<task-notification>`、`<additional_data>`（含被 trace 截断的未闭合形态）。
2. 替换凭证：`ghp_*`、`github_pat_*`、`glpat-*` 及裸 token 主体统一替换为 `<REDACTED>`。
3. **重新读取生成后的文件做自检**，确认关键 token 残留计数为 0 再提交。不要只相信写入时的统计。

## 八、v1.0 交付说明（2026-11-07）

### 8.1 本轮交付内容

**P0 × 3（流程正确性）**

1. 「已完成」需求保持手动归档，需求列表「在办」页签新增「只看已完成」筛选（默认「全部」）。
2. ④ 门禁判据不变（仓库非空且人工确认），前端阻断改以「仓库为空」为准，提示统一为中性「待确认」。
3. 阻断处置 `FORCE_PASS` 放行前补 ④ 门禁，校验先于任何 `stateMachine.transition`；⑫⑬ 退回重跑同批补齐。

**P1 × 5（用户可见错误）**

4. 生成完成文案不再无条件写「返工」：首次生成无来源词，打回/退回/人工重试各有来源词。
5. 全站时间按北京时间展示（不再慢 8 小时）。
6. counts 接口失败静默降级，不再弹英文原始报错。
7. Mock 生成的类名/文件名带需求语义（汇款/开户/贷款/支付等主题词）。
8. ⑧ 测试报告「生成时间」取真实生成时刻（接口返回版本与时间），缺时间显示「—」。

**性能处方 × 5 + 审计页**

- 审计日志分页（Flyway V21 + `created_at` 索引）、`selectableTree` 批量、`requirements` 预取、`submit-tests`/`todos` 批量、Hikari 10 → 20。
- 新增「系统管理 → 审计日志」只读页：列表 + 服务端分页 + 按需求筛选 + 导出封顶（不做详情/编辑/导出入口以外的能力）。

### 8.2 验收结论（证据可复现）

| 项 | 实测 | 证据 |
|---|---|---|
| 全量回归 | **Tests run: 299, Failures: 0, Errors: 0** + BUILD SUCCESS | [`v1.0-验收报告.md`](v1.0-验收报告.md) §二 |
| 前端类型检查 | `tsc --noEmit` exit 0 | 同上 §二 |
| 构建与产物 | jar **94.2 MB**；jar 内 `static/index.html` 与 `dist` SHA-256 **一致** | 同上 §三 |
| 启动冒烟 | `admin/123456` 登录 200；`GET /` 200；`/audit-logs` 返回 `PageVO` 字段齐全 | 同上 §四 |
| 端到端 | **25/25 步全过**（主链路八阶段到 COMPLETED；④ 门禁反向、阻断放行、打回、⑫⑬ 退回重跑各一次） | `docs/perf/e2e-acceptance.ps1`；`docs/evidence/v1.0/P4-E2E-acceptance.json` |
| 三档压测 | L 档审计 **5.1 KB / P95 176~375 ms / 0 个 500、0 OOM** | [`v1.0-三档压测报告.md`](v1.0-三档压测报告.md) §一 |

> 用例口径：285 条基线 → 阶段 2 增补（门禁回归）→ 阶段 4 新增 8 条审计分页/导出契约用例（`AuditLogPagingContractTest`），**最终 299 条**。

### 8.3 已知限制（交付需知）

1. **`selectable-tree` 在 L 档 4.1 MB / P95 12 s**：既有一次性返回契约，不 OOM；懒加载列 v1.2 候选。
2. **H2 全局审计排序 tableScan**：30 万行热态 P95 176 ms，偶发 Max 1.9~3.1 s；MySQL/GoldenDB 需按部署手册 `EXPLAIN` 验证 `idx_al_created_at`。
3. **审计导出上限 5 万条**：超限返回 400，要求按需求筛选分批导出（在线分页不受限）。
4. **未接入真实 AI 模型**：全链路为 Mock 拟真，真实模型接入清单列 v1.2；`AiGateway` 替换位、JSON 校验与修复重试接口已预留。
   > **2026-11-15 校准：本条已失效**。真实模型已接入 7/11 技能阶段（见文首），⑤ 也已改成提交模型真实产物。**仍有效的同类限制是**：第 6/7 阶段（单测、接口用例）为 Mock，且 ⑦ 产物是 `cases[]` JSON 而非可执行代码（问题在产物建模，不在模型）。
5. **同机多实例放大长尾**：交付按单实例单进程部署；>2 个 JVM 时审计 P95 可劣化到 3 s。
6. 凭据主密钥由 `AES_KEY_REF` 指向的环境变量注入；**未配置即拒绝加解密**（见部署手册）。

### 8.4 交付物与部署

- 交付包：`_delivery/`（**不进仓库**），含 `ai-rd-platform-1.0.0.jar` + `SHA256` + 版本号 + 构建时间；核对 jar 内静态资源与 `dist` 一致。
- 部署手册：[`v1.0-部署手册.md`](v1.0-部署手册.md)（JDK 17、环境变量清单、H2 → MySQL/GoldenDB 切换、时区与日志、常见故障、部署检查项）。
- 部署形态：单实例单进程；默认 H2 零依赖，生产 MySQL/GoldenDB + Flyway 自动迁移到 **V21（14 个脚本）**。
- **部署检查项（硬性）**：目标库执行 `EXPLAIN` 确认审计查询走 `audit_log(created_at)` 索引；连接池配额按库调整（默认 20）；生产显式 `SPRING_PROFILES_ACTIVE=prod` 并注入 `CREDENTIAL_AES_KEY_REF` + `AES_KEY_REF`（否则 fail-closed）。

### 8.5 后续版本（v1.2+）候选

1. `selectable-tree` 懒加载（消除 L 档唯一超过 1 s 的接口）。
2. 真实 AI 模型接入（Mock → 真实；失败注入与重跑链路已就位）。
3. 审计导出分批/异步，解除 5 万条上限。
4. GoldenDB 真实库压测 + 批量 `IN` 分片验证。
5. 鉴权 SQL 缓存（P3）。

## 九、v1.1 P1 验收口径（2026-11-08 定稿）

> 范围：产品评估 PR-01 / PR-02 / PR-03 / PR-04 / PR-06 五条 P1。
> **状态：5 条已于 2026-11-08 全部落地并通过验收，落地结果见第十节；本节保留为验收判据基线。**
> 本节即**开发实现口径 + 测试验收判据**；测试执行步骤与证据要求见 [`v1.1-P1修复-验收口径.md`](v1.1-P1修复-验收口径.md)，两处冲突以本节为准。
> 两档视口必须都过：**1440×900 与 1280×720**；每条证据 = 截图 + DOM 数值（`getBoundingClientRect` / `scrollWidth` / `clientWidth`），存 `docs/evidence/v1.1-p1/`。

### 9.1 提测操作列可见可点（PR-01）

**口径**
- 操作列**固定在表格右侧**（AntD `fixed: 'right'`）或压缩到无需横向滚动即可完整可见；中间数据列允许横向滚动。
- **1440 与 1280 同一策略：每行「提测」常显；「标记 UAT 完成 / 提测退回 / UAT 退回」收进同一操作列的「更多」下拉**；所有动作无需横向滚动，展开「更多」后 ≤2 次点击可达。
- 不允许为塞下操作列把「8 阶段完成情况 / 提测状态」压到不可读。

**通过判据（全部满足）**

| # | 判据 |
|---|---|
| 1 | 1440：`scrollLeft=0` 时「操作」表头与每行**常显控件（提测、更多）**完整在视口内（`rect.left ≥ 侧栏右边界` 且 `rect.right ≤ 1440`） |
| 2 | 1280：`scrollLeft=0` 时常显控件完整在视口内（`rect.right ≤ 1280`），不出现「1440 修好、1280 又裁掉」 |
| 3 | 1440 与 1280 均为「提测」常显 +「更多」收起其余三个；展开「更多」后三个动作全部可见、可点，点击行为与 v1.0 一致 |
| 4 | 横向滚动中间列时，操作列 `x` 坐标不变（固定列生效），按钮不被遮罩 |
| 5 | 同一列按钮左右边缘对齐，每行按钮 `x` 极差 ≤1 px；无文字截断/重叠；`document.body.scrollWidth ≤ innerWidth` |
| 6 | 点击行为与 v1.0 一致：提测成功 toast/状态变化、UAT 完成、退回弹窗、权限置灰与 tooltip 均不回归 |

**不通过**：需拖横向滚动条才能发现操作列；按钮被视口或侧栏裁切；为塞列压缩关键数据列；1280 回归。
**回归**：状态页签筛选、搜索、分页、三个弹窗、UAT 流程。

### 9.2 详情页阶段跟随（PR-02）

**口径**
1. **自动切换时机**：仅当需求 `status` 变化导致所处阶段变化（阶段流转完成）时，内容区自动切到新阶段；同阶段内的数据更新（版本号 +1、生成完成但仍在 ④）**不切**。
2. **手动锁定**：用户点击 stepper 任一节点即锁定该节点；锁定期间状态推进**不抢焦点**。面板顶部显示 `查看历史阶段（当前阶段：X）` + `回到当前阶段` 按钮。
3. **解锁规则**：**一次锁定只挡一次流转**——下一次状态流转发生时解除锁定并自动跟随到新阶段；若连续多次流转，跟到最新阶段。
4. **刷新/重新进入**：不保留锁定，**落在当前 `status` 对应阶段**；URL 不出现 stage 参数。
5. **数据安全**：自动跟随不得清空用户未保存的输入；有未保存内容时先保留草稿或先提示，不得静默丢失。

**通过判据（全部满足）**

| # | 判据 |
|---|---|
| 1 | ④ 确认后不点 stepper，3–10 s 内自动显示 ⑧ 测试报告面板（正文/门禁表/QA 确认入口） |
| 2 | stepper 高亮阶段 = 内容区面板阶段 = 当前 `status` 对应阶段（截图 + 状态接口双证） |
| 3 | 手动点 ④ 停留阅读 10 s 不被弹回；再发生一次流转后自动跟到新阶段，且锁标记消失 |
| 4 | 刷新页面后落在当前阶段（不是手动停留阶段）；URL 不变、无整页白屏 |
| 5 | 自动跟随不清空未保存输入（有输入时先提示或保留草稿） |
| 6 | 全程无「页面与流程不同步」的 toast；不出现「确认成功」后还需自己找入口 |

**不通过**：内容停在旧阶段；必须手点/刷新；锁定后永不再跟随；跟随清空输入；跟随到与 status 不符的阶段。
**回归**：stepper 点击联动、审批/打回时间线、打回重跑、②⑤⑥⑦ 自动阶段、⑧ 确认后跳提测。

### 9.3 ④ 门禁内联补仓库（PR-04）

**口径**
- **形态：右侧抽屉**（1440 宽 480 px / 1280 宽 420 px），不离开详情页；不使用居中弹窗，避免遮住阶段内容。
- **打开路径（三选一）**：① 0 关联时点「确认特性与故事」→ **不发请求、不弹 409**，直接打开抽屉；② 页内提示条的「关联仓库」；③ 交付设定页的「关联仓库」。
- **最小流程（1 个仓库 = 3 次点击）**：打开抽屉（1）→ 选仓库（2）→ 点「关联并确认」（3）→ 抽屉自动关闭；随后点「确认特性与故事」继续流程。全程不跳页。
- **AI 仅推测**：抽屉列出并标 `AI 推测·待确认`，提供「确认这些仓库」；点击等同人工确认并写审计。
- **自动确认文案（精确）**：`已自动确认（人工指定即视为确认）`。
  - 第二行仅在能取到真实审计时显示：`关联人：{operator} · 时间：{yyyy-MM-dd HH:mm}`；取不到**整段不显示**，不许兜底假值。
  - 页面任何位置不得出现 `409`、HTTP 状态码、「后端会拒绝」等技术词。
- **交付设定页状态**：已自动确认 → 显示上述徽标 +「重新设定」，**不再显示可点的「确认交付设定」**；仅 AI → `待人工确认（AI 推测 N 个）` + `确认这些仓库`；0 关联 → `未关联仓库` + `关联仓库`。
- **留痕**：人工关联/确认必须走后端既有接口并写 `REPO_LINK_CONFIRM`（操作人 + 时间）；无审计则不得声称「自动确认」。

**通过判据（全部满足）**

| # | 判据 |
|---|---|
| 1 | 0 关联点「确认特性与故事」→ 抽屉打开，无 409、无技术词 toast、页面未跳转 |
| 2 | 选 1 个仓库 →「关联并确认」≤3 次点击完成，抽屉自动关闭，toast 文案与 9.3 精确一致 |
| 3 | 关闭抽屉后 ④ 确认成功并推进；0 关联时仍无法确认（门禁未被削弱） |
| 4 | 审计存在 `REPO_LINK_CONFIRM`，操作人/时间与提示第二行一致；构造无审计数据时第二行整段不显示 |
| 5 | 仅 AI 关联不视为已确认；点「确认这些仓库」后才出现自动确认文案并写审计 |
| 6 | 交付设定页不再出现「已确认」与「确认交付设定」并存的矛盾状态 |

**不通过**：仍需离开详情页/仍弹 409；自动确认但查不到审计；文案与审计不一致；0 关联能直接确认。
**回归**：仓库移除、AI 重新推测、覆盖、交付设定三分区、④ 确认与 ⑤ 门禁。

### 9.4 审计检索（PR-03）

**口径**
- **三个条件**：需求（**编号或名称模糊**）、动作（**下拉单选**，全部动作 + 中文分组）、时间范围。
- **默认值**：时间 = **近 30 天（含今天）**；需求 = 空；动作 = 全部；`page=1`、`size=20`。
- **重置**：恢复上述默认值并把页码回 1；任一条件变更也把页码回 1；查询后条件保留。
- **时间边界**：北京时间；起始日 `00:00:00`（含），结束日次日 `00:00:00`（不含）；起止颠倒或结束日晚于今天 → 就地提示、不发请求。
- **需求列**：显示 `需求编号 + 标题`（如 `REQ-PLAN2026002-005 / 手机银行转账限额优化`）；无需求记录显示 `系统级`；数字 ID 只放 tooltip，不作主展示。
- **动作列**：100% 中文；未登记动作的兜底仅作工程保护，本轮验收不得出现。
- **时间列**：`yyyy-MM-dd HH:mm:ss`（审计到秒）。
- **空态**：`没有符合条件的审计记录` + `清除筛选`（恢复默认）。
- **兼容与性能**：数字 ID 仍可筛、`requirementId` 参数保留；需求信息必须批量取（无 N+1）；M 档 5 万审计 P95 < 300 ms。

**通过判据（全部满足）**

| # | 判据 |
|---|---|
| 1 | 首次进入时间回显「近 30 天」，需求空、动作全部、页码 1；重置后完全一致 |
| 2 | 按需求编号 / 名称关键字 / 数字 ID 三种方式都能查到；不存在的编号显示空态 |
| 3 | 动作下拉选中后仅剩该动作，标签中文；全表无大写枚举码 |
| 4 | 时间范围只返回区间内记录，边界含起始日、不含结束日次日；颠倒/未来日期被拦截 |
| 5 | 任一筛选变更页码回 1；分页 `total` 与结果一致；翻页保留条件 |
| 6 | 需求列显示编号+标题；系统级记录显示「系统级」；无裸数字 ID 主展示 |
| 7 | M 档 5 万审计 P95 < 300 ms，后端证明无 N+1 |

**不通过**：仍只能按数字 ID；出现英文动作码；默认全量导致慢/无空态；筛选后总数不对；系统级记录报错。
**回归**：分页、每页条数、加载失败重试、权限（非管理员不可见）、导出接口字段与上限不变（本轮导出不扩展筛选）。

### 9.5 交付设定预警按运行模式（PR-06）

**口径**
- **唯一事实来源**：后端返回的代码生成运行模式（`PLATFORM/LOCAL` + `gitlab.mock`）；前端不得从 localStorage、URL 或硬编码推断。
- **Mock 演示（`gitlab.mock=true` + PLATFORM）**：中性蓝灰提示，标题 `Mock 演示模式：提交身份未就绪不会真正阻断代码生成`；正文 `接入真实 GitLab 后将按此规则阻断；演示环境可继续。`；明细默认展开；**不出现红色、「将阻断」**。
- **真实 GitLab（`mock=false` + PLATFORM）**：红色 `提交身份未就绪 · 代码生成将阻断` + 明细 + 修复入口。
- **LOCAL 本地 Agent**：红色（平台侧确实会阻断，语义成立），文案按本地生成语义。
- **⑤ 已完成**：沿用现有灰色「已完成」降级，不转红。
- 同一页面不得同时出现「不会阻断」与「将阻断」两种结论。

**通过判据（全部满足）**

| # | 判据 |
|---|---|
| 1 | 当前默认 Mock：交付设定第 ② 区为中性提示，无红色/⛔/「将阻断」；⑤ 可正常通过 |
| 2 | 切 `gitlab.mock=false`（改配置重启）后刷新：同区变红色「代码生成将阻断」，明细与修复入口仍在 |
| 3 | LOCAL 模式下为红色；⑤ 完成后的灰色降级不回归 |
| 4 | 模式值来自接口（网络响应/DOM 可证）；清 localStorage、断网重试不改变判定 |
| 5 | 文案明确写出当前模式（Mock 演示 / 真实 GitLab / LOCAL），用户能判断为何不阻断或会阻断 |

**不通过**：Mock 下仍红警且秒过；前端硬编码模式；同一页两种结论并存；真实模式文案丢「将阻断」。
**回归**：提交身份三分区、凭据状态、阻断明细、⑤ 完成后展示。

### 9.6 本批不做（防范围蔓延）

PR-05 提测二次确认、PR-07 结论/状态语义、PR-08 全员标红 Git 身份、PR-09 技术黑话、PR-10 QA 文案、PR-11 用户表重置密码裁切 → 第二批；视觉 token/布局按 B 方案另排；真实 AI 接入与 `selectable-tree` 懒加载不在本批。

## 十、v1.1 交付说明（2026-11-08）

### 10.1 本轮交付内容

**界面（B 方案 + 可折叠侧边栏）**

- 藏青主色、辅助文字对比度 5.5:1、单行筛选、面包屑 + 全局搜索；需求详情左侧竖向阶段轨（210 px）+ 主内容 + 右侧上下文栏（260/300 px）；工作台分组；提测批量操作；审计三条件检索。
- 侧边栏：展开 **224 px** / 收起 **64 px**，**默认展开**，选择记入 `localStorage` 且路由切换不丢；**≤1280 自动收起**；收起态图标带 tooltip，Tab/Enter 可操作。

**P1 任务阻塞（5 条）**

1. 提测操作列固定右侧，「提测」常显、「更多」收其余三个，1440/1280 均无需横向滚动。
2. 详情页阶段跟随：仅阶段流转完成时自动切；手动点阶段轨锁定，**一次锁定只挡一次流转**；刷新落当前阶段；A2 两个逻辑缺口（同阶段 status 误触发、ConfirmBar 用 derivedStage）已修。
3. ④ 门禁内联：详情页右侧抽屉，0 关联点确认直接开抽屉、不弹 409；人工指定即自动确认，toast 精确 `已自动确认（人工指定即视为确认）`，审计写 `REPO_LINK_CONFIRM`。
4. 审计检索：需求编号/名称模糊 + 动作下拉 + 时间范围，默认近 30 天，动作列全中文，需求列显示编号+标题。
5. 交付设定预警按代码生成模式分级：Mock 中性提示、真实 GitLab 红色「将阻断」、LOCAL 红色；模式只认后端返回。

**本轮收口缺陷**：D1 审计裸枚举、D2 ④ 抽屉 toast 用词、D3 配置页 2K 超宽（两个入口）、D4 A2 同阶段误解锁/确认按钮消失、D5 硬编码色值入 token。

### 10.2 五档布局参数（DOM 实测）

| 视口 | 内容壳 / padding | 表格宽 | 表头 / 行高 | 详情右栏 |
|---|---|---|---|---|
| 2560×1440 | 1920 居中 / 40 | **1840** | 44 / 60 | 300 |
| 2048×1152（2K 125% 等效） | 内容区 / 32 | **1760** | 44 / 60 | 300 |
| 1920×1080 | 内容区 / 32 | **1632** | 37 / 55 | 260 |
| 1440×900 | 20 | 1152 / 1136 / 1110（按内容） | 37 / 44（基线） | 260（基线） |
| 1280×720 | 20 | 1152 / 1136 / 1110（按内容） | 同上 | 同上 |

- 上表为**侧栏展开（默认）**下的实测；收起 64 px 后内容区加宽，2048 档表格 1760 → 1920（+160 px），2560 档仍受 1920 内容壳约束。
- ≥1920 起：正文/表单/代码生成配置卡最大宽 **1400** 居中，表格铺满；**字号不放大**（17/14/12.5）。
- **推荐 2560×1440（2K）100% 缩放**，或 **1920×1080 100% 缩放**；125% 缩放等效 2048，可用但表格比 2K 少 80 px；不建议低于 1280 宽或高于 125% 缩放（表格会出现横向滚动）。
- 2559→2560 表格宽单步 2271→1840 是 1920 壳居中的必然结果，无闪烁、无横滚（见 10.4）。

### 10.3 验收结论（证据可复现）

> ⚠️ **本节是 v1.1 的历史结论，不是现状。** 下表 `307 条 / V22 / jar 94.2 MB` 描述的是 **2026-11-08 的 v1.1 交付物**，此后又经过 v1.2 ~ v1.7 共十余轮迭代。
> 当前口径请以**文件顶部最新一次校准**为准（截至 2026-11-30：**1622 条测试 / Flyway V47**）。
> 保留本节的理由：它是各版本各自的验收事实，改动历史数字会让"当时到底怎么验的"失真——所以只加这条提示，不改表格。

| 项 | 实测 | 证据 |
|---|---|---|
| 全量回归 | **Tests run: 307, Failures: 0, Errors: 0** + BUILD SUCCESS | [`v1.1-验收报告.md`](v1.1-验收报告.md) §三 |
| Flyway | **V22 / 15 个脚本**（含 `V22__audit_log_action_search.sql`） | 迁移目录 + §二/§五 |
| 五档布局 | **114/114**；五档 × 10 页 0 横向溢出；≥1920 三表差 ≤2 px | 同上 §四；`docs/evidence/v1.1-stage4/` |
| 断点抖动 | 1919→1920、2559→2560、2048 折叠三处 25ms 采样：单步入位、**0 次滚动条闪** | 同上 §4.3 |
| 端到端 + P1 | E2E **25/25**；A1/A2 **18/18**；A3/B1/B2 **11/11**；折叠 **8/8** | 同上 §五；`docs/evidence/v1.1-p1/` |
| 性能 | M 档审计热态 p95 **741 ms** vs v1.0 738 ms；0 个 500、无 OOM | 同上 §六 |
| 产物 | jar 94.2 MB；jar 内 `index.html` SHA-256 == `dist`；assets `index-D5WuIb0n.js` 同源 | 同上 §二/§三 |

### 10.4 已知限制（照验收报告 §8）

1. **A2 共享数据源**：查看历史阶段时，生成状态 banner 与右栏「最近打回」仍按当前阶段统计；主操作（确认/打回）已按所查看阶段正确。
2. **2559→2560 表宽单步收窄**：2271→1840 px 是 1920 内容壳居中的必然结果，无闪烁、无横滚。
3. **演示库不含审计种子**：审计页初始为空，需先做确认/打回/关联仓库等真实动作产生留痕；验收时造 31 条后复验。
4. 环境类限制（`selectable-tree` L 档 4.1 MB/12 s、H2 审计排序 tableScan、导出 5 万上限、未接真实 AI、同机多实例放大长尾）见 §八 8.3 与 README「已知限制」。

### 10.5 交付物与试用

- 交付包：`_delivery/ai-rd-platform-1.1.0.jar` + `.sha256` + `manifest`（版本/构建时间/提交号），jar 94.2 MB；`_delivery` 不进仓库。
- 本地试用：`http://127.0.0.1:8080`，`admin/123456`；账号 `reqm/dev/qa/biz` 密码同。
- 文档：`README.md`（v1.1 版本说明 + 适配表）、[`v1.1-部署手册.md`](v1.1-部署手册.md)（含 v1.1 增量与 2K 建议）、[`v1.1-验收报告.md`](v1.1-验收报告.md)。
- 版本口径：产品版本 **v1.1.0**；以 `_delivery/manifest` 记录的版本号与 SHA256 为准。

### 10.6 下一轮（v1.2）候选

1. `selectable-tree` 懒加载（消除 L 档唯一超过 1 s 的接口）。
2. 真实 AI 模型接入（Mock → 真实；`AiGateway` 与失败重跑链路已就位）。
3. 审计导出分批/异步，解除 5 万条上限。
4. GoldenDB 真实库压测 + 批量 `IN` 分片验证。
5. v1.1 第二批 P2（提测二次确认、结论/状态语义、Git 身份标红收敛、技术黑话、QA 文案、重置密码裁切）。


