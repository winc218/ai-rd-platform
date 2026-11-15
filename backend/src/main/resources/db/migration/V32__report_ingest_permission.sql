-- =====================================================================
-- V32: 报告上传（提交证据）独立成权限点 report:ingest
--
-- 起因：⑥⑦ 的上传端点 POST /requirements/{id}/reports/ingest 一直借用
--   menu 33 的 report:confirm。当时代码注释里就写着「更细的 report:ingest 属独立的一笔，
--   不夹在这里改」，这一版补上这一笔。
--
-- 为什么必须独立成点（提交证据 ≠ 确认结论，责任人不同）：
--   * report:confirm 是 ⑧「确认完成全流程」——QA 判定「这份报告成立、我认这个结论」，
--     是一次**背书**，按下之后门禁据此放行。
--   * report:ingest 是 ⑥⑦「上传证据」——把 jacoco/surefire 原件交上来，
--     平台只解析、不执行（见 V31 建表注释：覆盖率与测试结论的唯一来源是客户 CICD /
--     开发人员本机产出的报告）。
--   两者一个是「我说它成立」，一个是「我把料交给你」，责任人天然不同。
--   若继续复用 report:confirm，会直接撞上 V18 已经定下的事实：
--   V18 为了把 ⑧ 的判定权收归 QA，已从开发人员（role_id=3）身上摘掉了 menu 33。
--   于是「复用」的实际后果不是省事，而是**开发人员上传不了自己产出的报告**，
--   必须找 QA 代传——把一次数据搬运变成一次人工排队，且传错、漏传都没人认账。
--
-- 为什么必须给开发人员（role_id=3）：
--   PRD 第 6/7 阶段的口径是「执行由开发人员本机或客户 CICD 完成并回传报告」。
--   产出报告的人就是该上传的人。这不是「放宽权限」，而是把权限分配到真正持有证据的人手里；
--   ⑥⑦ 的判定权仍在门禁（CoverageGate / 接收结论），上传本身不构成放行。
--
-- 为什么不给需求管理员（role_id=2）：
--   需求管理员的职责是需求计划、评审组织与放行，不参与第 6/7 阶段的执行与取证。
--   给他上传权等于允许「没跑测试的人替跑测试的人交料」，与本轮「责任人清晰」的目标相反。
--   业务（role_id=5）同理不授。
--
-- 写法：幂等（NOT EXISTS），与 V18 / V20 一致；Flyway 已应用的脚本一律不改，故用新迁移续接。
-- =====================================================================

-- ---------- ① 权限点：上传测试报告（id=104，续接既有 1~71 / 80~97 / 100~103） ----------
-- parent_id = 7（需求详情），与 report:confirm(33) 同域；sort = 22（父节点 7 下 21 已被
-- feature:version-rollback 占用，见 V17）。
INSERT INTO menu (id, parent_id, name, type, permission_code, path, icon, sort, visible)
SELECT 104, 7, '上传测试报告', 'BUTTON', 'report:ingest', NULL, NULL, 22, TRUE FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM menu WHERE id = 104);

-- ---------- ② 授权：平台管理员 / 开发人员 / QA ----------
-- 平台管理员（role_id=1）：权限点应全量可见，与 V2 对 role 1 的全量授权口径一致。
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 1104, 1, 104 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 1 AND menu_id = 104);

-- 开发人员（role_id=3）：PRD 第 6/7 阶段的执行人与报告产出人，必须能自己回传。
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 3104, 3, 104 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 3 AND menu_id = 104);

-- QA（role_id=4）：可在开发不便时代传与复核；判定权仍由 report:confirm(33) 单独承载，
-- 这里给的只是上传，不改变 ⑧ 的结论归属。
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 4104, 4, 104 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 4 AND menu_id = 104);
