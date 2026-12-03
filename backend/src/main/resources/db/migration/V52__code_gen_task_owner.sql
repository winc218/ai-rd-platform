-- =====================================================================
-- V52: 代码生成产物按个人隔离（2026-12-03 决策）
--
-- 一、为什么需要这一列
--
--   决策：平台不再推送代码，只生成代码与补丁包，开发下载到本地改、本地推，
--   再回平台核对。于是同一个需求、同一个仓库下会出现**多份产物**——
--   甲生成了自己那份，乙也生成了自己那份，各自下载、各自提交。
--
--   而在此之前，代码里到处都在假定「一个需求 + 一个仓库 = 一个任务」：
--   `codeGenTaskRepository.findByRequirementId(...)` 有 8 处调用，
--   典型写法是 `filter(repoId).max(id)` 取"最新那条"。
--   一旦真的出现两份，这个取法会取到**别人的任务**，而且不报错
--   （最典型的是 markTaskFailed：甲生成失败，把乙的任务标成失败）。
--
--   所以必须先在数据层有"这份产物是谁的"，才谈得上视图与动作层的隔离。
--
-- 二、为什么 owner 与 leader / claimed_by 是两个概念，不复用
--
--   leader_id   = 仓库牵头人（提交责任人），是**仓库属性**，一个仓库一个人；
--   claimed_by  = MR 审批后的认领人，是**流程节点**的产物，可能为空；
--   owner_id    = 这次生成是谁发起的，是**操作事实**，一定有值。
--
--   三者经常是同一个人，但语义不同：牵头人可能自己不生成、让组员生成；
--   认领发生在 MR 之后，而生成发生在之前。混用会让"谁该看到这份产物"
--   这件事在流程不同阶段给出不同答案——那正是本列要消灭的歧义。
--
-- 三、为什么 owner_name 冗余存一份
--
--   任务列表要显示"谁的产物"，若每行都去 users 表查一次，列表就是 N+1。
--   用昵称冗余比 join 稳：用户改名后历史任务显示的是当时的名字，
--   这对审计更准确（"当时是谁做的"），而不是"这个人现在叫什么"。
--
-- 四、历史数据回填
--
--   回填顺序 claimed_by → leader_id：认领人是最接近"谁在做"的事实；
--   还没有认领的，退到牵头人。两者都没有的（极少数历史/异常行）留空，
--   查询侧按"无归属"处理——**不猜一个主人给它**，因为猜错会让另一个人
--   看不到自己本该看到的产物，而这种错没有报错可循。
-- =====================================================================

ALTER TABLE code_gen_task ADD COLUMN owner_id BIGINT;
ALTER TABLE code_gen_task ADD COLUMN owner_name VARCHAR(64);

UPDATE code_gen_task
SET owner_id = COALESCE(claimed_by, leader_id)
WHERE owner_id IS NULL;

-- 列表与详情都按 (requirement_id, owner_id) 过滤，故建复合索引；
-- 单列 owner_id 的查询（"我所有的任务"）由该索引的前缀覆盖不到，所以两个都建。
CREATE INDEX idx_code_gen_task_owner ON code_gen_task (owner_id);
CREATE INDEX idx_code_gen_task_req_owner ON code_gen_task (requirement_id, owner_id);

-- =====================================================================
-- 五、为什么要一个单独的 codegen:view-all 权限点
--
--   隔离之后默认"只看自己的产物"。但总有需要看全部的人：某人的生成挂了、
--   或者要审计"这个需求到底被几个人生成过"。所以留一个显式出口。
--
--   为什么不用「role_id = 1」硬编码：本项目所有能力都用权限点表达，硬编码角色
--   会让"谁能看全部"这件事在权限管理页里查不到，客户想调整也改不了。
--
--   为什么只授平台管理员：能看全部 = 能拿走别人的产物（导出补丁包）。
--   这不是"只读"，是"能取走内容"。开发和 QA 需要时由客户管理员在角色管理里自行授权，
--   改的是数据，不是这条迁移。
-- =====================================================================

INSERT INTO menu (id, parent_id, name, type, permission_code, path, icon, sort, visible)
SELECT 110, 7, '查看全部代码产物', 'BUTTON', 'codegen:view-all', NULL, NULL, 25, TRUE FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM menu WHERE id = 110);

INSERT INTO role_menu (id, role_id, menu_id)
SELECT 1110, 1, 110 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 1 AND menu_id = 110);
