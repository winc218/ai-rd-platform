-- =====================================================================
-- V44: 用量与质量看板（/insights）—— 菜单/授权 + 4 条只读查询索引
--
-- 【本脚本允许做的事，仅限三类，多一件都是设计走偏】
--   1) INSERT menu / role_menu（幂等，NOT EXISTS 守门）
--   2) CREATE INDEX（additive，可 DROP 回滚）
--   3) 注释
-- 禁止：ADD COLUMN、数据回填、UPDATE 任何业务行。本文件不含任何业务表 DML。
--
-- 【为什么必须新增 menu:insights，而不复用 menu:todos】
--   menu:todos 是**个人视角**：TodoService.todosOf(user) 按当前用户的角色过滤
--   （TodoService.java:88-179，入口 SystemController.java:51-54 连 @PreAuthorize 都没有）。
--   看板是**全局聚合**（PRD §6.1 已确认"不做行级隔离"）。
--   若复用 menu:todos，等于把**全量运营数据**开放给只该看自己待办的角色（业务提出人 role 5 就持有 menu:todos，
--   见 V2:107-109）。这不是重复授权，是两个受众边界。
--
-- 【为什么必须配 4 条索引】现状地图 §8.2 实测结论：
--   现有索引**没有一条**支撑"全局时间范围扫描"——
--     * skill_execution_log: idx_sel_req(requirement_id) / idx_sel_parse_level / idx_sel_stage_started(stage,started_at)
--       → 不带 stage 条件时只能全表扫，而该表含 3 个 LONGTEXT（V1:352-357）
--     * stage_approval: idx_sa_req(requirement_id,stage) / idx_sa_req_stage_time(requirement_id,stage,operate_time)
--       → 两条都以 requirement_id 打头，全局扫描完全用不上
--     * code_gen_task: idx_code_gen_task_req / idx_code_gen_task_status(status,mode)
--       → claim_status / approve_waiting_since 无索引
--   不加索引，看板一上线就是四张表全扫。
--
-- 【幂等性说明】
--   * menu / role_menu 用 INSERT ... SELECT ... WHERE NOT EXISTS，重放安全（同 V32 / V39 写法）。
--   * CREATE INDEX **不加** IF NOT EXISTS：MySQL 8.0 不支持该语法（H2 支持但两边必须同一份脚本）。
--     索引幂等由 Flyway 的一次性执行保证；若中途失败需 `flyway repair` 后重跑（见设计 §8 R1）。
-- =====================================================================

-- ---------- ① 菜单：id=106（既有已占 1~71 / 80~97 / 100~105） ----------
-- sort=12 的说明（不要改成 11）：
--   V19 已把顶级菜单 sort 压成 1~10（V19:38-59，id=82 在 V19:56），「我的 Git 凭据」id=82 的实际 sort 是 **9**，
--   不是 V11 种子里写的 11。selector 若取 11 会与"系统管理"(10) 抢位、并与 id=7 需求详情(sort=7) 混淆。
--   取 12 = 队尾，不改任何既有行。menu 表无 sort 唯一索引（V19:24-27 已核），无需两步法。
INSERT INTO menu (id, parent_id, name, type, permission_code, path, icon, sort, visible)
SELECT 106, NULL, '用量看板', 'MENU', 'menu:insights', '/insights', 'bar-chart', 12, TRUE FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM menu WHERE id = 106);

-- ---------- ② 授权：平台管理员(1) / 需求管理员(2) / QA(4) ----------
-- 开发人员(3) 不授：开发看 /todos 即可（PRD §4.1「不面向」）。
-- 业务提出人(5) 不授：同上。
--
-- role_menu.id 冲突核验（裁决 Q3 第③条：禁止按公式推，必须实测）：
--   本脚本用的 1106 / 2106 / 4106，已对**全部迁移脚本**的显式 role_menu.id 做过穷举：
--     role1 显式：1001~1071(V2:83 计算得出) / 1104,1105(V32:41,V39:47) / 6080~6097(V11:387) / 7100~7102(V17:30) / 8103(V20:34)
--     role2 显式：2001~2059 / 2105(V40:49) / 6201~6203(V11) / 7201~7203(V17)
--     role3 显式：3001~3055 / 3104(V32) / 6301~6306(V11)
--     role4 显式：4001~4055 / 4033(V18) / 4104,4105(V32,V39) / 7401,7402(V17)
--     role5 显式：5001~5021
--   → 1106 / 2106 / 4106 三者均未被占用。
--   【上生产前仍须再核一次】（目标库可能被手工改过）：
--     SELECT id, role_id, menu_id FROM role_menu WHERE id IN (1106, 2106, 4106);
--     期望 0 行。若有行 → 换一段未被占用的号段（例如 11106/12106/14106）后重新执行本脚本。
--
-- 为什么每条还带 NOT EXISTS(role_id, menu_id)：
--   保证"重放不重复授权"；若 id 被别人占了，脚本会因主键冲突**显式失败**（而不是静默跳过授权）。
--   ——失败要大声，静默跳过会变成"权限少了但没人知道"。
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 1106, 1, 106 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 1 AND menu_id = 106);

