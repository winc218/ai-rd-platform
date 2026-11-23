-- 回查结论落库：把「实际 vs 应为」留在任务行上，而不是只活在那次 verify 的响应体里
--
-- 起因：回查失败后任务只有 status=BLOCKED_VERIFY_FAILED / 「回查失败阻断」，真正的原因
-- （分支不存在 / 凭据无权 / commit 不存在 / 变更数未知 / 无文件差异 / 身份不一致）只出现在
-- 当时那次 POST .../verify 的响应里 —— 关掉页面就没了。开发看到「阻断」却不知道该改什么，
-- 只能重新点一次回查去"再问一遍"，而这次再问会覆盖一次 CodeGenVerifyRecord。
--
-- verify_reason：最近一次回查的结论（一句话，给界面展示）。
--                用 VARCHAR(1000) 而不是 TEXT/CLOB：这是给人看的一句话，不是结构化数据；
--                但写入端必须截断（见 LocalAgentGenCoordinator#truncateVerifyReason）——
--                本仓已经因为列宽出过一次 500（audit_log.stage_to，白名单串 37 字符），
--                同样的坑不再踩第二遍。
-- verify_at    ：该结论的产出时间。与既有的 last_verify_at 是同一次回查的同一时刻，
--                但 last_verify_at 是「回查动作发生过」的既有列（既有查询/展示在用，不动它），
--                verify_at 是「这条 reason 是什么时候下的」——两者写在同一处，不会不一致。
--                单独成列是为了让「reason 与时间」永远一起读，避免出现"有原因没时间"的中间态。
--
-- 两列都可空：历史任务、以及从未回查过的任务本来就没有结论。
-- 空值有含义：null = 没有结论（不是"回查通过"也不是"回查失败"）。中途抛异常时**保持上一次的值**，
-- 不写"没查成"——把「没查成」写成「查了不通过」会让开发去改一个可能根本没问题的分支。

ALTER TABLE code_gen_task ADD COLUMN verify_reason VARCHAR(1000);
ALTER TABLE code_gen_task ADD COLUMN verify_at TIMESTAMP;
