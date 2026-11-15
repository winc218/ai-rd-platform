package com.bank.aird.ai;

import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.SkillStageEnum;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Prompt 变量白名单（方案 §5.3）。
 *
 * <p><b>白名单而不是"模板里有什么就传什么"</b>：模板可以由管理员上传，如果变量来源不收敛，
 * 就等于给模板作者一个任意读数据库的通道。这里只暴露需求本体 + 上下文，够用且可控。</p>
 *
 * <p><b>变量名</b>：{@code {{requirementCode}}} 这类双花括号写法。未声明的变量由
 * {@link PromptAssembler} 保留字面量并记入 {@code unknownVars}（不中断，理由见该类的说明）。</p>
 */
@Component
public class AiPromptVars {

    /** 单次注入的需求正文上限（字符）。 */
    @Value("${app.ai.max-input-chars:60000}")
    private int maxInputChars = 60000;

    /**
     * 组装该阶段可用的全部变量。
     *
     * @param prevStageOutput 上一阶段产物（③ 用需规、⑤⑥⑦ 用故事清单），可空
     */
    public Vars of(SkillStageEnum stage, AiCallContext ctx, Requirement requirement,
                   String prevStageOutput) {
        Map<String, String> vars = new LinkedHashMap<>();
        if (requirement != null) {
            vars.put("requirementCode", nvl(requirement.getCode()));
            vars.put("requirementTitle", nvl(requirement.getTitle()));
            String content = nvl(requirement.getContentText());
            boolean truncated = content.length() > maxInputChars;
            vars.put("requirementContent", truncated ? content.substring(0, maxInputChars) : content);
            vars.put("requirementId", requirement.getId() == null ? "" : String.valueOf(requirement.getId()));
        } else {
            vars.put("requirementCode", "");
            vars.put("requirementTitle", "");
            vars.put("requirementContent", "");
            vars.put("requirementId", "");
        }
        vars.put("stage", stage == null ? "" : stage.name());
        vars.put("stageLabel", stage == null ? "" : stage.getLabel());
        vars.put("round", String.valueOf(ctx == null ? 0 : ctx.round()));
        vars.put("currentDate", LocalDate.now().toString());
        vars.put("prevStageOutput", nvl(prevStageOutput));
        vars.put("reviewComment", nvl(ctx == null ? null : ctx.rejectReason()));
        vars.put("storyList", nvl(prevStageOutput));
        // 平台没有执行器：测试/接口用例的执行结果与门禁结论先用占位，不谎称有真实结果。
        // （⑤ 的产物已改成模型真实输出，但它只负责「生成」，执行结论仍不归平台产生。）
        vars.put("execResult", "");
        // 接口覆盖率本期未接入（客户 2026-11-15 拍板，⑦ 门禁降级）：提示词里不能再把它列为门禁项，
        // 否则模型会在叙述里写「接口覆盖率达标」，与同一份报告的表格（未接入）自相矛盾。
        vars.put("coverageGate", "行覆盖率≥90%，分支覆盖率=100%（接口覆盖率本期未接入，不作为门禁项）");
        boolean contentTruncated = requirement != null
                && requirement.getContentText() != null
                && requirement.getContentText().length() > maxInputChars;
        return new Vars(vars, contentTruncated);
    }

    /** 变量集合 + 输入是否被截断。 */
    public record Vars(Map<String, String> values, boolean inputTruncated) {
        public Map<String, String> asMap() {
            return values;
        }
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }

    /** 供测试断言：白名单变量名（顺序稳定）。 */
    public static List<String> declaredNames() {
        return List.of("requirementCode", "requirementTitle", "requirementContent", "requirementId",
                "stage", "stageLabel", "round", "currentDate", "prevStageOutput",
                "reviewComment", "storyList", "execResult", "coverageGate");
    }
}
