-- =====================================================================
-- V14: Skill 时间戳（created_at / updated_at）
-- 背景：Skill 管理页「更新时间」列需要真实时间戳（原型要求显示真实时间，而非 '-'）。
-- 方案：为现有 skill 表追加 created_at / updated_at 两列，存量数据回填为当前时间。
-- 兼容：MySQL / GoldenDB / H2(MySQL 模式)。
--   两列均允许 NULL，不使用 DEFAULT CURRENT_TIMESTAMP（部分 H2 版本对 DATETIME
--   默认值支持不一致），由应用层（Skill 实体 @PrePersist/@PreUpdate）统一写入；
--   存量行在下方 UPDATE 中一次性回填，因此新老库都不会出现 NULL。
-- =====================================================================

ALTER TABLE skill ADD COLUMN created_at DATETIME NULL;
ALTER TABLE skill ADD COLUMN updated_at DATETIME NULL;

-- 存量数据回填（幂等：仅补 NULL 行，重复执行不会覆盖真实更新时间）
UPDATE skill SET created_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE created_at IS NULL;
UPDATE skill SET updated_at = CURRENT_TIMESTAMP WHERE updated_at IS NULL;

-- 按更新时间倒序展示（Skill 管理页无排序需求，此处仅加轻量索引，便于运维查询）
CREATE INDEX idx_skill_updated_at ON skill (updated_at);
