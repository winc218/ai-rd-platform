-- =====================================================================
-- U12: 回滚 V12（approve 回查记录去重键）
-- =====================================================================

ALTER TABLE mr_approval_record DROP CONSTRAINT uk_mr_approval_dedup;
ALTER TABLE mr_approval_record DROP COLUMN dedup_key;
