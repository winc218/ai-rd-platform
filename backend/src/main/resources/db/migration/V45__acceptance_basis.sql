-- =====================================================================
-- V45: AC 验收依据（append-only + 轮次绑定）+ ⑧ 门禁判定记录
--
-- 一、为什么是新建表，而不是在 acceptance_criteria 上加列
--
--   PRD §4.3：一条 AC 可挂 0..N 条依据；依据不可编辑、不可删除；撤销验收后依据保留
--   并打"失效"标记、行数不得减少；已验收的 AC 可继续补挂。
--   「0..N + 不可删 + 只追加 + 可补挂」四件事，任何一件都无法用"AC 上的列"表达
--   （列只能存最后一条：补挂会覆盖、撤销会丢历史）。D4 原文也写明「若要支持多条，
--   禁止把 JSON 数组塞进一列」——子表正是它指向的路。
--
-- 二、为什么要 accept_round（每条依据只属于一轮验收）
--
--   没有轮次时，「撤销」作废哪些行只能靠"当前未作废的全部都是这一轮的"去推断。
--   推断出来的事实不可审计，也挡不住将来的调用顺序变化（例如先补挂再撤销，
--   或并发两个 accept）。加一列之后：
--     · 每条依据写死它服务的那一轮；
--     · unaccept 只作废 WHERE accept_round = 当前轮；
--     · 「当前有效依据」= accept_round = 当前轮 ∧ voided_by_unaccept = FALSE。
--   于是"撤销→重验收不会把上一轮的作废依据算回来"是一个可在 SQL 里验证的事实，
--   而不是一段注释。
--
--   ★ acceptance_criteria.accept_round 的语义：最近一次验收的轮次。
--     null = 从未被验收过。unaccept 时**不清零**（保留"曾经验收到第几轮"这个事实，
--     UI 与排障都要它）；再次验收时 = 原值 + 1。
--     与之配套：accepted_at != null ⟹ accept_round >= 1。
--
-- 三、两类依据的必填字段互斥（PRD §4.2，H3 落地）
--
--   系统可核验（REPORT_INGEST / COMMIT_VERIFY）：fact_id + fact_verdict_json 必填；
--                                                statement / ref_text 必须为 NULL。
--   人工声明（MANUAL）                          ：statement 必填（非空、非占位符）；
--                                                ref_text 可选；fact_id / fact_verdict_json 必须 NULL。
--   不用数据库 CHECK：MySQL 8.0.16 以下静默忽略 CHECK，而本仓要同时跑 H2 与 MySQL
--   （V42 注释同一条顾虑）。改为「写路径校验 + 全表扫描的断言测试」——两者都在 CI 里
--   可执行；只写 CHECK 会在某个客户库上变成一行注释。
--
-- 四、fact_verdict_json 为什么必须存
--
--   PRD §4.2 要求展示"挂载时结论"与"该事实记录的最新状态"，不一致时必须显式提示。
--   那就必须把"挂载时"写死一次，否则事后只剩最新值，"变化"这件事永远不可发现。
--   存的是关键结论投影（不是整行）：报告=回执/归属/被验commit/用例数；
--   校验记录=passed/commitExists/changedFileCount/identityMatched。
--   ★ 比较时逐字段比，不比较 JSON 字符串——字符串比较会被字段顺序与时间格式变化打挂。
--
-- 五、voided_by_unaccept 为什么带 DEFAULT FALSE（与 V43 的教训不矛盾）
--
--   V43 的教训是「给既有表的新列留 DEFAULT，等于替历史行先表个态」。这里是新表：
--   INSERT 那一刻「这条依据尚未失效」是事实而非猜测。且代码永远显式写入，
--   DEFAULT 只是护栏。业务侧唯一的 UPDATE 就是把它置 TRUE（void 标记）；
--   kind / fact_id / fact_verdict_json / statement / ref_text 一经写入**永不修改**。
--
-- 六、acceptance_criteria 的 5 个新列（全 nullable、无默认、不回填）
--
--   accept_round       : 最近一次验收的轮次（null = 从未验收）。
--   gate_at_accept     : 这次验收动作发生时门禁是否启用（GATE_ON / GATE_OFF）。
--                        NULL = 本版之前的验收（当时没有这个机制，无可查标记）。
--                        ★ PRD A5：历史豁免靠显式标记，不得靠时间戳、不得读当前配置。
--                          这一列就是那个"显式标记"；缺了它「门禁从关到开」那一刻
--                          只能靠猜（见设计 §5.5）。
--   exempt_reason/_by/_at : 免证声明（PRD §4.0 D 态）。三列同进同出。
--                        ★ 为什么不做成 acceptance_basis 里 kind=EXEMPT 的一行：
--                          PRD 明确 D 态"依据条数 = 0"。若免证进依据表，"数依据"就必须带
--                          WHERE kind<>'EXEMPT'，漏写一处就把免证算成依据——正是 H3 要消灭的形态。
--
-- 七、stage_approval 的 2 个新列（PRD §4.4 / A4）
--
--   acceptance_gate_result        : GATE_OFF（关闭时也写）/ GATE_PASS（开启且通过）。
--                                   其它阶段、其它动作、历史行一律 NULL。
--   acceptance_gate_snapshot_json : 通过时的计数快照。GATE_OFF 时**必须为 NULL**
--                                   （关闭态不统计：统计值会被读成"当时核验过"）。
--   ★ 必须挂在这一条审批留痕自身：另起一行会污染「⑧ 确认了几次」这个数
--     （v1.4 §3.2 M2 就用 stage='TEST_REPORT' AND action='APPROVE' 当唯一锚点）；
--     写进 comment_text 会让机器事实寄生在人工可编辑字段上。
-- =====================================================================

