-- =====================================================================
-- U13: 回滚 V13（AI 多级容错解析链 · 解析质量标记）
-- =====================================================================

DROP INDEX idx_sel_parse_level ON skill_execution_log;
ALTER TABLE skill_execution_log DROP COLUMN parse_cost_ms;
ALTER TABLE skill_execution_log DROP COLUMN degraded;
ALTER TABLE skill_execution_log DROP COLUMN retried;
ALTER TABLE skill_execution_log DROP COLUMN parse_level;
