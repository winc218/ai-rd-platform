-- =====================================================================
-- V25: 代码生成的发布 outbox（跨系统一致性）
--
-- 背景：一次「提交进仓库」有两半——DB 行与远端 commit。它们不属于同一个事务，
--   GitLab/GitHub 都不提供事务接口。把 HTTP 关在 @Transactional 里只是「看起来
--   原子」：事务开到方法返回，全程持连接与行锁；回滚时远端已建好的分支和 commit
--   不会跟着回滚，DB 里却什么都没留下——谁都不知道远端到底有没有东西。
--
-- 做法：把「我打算提交什么」先写成库里的一行事实（含<b>内容哈希</b>），再去做
--   外部调用。任何一侧出问题都能靠这行重建现场，不靠猜。
--
-- 为什么 expected_file_set 存哈希而不是只存路径：
--   远端只能告诉我们「某个 commit 改了哪些路径」。判断它是不是<b>我们那次</b>提交，
--   只能靠内容比对——同一个路径可以是别人改的，也可以是上一次重试改的。
--
-- 类型选择：用 VARCHAR(65535) 而不是 TEXT/CLOB。
--   H2 在部分兼容模式下不识别 TEXT；CLOB 与 Hibernate 的 @Lob 组合另有类型处理器
--   的坑。65535 足够放几百个文件的哈希清单（单条约 150 字节）。
--
-- 兼容性：纯新增表，不改任何历史表结构；Hibernate ddl-auto=none，加表不影响旧版本启动。
--
-- 回滚：
--   DROP TABLE codegen_publish_outbox;
-- =====================================================================

CREATE TABLE IF NOT EXISTS codegen_publish_outbox (
    id                  BIGINT       PRIMARY KEY,
    code_gen_task_id    BIGINT       NOT NULL,
    requirement_id      BIGINT       NOT NULL,
    repo_id             BIGINT       NOT NULL,
    branch_name         VARCHAR(128) NOT NULL,
    base_ref            VARCHAR(128),

    -- 待提交内容的不可变快照：JSON [{path, contentSha256, action}]
    -- 这是「我打算提交什么」的唯一事实来源，恢复任务靠它认领「那次提交就是我的」。
    expected_file_set   VARCHAR(65535) NOT NULL,

    -- 执行进度（一个任务一行，按 step 单向前进）
    step                VARCHAR(32)  NOT NULL,
    state               VARCHAR(24)  NOT NULL,
    attempt             INT          NOT NULL DEFAULT 0,
    last_attempt_at     TIMESTAMP,
    next_retry_at       TIMESTAMP,
    last_error          VARCHAR(4000),

    commit_sha          VARCHAR(64),
    mr_iid              VARCHAR(64),
    mr_url              VARCHAR(512),
    created_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 恢复任务按 (state, next_retry_at) 找超时的行
CREATE INDEX IF NOT EXISTS idx_pub_outbox_state ON codegen_publish_outbox (state, next_retry_at);
-- 按任务查（页面展示「这次提交到底走到哪一步」）
CREATE INDEX IF NOT EXISTS idx_pub_outbox_task ON codegen_publish_outbox (code_gen_task_id);
