-- V29：解析级别与「需人工确认」的诚实三态
--
-- 起因：V13 给 skill_execution_log 加了 parse_level / retried，但那两条列从建起来的那天
-- 起就说不清「不知道」这件事：
--
--   retried BOOLEAN NOT NULL DEFAULT FALSE   → 每条新行在写入前就已经声明「没重试过」，
--                                              而很多路径（②⑪ 纯 Markdown、④ 结构化适配）
--                                              根本没有解析链，没有「重试过没有」这个事实。
--   实体 SkillExecutionLog.retried = false   → 第二层兜底，把「没写」也算成 false。
--
-- 结果就是：值算出来了没人接（今天的 setParseLevel(null)、setRetried(false)、parseLevel ?? 5、
-- parseFiles 里那个被扔掉的 level，是同一个病）。所以这里的处置不是「再补一个默认值」，
-- 而是把「不知道」变成一种写得出来、也查得出来的取值。
--
-- 三步：
--   1. retried 放开 NOT NULL 并清掉默认值 → 三态：NULL = 不知道 / FALSE = 没重试 / TRUE = 重试过
--   2. 新增 parse_level_state VARCHAR(16) → APPLIED / NOT_APPLICABLE / UNKNOWN
--   3. 显式回填历史行
--
-- 【为什么 retried 必须用 MODIFY COLUMN，且不能写 DEFAULT NULL】H2 2.2.224（MySQL 模式）实测五种写法：
--     ALTER COLUMN retried SET NULL                              → is_nullable=YES，但 COLUMN_DEFAULT 仍是 FALSE
--     ALTER COLUMN retried DROP NOT NULL                         → is_nullable=YES，但 COLUMN_DEFAULT 仍是 FALSE
--     CHANGE COLUMN retried retried BOOLEAN NULL DEFAULT NULL    → 不报错，但 is_nullable 仍是 NO
--     MODIFY COLUMN retried BOOLEAN NULL DEFAULT NULL            → 语义正确，但 INFORMATION_SCHEMA 里
--                                                                  COLUMN_DEFAULT 是字符串 'NULL'（不是 SQL NULL），
--                                                                  与「列没有默认值」在元数据上仍然分不开
--     MODIFY COLUMN retried BOOLEAN NULL                         → 唯一让 COLUMN_DEFAULT 真正为 SQL NULL 的写法
-- 前三种都会让「迁移成功」与「约束变了」分家，而这是今天已经栽过四次的同一类问题
-- （copy-resources 只 WARN、变异体被当修复提交、CHANGE COLUMN 静默无操作、旧 jar 冒充新构建）。
-- 第四种更隐蔽：**插入行为完全一样（省略该列即 NULL）**，只有元数据里的表示不同——
-- 也就是说「跑一遍行为测试」验不出这个差别，只能读 INFORMATION_SCHEMA。
-- 验收判据因此不是「脚本没报错」，也不是「插入得到 null」，而是
-- IS_NULLABLE='YES' 且 COLUMN_DEFAULT IS NULL（SQL NULL，不是字符串）——见 V29ParseLevelStateSchemaTest。

ALTER TABLE skill_execution_log MODIFY COLUMN retried BOOLEAN NULL;

-- 【为什么 parse_level_state 不给 DEFAULT】三态里「不知道」是一个合法取值（UNKNOWN），
-- 而「没人写」不是。给列一个 DEFAULT 会让这两件事长得一模一样，等于把 retried 的旧毛病
-- 挪了个位置。所以：列可空、无默认值、历史行显式回填；此后任何 NULL 都只可能是漏写，可查。
--
-- 【为什么历史行一律回填 UNKNOWN，而不是按 parse_level 反推 APPLIED】
-- 历史上写进 parse_level 的值有三类：
--   a) parsed.level() 的真实结果（L1~L5）
--   b) ②⑪ 纯文本路径写死的 0（「不在这条链上」的占位，不是级别）
--   c) ④ 结构化适配分支写死的 1 —— 它和真实的 L1 在库里完全无法区分
-- 因为 c 的存在，任何「parse_level 在 1..5 之间就当 APPLIED」的回填都会凭空升级出一批
-- 从未被解析过的 L1。宁可全部记作 UNKNOWN（诚实的「不知道」），也不制造一批看起来
-- 有据可查的历史数据。
--
-- 【为什么不改 V13】application.yml 的 flyway 只有 enabled / locations，没有
-- validateOnMigrate=false。就地改一个已经执行过的脚本，会让所有跑过 V13 的库（含 8080
-- 那台）启动时 Migration checksum mismatch 直接起不来。
ALTER TABLE skill_execution_log ADD COLUMN parse_level_state VARCHAR(16);

-- 显式回填：历史行没有可信的级别状态，只能记「不知道」。
UPDATE skill_execution_log SET parse_level_state = 'UNKNOWN' WHERE parse_level_state IS NULL;
