-- =====================================================================
-- V2: RBAC 初始化数据 —— 预设 5 角色 + 菜单/按钮权限点树 + 默认授权矩阵
-- 权限点编码约定 {模块}:{动作}；4 个人工确认卡点按钮（req:confirm /
-- spec:confirm / feature:confirm / report:confirm）挂于「需求详情」菜单下
-- =====================================================================

-- ---------- 预设 5 角色 ----------
INSERT INTO sys_role (id, code, name, type, description, builtin, active, sort) VALUES
 (1, 'PLATFORM_ADMIN',  '平台管理员',     'BUILTIN', '系统最高权限：用户/角色/菜单权限、AI 模型配置、Skill 与模板管理、系统配置', TRUE, TRUE, 1),
 (2, 'REQ_MANAGER',     '需求管理员',     'BUILTIN', '需求计划/需求管理、评审组织与放行、特性与用户故事确认、投产计划、提测/UAT、迭代管理', TRUE, TRUE, 2),
 (3, 'DEVELOPER',       '开发人员',       'BUILTIN', '需规评审、用户故事编辑、AI 产出物确认与打回、阻断后人工处理', TRUE, TRUE, 3),
 (4, 'QA',              'QA',            'BUILTIN', '单元测试/接口测试/测试报告确认、提测/UAT', TRUE, TRUE, 4),
 (5, 'BUSINESS_OWNER',  '业务需求提出人', 'BUILTIN', '上传需求（新建）、更新说明书、补充澄清材料', TRUE, TRUE, 5);

-- ---------- 菜单（MENU） ----------
INSERT INTO menu (id, parent_id, name, type, permission_code, path, icon, sort, visible) VALUES
 (1,  NULL, '我的待办',   'MENU', 'menu:todos',        '/todos',            'dashboard', 1,  TRUE),
 (2,  NULL, '需求管理',   'MENU', 'menu:requirements', '/requirements',     'file-text', 2,  TRUE),
 (3,  NULL, '需求计划',   'MENU', 'menu:plans',        '/plans',            'folder',    3,  TRUE),
 (4,  NULL, '提测管理',   'MENU', 'menu:submit-test',  '/submit-test',      'send',      4,  TRUE),
 (5,  NULL, '迭代管理',   'MENU', 'menu:sprints',      '/sprints',          'clock',     5,  TRUE),
 (6,  NULL, '投产计划',   'MENU', 'menu:release',      '/release',          'rocket',    6,  TRUE),
 (7,  NULL, '需求详情',   'MENU', 'menu:req-detail',   '/requirements/:id', 'profile',   7,  FALSE),
 (8,  NULL, 'Skill 管理', 'MENU', 'menu:skill',        '/skill-manage',     'appstore',  8,  TRUE),
 (9,  NULL, '模板管理',   'MENU', 'menu:template',     '/template-manage',  'template',  9,  TRUE),
 (10, NULL, '系统管理',   'MENU', 'menu:system',       '/system-manage',    'setting',   10, TRUE),
 (11, 10,   '用户管理',   'MENU', 'menu:user',         '/system-manage/users',  'user',  1, TRUE),
 (12, 10,   '角色管理',   'MENU', 'menu:role',         '/system-manage/roles',  'team',  2, TRUE),
 (13, 10,   '菜单权限',   'MENU', 'menu:menu',         '/system-manage/menus',  'safety', 3, TRUE),
 (14, 10,   'AI 模型配置','MENU', 'menu:model',        '/system-manage/model',  'robot', 4, TRUE);

