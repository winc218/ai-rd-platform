package com.bank.aird.ai;

import com.bank.aird.entity.Skill;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.entity.SkillVersion;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.repository.SkillRepository;
import com.bank.aird.repository.SkillVersionRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 产物签名（供前端「产物签名条」）。
 *
 * <p><b>为什么由后端 join</b>：产物表只有 {@code ai_mode} + {@code skill_run_id}，
 * 而签名条要的模型名 / token / 耗时 / {@code skillCode@version} 都在 {@code skill_execution_log}。
 * 让前端每个面板再调一次 {@code /ai/executions/{id}} 就是 N+1，所以在 VO 里直接拼好。</p>
 *
 * <p><b>字段固定 8 个</b>（前后端约定）：{@code aiMode / modelName / latencyMs / promptTokens /
 * completionTokens / skillCode / skillVersion / generatedAt}。Mock 产物只有 {@code aiMode=MOCK}
 * 有值，其余为 null —— 前端按 {@code aiMode} 决定渲染哪套文案，<b>不猜</b>。</p>
 */
@Component
public class AiArtifactSignature {

    private final SkillExecutionLogRepository logRepository;
    private final SkillRepository skillRepository;
    private final SkillVersionRepository skillVersionRepository;

    public AiArtifactSignature(SkillExecutionLogRepository logRepository,
                               SkillRepository skillRepository,
                               SkillVersionRepository skillVersionRepository) {
        this.logRepository = logRepository;
        this.skillRepository = skillRepository;
        this.skillVersionRepository = skillVersionRepository;
    }

    /**
     * 组装签名。
     *
     * @param aiMode      产物上的 {@code ai_mode}（可空 → 按 MOCK 处理，历史行本来都是 Mock）
     * @param skillRunId  产物上的 {@code skill_run_id}（可空 → 无留痕，其余字段为 null）
     * @param generatedAt 产物生成时间（必填，前端要显示）
     */
    public Map<String, Object> of(String aiMode, Long skillRunId, Instant generatedAt) {
        Map<String, Object> sig = new LinkedHashMap<>();
        String mode = (aiMode == null || aiMode.isBlank()) ? "MOCK" : aiMode;
        sig.put("aiMode", mode);
        sig.put("generatedAt", generatedAt);
        if (skillRunId == null) {
            sig.put("modelName", null);
            sig.put("latencyMs", null);
            sig.put("promptTokens", null);
            sig.put("completionTokens", null);
            sig.put("skillCode", null);
            sig.put("skillVersion", null);
            return sig;
        }
        SkillExecutionLog row = logRepository.findById(skillRunId).orElse(null);
        if (row == null) {
            sig.put("modelName", null);
            sig.put("latencyMs", null);
            sig.put("promptTokens", null);
            sig.put("completionTokens", null);
            sig.put("skillCode", null);
            sig.put("skillVersion", null);
            return sig;
        }
        sig.put("modelName", row.getModelName());
        sig.put("latencyMs", row.getLatencyMs());
        sig.put("promptTokens", row.getPromptTokens());
        sig.put("completionTokens", row.getCompletionTokens());
        String code = null;
        if (row.getSkillId() != null) {
            Skill skill = skillRepository.findById(row.getSkillId()).orElse(null);
            code = skill == null ? null : skill.getSkillCode();
        }
        String version = null;
        if (row.getSkillVersionId() != null) {
            version = skillVersionRepository.findById(row.getSkillVersionId())
                    .map(SkillVersion::getVersion).orElse(null);
        }
        sig.put("skillCode", code);
        sig.put("skillVersion", version);
        return sig;
    }
}
