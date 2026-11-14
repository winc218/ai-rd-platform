-- ⑤ 前置状态门禁：把「本次跳过了 ④ 确认」落到任务行上
--
-- 起因：StateMachineService.ensureCodeGenReviewing 改造前在非 FEATURE_STORY_CONFIRMED 状态下
-- 直接 return requirement，不报错不落库。于是 POST /api/v1/code-gen/tasks 可以在需求还停在
-- 「特性故事待确认」（④ 卡点没确认）时直接跑完整条真实代码生成——人工确认被静默绕过，
-- 实测一次绕过烧掉 429,602 token。
--
-- 改造后默认卡死（非法来源 409）。同时给一个显式强制通道（请求体 forceStageGate=true），
-- 但跳过必须留痕：审计日志会被轮转，页面能查到的只有任务行。所以这两列落在 code_gen_task 上。
--
-- 两列都可空：历史任务、以及绝大多数正常推进的任务本来就没有「跳过」这件事。
-- 空值本身有含义：null = 未跳过（或历史任务无从得知），不是 false——把「不知道」写成「没跳过」
-- 会让复盘时看不出边界。与 V26/V27 同一条规矩。

ALTER TABLE code_gen_task ADD COLUMN stage_gate_bypassed BOOLEAN;
ALTER TABLE code_gen_task ADD COLUMN stage_gate_bypass_from VARCHAR(32);