-- ---------- 按钮权限点（BUTTON） ----------
INSERT INTO menu (id, parent_id, name, type, permission_code, path, icon, sort, visible) VALUES
 -- 需求管理
 (20, 2, '上传需求',       'BUTTON', 'req:upload',          NULL, NULL, 1, TRUE),
 (21, 2, '更新说明书',     'BUTTON', 'req:update-doc',      NULL, NULL, 2, TRUE),
 (22, 2, '里程碑设定',     'BUTTON', 'req:milestone',       NULL, NULL, 3, TRUE),
 (23, 2, '需求归档',       'BUTTON', 'req:archive',         NULL, NULL, 4, TRUE),
 -- 需求详情 · 4 个人工确认卡点 + 阻断处置 + 产物操作
 (30, 7, '确认需求评审',   'BUTTON', 'req:confirm',         NULL, NULL, 1, TRUE),
 (31, 7, '确认需规',       'BUTTON', 'spec:confirm',        NULL, NULL, 2, TRUE),
 (32, 7, '确认特性与故事', 'BUTTON', 'feature:confirm',     NULL, NULL, 3, TRUE),
 (33, 7, '确认测试报告完成','BUTTON','report:confirm',      NULL, NULL, 4, TRUE),
 (34, 7, '阻断放行',       'BUTTON', 'block:force-pass',    NULL, NULL, 5, TRUE),
 (35, 7, '阻断重试',       'BUTTON', 'block:retry',         NULL, NULL, 6, TRUE),
 (36, 7, '阻断终止',       'BUTTON', 'block:terminate',     NULL, NULL, 7, TRUE),
 (37, 7, '特性故事增删改', 'BUTTON', 'feature:edit',        NULL, NULL, 8, TRUE),
 (38, 7, 'AC 澄清确认',    'BUTTON', 'ac:clarify',          NULL, NULL, 9, TRUE),
 (39, 7, '导出 Excel 清单','BUTTON', 'excel:export',        NULL, NULL, 10, TRUE),
 (40, 7, '导出需规文档',   'BUTTON', 'spec:export',         NULL, NULL, 11, TRUE),
 (41, 7, '导出评审文档',   'BUTTON', 'review:export',       NULL, NULL, 12, TRUE),
 -- 提测管理
 (50, 4, '提测',           'BUTTON', 'feature:submit-test', NULL, NULL, 1, TRUE),
 (51, 4, '标记 UAT 完成',  'BUTTON', 'feature:uat-complete',NULL, NULL, 2, TRUE),
 -- 迭代管理
 (52, 5, '新建迭代',       'BUTTON', 'sprint:create',       NULL, NULL, 1, TRUE),
 (53, 5, '编辑迭代',       'BUTTON', 'sprint:edit',         NULL, NULL, 2, TRUE),
 (54, 5, '故事拉入/迁移',  'BUTTON', 'story:sprint-assign', NULL, NULL, 3, TRUE),
 (55, 5, 'AC 验收确认',    'BUTTON', 'ac:accept',           NULL, NULL, 4, TRUE),
 -- 投产计划
 (56, 6, '创建投产计划',   'BUTTON', 'release:create',      NULL, NULL, 1, TRUE),
 (57, 6, '投产项管理',     'BUTTON', 'release:item',        NULL, NULL, 2, TRUE),
 (58, 6, '投产状态推进',   'BUTTON', 'release:advance',     NULL, NULL, 3, TRUE),
 (59, 6, '导出 HTML',      'BUTTON', 'release:export-html', NULL, NULL, 4, TRUE),
 -- Skill 管理（仅平台管理员）
 (60, 8, 'Skill 查看',     'BUTTON', 'skill:manage',        NULL, NULL, 1, TRUE),
 (61, 8, '上传 Skill',     'BUTTON', 'skill:create',        NULL, NULL, 2, TRUE),
 (62, 8, '修改 Skill',     'BUTTON', 'skill:update',        NULL, NULL, 3, TRUE),
 (63, 8, '删除 Skill',     'BUTTON', 'skill:delete',        NULL, NULL, 4, TRUE),
 (64, 8, '修改绑定阶段',   'BUTTON', 'skill:bind-stage',    NULL, NULL, 5, TRUE),
 (65, 8, '设为默认',       'BUTTON', 'skill:set-default',   NULL, NULL, 6, TRUE),
 -- 模板管理（仅平台管理员）
 (66, 9, '模板管理操作',   'BUTTON', 'template:manage',     NULL, NULL, 1, TRUE),
 -- 系统管理（仅平台管理员）
 (67, 11, '用户管理操作',  'BUTTON', 'user:manage',         NULL, NULL, 1, TRUE),
 (68, 12, '角色管理操作',  'BUTTON', 'role:manage',         NULL, NULL, 1, TRUE),
 (69, 12, '配置角色权限',  'BUTTON', 'role:assign-menu',    NULL, NULL, 2, TRUE),
 (70, 13, '菜单权限配置',  'BUTTON', 'menu:config',         NULL, NULL, 1, TRUE),
 (71, 14, 'AI 模型配置操作','BUTTON','config:model',        NULL, NULL, 1, TRUE);

-- ---------- 平台管理员：全部权限点 ----------
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 1000 + id, 1, id FROM menu;

-- ---------- 需求管理员 ----------
INSERT INTO role_menu (id, role_id, menu_id) VALUES
 (2001,2,1),(2002,2,2),(2003,2,3),(2004,2,4),(2005,2,5),(2006,2,6),(2007,2,7),
 (2020,2,20),(2021,2,21),(2022,2,22),(2023,2,23),
 (2030,2,30),(2032,2,32),(2034,2,34),(2035,2,35),(2036,2,36),(2037,2,37),(2038,2,38),
 (2039,2,39),(2040,2,40),(2041,2,41),
 (2050,2,50),(2051,2,51),
 (2052,2,52),(2053,2,53),(2054,2,54),(2055,2,55),
 (2056,2,56),(2057,2,57),(2058,2,58),(2059,2,59);

-- ---------- 开发人员 ----------
INSERT INTO role_menu (id, role_id, menu_id) VALUES
 (3001,3,1),(3002,3,2),(3004,3,4),(3005,3,5),(3007,3,7),
 (3031,3,31),(3033,3,33),(3035,3,35),(3037,3,37),(3038,3,38),
 (3039,3,39),(3040,3,40),(3041,3,41),(3055,3,55);

-- ---------- QA ----------
INSERT INTO role_menu (id, role_id, menu_id) VALUES
 (4001,4,1),(4002,4,2),(4004,4,4),(4005,4,5),(4007,4,7),
 (4035,4,35),(4050,4,50),(4051,4,51),(4055,4,55);

-- ---------- 业务需求提出人 ----------
INSERT INTO role_menu (id, role_id, menu_id) VALUES
 (5001,5,1),(5002,5,2),(5007,5,7),
 (5020,5,20),(5021,5,21);
