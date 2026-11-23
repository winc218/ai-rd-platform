-- =====================================================================
-- V40: 报告 ↔ 代码树的绑定（E3 的唯一事实来源）
--
-- 一、为什么必须新增这几列
--
--   上传通道的 `ownership=VERIFIED` 只证明「build-info.json 里自述的 commit == 平台记录的 commit」，
--   从来没有证明「你交给我的这份字节，存在于那个提交的树里」。前者是两个字符串相等，
--   后者才是「这份报告属于这个 commit」。没有这一步，E3 就是一句没有事实支撑的话（设计 §3.5.1）。
--
--   所以接收报告时多一步：按约定路径把该 commit 的树取回来，只解出命中的几个 entry，
--   算 sha256 与收到的字节比。结论落在下面三列上。
--
-- 二、每列的含义（全部 nullable，无回填）
--
--   repo_id               本次取树用的是哪个仓库。取数链路的副作用：报告行的归属从此可复核。
--   report_commit         报告所在提交 = 取树用的那个 commit。**只有对账通过才写**：
--                         没通过时"报告在哪个提交里"仍然未知，写一个值会让下游（E4 祖先探测）
--                         基于一个没被证明的提交去比较先后。
--   report_tree_verified  对账布尔结论。三态必须保留 (见下)：
--                           true  = 对账通过
--                           false = 对账跑过且没通过（原因在 report_tree_note 的码前缀里）
--                           NULL  = **没做过对账**（本迁移之前的历史行 / 归属不可信时不做）
--                         把 false 与 NULL 混成一列 false，会让"历史数据"和"查过不一致"
--                         在导出件里长得一样——那是两种完全不同的处境。
--   report_tree_paths     命中的文件路径（逗号分隔，用于复核与排障）。
--   report_tree_note      对账说明。**格式约定 `<STATE>：<中文说明>`**，STATE ∈
--                         {VERIFIED, PATH_NOT_CONVENTIONAL, NOT_FOUND, MISMATCH, READ_FAILED}。
--                         判定器按 STATE 前缀区分「没找到 / 内容不一致 / 没读到 / 没按约定路径提交」——
--                         四者对用户的动作完全不同（前三者不能给同一个理由）。
--
-- 三、为什么没有 report_tree_note 之外的"状态列"
--   状态是**接收那一刻的派生值**，真正的输入是布尔列 + 说明。多开一个枚举列会让两处状态可能自相矛盾
--   （布尔说 true、状态说 MISMATCH），而这类矛盾没有任何自动发现机制。
--
-- 四、空库与存量库都要能跑：全是 ADD COLUMN + 幂等 GRANT，不改任何既有行。
-- =====================================================================

ALTER TABLE test_report_ingest ADD COLUMN repo_id BIGINT;
ALTER TABLE test_report_ingest ADD COLUMN report_commit VARCHAR(64);
ALTER TABLE test_report_ingest ADD COLUMN report_tree_verified BOOLEAN;
ALTER TABLE test_report_ingest ADD COLUMN report_tree_paths VARCHAR(512);
ALTER TABLE test_report_ingest ADD COLUMN report_tree_note VARCHAR(512);

-- ---------- 补授导出权限：需求管理员（role 2） ----------
-- V39 只授了平台管理员(1) + QA(4)。team-lead 定案：需求管理员是需求文档与投产计划的责任人，
-- 导出件正是投产/审计材料，让他去借 QA 的号导出不合理；开发人员(3) 仍然只读不导。
-- 用 NOT EXISTS 保持幂等（与 V18/V20/V32/V39 一致）。
INSERT INTO role_menu (id, role_id, menu_id)
SELECT 2105, 2, 105 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM role_menu WHERE role_id = 2 AND menu_id = 105);
