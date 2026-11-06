-- =====================================================================
-- V19: 左侧菜单顺序按「需求计划 → 投产」业务顺流重排
--
-- 背景：原 sort 为「1 我的待办 / 2 需求管理 / 3 需求计划 / 4 提测管理 / 5 迭代管理 /
--       6 投产计划 / 8 Skill 管理 / 9 模板管理 / 10 系统管理 / 11 我的 Git 凭据」，
--       与真实业务顺流（先立计划、再收需求、再迭代排期、再提测、最后投产）不一致。
--
-- 目标顺序（本次只 UPDATE sort，不增删菜单、不改 visible、不改 parent_id）：
--   1  我的待办      id=1
--   2  需求计划      id=3
--   3  需求管理      id=2
--   4  迭代管理      id=5
--   5  提测管理      id=4
--   6  投产计划      id=6
--   7  Skill 管理    id=8
--   8  模板管理      id=9
--   9  我的 Git 凭据 id=82
--  10  系统管理      id=10
--
-- 冲突风险说明：本库 menu 表只有唯一约束 uk_menu_perm_code(permission_code)，
--   **没有** sort 唯一索引（见 V1__init.sql 的 menu DDL），故无需「先 +100 再赋值」两步法，
--   逐条按 id 赋值不会撞唯一键。若目标库后续自行给 sort 加了唯一索引，请改为两步法执行。
--
-- 未触碰项（保持原样）：
--   * id=7「需求详情」visible=FALSE、sort=7 不动（前端 BasicLayout.toMenuItems 按 visible
--     过滤，不参与左侧渲染；与新 Skill 管理 sort 值相同也不会造成可见顺序错乱）。
--   * V15 置 visible=FALSE 的 (11,12,13,14,80,81) 保持 FALSE，sort 不动。
--   * 各 BUTTON 节点（parent_id 非空）的 sort 不动，仅父级菜单之间的相对顺序变化。
-- =====================================================================

-- 1 我的待办（原本已是 1，显式写回便于阅读与幂等核对）
UPDATE menu SET sort = 1 WHERE id = 1;

-- 2 需求计划（原 3）
UPDATE menu SET sort = 2 WHERE id = 3;

-- 3 需求管理（原 2）
UPDATE menu SET sort = 3 WHERE id = 2;

-- 4 迭代管理（原 5）
UPDATE menu SET sort = 4 WHERE id = 5;

-- 5 提测管理（原 4）
UPDATE menu SET sort = 5 WHERE id = 4;

-- 6 投产计划（原 6，位置不变）
UPDATE menu SET sort = 6 WHERE id = 6;

-- 7 Skill 管理（原 8）
UPDATE menu SET sort = 7 WHERE id = 8;

-- 8 模板管理（原 9）
UPDATE menu SET sort = 8 WHERE id = 9;

-- 9 我的 Git 凭据（原 11；V11 种子的顶级菜单）
UPDATE menu SET sort = 9 WHERE id = 82;

-- 10 系统管理（原 10，位置不变）
UPDATE menu SET sort = 10 WHERE id = 10;
