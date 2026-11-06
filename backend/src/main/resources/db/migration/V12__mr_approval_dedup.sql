-- =====================================================================
-- V12: approve 回查记录去重键（P2-2）
-- 背景：webhook 与轮询双通道「真并发」命中同一 MR 时，可能重复追加
--       mr_approval_record（append-only，原无去重约束）。
-- 方案：新增 dedup_key（= sha256(taskId|mrIid|approvers)）+ 唯一约束，
--       实现 (code_gen_task_id, mr_iid, approver) 级去重。
-- 兼容：MySQL / GoldenDB / H2(MySQL 模式)。允许 NULL（存量行不受影响）。
-- =====================================================================

ALTER TABLE mr_approval_record ADD COLUMN dedup_key VARCHAR(64);
ALTER TABLE mr_approval_record ADD CONSTRAINT uk_mr_approval_dedup UNIQUE (dedup_key);
