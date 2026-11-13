-- =====================================================================
-- V23: v1.2 真实 AI 接入（Skill 装配 + 真实执行留痕 + 产物来源标记）
--
-- 背景：v1.1 及以前 AI 全部是 Mock，`skill_execution_log` 只记「解析质量」，
--   没有模型调用维度（token/错误码/断流原因）；产物表也无法区分「这条是真实模型产的
--   还是拟真数据」。v1.2 接真实 DeepSeek 后，这两件事必须能查、能区分，否则
--   「真实生效」的判据（模型名/token 用量/耗时/Skill 标识/产物与 Mock 不同）无从验证。
--
-- 兼容性（关键）：
--   * 全部新增列可空或带默认值，存量行零迁移成本；
--   * `ai_mode` 默认 'MOCK' —— v1.1 的历史产物本来就是 Mock，默认值让旧数据「自动说真话」，
--     不需要回填（回填等于编造数据）；
--   * Hibernate ddl-auto=none，不多不少加列不影响旧版本启动。
--
-- 回滚（逐条执行）：
--   DROP INDEX idx_sel_stage_started ON skill_execution_log;  -- H2 用 DROP INDEX idx_sel_stage_started;
--   ALTER TABLE artifact_result DROP COLUMN skill_run_id;
--   ALTER TABLE artifact_result DROP COLUMN ai_mode;
--   ALTER TABLE test_report     DROP COLUMN skill_run_id;
--   ALTER TABLE test_report     DROP COLUMN ai_mode;
--   ALTER TABLE spec_document   DROP COLUMN skill_run_id;
--   ALTER TABLE spec_document   DROP COLUMN ai_mode;
--   ALTER TABLE review_record   DROP COLUMN ai_mode;
--   ALTER TABLE skill_execution_log DROP COLUMN skill_id;
--   ALTER TABLE skill_execution_log DROP COLUMN model_config_id;
--   ALTER TABLE skill_execution_log DROP COLUMN error_code;
--   ALTER TABLE skill_execution_log DROP COLUMN finish_reason;
--   ALTER TABLE skill_execution_log DROP COLUMN completion_tokens;
--   ALTER TABLE skill_execution_log DROP COLUMN prompt_tokens;
--   ALTER TABLE skill_execution_log DROP COLUMN ai_mode;
-- =====================================================================

-- ---------- 1) 留痕：真实调用所需的模型 / token / 错误维度 ----------
ALTER TABLE skill_execution_log ADD COLUMN ai_mode VARCHAR(8);
ALTER TABLE skill_execution_log ADD COLUMN prompt_tokens INT;
ALTER TABLE skill_execution_log ADD COLUMN completion_tokens INT;
ALTER TABLE skill_execution_log ADD COLUMN finish_reason VARCHAR(32);
ALTER TABLE skill_execution_log ADD COLUMN error_code VARCHAR(32);
ALTER TABLE skill_execution_log ADD COLUMN model_config_id BIGINT;
ALTER TABLE skill_execution_log ADD COLUMN skill_id BIGINT;

-- 按阶段聚合成本 / 按阶段查执行记录（第 3 阶段「11 阶段各自执行」的核对入口）
-- 注意：此表没有 created_at 列，时间维度是 started_at（V1__init.sql:361）。
-- 列名必须与真实 DDL 一致，否则 Flyway 直接 fail（H2/MySQL 都是 42S22 Column not found）。
CREATE INDEX idx_sel_stage_started ON skill_execution_log (stage, started_at);

-- ---------- 2) 产物：区分 Mock / 真实（历史行 = MOCK，是真话） ----------
ALTER TABLE review_record   ADD COLUMN ai_mode VARCHAR(8) NOT NULL DEFAULT 'MOCK';
ALTER TABLE spec_document   ADD COLUMN ai_mode VARCHAR(8) NOT NULL DEFAULT 'MOCK';
ALTER TABLE test_report     ADD COLUMN ai_mode VARCHAR(8) NOT NULL DEFAULT 'MOCK';
ALTER TABLE artifact_result ADD COLUMN ai_mode VARCHAR(8) NOT NULL DEFAULT 'MOCK';

-- ---------- 3) 产物 ↔ 留痕（review_record.skill_run_id 已存在，补齐其余三张） ----------
ALTER TABLE spec_document   ADD COLUMN skill_run_id BIGINT;
ALTER TABLE test_report     ADD COLUMN skill_run_id BIGINT;
ALTER TABLE artifact_result ADD COLUMN skill_run_id BIGINT;

-- 说明：不给 skill_version 回填 output_schema_json —— 全仓从未写入过，
--   回填等于编造数据。v1.2 的 Schema 走代码内置 + DB 允许覆盖（方案 §5.4）。
