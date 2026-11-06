-- =====================================================================
-- V13: AI 多级容错解析链 · 解析质量标记（#5，对齐 07 §26.5）
-- 背景：内网模型不支持结构化 JSON / Function Calling；平台以 L1~L5 容错解析链
--       自动提取结构化结果，需记录「命中级别 / 是否重试 / 是否降级 / 解析耗时」。
-- 方案：扩展现有 skill_execution_log（不新增解析框架），追加 4 列 + 索引。
-- 兼容：MySQL / GoldenDB / H2(MySQL 模式)。新增列允许 NULL 或带默认值，存量行不受影响。
-- =====================================================================

ALTER TABLE skill_execution_log ADD COLUMN parse_level INT;
ALTER TABLE skill_execution_log ADD COLUMN retried BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE skill_execution_log ADD COLUMN degraded BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE skill_execution_log ADD COLUMN parse_cost_ms BIGINT;

CREATE INDEX idx_sel_parse_level ON skill_execution_log (parse_level);
