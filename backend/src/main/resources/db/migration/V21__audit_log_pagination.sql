-- =====================================================================
-- V21: 审计日志分页索引（性能处方 1）
--
-- 背景：/api/v1/audit-logs 原实现 findAllByOrderByCreatedAtDesc() 全量装载，
--   L 档 30 万行 → 81.5 MB 响应，是 OOM 的根因。改为数据库分页后：
--     * 全局列表：ORDER BY created_at DESC, id DESC LIMIT n  → idx_al_created_at
--     * 按需求筛选：WHERE requirement_id = ? ORDER BY created_at DESC, id DESC
--       → idx_al_req_created（前置 requirement_id 等值 + created_at 排序）
--   COUNT(*) 也走同一索引（覆盖索引扫描，不回落主表）。
--
-- 说明：
--   * 只加索引，不加列、不改类型，可在线执行；
--   * 现有 idx_al_req (requirement_id) 保留不删，避免 MySQL 索引名/外键差异风险；
--   * 排序稳定：created_at 相同按雪花 id 倒序，翻页不重复/不跳行。
-- =====================================================================

CREATE INDEX idx_al_created_at ON audit_log (created_at);

CREATE INDEX idx_al_req_created ON audit_log (requirement_id, created_at);
