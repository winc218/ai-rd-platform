-- =====================================================================
-- V11: 代码生成与仓库管理 增量（本轮全部新表 + RBAC 权限点）
-- 覆盖（对齐 07 §2.2 / §15.2）：
--   ① 仓库注册中心 repo / repo_module
--   ② 仓库档案 repo_profile / repo_profile_draft
--   ③ 仓库记忆三层 repo_memory_index / repo_memory_chunk / repo_memory_change_log
--   ④ 需求/故事↔仓库关联 req_repo_link / story_repo_link
--   ⑤ 跨仓库变更依赖 repo_change_dependency
--   ⑥ 代码生成双模式 code_gen_task / code_gen_verify_record
--   ⑦ 提交身份与认领 repo_leader / commit_identity_snapshot / code_claim_record
--      / mr_approval_record / claim_remind_record
--   ⑧ 个人 Git 凭据 user_git_credential（路径A）
--   ⑨ users 扩展 Git 身份字段
--   ⑩ RBAC 追加菜单/按钮权限点 + 默认角色授权
-- MySQL 语法，兼容 GoldenDB / H2 MySQL 模式；CREATE TABLE IF NOT EXISTS 幂等。
-- =====================================================================

-- ---------- ① 仓库注册中心 ----------
CREATE TABLE IF NOT EXISTS repo (
    id             BIGINT        PRIMARY KEY,
    name           VARCHAR(128)  NOT NULL,
    repo_key       VARCHAR(64)   NOT NULL,
    gitlab_url     VARCHAR(512)  NOT NULL,
    project_id     VARCHAR(64),
    default_branch VARCHAR(64)   NOT NULL DEFAULT 'main',
    responsibility VARCHAR(1024) NOT NULL,
    tech_stack     VARCHAR(512),
    type           VARCHAR(16)   NOT NULL DEFAULT 'BACKEND',
    status         VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE',
    auth_mode      VARCHAR(32)   NOT NULL DEFAULT 'TOKEN',
    credential_ref VARCHAR(256),
    owner_id       BIGINT,
    created_at     TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_repo_key UNIQUE (repo_key)
);
CREATE INDEX idx_repo_status ON repo (status);
CREATE INDEX idx_repo_type ON repo (type);

CREATE TABLE IF NOT EXISTS repo_module (
    id               BIGINT        PRIMARY KEY,
    repo_id          BIGINT        NOT NULL,
    module_path      VARCHAR(512)  NOT NULL,
    module_name      VARCHAR(128),
    responsibility   VARCHAR(1024),
    key_classes_json TEXT,
    package_prefix   VARCHAR(512),
    sort             INT           NOT NULL DEFAULT 0,
    created_at       TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_repo_module UNIQUE (repo_id, module_path)
);
CREATE INDEX idx_repo_module_repo ON repo_module (repo_id);

