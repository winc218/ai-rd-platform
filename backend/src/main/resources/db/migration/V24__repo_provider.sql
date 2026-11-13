-- =====================================================================
-- V24: 仓库托管平台标识（GitLab / GitHub）
--
-- 背景：v1.2 之前的代码托管集成全部按 GitLab 实现（REST base = /api/v4，
--   鉴权头 PRIVATE-TOKEN，建分支/提交/MR 的语义都按 GitLab 写的）。要接 GitHub
--   必须能区分同一个平台里哪些仓库在 GitLab、哪些在 GitHub——差异不是配置项而是
--   协议层的：建分支要先取 SHA、原子提交要 Git Data API、没有 approve 端点。
--
-- 兼容性（关键）：
--   * 默认值 'GITLAB' —— 存量仓库一行都不用改，行为与本次迁移前完全一致；
--   * 不给历史行回填任何别的东西（回填等于编造，见 V23 同类说明）；
--   * Hibernate ddl-auto=none，加列不影响旧版本启动。
--
-- 回滚：
--   ALTER TABLE repo DROP COLUMN provider;
-- =====================================================================

ALTER TABLE repo ADD COLUMN provider VARCHAR(16) NOT NULL DEFAULT 'GITLAB';
