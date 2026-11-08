-- =====================================================================
-- V22: 审计检索索引（v1.1 A3）
--
-- 背景：审计页新增「动作 + 时间范围」筛选（GET /audit-logs?action=&from=&to=），
--   查询形如 `action = ? AND created_at BETWEEN ? AND ? ORDER BY created_at DESC, id DESC`。
--   已有 V21 的 idx_al_created_at / idx_al_req_created 不覆盖「动作等值 + 时间排序」，
--   新增 (action, created_at) 复合索引：
--     * 等值列在前、排序列在后，MySQL/InnoDB 可反向扫描出 (created_at DESC, PK DESC)；
--     * 只加索引，不加列、不改类型，可在线执行；回滚：DROP INDEX idx_al_action_created ON audit_log;
--
-- 说明：关键字筛选先解析为需求 ID 集合，走 idx_al_req_created（IN 查询），不需要额外索引。
-- =====================================================================

CREATE INDEX idx_al_action_created ON audit_log (action, created_at);
