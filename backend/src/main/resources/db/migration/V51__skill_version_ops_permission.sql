-- =====================================================================
-- V51: Skill 版本运维闭环（A7）—— skill:version-ops 权限点
--
-- 一、这个权限点管什么
--
--   A7 要求「固定版本被停用 → 阻断，文案给出『换版需确认 / 恢复版本』两个动作」。
--   要让它成立，产品里必须先真实存在两个动作：
--
--     换版      PUT /api/v1/skills/{id}/default-version
--     版本启停  PUT /api/v1/skills/{id}/versions/{vid}/status
--
--   在此之前，skill_version.status 参与装配选版（PromptAssembler#resolveVersion）
--   却没有任何端点能改它，skill.default_version 也只有"上传新版本"会写——
--   于是"停用版本"这个动作在整个系统里不存在，A7 描述的场景根本无法发生，
--   而"换版/恢复"更无从谈起。这条迁移登记的就是打开这两个入口的权限。
--
-- 二、为什么换版与启停合并成一个权限点，而不是两个
--
--   它们是同一件事的两面：停用一个版本是为了逼人换版，换版是为了避开被停用的版本。
--   若拆成两个点，会造出"能停用但不能换版"这种荒谬组合——那等于把系统锁死在一个
--   没有可用版本的阶段上，且操作者看不出自己缺哪个权限。
--
-- 三、为什么单独开点，不复用 skill:update / skill:set-default
--
--   1) skill:update(62) 已授给开发(role 3)，含义是"改 Skill 的配置"。而版本启停会直接
--      改变下一个需求走哪个版本的提示词——这是影响生产行为的开关，不该随"改配置"放出去。
--   2) skill:set-default(65) 管的是"同阶段哪条 Skill 是默认"，与"这条 Skill 内部用哪个
--      版本"是两回事。复用会让两个语义纠缠，排查时说不清是谁动的。
--
-- 四、为什么只授平台管理员(role_id=1)
--
--   版本切换是内容治理动作：谁改了默认版本，就要能为下一次装配的结果负责。
--   【故意不授 role 2/3/4/5】不要"好心补齐"：需要时由客户管理员在角色管理里自行授权，
--   改的是数据，不是这条迁移。
-- =====================================================================

-- ---------- 权限点：版本运维（换版 + 启停，id=109，续接 108） ----------
-- parent_id = 8（Skill 管理）；sort = 8：父节点 8 下 1~7 已被 60~65 与 108 占用。
INSERT INTO menu (id, parent_id, name, type, permission_code, path, icon, sort, visible)
SELECT 109, 8, '版本运维（换版/启停）', 'BUTTON', 'skill:version-ops', NULL, NULL, 8, TRUE FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM menu WHERE id = 109);

-- ---------- 授权：仅平台管理员(1) ----------
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 1109, 1, 109 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 1 AND menu_id = 109);