-- ---------- ② 仓库档案（结构化） ----------
CREATE TABLE IF NOT EXISTS repo_profile (
    id                   BIGINT       PRIMARY KEY,
    repo_id              BIGINT       NOT NULL,
    responsibility       VARCHAR(1024),
    tech_stack           VARCHAR(512),
    module_summary_json  TEXT,
    architecture_notes   TEXT,
    source               VARCHAR(16)  NOT NULL DEFAULT 'AI_DRAFTED',
    human_confirmed      BOOLEAN      NOT NULL DEFAULT FALSE,
    confirmed_by         BIGINT,
    confirmed_at         TIMESTAMP,
    version              INT          NOT NULL DEFAULT 1,
    content_sha256       VARCHAR(64),
    created_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_repo_profile_repo ON repo_profile (repo_id, human_confirmed);

CREATE TABLE IF NOT EXISTS repo_profile_draft (
    id                  BIGINT       PRIMARY KEY,
    repo_id             BIGINT       NOT NULL,
    draft_json          TEXT,
    based_on_profile_id BIGINT,
    status              VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    generated_by_ai     BIGINT,
    ai_model_name       VARCHAR(128),
    reviewed_by         BIGINT,
    reviewed_at         TIMESTAMP,
    created_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_repo_profile_draft_repo ON repo_profile_draft (repo_id, status);

-- ---------- ③ 仓库记忆三层 ----------
CREATE TABLE IF NOT EXISTS repo_memory_index (
    id                  BIGINT       PRIMARY KEY,
    repo_id             BIGINT       NOT NULL,
    branch              VARCHAR(64),
    commit_sha          VARCHAR(64),
    level               VARCHAR(16)  NOT NULL DEFAULT 'MODULE',
    status              VARCHAR(16)  NOT NULL DEFAULT 'NOT_INDEXED',
    file_count          INT          NOT NULL DEFAULT 0,
    module_count        INT          NOT NULL DEFAULT 0,
    vector_count        INT          NOT NULL DEFAULT 0,
    index_object_key    VARCHAR(512),
    meta_json           TEXT,
    embedding_mode      VARCHAR(16)  NOT NULL DEFAULT 'KEYWORD',
    embedding_model     VARCHAR(128),
    last_full_index_at  TIMESTAMP,
    last_incremental_at TIMESTAMP,
    created_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_repo_memory_index_repo ON repo_memory_index (repo_id, status);

CREATE TABLE IF NOT EXISTS repo_memory_chunk (
    id           BIGINT        PRIMARY KEY,
    index_id     BIGINT        NOT NULL,
    repo_id      BIGINT        NOT NULL,
    module_path  VARCHAR(512),
    file_path    VARCHAR(1024),
    chunk_type   VARCHAR(32),
    symbol_name  VARCHAR(256),
    summary      VARCHAR(2048),
    vector_ref   VARCHAR(512),
    keywords     VARCHAR(1024),
    content_hash VARCHAR(64),
    updated_at   TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_repo_memory_chunk_repo ON repo_memory_chunk (repo_id, module_path);
CREATE INDEX idx_repo_memory_chunk_hash ON repo_memory_chunk (content_hash);

CREATE TABLE IF NOT EXISTS repo_memory_change_log (
    id                 BIGINT       PRIMARY KEY,
    repo_id            BIGINT       NOT NULL,
    from_commit        VARCHAR(64),
    to_commit          VARCHAR(64),
    source             VARCHAR(16)  NOT NULL DEFAULT 'MANUAL',
    changed_files_json TEXT,
    added_count        INT          NOT NULL DEFAULT 0,
    modified_count     INT          NOT NULL DEFAULT 0,
    deleted_count      INT          NOT NULL DEFAULT 0,
    status             VARCHAR(16)  NOT NULL DEFAULT 'INCREMENTAL',
    created_at         TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_repo_memory_change_repo ON repo_memory_change_log (repo_id);

-- ---------- ④ 需求/故事↔仓库关联 ----------
CREATE TABLE IF NOT EXISTS req_repo_link (
    id                   BIGINT       PRIMARY KEY,
    requirement_id       BIGINT       NOT NULL,
    repo_id              BIGINT       NOT NULL,
    source               VARCHAR(16)  NOT NULL DEFAULT 'AI',
    reason               VARCHAR(1024),
    confidence           DECIMAL(5,4),
    matched_modules_json TEXT,
    human_overridden     BOOLEAN      NOT NULL DEFAULT FALSE,
    ai_suggested_repo_json TEXT,
    created_by           BIGINT,
    created_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_req_repo_link UNIQUE (requirement_id, repo_id)
);
CREATE INDEX idx_req_repo_link_req ON req_repo_link (requirement_id);
CREATE INDEX idx_req_repo_link_repo ON req_repo_link (repo_id);

CREATE TABLE IF NOT EXISTS story_repo_link (
    id                   BIGINT       PRIMARY KEY,
    user_story_id        BIGINT       NOT NULL,
    repo_id              BIGINT       NOT NULL,
    module_path          VARCHAR(512),
    source               VARCHAR(16)  NOT NULL DEFAULT 'AI',
    reason               VARCHAR(1024),
    confidence           DECIMAL(5,4),
    human_overridden     BOOLEAN      NOT NULL DEFAULT FALSE,
    ai_suggested_repo_json TEXT,
    created_by           BIGINT,
    created_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_story_repo_link UNIQUE (user_story_id, repo_id, module_path)
);
CREATE INDEX idx_story_repo_link_story ON story_repo_link (user_story_id);
CREATE INDEX idx_story_repo_link_repo ON story_repo_link (repo_id);

-- ---------- ⑤ 跨仓库变更依赖 ----------
CREATE TABLE IF NOT EXISTS repo_change_dependency (
    id             BIGINT        PRIMARY KEY,
    requirement_id BIGINT        NOT NULL,
    from_repo_id   BIGINT        NOT NULL,
    to_repo_id     BIGINT        NOT NULL,
    type           VARCHAR(16)   NOT NULL DEFAULT 'API_CONTRACT',
    description    VARCHAR(1024),
    contract_ref   VARCHAR(512),
    status         VARCHAR(16)   NOT NULL DEFAULT 'PENDING',
    operator_id    BIGINT,
    created_at     TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_repo_change_dep_req ON repo_change_dependency (requirement_id);

-- ---------- ⑥ 代码生成双模式 ----------
CREATE TABLE IF NOT EXISTS code_gen_task (
    id                    BIGINT       PRIMARY KEY,
    requirement_id        BIGINT       NOT NULL,
    plan_id               BIGINT,
    mode                  VARCHAR(16)  NOT NULL DEFAULT 'PLATFORM',
    status                VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
    repo_id               BIGINT,
    branch_name           VARCHAR(128),
    workspace_path        VARCHAR(512),
    lock_key              VARCHAR(128),
    conflict_report_json  TEXT,
    registered_by         VARCHAR(128),
    registered_at         TIMESTAMP,
    gitlab_verified       BOOLEAN      NOT NULL DEFAULT FALSE,
    last_verify_at        TIMESTAMP,
    verify_detail_json    TEXT,
    mr_iid                VARCHAR(64),
    mr_url                VARCHAR(512),
    commit_sha            VARCHAR(64),
    xrepo_group_id        VARCHAR(64),
    retry_round           INT          NOT NULL DEFAULT 0,
    leader_id             BIGINT,
    claim_status          VARCHAR(32),
    claimed               BOOLEAN      NOT NULL DEFAULT FALSE,
    claimed_by            BIGINT,
    approved_at           TIMESTAMP,
    approve_waiting_since TIMESTAMP,
    identity_snapshot_id  BIGINT,
    created_at            TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at            TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_code_gen_task_req ON code_gen_task (requirement_id);
CREATE INDEX idx_code_gen_task_status ON code_gen_task (status, mode);

CREATE TABLE IF NOT EXISTS code_gen_verify_record (
    id                       BIGINT       PRIMARY KEY,
    code_gen_task_id         BIGINT       NOT NULL,
    repo_id                  BIGINT,
    branch_name              VARCHAR(128),
    branch_exists            BOOLEAN      NOT NULL DEFAULT FALSE,
    head_commit              VARCHAR(64),
    commit_exists            BOOLEAN      NOT NULL DEFAULT FALSE,
    diff_summary             TEXT,
    passed                   BOOLEAN      NOT NULL DEFAULT FALSE,
    operator                 VARCHAR(128),
    verify_time              TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    author_name              VARCHAR(128),
    author_email             VARCHAR(256),
    committer_name           VARCHAR(128),
    committer_email          VARCHAR(256),
    identity_matched         BOOLEAN,
    identity_mismatch_reason VARCHAR(512)
);
CREATE INDEX idx_code_gen_verify_task ON code_gen_verify_record (code_gen_task_id);

-- ---------- ⑦ 提交身份与认领 ----------
CREATE TABLE IF NOT EXISTS repo_leader (
    id              BIGINT       PRIMARY KEY,
    repo_id         BIGINT       NOT NULL,
    requirement_id  BIGINT,
    user_story_id   BIGINT,
    leader_id       BIGINT       NOT NULL,
    source          VARCHAR(16)  NOT NULL DEFAULT 'REPO',
    manual_override BOOLEAN      NOT NULL DEFAULT FALSE,
    match_score     DECIMAL(5,4),
    created_by      BIGINT,
    created_at      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_repo_leader_repo ON repo_leader (repo_id);

CREATE TABLE IF NOT EXISTS commit_identity_snapshot (
    id                       BIGINT       PRIMARY KEY,
    code_gen_task_id         BIGINT       NOT NULL,
    requirement_id           BIGINT,
    repo_id                  BIGINT,
    mode                     VARCHAR(16)  NOT NULL DEFAULT 'PLATFORM',
    author_name              VARCHAR(128),
    author_email             VARCHAR(256),
    committer_name           VARCHAR(128),
    committer_email          VARCHAR(256),
    email_domain             VARCHAR(128),
    commit_message_meta_json TEXT,
    commit_sha               VARCHAR(64),
    injected_by_platform     BOOLEAN      NOT NULL DEFAULT TRUE,
    resolved_leader_id       BIGINT,
    leader_source            VARCHAR(16),
    check_result             VARCHAR(32)
);
CREATE INDEX idx_commit_identity_task ON commit_identity_snapshot (code_gen_task_id);

CREATE TABLE IF NOT EXISTS code_claim_record (
    id                   BIGINT       PRIMARY KEY,
    code_gen_task_id     BIGINT       NOT NULL,
    requirement_id       BIGINT,
    repo_id              BIGINT,
    mr_iid               VARCHAR(64),
    mr_url               VARCHAR(512),
    claim_status         VARCHAR(32)  NOT NULL DEFAULT 'WAIT_APPROVE',
    approve_state_raw    VARCHAR(32),
    approver_user_id     BIGINT,
    approver_git_account VARCHAR(128),
    approved_at          TIMESTAMP,
    claimed_by           BIGINT,
    claimed_at           TIMESTAMP,
    exception_reason     VARCHAR(512),
    remind_round         INT          NOT NULL DEFAULT 0,
    last_remind_at       TIMESTAMP,
    CONSTRAINT uk_code_claim_task UNIQUE (code_gen_task_id)
);
CREATE INDEX idx_code_claim_status ON code_claim_record (claim_status);

CREATE TABLE IF NOT EXISTS mr_approval_record (
    id                     BIGINT       PRIMARY KEY,
    code_gen_task_id       BIGINT       NOT NULL,
    claim_record_id        BIGINT,
    mr_iid                 VARCHAR(64),
    approve_state_raw      VARCHAR(32),
    approvers_json         TEXT,
    matched_approver_user_id BIGINT,
    approval_matched       BOOLEAN      NOT NULL DEFAULT FALSE,
    detect_source          VARCHAR(32),
    detected_at            TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_mr_approval_task ON mr_approval_record (code_gen_task_id);

CREATE TABLE IF NOT EXISTS claim_remind_record (
    id              BIGINT       PRIMARY KEY,
    code_gen_task_id BIGINT      NOT NULL,
    remind_round    INT          NOT NULL DEFAULT 1,
    channel         VARCHAR(32),
    target_user_id  BIGINT,
    success         BOOLEAN      NOT NULL DEFAULT FALSE,
    dedup_key       VARCHAR(128) NOT NULL,
    sent_at         TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_claim_remind_dedup UNIQUE (dedup_key)
);
CREATE INDEX idx_claim_remind_task ON claim_remind_record (code_gen_task_id);

-- ---------- ⑧ 个人 Git 凭据（路径A） ----------
CREATE TABLE IF NOT EXISTS user_git_credential (
    id                 BIGINT        PRIMARY KEY,
    user_id            BIGINT        NOT NULL,
    repo_id            BIGINT,
    credential_type    VARCHAR(16)   NOT NULL DEFAULT 'PAT',
    encrypted_secret   VARCHAR(2048) NOT NULL,
    secret_fingerprint VARCHAR(64)   NOT NULL,
    scope              VARCHAR(128)  NOT NULL,
    expires_at         TIMESTAMP,
    status             VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE',
    last_verified_at   TIMESTAMP,
    bound_at           TIMESTAMP,
    revoked_at         TIMESTAMP,
    CONSTRAINT uk_user_git_credential UNIQUE (user_id, repo_id, credential_type)
);
CREATE INDEX idx_user_git_credential_user ON user_git_credential (user_id);

-- ---------- ⑨ users 扩展 Git 身份字段（对齐 07 §15.2.1） ----------
ALTER TABLE users ADD COLUMN git_name VARCHAR(128);
ALTER TABLE users ADD COLUMN git_email VARCHAR(256);
ALTER TABLE users ADD COLUMN git_email_verified BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE users ADD COLUMN git_account_ref VARCHAR(128);
ALTER TABLE users ADD CONSTRAINT uk_users_git_email UNIQUE (git_email);

-- ---------- ⑩ RBAC 追加菜单/按钮权限点 ----------
INSERT INTO menu (id, parent_id, name, type, permission_code, path, icon, sort, visible) VALUES
 (80, 10,   '仓库管理',           'MENU',   'menu:repo',                 '/repo-manage',             'database',   5,  TRUE),
 (81, 10,   '代码生成配置',       'MENU',   'menu:codegen-config',       '/system-manage/codegen',   'thunderbolt',6,  TRUE),
 (82, NULL, '我的 Git 凭据',      'MENU',   'menu:git-credential',       '/my-git-credential',       'key',        11, TRUE),
 -- 仓库管理（80）
 (83, 80,   '仓库管理操作',       'BUTTON', 'repo:manage',               NULL, NULL, 1, TRUE),
 (84, 80,   '确认仓库档案',       'BUTTON', 'repo:profile-confirm',      NULL, NULL, 2, TRUE),
 (85, 80,   '确认需求涉及仓库',   'BUTTON', 'repo:link-confirm',         NULL, NULL, 3, TRUE),
 -- 代码生成配置（81）
 (86, 81,   '系统配置',           'BUTTON', 'system:config',             NULL, NULL, 1, TRUE),
 (87, 81,   '凭据加密/校验配置',  'BUTTON', 'system:credential-config',  NULL, NULL, 2, TRUE),
 (88, 81,   '认领卡点配置',       'BUTTON', 'codegen:approve-config',    NULL, NULL, 3, TRUE),
 -- 需求详情（7）· ⑤代码生成 + ⑥认领
 (89, 7,    '发起代码生成',       'BUTTON', 'codegen:run',               NULL, NULL, 13, TRUE),
 (90, 7,    '登记分支',           'BUTTON', 'codegen:register-branch',   NULL, NULL, 14, TRUE),
 (91, 7,    '回查 GitLab',        'BUTTON', 'codegen:verify-branch',     NULL, NULL, 15, TRUE),
 (92, 7,    '模式B本地生成确认',  'BUTTON', 'codegen:local-confirm',     NULL, NULL, 16, TRUE),
 (93, 7,    '认领管理',           'BUTTON', 'claim:manage',              NULL, NULL, 17, TRUE),
 (94, 7,    '手动催办',           'BUTTON', 'claim:remind',              NULL, NULL, 18, TRUE),
 (95, 7,    '认领一致性巡检',     'BUTTON', 'claim:consistency-check',   NULL, NULL, 19, TRUE),
 -- 用户管理（11）/ 我的 Git 凭据（82）
 (96, 11,   '维护用户Git身份',    'BUTTON', 'user:git-identity',         NULL, NULL, 2, TRUE),
 (97, 82,   '管理个人Git凭据',    'BUTTON', 'user:git-credential',       NULL, NULL, 1, TRUE);

-- 平台管理员：全量授权新增权限点
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 6000 + id, 1, id FROM menu WHERE id BETWEEN 80 AND 97;

-- 需求管理员：关联确认 + 代码生成（模式选择/本地生成确认）
INSERT INTO role_menu (id, role_id, menu_id) VALUES
 (6201, 2, 85), (6202, 2, 89), (6203, 2, 92);

-- 开发人员：代码生成全流程（登记/回查/本地确认）+ 个人 Git 凭据自助绑定
INSERT INTO role_menu (id, role_id, menu_id) VALUES
 (6301, 3, 82), (6302, 3, 89), (6303, 3, 90), (6304, 3, 91), (6305, 3, 92), (6306, 3, 97);
