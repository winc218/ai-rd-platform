-- =====================================================================
-- V42: 生成产物落库（路径C 形态1 的前置）
--
-- 一、为什么必须落库
--
--   现在 AI 产物只在 PlatformGenCoordinator 的内存里活一下：拼成 FileBlob → push → 丢弃。
--   于是「导出补丁包」没有任何素材可导出——不是没写导出功能，是**内容根本不存在**。
--   路径C（半自动）要求"平台生成、人在本地提交"，那内容就必须先成为库里的事实。
--
-- 二、为什么是 (task_id, file_path) 唯一 + 生成时覆盖
--
--   同一任务重复生成（重试/重新生成）时，语义是**这一版产物**，不是历史累积：
--   追加会让导出包带上两份互相矛盾的同名文件，而人只会看到最后那份被 git apply 进去。
--   所以写入即"整任务替换"，唯一约束是它的护栏（并发写两次会在这里炸，而不是悄悄留两行）。
--
-- 三、change_hint 存什么
--
--   create / update / delete（与 CommitFileActions 的 action 同一套词），
--   或 BINARY_UNSUPPORTED：产物看起来是二进制，平台**明确拒绝**保存其内容
--   （content 为 null），而不是静默跳过——跳过会让导出包少一个文件却看不出来。
--
--   ★ change_hint 用 VARCHAR(24) 而不是 16：BINARY_UNSUPPORTED 这个字面量本身就有 18 个字符，
--     16 装不下（建表能过，写入会炸在运行期）。列宽按**取值**定，不按"看起来差不多"定。
--
--   ★ 为什么 content 用 text 而不是 blob：这些是源码文本（AI 返回的就是字符串），
--     用 text 才可能核对 sha256 与 diff；真遇到二进制就按上面那条如实记录。
--
-- 四、全部 nullable 之外的约束只加在必须的列上
--   content 与 sha256 可空（删除项没有内容；BINARY_UNSUPPORTED 也没有）。
-- =====================================================================

CREATE TABLE code_gen_file (
    id           BIGINT       NOT NULL PRIMARY KEY,
    task_id      BIGINT       NOT NULL,
    file_path    VARCHAR(512) NOT NULL,
    content      TEXT,
    sha256       VARCHAR(64),
    change_hint  VARCHAR(24)  NOT NULL,
    created_at   TIMESTAMP    NOT NULL,
    CONSTRAINT uk_code_gen_file_task_path UNIQUE (task_id, file_path)
);

CREATE INDEX idx_code_gen_file_task ON code_gen_file (task_id);
