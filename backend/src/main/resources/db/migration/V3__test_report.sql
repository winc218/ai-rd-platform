-- V3: 测试报告存储表（⑧ 阶段产物，Markdown 原文，版本递增）
CREATE TABLE test_report (
    id               BIGINT       PRIMARY KEY,
    requirement_id   BIGINT       NOT NULL,
    content_markdown LONGTEXT,
    version          INT          NOT NULL DEFAULT 1,
    created_at       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_tr_req ON test_report (requirement_id);
