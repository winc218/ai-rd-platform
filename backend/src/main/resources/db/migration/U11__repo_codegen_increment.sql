-- =====================================================================
-- U11: 回滚 V11（代码生成与仓库管理 增量）
-- 顺序：RBAC → users 扩展列 → 各业务表（与 V11 相反）
-- MySQL/GoldenDB 语法。
-- =====================================================================

-- ---------- ⑩ RBAC 权限点回滚 ----------
DELETE FROM role_menu WHERE id >= 6000 AND id < 7000;
DELETE FROM menu WHERE id BETWEEN 80 AND 97;

-- ---------- ⑨ users Git 身份字段回滚 ----------
ALTER TABLE users DROP INDEX uk_users_git_email;
ALTER TABLE users DROP COLUMN git_account_ref;
ALTER TABLE users DROP COLUMN git_email_verified;
ALTER TABLE users DROP COLUMN git_email;
ALTER TABLE users DROP COLUMN git_name;

-- ---------- ⑧ 个人 Git 凭据 ----------
DROP TABLE IF EXISTS user_git_credential;

-- ---------- ⑦ 提交身份与认领 ----------
DROP TABLE IF EXISTS claim_remind_record;
DROP TABLE IF EXISTS mr_approval_record;
DROP TABLE IF EXISTS code_claim_record;
DROP TABLE IF EXISTS commit_identity_snapshot;
DROP TABLE IF EXISTS repo_leader;

-- ---------- ⑥ 代码生成双模式 ----------
DROP TABLE IF EXISTS code_gen_verify_record;
DROP TABLE IF EXISTS code_gen_task;

-- ---------- ⑤ 跨仓库变更依赖 ----------
DROP TABLE IF EXISTS repo_change_dependency;

-- ---------- ④ 需求/故事↔仓库关联 ----------
DROP TABLE IF EXISTS story_repo_link;
DROP TABLE IF EXISTS req_repo_link;

-- ---------- ③ 仓库记忆三层 ----------
DROP TABLE IF EXISTS repo_memory_change_log;
DROP TABLE IF EXISTS repo_memory_chunk;
DROP TABLE IF EXISTS repo_memory_index;

-- ---------- ② 仓库档案 ----------
DROP TABLE IF EXISTS repo_profile_draft;
DROP TABLE IF EXISTS repo_profile;

-- ---------- ① 仓库注册中心 ----------
DROP TABLE IF EXISTS repo_module;
DROP TABLE IF EXISTS repo;
