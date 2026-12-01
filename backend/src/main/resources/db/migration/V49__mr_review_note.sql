-- =====================================================================
-- V49: MR 评审意见镜像表 mr_review_note（P0-3 第一段：只做「看见」）+ 读权限点
--
-- 一、为什么新开一张表，而不是复用 ReviewService / review_* 那套
--
--   `ReviewService` 类注释原话是「需求评审服务：AI 可行性评审产出 + 人工评审富文本」——
--   它评审的是**需求文档**，落点是 review_record / review_comment，主语是"这份需求能不能做"。
--   本表存的是**评审人在 GitLab MR 上写的代码意见**，主语是"这一行代码改一下"。
--   两者同名不同物：混用会让 MR 的行内意见出现在需求评审页（或者反过来），
--   而页面上一旦混进来一条语义不同的东西，用户不会去分辨它是哪一类，只会认为这两个功能都不可信。
--   命名纪律因此写死：表 mr_review_note / 实体 MrReviewNote，**不叫** review_*。
--
-- 二、为什么幂等键是 (repo_id, gitlab_note_id) 两列，而不是 gitlab_note_id 单列
--
--   PRD 写的 uk(gitlab_note_id) 在**今天的部署**下成立：application.yml 里
--   app.gitlab.endpoint 是单值，平台只连一个 GitLab 实例。但这个成立条件是"环境拓扑"，
--   不是"数据事实"，把它写进约束等于把今天的部署形态固化成 schema：
--     · repo.project_id 是 VARCHAR(64) 且**没有唯一约束**（V11:24），
--       findFirstByProjectId 的存在本身就隐含"可能有多行同 project"；
--     · 平台已支持双 provider（Repo.provider = GITLAB / GITHUB）。
--   一旦换实例、双环境共库或多 provider 并存，两套系统的 note id 各自从 1 开始，
--   单列唯一键会把 A 系统的意见当成 B 系统的重复**静默丢掉**——不报错、不告警，
--   查起来只能是"那条意见平台没收到"。两列键在 AC2 下与单列等价
--   （同一条 note 必然同 project → 同 repo_id → 仍然恒 1 行），代价只是一列。
--
-- 三、为什么 resolved 可空，且**不回填 false**
--
--   "不适用"与"未解决"是两件事：整体评论（individual_note）在 GitLab 侧不可解决，
--   那里根本没有 resolved 这个事实。填 false 就是平台替 GitLab 做了判定，
--   页面上会显示"未解决"，而评审人从未说过这句话——这正是 PRD §一 非目标里
--   「平台不替 GitLab 判定」要禁止的那件事。所以：GitLab 给了就照抄（含 false），
--   没给就留 NULL，前端显示"不适用"。NULL 的含义是"不知道"，不是"没问题"，
--   与本仓一贯口径（V48 的 template_sha256）一致。
--
-- 四、为什么 body 用 TEXT 且不截断
--
--   意见原文是审计证据（US4/PRD §六）。截断后的"证据"在客户事后核对
--   "平台到底收没收到这条意见、收到的是不是原文"时毫无用处，反而会造成
--   "平台存的和 GitLab 上的不一样"这种无法自证的怀疑。改写成摘要同理：
--   谁来判断哪句该留？平台没有这个资格。所以原样存，长度交给 TEXT。
--   注意与本仓 V46/V47 的 extra_discarded 口径**不冲突**：那两列存的是**路径清单**，
--   超列宽会让一次成功的生成因为"记账太长"而失败；这里存的就是正文本身，性质相反。
--
-- 五、为什么留三个时间（gitlab_created_at / fetched_at / created_at / updated_at）
--
--   US4 的判据是"平台当前看到的是不是全量"，这要求三个时间**可以互不相同**，
--   且各自语义不能被一个 now() 顶掉：
--     · gitlab_created_at / gitlab_updated_at —— **GitLab 侧**的时间，不是入库时间；
--       gitlab_updated_at 只作"要不要刷 body"的判据，不参与平台排序。
--     · fetched_at —— 平台**第一次看见它**是什么时候，此后**永不更新**。
--       没有它，"这条意见是 10 分钟前同步来的，还是上个月的"就答不上来。
--     · created_at —— 本行第一次写入，**永不变**（AC2 直接断言它不变）。
--     · updated_at —— 本行最后一次被写入（重投 / resolved 变化 / 手工同步刷新都动它）。
--   把 fetched_at 并进 created_at 是省一列的常见写法，代价是"后来才补收到的老意见"
--   永远说不清"我们是何时才看到的"。
--
-- 六、为什么 author_is_platform_user 只作展示标记，不建外键
--
--   PRD U5：非平台登记用户写的意见**照样收**，无例外。理由是把"知情"和"授权"分开——
--   平台不该因为作者没注册就假装没这条意见，那会造成"评审说过了但平台里查不到"的审计黑洞。
--   反过来也成立：这个标记**不得用于任何授权判定**。它依据的 users.git_account_ref
--   可空且**非唯一**（V11:357），两行同值是合法的，据此授权等于凭一个不唯一的字符串放行。
--   不建外键同样是这个原因：外键会隐含唯一性假设，且会把"未登记作者的意见"挡在库外。
--
-- 七、为什么权限点 codegen:review-note:read 是三段式（本仓首次破例，勿改成两段式）
--
--   仓库既有 71 个权限点全部是两段式 {模块}:{动作}（docs/product/09-增量设计校验报告.md:110
--   记录过这条约定）。这里破例是因为两段式在本模块会产生**歧义**：
--   codegen:review-note 读起来是"一个叫 review-note 的动作"，将来第二段要加"响应/指派"动作时
--   只能再起 codegen:reply-review-note 之类的长名，或者把读权限当成动作前缀，
--   两种都会让权限码本身说不清"这是读还是写"。
--   三段式 {模块}:{资源}:{动作} 让读写可以自然扩展（本段只读，故为 :read）。
--   **后续任何人看到它不要"顺手改回两段式"**：前端 usePermission(code) 与后端
--   @PreAuthorize 用的是同一个字符串字面量，改一处就是前后端分叉，表现是"有权限也 403"。
--
-- 八、建表写法与兼容性
--
--   照 V47：不写 ENGINE=InnoDB、不用 COMMENT=、时间列 TIMESTAMP + 实体 Instant、
--   布尔 BOOLEAN NOT NULL DEFAULT、主键 BIGINT NOT NULL PRIMARY KEY（无 AUTO_INCREMENT，
--   由应用层 IdGenerator.nextId() 生成）、唯一约束用 CONSTRAINT uk_<表>_<后缀>、
--   独立 CREATE INDEX idx_<表>_<用途>。H2(MODE=MySQL) 与 MySQL 都能跑。
--   版本号必须是 V49：V48__skill_template_sha256.sql 已被 P0-2 占用，用 V48 会让 Flyway 启动即失败。
-- =====================================================================

