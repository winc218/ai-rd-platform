-- V31：测试报告接收流水（⑥⑦ 门禁的「外部报告」来源）
--
-- 起因：v3.1 口径（客户 2026-11-15 11:36「就按改 PRD（选 A）」）规定平台不执行代码与测试，
-- 覆盖率与测试结论的唯一来源是客户 CICD / 开发人员本机产出的报告。但这条链路此前一行都没有
-- （reportIngestor / TestReportIngestor 全仓零命中），于是 AC-37 修完之后 REAL 模式的 ⑥⑦
-- 只能永远停在「覆盖率未采集」——阻断是对的，却没有任何通路能让它变成「可判定」。
--
-- 为什么新建表，而不是复用 artifact_result：
--   artifact_result 的唯一键含 user_story_id（NOT NULL），而 jacoco/junit 是**需求级/模块级**
--   报告，没有故事归属。硬塞一个 userStoryId=0 会在 ⑥⑦ 面板里长出一个叫「-」的假故事组，
--   把「不知道属于谁」伪装成「属于某个故事」。这里按「一次接收一行」存，天然是审计流水。
--
-- 为什么保留失败/不成立的行（不覆盖写）：
--   「这份报告对不上 commit」本身就是需要留痕的事实。只存最新一行成功记录，
--   会让「曾经传过一份 commit 不符的报告」在事后完全查不到。
--   聚合时按 stage 取最新一行即可，不需要物理清理历史。
CREATE TABLE test_report_ingest (
    id                 BIGINT       PRIMARY KEY,
    requirement_id     BIGINT       NOT NULL,
    stage              VARCHAR(32)  NOT NULL,
    -- 上传时声明的「被验 commit」。为空表示调用方没声明，只能靠平台记录反推
    commit_sha         VARCHAR(64),
    -- build-info.json 里声明的 commit（归属校验的唯一凭据）
    build_info_commit  VARCHAR(64),
    -- VERIFIED / MISMATCH / UNVERIFIABLE（后者=平台不知道被验的是哪个 commit）
    ownership          VARCHAR(16)  NOT NULL,
    -- 接收结论：PASS（报告成立、无用例失败）/ FAIL（报告成立、有用例失败）/ NOT_VERIFIED（归属或解析不成立）
    -- 注意它**不是门禁结论**：覆盖率是否达标由 CoverageGate 判，两者分开存，避免两套结论互相冒充
    receipt_state      VARCHAR(16)  NOT NULL,
    line_coverage      DOUBLE,
    branch_coverage    DOUBLE,
    api_coverage       DOUBLE,
    case_count         INT,
    failure_count      INT,
    error_count        INT,
    skipped_count      INT,
    pass_rate          DOUBLE,
    -- 失败用例名（截断到 50 条），报告里能直接指出是哪条，不必回 CI 翻日志
    failed_cases       VARCHAR(2048),
    note               VARCHAR(512),
    jacoco_sha256      VARCHAR(64),
    junit_sha256       VARCHAR(64),
    build_info_sha256  VARCHAR(64),
    source             VARCHAR(32)  NOT NULL,
    ingested_by        VARCHAR(64),
    ingested_at        TIMESTAMP    NOT NULL
);
CREATE INDEX idx_tri_req_stage ON test_report_ingest (requirement_id, stage, ingested_at);
