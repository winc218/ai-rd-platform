-- =====================================================================
-- V1: 需求端到端 AI 研发交付平台 全量初始化 Schema（MySQL 语法，兼容 GoldenDB / H2 MySQL 模式）
-- 覆盖：RBAC / 需求计划 / 需求 / 特性 / 用户故事 / 迭代 / AC / 提测 / 投产 /
--       评审与需规 / Skill / 自闭环文件级结果 / 阻断 / 审计留痕 / 导出记录
-- =====================================================================

-- ---------- RBAC ----------
CREATE TABLE users (
    id            BIGINT       PRIMARY KEY,
    username      VARCHAR(64)  NOT NULL,
    password_hash VARCHAR(128) NOT NULL,
    name          VARCHAR(64)  NOT NULL,
    email         VARCHAR(128),
    phone         VARCHAR(32),
    department    VARCHAR(64),
    role          VARCHAR(32)  NOT NULL,          -- 主角色（兼容），权限以 user_role 并集为准
    active        BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_users_username UNIQUE (username)
);

CREATE TABLE sys_role (
    id          BIGINT      PRIMARY KEY,
    code        VARCHAR(64) NOT NULL,
    name        VARCHAR(64) NOT NULL,
    type        VARCHAR(16) NOT NULL,             -- BUILTIN / CUSTOM
    description VARCHAR(256),
    builtin     BOOLEAN     NOT NULL DEFAULT FALSE,
    active      BOOLEAN     NOT NULL DEFAULT TRUE,
    sort        INT         NOT NULL DEFAULT 0,
    created_at  TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_role_code UNIQUE (code)
);

CREATE TABLE menu (
    id              BIGINT      PRIMARY KEY,
    parent_id       BIGINT,                        -- 树形自关联，根为 NULL
    name            VARCHAR(64) NOT NULL,
    type            VARCHAR(8)  NOT NULL,          -- MENU / BUTTON
    permission_code VARCHAR(64) NOT NULL,
    path            VARCHAR(128),
    icon            VARCHAR(32),
    sort            INT         NOT NULL DEFAULT 0,
    visible         BOOLEAN     NOT NULL DEFAULT TRUE,
    CONSTRAINT uk_menu_perm_code UNIQUE (permission_code)
);
CREATE INDEX idx_menu_parent ON menu (parent_id);

CREATE TABLE role_menu (
    id         BIGINT    PRIMARY KEY,
    role_id    BIGINT    NOT NULL,
    menu_id    BIGINT    NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_role_menu UNIQUE (role_id, menu_id)
);
CREATE INDEX idx_role_menu_menu ON role_menu (menu_id);

CREATE TABLE user_role (
    id         BIGINT    PRIMARY KEY,
    user_id    BIGINT    NOT NULL,
    role_id    BIGINT    NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_user_role UNIQUE (user_id, role_id)
);
CREATE INDEX idx_user_role_role ON user_role (role_id);

-- ---------- 需求计划 / 需求 ----------
CREATE TABLE requirement_plan (
    id          BIGINT       PRIMARY KEY,
    plan_code   VARCHAR(64)  NOT NULL,
    name        VARCHAR(128) NOT NULL,
    plan_year   INT          NOT NULL,
    description TEXT,
    owner_id    BIGINT,
    status      VARCHAR(16)  NOT NULL DEFAULT 'IN_PROGRESS',  -- IN_PROGRESS / COMPLETED
    created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_plan_code UNIQUE (plan_code)
);
CREATE INDEX idx_plan_year ON requirement_plan (plan_year);

