-- =====================================================================
-- V18: 测试报告确认权归属调整
--
-- 业务决定：测试报告「确认完成全流程」由 QA 判定，开发不再具备该权限。
--   ① 收回开发人员（role_id=3）的 menu 33（report:confirm）
--   ② 授予 QA（role_id=4）的 menu 33
--
-- 说明：
--   * menu 33 = '确认测试报告完成' / permission_code = 'report:confirm'（见 V2 种子），
--     后端 @PreAuthorize 与前端 ConfirmBar 均按该权限点判定，故只调整 role_menu 关联即可，
--     不涉及代码。平台管理员（role_id=1）在 V2 中已按全量授权，保持不变。
--   * 其余三个卡点维持原归属：需求评审=需求管理员、需规评审=开发、特性故事=需求管理员。
-- =====================================================================

-- ① 收回开发的测试报告确认权
DELETE FROM role_menu WHERE role_id = 3 AND menu_id = 33;

-- ② 授予 QA 测试报告确认权（幂等：已存在则不重复插入）
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 4033, 4, 33 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 4 AND menu_id = 33);
