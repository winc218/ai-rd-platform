-- 失败可读性：任务失败时页面要能说清「为什么」和「模型原文在哪」
--
-- error_message：§4.1 要求失败卡带原始错误摘要。没有它，页面只能显示「原因未记录」，
--                用户既不知道发生了什么、也不知道该改什么。
-- skill_run_id ：指向 skill_execution_log.id（模型原文完整存在那一行，
--                structured_output_json 不截断）。有它才能说「模型输出已保存在执行留痕 <id>」。
--
-- 两列都可空：历史任务与成功任务没有这些值，回填本来就不存在的事实属于造假。

ALTER TABLE code_gen_task ADD COLUMN error_message VARCHAR(2000);
ALTER TABLE code_gen_task ADD COLUMN skill_run_id BIGINT;