-- ---------- ① 依据承载表（append-only + 轮次绑定） ----------
CREATE TABLE acceptance_basis (
    id                 BIGINT       PRIMARY KEY,
    ac_id              BIGINT       NOT NULL,
    -- 该依据服务的那一轮验收（与 acceptance_criteria.accept_round 对应）
    accept_round       INT          NOT NULL,
    -- 该 AC 内的挂载序号（1..N，跨轮单调递增，作废行的序号不重用）
    seq                INT          NOT NULL,
    -- REPORT_INGEST / COMMIT_VERIFY / MANUAL
    kind               VARCHAR(16)  NOT NULL,
    -- 被指向的事实行主键（REPORT_INGEST→test_report_ingest.id；COMMIT_VERIFY→code_gen_verify_record.id）
    fact_id            BIGINT,
    -- 挂载时从该事实读到的结论快照（JSON）
    fact_verdict_json  TEXT,
    -- 人工声明正文（MANUAL 必填）
    statement          TEXT,
    -- 人工声明的可选引用标识（单号 / 会议纪要号 / commit 短号）
    ref_text           VARCHAR(256),
    recorded_by        BIGINT       NOT NULL,
    recorded_at        TIMESTAMP    NOT NULL,
    -- 撤销验收时置 TRUE（依据不删、行数不减）
    voided_by_unaccept BOOLEAN      NOT NULL DEFAULT FALSE,
    voided_at          TIMESTAMP,
    CONSTRAINT uk_basis_ac_seq UNIQUE (ac_id, seq)
);
-- 「取当前轮的有效依据」与「数全部行（行数不减断言）」两条查询都走这个索引
CREATE INDEX idx_basis_ac_round ON acceptance_basis (ac_id, accept_round, voided_by_unaccept, seq);

-- ---------- ② AC：轮次 / 门禁标记 / 免证声明（全 nullable，历史行不回填） ----------
ALTER TABLE acceptance_criteria ADD COLUMN accept_round INT NULL;
ALTER TABLE acceptance_criteria ADD COLUMN gate_at_accept VARCHAR(16) NULL;
ALTER TABLE acceptance_criteria ADD COLUMN exempt_reason VARCHAR(512) NULL;
ALTER TABLE acceptance_criteria ADD COLUMN exempt_by BIGINT NULL;
ALTER TABLE acceptance_criteria ADD COLUMN exempt_at TIMESTAMP NULL;

-- ---------- ③ ⑧ 审批留痕：门禁判定（全 nullable） ----------
ALTER TABLE stage_approval ADD COLUMN acceptance_gate_result VARCHAR(16) NULL;
ALTER TABLE stage_approval ADD COLUMN acceptance_gate_snapshot_json TEXT NULL;
