-- =====================================================================
-- V20: 试用期数据清除（系统管理 · 数据维护）
--
-- 业务背景：平台对外试用会产生大量演示/验证脏数据，试用结束需由平台管理员
--   在页面上一键清除业务数据，从零开始真实使用。
--
-- 本次迁移只做两件事：
--   ① 新增权限点 system:data-purge（仅授予 PLATFORM_ADMIN），用于收口清理接口；
--   ② 新建 app_meta（key/value 元数据表），用于记录「已执行过数据清除」的标记，
--      使 DataInitializer 重启后不再自动播种演示数据（见 DataPurgeService / DataInitializer）。
--
-- 说明：
--   * 本迁移<b>不删除任何业务数据</b>，清除动作由管理员在页面显式触发；
--   * 表名/字段名沿用项目既有风格（蛇形小写、无物理外键）；
--   * CREATE TABLE IF NOT EXISTS 与 V11 保持一致，保证重复执行不报错。
-- =====================================================================

-- ---------- ② 元数据表（app_meta） ----------
CREATE TABLE IF NOT EXISTS app_meta (
  meta_key   VARCHAR(64)  NOT NULL PRIMARY KEY,
  meta_value VARCHAR(512),
  updated_at TIMESTAMP
);

-- ---------- ① 权限点：数据清除（id=103，续接既有 1~102） ----------
-- parent_id = 10（系统管理）；type = BUTTON（与 system:config 等系统级权限点一致）。
-- 幂等写法参照 V18：NOT EXISTS 保证重复执行不产生主键冲突。
INSERT INTO menu (id, parent_id, name, type, permission_code, path, icon, sort, visible)
SELECT 103, 10, '数据清除', 'BUTTON', 'system:data-purge', NULL, NULL, 7, TRUE FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM menu WHERE id = 103);

-- 仅授予平台管理员（role_id = 1）；其他角色一律不授权（含需求管理员/开发/QA/业务）。
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 8103, 1, 103 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 1 AND menu_id = 103);
