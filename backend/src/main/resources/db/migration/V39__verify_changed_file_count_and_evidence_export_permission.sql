-- =====================================================================
-- V39: 回查记录补「变更文件数」整数列 + 证据审计导出权限点
--
-- 一、为什么必须新增 changed_file_count
--
--   证据等级 E2 的判据是「commit 真实存在 ∧ 变更文件数 > 0」。这个数现在只存在于
--   `diff_summary` 那句中文里（「变更文件数：6（相对基线 main@abc1234）」）。
--   运行时去解析那句中文是**禁止**的：文案一改，等级就静默漂移，而且没人会注意到
--   ——同一句话在两处被当真值，是这仓已经栽过的形态。
--
--   另一条不能走的路：用 `passed` 判 E2。`passed` 的实际值是 **E2 ∧ A1**
--   （`LocalAgentGenCoordinator` 里 `finalPassed = result.passed() && identityOk` 才落库），
--   用它判 E2 就是把「证据」和「身份」两个正交维度又合成一个 —— 26 号文 §3 明令禁止。
--
--   所以：加一个 nullable 整数列，回查时原样写进去。
--
--   ★ 可空是设计意图，不是遗漏：
--     - 本迁移之前的历史行没有这个数（无法回溯「当时查到几」，回填等于编造）；
--     - 历史行只允许**单向**借 `passed=true` 推导 E2（逻辑蕴含 E2∧A1 ⟹ E2 成立）；
--     - `passed=false` 的历史行**无法区分**「读不出来」与「确实没变更」→ 只能判 E1
--       （reason: CHANGED_COUNT_UNKNOWN），导出件里如实标「当时没记录变更文件数」。
--
-- 二、为什么新开 evidence:export（而不是复用现有点）
--   * menu:system —— 现有审计导出用的它，语义是「系统管理菜单」。把业务证据导出挂在系统管理下，
--     业务/QA 角色拿不到，只能找管理员代导（一次人工排队）。
--   * review:export —— 只覆盖 ① 的评审文档 HTML 导出，范围不同。
--   * report:ingest —— 是「提交证据」，与「导出审计」责任人相反（V32 已把两者严格分开）。
--   授权：平台管理员(1) + QA(4)。开发人员(3) 不授（导出件含全阶段内容与「为什么不是上一档」，
--   属审计材料）；需求管理员(2) 本期不授，若产品要求可加一条 role_menu 即可。
--   读证据等级（GET /requirements/{id}/evidence）**不加新点**，与需求详情同权——
--   否则开发人员看不到自己 ⑤⑥⑦ 的证据等级。
--
-- 写法：幂等（NOT EXISTS），与 V18 / V20 / V32 一致。
-- =====================================================================

ALTER TABLE code_gen_verify_record ADD COLUMN changed_file_count INTEGER;

-- ---------- ① 权限点：导出证据审计（id=105，续接 V32 的 104） ----------
-- parent_id = 7（需求详情），与 report:ingest(104) 同域；sort = 23。
INSERT INTO menu (id, parent_id, name, type, permission_code, path, icon, sort, visible)
SELECT 105, 7, '导出证据审计', 'BUTTON', 'evidence:export', NULL, NULL, 23, TRUE FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM menu WHERE id = 105);

-- ---------- ② 授权：平台管理员 / QA ----------
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 1105, 1, 105 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 1 AND menu_id = 105);

INSERT INTO role_menu (id, role_id, menu_id)
SELECT 4105, 4, 105 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 4 AND menu_id = 105);