CREATE TABLE mr_review_note (
    id                       BIGINT       NOT NULL PRIMARY KEY,
    repo_id                  BIGINT       NOT NULL,
    mr_iid                   INT          NOT NULL,
    gitlab_note_id           BIGINT       NOT NULL,
    discussion_id            VARCHAR(64),
    note_type                VARCHAR(24)  NOT NULL,
    file_path                VARCHAR(512),
    line_number              INT,
    author_username          VARCHAR(128) NOT NULL,
    author_is_platform_user  BOOLEAN      NOT NULL DEFAULT FALSE,
    body                     TEXT         NOT NULL,
    resolved                 BOOLEAN,
    source                   VARCHAR(16)  NOT NULL,
    gitlab_created_at        TIMESTAMP    NOT NULL,
    gitlab_updated_at        TIMESTAMP    NOT NULL,
    fetched_at               TIMESTAMP    NOT NULL,
    created_at               TIMESTAMP    NOT NULL,
    updated_at               TIMESTAMP    NOT NULL,
    CONSTRAINT uk_mr_review_note_gitlab UNIQUE (repo_id, gitlab_note_id)
);

CREATE INDEX idx_mr_review_note_mr ON mr_review_note (repo_id, mr_iid);

-- ---------- 权限点：查看 MR 评审意见（id=107，续接既有 1~71 / 80~97 / 100~106） ----------
-- parent_id = 7（需求详情），与 codegen:run(89) 同域：评审意见挂在代码生成任务详情页上，
-- 不在"仓库/集成"菜单下。sort = 24（父节点 7 下 23 已被 V39 的 menu 105 占用）。
-- 幂等写法（NOT EXISTS）照 V32 / V18 / V20：Flyway 已应用的脚本一律不改，故用新迁移续接。
INSERT INTO menu (id, parent_id, name, type, permission_code, path, icon, sort, visible)
SELECT 107, 7, '查看 MR 评审意见', 'BUTTON', 'codegen:review-note:read', NULL, NULL, 24, TRUE FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM menu WHERE id = 107);

-- ---------- 授权：平台管理员(1) + 开发人员(3) ----------
-- 平台管理员（role_id=1）：权限点应全量可见，与 V2 / V11 / V32 对 role 1 的口径一致。
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 1107, 1, 107 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 1 AND menu_id = 107);

-- 开发人员（role_id=3）：评审意见指向的就是他们写的代码，看意见是这个角色的本职。
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 3107, 3, 107 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 3 AND menu_id = 107);

-- 【故意不授 QA(4) 与需求管理员(2)】不要"好心补齐"：
--   1) QA 不授是 AC13 的天然夹具——FileLevelRetryApiTest 的 login("qa") 一次就能拿到
--      "无该权限"的真实身份。给 QA 补授会让 AC13（无权限两个接口都 403）变红，
--      且仓库里没有第二个天然无此权限的账号可替代。
--   2) 需求管理员的工作是需求计划与放行，不读代码行内意见；给他等于扩大代码内容的可见面。
--   3) 需要时由客户管理员在角色管理里自行授权（PRD §六 交付动作第 6 步），
--      代码不预设。任何角色来要权限，改的是数据，不是这条迁移。
