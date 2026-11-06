-- =====================================================================
-- V15: 系统管理菜单扁平化
--
-- 背景：左侧「系统管理」的 6 个子项与系统管理页面内的 tab 完全重复，
--       用户要求左侧不再有子菜单，「系统管理」像其他菜单一样点击直达页面。
--
-- 实现方式：只置 visible=FALSE，不物理删除记录。原因：
--   1) 'menu:model' 被 SystemController 的 @PreAuthorize 引用；
--   2) 'repo:manage' 被 RepoController 的 @PreAuthorize 引用（挂在 id=80 下）；
--   物理删除会连带清空 role_menu 授权，导致「AI 模型配置」「仓库管理」接口 403。
--
-- 影响：RbacService.menuTreeOf() 仍返回这些节点（权限仍在），但前端
--       BasicLayout.toMenuItems() 按 visible=false 过滤，左侧不再渲染子项。
--       id=10「系统管理」保留 visible=TRUE 与 path='/system-manage'。
-- =====================================================================

UPDATE menu SET visible = FALSE WHERE id IN (11, 12, 13, 14, 80, 81);
