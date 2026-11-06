-- =====================================================================
-- V17: ⑫⑬ 退回状态列宽 + 新权限点 + 角色授权
--
-- 1) feature_phase_record.submit_test_status 原为 VARCHAR(16)，
--    SUBMIT_TEST_REJECTED 需 21 字符 → 扩到 VARCHAR(24)。
--    uat_status 加 UAT_REJECTED（12 字符）本可容纳，但统一扩到 24 以防后续演进。
--    只扩宽不缩窄，对既有数据无影响。
--
--    【H2 兼容性实测结论（T01 第一个验证点）】
--    本环境 H2 2.2.224 + MODE=MySQL 下 `ALTER TABLE ... MODIFY COLUMN ... NOT NULL DEFAULT ...`
--    **可用**，且实测：列宽 16 → 24；NOT NULL 保持为 NO；DEFAULT 保持 'A'；已有行数据不丢。
--    因 MySQL 生产库标准语法也是 MODIFY COLUMN（8.0 并非所有小版本都支持
--    ALTER COLUMN ... SET DATA TYPE），故**保持设计原文的 MODIFY COLUMN 写法**，不切换。
--    （备选写法 ALTER TABLE ... ALTER COLUMN ... SET DATA TYPE VARCHAR(24) 亦实测可用，
--      仅作为 H2 其它版本的兜底备选，不落库。）
--
-- 2) 新增 3 个按钮权限点（menu id 100~102，避开既有 1~71 与 80~81）。
-- =====================================================================

ALTER TABLE feature_phase_record MODIFY COLUMN submit_test_status VARCHAR(24) NOT NULL DEFAULT 'NOT_SUBMITTED';
ALTER TABLE feature_phase_record MODIFY COLUMN uat_status VARCHAR(24) NOT NULL DEFAULT 'NOT_DONE';

INSERT INTO menu (id, parent_id, name, type, permission_code, path, icon, sort, visible) VALUES
 (100, 4, '提测退回',         'BUTTON', 'feature:submit-test-reject', NULL, NULL, 3, TRUE),
 (101, 4, 'UAT 退回',         'BUTTON', 'feature:uat-reject',         NULL, NULL, 4, TRUE),
 (102, 7, '特性版本回滚',     'BUTTON', 'feature:version-rollback',   NULL, NULL, 21, TRUE);

-- 平台管理员：全量（role_id=1）
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 7000 + id, 1, id FROM menu WHERE id BETWEEN 100 AND 102;

-- 需求管理员（role_id=2）：提测退回 + UAT 退回 + 版本回滚
INSERT INTO role_menu (id, role_id, menu_id) VALUES
 (7201, 2, 100), (7202, 2, 101), (7203, 2, 102);

-- QA（role_id=4）：提测退回 + UAT 退回（测试不通过是 QA 的职责）
INSERT INTO role_menu (id, role_id, menu_id) VALUES
 (7401, 4, 100), (7402, 4, 101);
