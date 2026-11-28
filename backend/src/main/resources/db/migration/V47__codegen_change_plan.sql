-- =====================================================================
-- V47: 生成前「改动计划」层（P0-1）
--
-- 一、为什么需要它
--
--   ⑤ 一被调用就跑到推送：建分支 → 调模型 → 落库 → 提交 → 建 MR，中间没有可返回的暂停点。
--   人只能在既成事实之后判断好坏。注释里记着两次真实事故：
--     · 绕过 ④ 人工确认，一次烧掉 42.9 万 token（PlatformGenCoordinator:227-228）
--     · 两次调用烧掉 484,097 token、仓库一行代码没进（同文件 :234-236）
--   计划层是最便宜的止损手段：在花钱之前让人看一眼"要改哪些文件"。
--
-- 二、为什么是两张表，而不是一张表 + 一个 JSON 列
--
--   勾选状态必须落在"某一个文件"上。塞成 JSON，勾选就是"读全文 → 改一个字段 → 写回全文"，
--   两个人同时勾不同文件时必丢更新，而丢的那一下表现为"我明明取消了它，还是被改了"。
--   code_gen_plan（一次计划一行）+ code_gen_plan_item（一个文件一行）是它的最小形状。
--
-- 三、为什么 keep_paths_json 与 item.kept 两份都要
--
--   kept 是可变的勾选态（人还会点）；keep_paths_json 是**确认那一刻的快照**。
--   生成判越界只读快照 —— 否则确认后有人再点一下勾选框，
--   就会改掉一次已经在跑的生成的判定依据。两条链共用一份可变状态是最典型的"改完这头坏那头"。
--
-- 四、为什么 extra_discarded 是 VARCHAR(2000) 而不是 TEXT
--
--   与 V46 的 file_retry_extra_files 同口径：内容是路径清单不是正文；路径长度不可控，
--   超列宽在 MySQL 严格模式下直接抛错，让一次**成功**的生成因为"记账太长"而失败。
--   写入端截断并写「等 N 个」（不能只截断不说明，否则读的人会以为清单是完整的）。
--
-- 五、为什么不加列到 code_gen_task 上
--
--   计划有"每一行文件"的粒度，装不进任务行的列。任务行只多一个状态值（PLAN_PENDING /
--   PLAN_CONFIRMED），而 status 列已经是 VARCHAR(32)，装得下，不需要 ALTER。
--
-- 六、为什么不在任务行上加 change_plan_id 外键
--
--   任务 → 计划是 1:1（本版一个任务只出一份计划，重出要放弃后重新发起），
--   反向查（计划 → 任务）才是主要读法，所以 task_id 放在计划上并加唯一约束。
--   再加一条任务→计划的反向列，就要维护两个方向的一致性，而它换不来任何查询能力。
-- =====================================================================

CREATE TABLE code_gen_plan (
    id              BIGINT       NOT NULL PRIMARY KEY,
    task_id         BIGINT       NOT NULL,
    status          VARCHAR(16)  NOT NULL,
    keep_paths_json TEXT,
    extra_discarded VARCHAR(2000),
    model_name      VARCHAR(128),
    skill_run_id    BIGINT,
    confirmed_by    VARCHAR(64),
    confirmed_at    TIMESTAMP,
    created_at      TIMESTAMP    NOT NULL,
    updated_at      TIMESTAMP    NOT NULL,
    CONSTRAINT uk_code_gen_plan_task UNIQUE (task_id)
);

CREATE TABLE code_gen_plan_item (
    id          BIGINT       NOT NULL PRIMARY KEY,
    plan_id     BIGINT       NOT NULL,
    file_path   VARCHAR(512) NOT NULL,
    intent      VARCHAR(500),
    story_id    BIGINT,
    change_type VARCHAR(16),
    kept        BOOLEAN      NOT NULL DEFAULT TRUE,
    CONSTRAINT uk_code_gen_plan_item UNIQUE (plan_id, file_path)
);

CREATE INDEX idx_code_gen_plan_item_plan ON code_gen_plan_item (plan_id);