CREATE TABLE requirement (
    id                  BIGINT       PRIMARY KEY,
    code                VARCHAR(128) NOT NULL,     -- REQ-{planCode}-{seq}
    title               VARCHAR(256) NOT NULL,
    content_text        LONGTEXT,
    source_filename     VARCHAR(256),
    source_url          VARCHAR(512),
    plan_id             BIGINT,
    status              VARCHAR(32)  NOT NULL,     -- 8 阶段状态机
    total_score         DECIMAL(5,2),
    p0_unclosed         INT          NOT NULL DEFAULT 0,
    p1_unclosed         INT          NOT NULL DEFAULT 0,
    decision            VARCHAR(16),               -- READY / CONDITIONAL / NOT_READY
    plan_dev_date       DATE,
    plan_test_date      DATE,
    plan_release_date   DATE,
    submitter_id        BIGINT,
    current_owner_id    BIGINT,
    autoloop_max_retry  INT,                       -- 需求级自闭环重试上限覆盖（可空）
    archived            BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_requirement_code UNIQUE (code)
);
CREATE INDEX idx_requirement_plan ON requirement (plan_id);
CREATE INDEX idx_requirement_status ON requirement (status);

-- ---------- 特性 / 用户故事 / AC ----------
CREATE TABLE feature (
    id             BIGINT       PRIMARY KEY,
    code           VARCHAR(192) NOT NULL,          -- F-{requirementCode}-{seq}
    requirement_id BIGINT       NOT NULL,
    name           VARCHAR(256) NOT NULL,
    description    TEXT,
    leader         BIGINT,                         -- 特性牵头人（User.id）
    source         VARCHAR(16)  NOT NULL DEFAULT 'AI_GENERATED',
    created_at     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_feature_code UNIQUE (code)
);
CREATE INDEX idx_feature_req ON feature (requirement_id);

CREATE TABLE user_story (
    id                  BIGINT       PRIMARY KEY,
    code                VARCHAR(192) NOT NULL,     -- US-{requirementCode}-{seq}
    requirement_id      BIGINT       NOT NULL,
    feature_id          BIGINT,
    sprint_id           BIGINT,
    story_point         INT,
    story_point_source  VARCHAR(16),               -- AI_ESTIMATED / MANUAL_ADJUSTED
    task_template_id    INT,                       -- 0 / 2997240 / 3008364 / 3008363
    generated_code      VARCHAR(128),
    title               VARCHAR(256) NOT NULL,
    description         TEXT,
    acceptance_criteria TEXT,                      -- UI 概览摘要（真源为 acceptance_criteria 表）
    priority            INT          NOT NULL DEFAULT 3,
    leader              BIGINT,                    -- 故事牵头人（User.id）
    source              VARCHAR(16)  NOT NULL DEFAULT 'AI_GENERATED',
    created_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_user_story_code UNIQUE (code)
);
CREATE INDEX idx_story_req ON user_story (requirement_id);
CREATE INDEX idx_story_feature ON user_story (feature_id);
CREATE INDEX idx_story_sprint ON user_story (sprint_id);

CREATE TABLE acceptance_criteria (
    id           BIGINT      PRIMARY KEY,
    user_story_id BIGINT     NOT NULL,
    code         VARCHAR(64) NOT NULL,             -- AC-{storyCode}-{seq}
    content      TEXT        NOT NULL,
    status       VARCHAR(16) NOT NULL DEFAULT 'NOT_CLARIFIED',  -- NOT_CLARIFIED / CLARIFIED
    clarified_by BIGINT,
    clarified_at TIMESTAMP,
    accepted_by  BIGINT,                           -- 验收确认（独立记录）
    accepted_at  TIMESTAMP,
    created_at   TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_ac_code UNIQUE (user_story_id, code)
);
CREATE INDEX idx_ac_status ON acceptance_criteria (status);

-- ---------- 迭代 ----------
CREATE TABLE sprint (
    id         BIGINT       PRIMARY KEY,
    code       VARCHAR(64)  NOT NULL,
    name       VARCHAR(128) NOT NULL,
    start_date DATE,
    end_date   DATE,
    status     VARCHAR(16)  NOT NULL DEFAULT 'NOT_STARTED',  -- NOT_STARTED / IN_PROGRESS / CLOSED
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_sprint_code UNIQUE (code)
);

