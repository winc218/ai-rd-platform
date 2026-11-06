-- =====================================================================
-- V16 / V17 手工回滚脚本（**不要放进 db/migration 目录**）
--
-- 适用场景：仅当必须把库结构退化到 V15 形态时手工执行。
-- 首选回滚手段仍是「应用级回滚」——V16/V17 全为 additive 变更，
-- 旧版本代码可直接运行在 V16/V17 之上，无需动库。
--
-- 执行顺序：先备份 → 再处理 active=false 的「历史版本行」→ 最后 DROP。
-- 数据库：MySQL 8 / GoldenDB（H2 仅用于本地演练，语法已在注释中给出替代写法）
-- =====================================================================

-- ---------------------------------------------------------------------
-- Step 0. 备份（强烈建议，本脚本不可逆）
-- ---------------------------------------------------------------------
CREATE TABLE bak_generation_task        AS SELECT * FROM generation_task;
CREATE TABLE bak_stage_approval_v16     AS SELECT * FROM stage_approval;
CREATE TABLE bak_feature_v16            AS SELECT * FROM feature;
CREATE TABLE bak_user_story_v16         AS SELECT * FROM user_story;
CREATE TABLE bak_feature_phase_rec_v16  AS SELECT * FROM feature_phase_record;

-- ---------------------------------------------------------------------
-- Step 1. 处理「非当前版」的历史行
--
-- 关键：直接 DROP feature.active 会让 active=false 的历史版本「复活」，
--       前端会看到同一需求下 2~3 倍重复的特性与故事（严重脏数据）。
--       因此必须先把历史版本搬进归档表，再从主表删除。
-- ---------------------------------------------------------------------
CREATE TABLE feature_history_archive AS
SELECT * FROM feature WHERE active = FALSE;

CREATE TABLE user_story_history_archive AS
SELECT * FROM user_story WHERE active = FALSE;

DELETE FROM feature    WHERE active = FALSE;
DELETE FROM user_story WHERE active = FALSE;

-- 校验：归档行数 = 被删除行数
-- SELECT (SELECT COUNT(*) FROM feature_history_archive)  AS f_archived,
--        (SELECT COUNT(*) FROM user_story_history_archive) AS s_archived;

-- ---------------------------------------------------------------------
-- Step 2. 回退 ⑫⑬ 状态列宽（先确保没有 REJECTED 值残留，否则 MODIFY 会截断）
-- ---------------------------------------------------------------------
UPDATE feature_phase_record SET submit_test_status = 'NOT_SUBMITTED'
 WHERE submit_test_status = 'SUBMIT_TEST_REJECTED';
UPDATE feature_phase_record SET uat_status = 'NOT_DONE'
 WHERE uat_status = 'UAT_REJECTED';

ALTER TABLE feature_phase_record MODIFY COLUMN submit_test_status VARCHAR(16) NOT NULL DEFAULT 'NOT_SUBMITTED';
ALTER TABLE feature_phase_record MODIFY COLUMN uat_status         VARCHAR(16) NOT NULL DEFAULT 'NOT_DONE';
-- H2 替代写法：
-- ALTER TABLE feature_phase_record ALTER COLUMN submit_test_status VARCHAR(16) NOT NULL;

-- ---------------------------------------------------------------------
-- Step 3. 删除 V16 新增列与索引
-- ---------------------------------------------------------------------
DROP INDEX idx_sa_req_stage_time ON stage_approval;
ALTER TABLE stage_approval DROP COLUMN reject_target;
ALTER TABLE stage_approval DROP COLUMN target_stage;
ALTER TABLE stage_approval DROP COLUMN reject_seq;
ALTER TABLE stage_approval DROP COLUMN generation_task_id;
ALTER TABLE stage_approval DROP COLUMN escalation_level;
ALTER TABLE stage_approval DROP COLUMN responded_at;

DROP INDEX idx_feature_req_active ON feature;
ALTER TABLE feature DROP COLUMN version;
ALTER TABLE feature DROP COLUMN active;
ALTER TABLE feature DROP COLUMN superseded_at;
ALTER TABLE feature DROP COLUMN generation_task_id;
ALTER TABLE feature DROP COLUMN carry_key;

DROP INDEX idx_story_req_active ON user_story;
DROP INDEX idx_story_carry ON user_story;
ALTER TABLE user_story DROP COLUMN version;
ALTER TABLE user_story DROP COLUMN active;
ALTER TABLE user_story DROP COLUMN superseded_at;
ALTER TABLE user_story DROP COLUMN generation_task_id;
ALTER TABLE user_story DROP COLUMN carry_key;

ALTER TABLE spec_document DROP COLUMN generation_task_id;
ALTER TABLE test_report   DROP COLUMN generation_task_id;

ALTER TABLE feature_phase_record DROP COLUMN submit_test_reject_time;
ALTER TABLE feature_phase_record DROP COLUMN submit_test_reject_operator_id;
ALTER TABLE feature_phase_record DROP COLUMN submit_test_reject_operator_name;
ALTER TABLE feature_phase_record DROP COLUMN submit_test_reject_reason;
ALTER TABLE feature_phase_record DROP COLUMN submit_test_reject_round;
ALTER TABLE feature_phase_record DROP COLUMN submit_test_reject_story_ids;
ALTER TABLE feature_phase_record DROP COLUMN uat_reject_time;
ALTER TABLE feature_phase_record DROP COLUMN uat_reject_operator_id;
ALTER TABLE feature_phase_record DROP COLUMN uat_reject_operator_name;
ALTER TABLE feature_phase_record DROP COLUMN uat_reject_reason;
ALTER TABLE feature_phase_record DROP COLUMN uat_reject_round;
ALTER TABLE feature_phase_record DROP COLUMN uat_reject_story_ids;

-- ---------------------------------------------------------------------
-- Step 4. 删除生成任务表
-- ---------------------------------------------------------------------
DROP INDEX idx_gt_req_stage ON generation_task;
DROP INDEX idx_gt_state ON generation_task;
DROP TABLE generation_task;

-- ---------------------------------------------------------------------
-- Step 5. 删除 V17 新增权限点与授权
-- ---------------------------------------------------------------------
DELETE FROM role_menu WHERE menu_id BETWEEN 100 AND 102;
DELETE FROM menu      WHERE id      BETWEEN 100 AND 102;

-- ---------------------------------------------------------------------
-- Step 6. 回退 Flyway 版本记录（必须，否则下次启动会认为 V16/V17 已执行）
-- ---------------------------------------------------------------------
DELETE FROM flyway_schema_history WHERE version IN ('16', '17');
-- 若表名为大写（部分配置），改为：
-- DELETE FROM "flyway_schema_history" WHERE version IN ('16','17');

-- ---------------------------------------------------------------------
-- 回滚后自检清单
--   1) SELECT COUNT(*) FROM feature / user_story  与 V15 时一致（+ 归档表已存差异）
--   2) 应用启动时 Flyway 显示 up to date at V15
--   3) 需求详情 8 阶段、提测管理页正常渲染（无 500）
--   4) 打回按钮仍可用（退化为旧的「原地重生成」语义）
-- ---------------------------------------------------------------------
