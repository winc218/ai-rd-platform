-- 被拒明细可回查：闸门打回时到底哪几个文件、为什么
--
-- artifact_rejections_json：JSON 数组，元素 {rawPath, reason}。此前这份明细只活在
--                ArtifactGateBlockedException 对象里，任务一失败就随栈帧消失，
--                页面上只剩「其中 3 个无法安全提交」——用户既不知道改哪个文件，
--                也无从判断是模型乱来还是闸门规则误伤（后者要修的是规则，不是放宽闸门）。
-- artifact_total_files   ：当时模型一共产出几个文件。理由列表会随版本演进变化，
--                「一共几个」是当时的客观事实，单独存一列，复盘时不用靠列表长度反推。
--
-- 两列都可空：历史任务与没被闸门拦过的任务没有这些值。回填本来就不存在的事实属于造假，
-- 与 V26 的 error_message / skill_run_id 同一条规矩。空值本身有含义：
-- null = 没记录明细，「记录了但一条都没被拒」是另一种情况，两者在回查接口里必须区分。

ALTER TABLE code_gen_task ADD COLUMN artifact_rejections_json TEXT;
ALTER TABLE code_gen_task ADD COLUMN artifact_total_files INT;
