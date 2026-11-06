-- =====================================================================
-- V16: 打回流程改造 —— 生成任务单 / 打回指令留痕 / ④ 版本化 / ⑫⑬ 退回字段
--
-- 原则：全部为「加表 / 加列 / 加索引」的 additive 变更，不修改、不删除任何
--       历史列与历史数据；V1~V15 一律不动。
-- 兼容：新列对历史行取默认值（feature / user_story 历史行 version=1 / active=TRUE，
--       语义上等价于「唯一的一版且为当前版」）；carry_key 允许为空，由 Java 侧
--       惰性回填（见系统设计 §2.5，刻意不在 SQL 里做归一化，避免 SQL 与 Java 算法漂移）。
-- =====================================================================

-- ---------- 1. 生成任务单 ----------
CREATE TABLE generation_task (
    id               BIGINT       PRIMARY KEY,
    requirement_id   BIGINT       NOT NULL,
    stage            VARCHAR(32)  NOT NULL,           -- SPEC_REVIEW / FEATURE_STORY / TEST_REPORT（复用 MergedStageEnum）
    trigger_type     VARCHAR(24)  NOT NULL,           -- AUTO_ADVANCE / REJECT_REGENERATE / REJECT_RETEST / MANUAL_RETRY
    state            VARCHAR(16)  NOT NULL,           -- PENDING / RUNNING / SUCCESS / FAILED
    reject_record_id BIGINT,                          -- 关联 stage_approval.id（action=REJECT）
    reason_text      TEXT,                            -- 打回原因快照（= 生成上下文输入，不可变）
    revision_note    TEXT,                            -- 生成说明：响应了哪条意见 / 本次变更点 / Mock 说明
    version_from     INT,
    version_to       INT,
    payload_json     TEXT,                            -- 扩展载荷：retestStoryIds / targetStage / 指定返工故事
    error_message    TEXT,
    started_at       TIMESTAMP,
    finished_at      TIMESTAMP,
    created_by       BIGINT,
    created_at       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_gt_req_stage ON generation_task (requirement_id, stage, created_at);
CREATE INDEX idx_gt_state ON generation_task (state);

-- ---------- 2. 打回指令留痕（复用 stage_approval，不新建打回表） ----------
ALTER TABLE stage_approval ADD COLUMN reject_target VARCHAR(24);
ALTER TABLE stage_approval ADD COLUMN target_stage VARCHAR(32);
ALTER TABLE stage_approval ADD COLUMN reject_seq INT;
ALTER TABLE stage_approval ADD COLUMN generation_task_id BIGINT;
ALTER TABLE stage_approval ADD COLUMN escalation_level VARCHAR(16);
ALTER TABLE stage_approval ADD COLUMN responded_at TIMESTAMP;
CREATE INDEX idx_sa_req_stage_time ON stage_approval (requirement_id, stage, operate_time);

-- ---------- 3. ④ 版本化：feature ----------
ALTER TABLE feature ADD COLUMN version INT NOT NULL DEFAULT 1;
ALTER TABLE feature ADD COLUMN active BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE feature ADD COLUMN superseded_at TIMESTAMP;
ALTER TABLE feature ADD COLUMN generation_task_id BIGINT;
ALTER TABLE feature ADD COLUMN carry_key VARCHAR(160);
CREATE INDEX idx_feature_req_active ON feature (requirement_id, active, version);

-- ---------- 4. ④ 版本化：user_story ----------
ALTER TABLE user_story ADD COLUMN version INT NOT NULL DEFAULT 1;
ALTER TABLE user_story ADD COLUMN active BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE user_story ADD COLUMN superseded_at TIMESTAMP;
ALTER TABLE user_story ADD COLUMN generation_task_id BIGINT;
ALTER TABLE user_story ADD COLUMN carry_key VARCHAR(160);
CREATE INDEX idx_story_req_active ON user_story (requirement_id, active, version);
CREATE INDEX idx_story_carry ON user_story (requirement_id, carry_key);

-- ---------- 5. 产物反向指回生成任务（③ 需规 / ⑧ 报告） ----------
ALTER TABLE spec_document ADD COLUMN generation_task_id BIGINT;
ALTER TABLE test_report  ADD COLUMN generation_task_id BIGINT;

-- ---------- 6. 特性级 ⑫提测 / ⑬UAT 退回字段 ----------
ALTER TABLE feature_phase_record ADD COLUMN submit_test_reject_time TIMESTAMP;
ALTER TABLE feature_phase_record ADD COLUMN submit_test_reject_operator_id BIGINT;
ALTER TABLE feature_phase_record ADD COLUMN submit_test_reject_operator_name VARCHAR(64);
ALTER TABLE feature_phase_record ADD COLUMN submit_test_reject_reason TEXT;
ALTER TABLE feature_phase_record ADD COLUMN submit_test_reject_round INT NOT NULL DEFAULT 0;
ALTER TABLE feature_phase_record ADD COLUMN submit_test_reject_story_ids VARCHAR(512);
ALTER TABLE feature_phase_record ADD COLUMN uat_reject_time TIMESTAMP;
ALTER TABLE feature_phase_record ADD COLUMN uat_reject_operator_id BIGINT;
ALTER TABLE feature_phase_record ADD COLUMN uat_reject_operator_name VARCHAR(64);
ALTER TABLE feature_phase_record ADD COLUMN uat_reject_reason TEXT;
ALTER TABLE feature_phase_record ADD COLUMN uat_reject_round INT NOT NULL DEFAULT 0;
ALTER TABLE feature_phase_record ADD COLUMN uat_reject_story_ids VARCHAR(512);
