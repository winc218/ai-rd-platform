package com.bank.aird.service.codegen;

import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.repository.RequirementRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * commit message 元数据构造器（对齐 07 §17 / PRD §4L.2）。
 *
 * <p>固定 <b>8 字段 Trailer</b> 模板：{@code Generated-By} / {@code Skill-Name} / {@code Skill-Version} /
 * {@code Requirement} / {@code Stage} / {@code Model} / {@code Reviewed-by} / {@code Co-authored-by}。</p>
 *
 * <p>T04 阶段提交身份信息可为空/占位（提交身份 T06/T07 才落地），但 <b>Trailer 结构必须完整实现</b>。</p>
 */
@Component
public class CommitMessageMetaBuilder {

    /** Trailer 固定值：本轮阶段。 */
    public static final String STAGE_TRAILER = "⑤-code-generation";

    private final RequirementRepository requirementRepository;

    public CommitMessageMetaBuilder(RequirementRepository requirementRepository) {
        this.requirementRepository = requirementRepository;
    }

    /** 提交元数据（Skill 执行信息）。 */
    public record SkillMeta(String skillName, String skillVersion, String aiModelName) {
    }

    /** 提交身份（author/committer=牵头人；reviewer 认领后回填）。 */
    public record CommitIdentity(String name, String email, String reviewerName, String reviewerEmail) {
    }

    /**
     * 构造完整 commit message（含 8 字段 Trailer）。
     *
     * @param task      代码生成任务
     * @param skill     Skill 执行元数据（可空，缺省占位）
     * @param identity  提交身份（可空 → T04 占位）
     * @param changeNote 本次变更一句话说明（可空）
     */
    public String build(CodeGenTask task, SkillMeta skill, CommitIdentity identity, String changeNote) {
        Requirement req = requirementRepository.findById(task.getRequirementId()).orElse(null);
        String code = req != null ? req.getCode() : ("REQ-" + task.getRequirementId());
        String title = req != null ? req.getTitle() : code;
        return build(title, code, task.getMode(), skill, identity, changeNote);
    }

    /** 构造完整 commit message（不依赖任务实体，便于单测）。 */
    public String build(String requirementTitle, String requirementCode, CodeGenMode mode,
                        SkillMeta skill, CommitIdentity identity, String changeNote) {
        StringBuilder sb = new StringBuilder();
        sb.append(requirementTitle == null ? "" : requirementTitle)
                .append("（").append(requirementCode).append(" ⑤代码生成）\n\n");
        if (changeNote != null && !changeNote.isBlank()) {
            sb.append(changeNote).append("\n\n");
        }
        for (String trailer : trailers(requirementCode, mode, skill, identity)) {
            sb.append(trailer).append('\n');
        }
        return sb.toString();
    }

    /** 8 字段 Trailer 段（结构化，便于快照与断言）。 */
    public List<String> trailers(String requirementCode, CodeGenMode mode, SkillMeta skill,
                                 CommitIdentity identity) {
        List<String> list = new ArrayList<>(8);
        list.add("Generated-By: " + (mode == CodeGenMode.LOCAL ? "AI-LOCAL-AGENT" : "AI-PLATFORM"));
        list.add("Skill-Name: " + (skill == null ? "" : nullSafe(skill.skillName())));
        list.add("Skill-Version: " + (skill == null ? "" : nullSafe(skill.skillVersion())));
        list.add("Requirement: " + requirementCode);
        list.add("Stage: " + STAGE_TRAILER);
        list.add("Model: " + (skill == null ? "" : nullSafe(skill.aiModelName())));
        list.add("Reviewed-by: " + reviewerOf(identity));
        list.add("Co-authored-by: " + (identity == null ? "" : formatIdentity(identity.name(), identity.email())));
        return list;
    }

    private String reviewerOf(CommitIdentity identity) {
        if (identity == null || identity.reviewerName() == null) {
            return "";
        }
        return formatIdentity(identity.reviewerName(), identity.reviewerEmail());
    }

    private String formatIdentity(String name, String email) {
        if (name == null && email == null) {
            return "";
        }
        return nullSafe(name) + "<" + nullSafe(email) + ">";
    }

    private String nullSafe(String s) {
        return s == null ? "" : s;
    }
}