CREATE TABLE story_sprint_history (
    id             BIGINT      PRIMARY KEY,
    user_story_id  BIGINT      NOT NULL,
    from_sprint_id BIGINT,
    to_sprint_id   BIGINT,
    operator_id    BIGINT,
    operator_name  VARCHAR(64),
    operate_time   TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reason         VARCHAR(512)
);
CREATE INDEX idx_ssh_story ON story_sprint_history (user_story_id);

CREATE TABLE sprint_meeting (
    id              BIGINT      PRIMARY KEY,
    sprint_id       BIGINT      NOT NULL,
    meeting_type    VARCHAR(16) NOT NULL,          -- PLANNING / DEMO
    meeting_time    TIMESTAMP,
    operator_id     BIGINT,
    operator_name   VARCHAR(64),
    ac_summary_json LONGTEXT,                      -- 仅 AC 清单快照，不留纪要正文
    created_at      TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_sm_sprint ON sprint_meeting (sprint_id);

-- ---------- 特性级 12/13 阶段（提测 / UAT） ----------
CREATE TABLE feature_phase_record (
    id                        BIGINT      PRIMARY KEY,
    feature_id                BIGINT      NOT NULL,
    requirement_id            BIGINT      NOT NULL,
    submit_test_status        VARCHAR(16) NOT NULL DEFAULT 'NOT_SUBMITTED',
    submit_test_time          TIMESTAMP,
    submit_test_operator_id   BIGINT,
    submit_test_operator_name VARCHAR(64),
    uat_status                VARCHAR(16) NOT NULL DEFAULT 'NOT_DONE',
    uat_complete_time         TIMESTAMP,
    uat_operator_id           BIGINT,
    uat_operator_name         VARCHAR(64),
    created_at                TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at                TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_fpr_feature UNIQUE (feature_id)
);
CREATE INDEX idx_fpr_req ON feature_phase_record (requirement_id);
CREATE INDEX idx_fpr_status ON feature_phase_record (submit_test_status, uat_status);

-- ---------- 投产计划 ----------
CREATE TABLE release_plan (
    id           BIGINT       PRIMARY KEY,
    release_code VARCHAR(64)  NOT NULL,
    name         VARCHAR(128) NOT NULL,
    release_date DATE,
    status       VARCHAR(16)  NOT NULL DEFAULT 'DRAFT',  -- DRAFT/PENDING_CONFIRM/CONFIRMED/RELEASED/ARCHIVED/CANCELLED
    created_by   BIGINT,
    created_at   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_release_code UNIQUE (release_code)
);

CREATE TABLE release_item (
    id              BIGINT       PRIMARY KEY,
    release_plan_id BIGINT       NOT NULL,
    item_type       VARCHAR(16)  NOT NULL,         -- REQUIREMENT / FEATURE / USER_STORY
    item_id         BIGINT       NOT NULL,
    item_name       VARCHAR(256) NOT NULL,
    parent_id       BIGINT,                        -- 层级自关联
    created_at      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_ri_plan ON release_item (release_plan_id);
CREATE INDEX idx_ri_item ON release_item (item_type, item_id);

-- ---------- 评审 / 需规文档 ----------
CREATE TABLE review_record (
    id                            BIGINT       PRIMARY KEY,
    requirement_id                BIGINT       NOT NULL,
    skill_run_id                  BIGINT,
    score                         DECIMAL(5,2),
    dimensions_json               TEXT,
    p0_issues_json                TEXT,
    p1_issues_json                TEXT,
    p0_open_count                 INT          NOT NULL DEFAULT 0,
    p1_open_count                 INT          NOT NULL DEFAULT 0,
    decision                      VARCHAR(16),
    review_opinion                TEXT,
    modification_suggestions_json TEXT,
    clarification_questions_json  TEXT,
    rich_content                  LONGTEXT,      -- 人工评审富文本（HTML）
    reviewer_id                   BIGINT,
    created_at                    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at                    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_rr_req ON review_record (requirement_id);

CREATE TABLE spec_document (
    id               BIGINT       PRIMARY KEY,
    requirement_id   BIGINT       NOT NULL,
    template_id      BIGINT,
    content_html     LONGTEXT,
    content_markdown LONGTEXT,
    version          INT          NOT NULL DEFAULT 1,
    docx_object_key  VARCHAR(256),
    status           VARCHAR(16)  NOT NULL DEFAULT 'GENERATED',
    last_edited_by   BIGINT,
    created_at       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_sd_req ON spec_document (requirement_id);

-- ---------- 模板 / 模型配置 ----------
CREATE TABLE template (
    id                      BIGINT       PRIMARY KEY,
    type                    VARCHAR(16)  NOT NULL,  -- REQ_SPEC / SRS
    name                    VARCHAR(128) NOT NULL,
    file_path               VARCHAR(512),
    placeholder_schema_json TEXT,
    default_flag            BOOLEAN      NOT NULL DEFAULT FALSE,
    active                  BOOLEAN      NOT NULL DEFAULT TRUE,
    uploaded_by             BIGINT,
    created_at              TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE model_config (
    id                   BIGINT       PRIMARY KEY,
    name                 VARCHAR(64)  NOT NULL,
    base_url             VARCHAR(256),
    api_key_enc          VARCHAR(256),
    model                VARCHAR(64),
    temperature          DECIMAL(3,2) NOT NULL DEFAULT 0.30,
    supports_json_schema BOOLEAN      NOT NULL DEFAULT TRUE,
    timeout              INT          NOT NULL DEFAULT 60,
    max_retries          INT          NOT NULL DEFAULT 2,
    default_flag         BOOLEAN      NOT NULL DEFAULT FALSE,
    active               BOOLEAN      NOT NULL DEFAULT TRUE
);

-- ---------- Skill 体系 ----------
CREATE TABLE skill (
    id              BIGINT       PRIMARY KEY,
    skill_code      VARCHAR(64)  NOT NULL,
    name            VARCHAR(128) NOT NULL,
    description     TEXT,
    stage           VARCHAR(32)  NOT NULL,         -- SkillStageEnum（11 阶段）
    default_version VARCHAR(32),
    latest_version  VARCHAR(32),
    obs_bucket      VARCHAR(128),
    obs_prefix      VARCHAR(256),
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    builtin         BOOLEAN      NOT NULL DEFAULT FALSE,
    is_default      BOOLEAN      NOT NULL DEFAULT FALSE,
    sort            INT          NOT NULL DEFAULT 0,
    owner           VARCHAR(64),
    CONSTRAINT uk_skill_code UNIQUE (skill_code)
);
CREATE INDEX idx_skill_stage ON skill (stage);

CREATE TABLE skill_version (
    id                  BIGINT       PRIMARY KEY,
    skill_id            BIGINT       NOT NULL,
    version             VARCHAR(32)  NOT NULL,
    status              VARCHAR(16)  NOT NULL DEFAULT 'ENABLED',
    obs_object_key      VARCHAR(512),
    front_matter_json   TEXT,
    prompt_template     LONGTEXT,
    input_schema_json   TEXT,
    output_schema_json  TEXT,
    model_params_json   TEXT,
    requires_execution  BOOLEAN      NOT NULL DEFAULT FALSE,
    human_gate          BOOLEAN      NOT NULL DEFAULT FALSE,
    content_sha256      VARCHAR(64)
);
CREATE INDEX idx_sv_skill ON skill_version (skill_id);

CREATE TABLE skill_execution_log (
    id                     BIGINT       PRIMARY KEY,
    requirement_id         BIGINT       NOT NULL,
    stage                  VARCHAR(32),
    skill_version_id       BIGINT,
    model_name             VARCHAR(64),
    rendered_prompt        LONGTEXT,
    structured_output_json LONGTEXT,
    exec_status            VARCHAR(24),
    exec_result_json       LONGTEXT,
    latency_ms             INT,
    round_no               INT          NOT NULL DEFAULT 0,
    started_at             TIMESTAMP,
    finished_at            TIMESTAMP
);
CREATE INDEX idx_sel_req ON skill_execution_log (requirement_id);

-- ---------- 自闭环：文件级结果 / 阻断 ----------
CREATE TABLE artifact_result (
    id             BIGINT       PRIMARY KEY,
    requirement_id BIGINT       NOT NULL,
    stage          VARCHAR(32)  NOT NULL,          -- CODE_GEN_REVIEW / UNIT_TEST_VERIFY / API_CASE_TEST
    user_story_id  BIGINT       NOT NULL,
    file_name      VARCHAR(256) NOT NULL,
    metrics_json   TEXT,
    detail_text    LONGTEXT,
    passed         BOOLEAN      NOT NULL DEFAULT FALSE,
    retry_round    INT          NOT NULL DEFAULT 0,
    created_at     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_artifact UNIQUE (requirement_id, stage, user_story_id, file_name)
);
CREATE INDEX idx_ar_story ON artifact_result (user_story_id);

CREATE TABLE stage_block_record (
    id                 BIGINT      PRIMARY KEY,
    requirement_id     BIGINT      NOT NULL,
    stage              VARCHAR(32) NOT NULL,
    reason             TEXT,
    retry_rounds       INT         NOT NULL DEFAULT 0,
    max_retry_rounds   INT         NOT NULL DEFAULT 3,
    action             VARCHAR(16),             -- FORCE_PASS / RETRY / TERMINATE
    forced_pass        BOOLEAN     NOT NULL DEFAULT FALSE,
    forced_pass_reason TEXT,
    operator_id        BIGINT,
    operator_name      VARCHAR(64),
    operate_time       TIMESTAMP,
    created_at         TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_sbr_req ON stage_block_record (requirement_id);

-- ---------- 审计留痕 ----------
CREATE TABLE audit_log (
    id             BIGINT      PRIMARY KEY,
    requirement_id BIGINT,
    actor_id       BIGINT,
    actor_name     VARCHAR(64),
    action         VARCHAR(64) NOT NULL,
    stage_from     VARCHAR(32),
    stage_to       VARCHAR(32),
    detail_json    TEXT,
    created_at     TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_al_req ON audit_log (requirement_id);

CREATE TABLE stage_approval (
    id             BIGINT      PRIMARY KEY,
    requirement_id BIGINT      NOT NULL,
    stage          VARCHAR(32) NOT NULL,
    action         VARCHAR(16) NOT NULL,          -- APPROVE / REJECT / SUBMIT
    operator_id    BIGINT,
    operator_name  VARCHAR(64),
    operator_role  VARCHAR(32),
    operate_time   TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    comment_text   TEXT
);
CREATE INDEX idx_sa_req ON stage_approval (requirement_id, stage);

-- ---------- 导出记录 / 编号序列 ----------
CREATE TABLE export_record (
    id            BIGINT      PRIMARY KEY,
    scope_type    VARCHAR(16) NOT NULL,           -- SPRINT / REQUIREMENT / RELEASE_PLAN
    scope_id      BIGINT      NOT NULL,
    version       INT         NOT NULL DEFAULT 1,
    operator_id   BIGINT,
    trigger_at    TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    trigger_phase VARCHAR(32),
    row_count     INT         NOT NULL DEFAULT 0,
    obs_key       VARCHAR(512)
);

CREATE TABLE code_sequence (
    seq_key   VARCHAR(128) PRIMARY KEY,
    seq_value BIGINT       NOT NULL DEFAULT 0
);
