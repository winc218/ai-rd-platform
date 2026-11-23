-- =====================================================================
-- V38: 让 B3 的提示词修正对【存量库】也生效
--
-- 病：提示词的修正只落在 `DataInitializer`（空库播种时写入），已部署库里
--     `skill_version.prompt_template` 仍是旧句子 —— 线上其实没生效，模型照旧被告知
--     「执行 mvn test + JaCoCo」「判定接口覆盖率 100%」，而平台既不执行命令、也没有接口覆盖率通道。
--
-- 做法：**条件更新**，只改「当前仍是旧原文逐字相同」的行：
--   · 没改过提示词的部署 → 自动升级到新文案；
--   · 客户自己改过的提示词 → 条件不成立，**不动**（迁移不是覆盖工具，是补默认值）。
--     不这样写就会把客户精心调过的提示词冲掉，而那是最不该被自动改写的东西。
--
-- 为什么不写多行字符串字面量：本仓在不同机器上 checkout 的换行可能是 CRLF，
-- 字面量里的换行会变成 "\r\n"，与库里存的 "\n" 逐字比对必然不相等 ——
-- 迁移会**静默地什么也不做**（最坏的失败形态）。所以用 CHAR(10) 拼出换行，
-- 并对 CONCAT 做二元嵌套，避开各库「可变参数 CONCAT」的差异。
--
-- 覆盖三条（API_CASE_GENERATE 与上面两条同源：它原来承诺「全部对外接口 + 接口覆盖清单」）。
-- 幂等：执行第二次时条件已不成立，不会重复改写。
-- =====================================================================

-- ① UNIT_TEST_VERIFY：平台不执行命令，报告由本机/客户 CICD 回传，模型只判读：仅当仍是旧原文时升级（客户改过的不动）
UPDATE skill_version
   SET prompt_template = CONCAT(CONCAT(CONCAT(CONCAT(CONCAT(CONCAT('# 角色',
               CHAR(10)),
               '你是质量门禁守卫。'),
               CHAR(10)),
               '# 任务'),
               CHAR(10)),
               '由开发人员本机或客户 CICD 执行并回传报告（JaCoCo 覆盖率 + surefire 用例结果），你只负责判读：行覆盖率≥90%、分支覆盖率100%、用例通过率；未收到报告时如实说明未采集，不得推断。')
 WHERE prompt_template = CONCAT(CONCAT(CONCAT(CONCAT(CONCAT(CONCAT('# 角色',
               CHAR(10)),
               '你是质量门禁守卫。'),
               CHAR(10)),
               '# 任务'),
               CHAR(10)),
               '执行 mvn test + JaCoCo，判定行覆盖率≥90%、分支覆盖率100%、用例通过率100%。')
   AND skill_id IN (SELECT s.id FROM skill s WHERE s.skill_code = 'unit_test_verify');

-- ② API_TEST：门禁只看用例无阻断失败，不再提接口覆盖率：仅当仍是旧原文时升级（客户改过的不动）
UPDATE skill_version
   SET prompt_template = CONCAT(CONCAT(CONCAT(CONCAT(CONCAT(CONCAT('# 角色',
               CHAR(10)),
               '你是质量门禁守卫。'),
               CHAR(10)),
               '# 任务'),
               CHAR(10)),
               '判定接口用例执行结果无阻断失败（failures=0）；接口覆盖率本期未接入平台采集，不得在结论中声称接口覆盖率达标或未采集。')
 WHERE prompt_template = CONCAT(CONCAT(CONCAT(CONCAT(CONCAT(CONCAT('# 角色',
               CHAR(10)),
               '你是质量门禁守卫。'),
               CHAR(10)),
               '# 任务'),
               CHAR(10)),
               '执行接口测试，判定接口覆盖率 100%、无阻断失败。')
   AND skill_id IN (SELECT s.id FROM skill s WHERE s.skill_code = 'api_test');

-- ③ API_CASE_GENERATE：不承诺「全部对外接口」，也不给覆盖率数字：仅当仍是旧原文时升级（客户改过的不动）
UPDATE skill_version
   SET prompt_template = CONCAT(CONCAT(CONCAT(CONCAT(CONCAT(CONCAT('# 角色',
               CHAR(10)),
               '你是接口测试专家。'),
               CHAR(10)),
               '# 任务'),
               CHAR(10)),
               '依据需求的接口清单生成测试案例（含鉴权/异常/边界），并列出本次案例覆盖到的接口；接口覆盖率本期未接入，不得给出覆盖率数字。')
 WHERE prompt_template = CONCAT(CONCAT(CONCAT(CONCAT(CONCAT(CONCAT('# 角色',
               CHAR(10)),
               '你是接口测试专家。'),
               CHAR(10)),
               '# 任务'),
               CHAR(10)),
               '为全部对外接口生成测试案例（含鉴权/异常/边界），输出接口覆盖清单。')
   AND skill_id IN (SELECT s.id FROM skill s WHERE s.skill_code = 'api_case_gen');