INSERT INTO role_menu (id, role_id, menu_id)
SELECT 2106, 2, 106 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 2 AND menu_id = 106);

INSERT INTO role_menu (id, role_id, menu_id)
SELECT 4106, 4, 106 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 4 AND menu_id = 106);

-- ---------- ③ 索引（每条都能指到一条具体查询，见设计 §3.0） ----------

-- 服务 Q-AI：select ... from SkillExecutionLog where startedAt >= ? and startedAt < ?
--   （三区全部指标 M11~M16 的取数入口；不带 stage 条件，故 idx_sel_stage_started(stage,started_at) 用不上）
CREATE INDEX idx_sel_started ON skill_execution_log (started_at);

-- 服务 Q-APPR-WIN / Q-APPR-REJ / M6：
--   where stage in (...) and operate_time < ? / operate_time >= ? and operate_time < ?
--   （M2 完成数走 stage='TEST_REPORT'；M6 走 4 个卡点阶段）
CREATE INDEX idx_sa_stage_time ON stage_approval (stage, operate_time);

-- 服务 P5 / M7：
--   where escalation_level='FORCED_MANUAL' and responded_at is null and operate_time < ?
--   （FORCED_MANUAL 行极稀少 → 选择性高，是四条索引里收益最大的一条）
CREATE INDEX idx_sa_escalation_time ON stage_approval (escalation_level, operate_time);

-- 服务 Q-CLAIM / P1 / P7 / M18 / M19：
--   where claim_status = ? [and approve_waiting_since < ?]
--   （现有 idx_code_gen_task_status(status, mode) 覆盖不了 claim_status）
CREATE INDEX idx_cgt_claim_wait ON code_gen_task (claim_status, approve_waiting_since);

-- ---------- ④ 明确不建的索引（避免"顺手多建"，裁决 D2 后半句） ----------
--   generation_task(created_at) / (state, finished_at)：**不建**。
--     · 本版无任何指标用 generation_task 做时间聚合（PRD §3.2 无"生成成功率/生成耗时"）；
--     · 唯一查询是 P6 `state='RUNNING' and started_at < ?`，既有 idx_gt_state(state)（V16:31）
--       已足够（RUNNING 行恒为个位数）。
--   audit_log 相关：**绝对不建**。三条既有索引已经把本设计全部 audit 查询覆盖完了：
--     · idx_al_created_at(created_at)            V21:17  → Q-AUDIT（时间窗扫描，M5 的唯一入口）
--     · idx_al_req_created(requirement_id,created_at) V21:19 → M10/P4 按需求取最新
--     · idx_al_action_created(action,created_at)  V22:14 → self-check 的 latestAudit（action='DATA_PURGE'）
--   audit_log 是本轮"阶段停留时长"的唯一数据源（stage_from/stage_to 只在这张表），
--   但它的时间扫描**已经被 V21 覆盖**。重复建索引=每次启动白等一次 DDL + 每次写入多维护一棵树，
--   是纯负债。**如果你看到有人想给 audit_log 加索引，先让他读这一段。**
--   test_report_ingest：**不建**。M9/P2 按 requirement_id 前缀查，既有
--     idx_tri_req_stage(requirement_id, stage, ingested_at)（V31:48）已覆盖。
--   stage_block_record：**不建**。P3/M8 走既有 findByActionIsNullOrderByCreatedAtDesc()
--     （未处置阻断恒为个位数，现状地图 §2.4 已记）。
--   requirement(created_at)：**不建**。M1 是 COUNT，requirement 行数小（见 §8 R6 的量级假设）；
--     若某客户 requirement > 5 万行再补，届时它会真正被规划器选中。
