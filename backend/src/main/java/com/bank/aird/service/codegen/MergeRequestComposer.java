package com.bank.aird.service.codegen;

import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 组织 MR 的标题与描述。
 *
 * <p><b>为什么单独抽出来</b>：MR 现在有<b>两个</b>产出口——正常链路（{@code PlatformGenCoordinator}）
 * 与恢复任务（{@link PublishRecoveryJob} 补建）。如果两边各写一份文案，
 * 补建出来的 MR 与正常建出来的会长得不一样，而「同一个需求的两条路径产出的东西不一致」
 * 恰恰是最难排查的一类问题。文案只有一份，两条路径都调它。</p>
 *
 * <p>入参只用到「需求 + 冲突预检 JSON + 提交组」，都是<b>可以在事后从库里重新取到</b>的东西——
 * 恢复任务手里没有当初的 {@code ConflictReport} 对象，只有 {@code task.conflict_report_json}，
 * 所以这里收的是字符串而不是对象。</p>
 */
@Component
public class MergeRequestComposer {

    private final ReqRepoLinkRepository reqRepoLinkRepository;
    private final RepoRepository repoRepository;

    public MergeRequestComposer(ReqRepoLinkRepository reqRepoLinkRepository,
                                RepoRepository repoRepository) {
        this.reqRepoLinkRepository = reqRepoLinkRepository;
        this.repoRepository = repoRepository;
    }

    /** MR 标题：{@code [REQ-<编号>] <需求标题> @<仓库标识>}。 */
    public String title(Requirement requirement, Repo repo) {
        return "[REQ-" + requirement.getCode().replaceFirst("^REQ-", "") + "] "
                + requirement.getTitle() + " @" + repo.getRepoKey();
    }

    /**
     * MR 描述。
     *
     * @param conflictReportJson 冲突预检结果 JSON；为空时写 {@code {}} 而不是留空，
     *                           否则读的人分不清「预检没跑」和「预检跑了但结果没记下来」
     * @param xrepoGroupId       跨仓库统一提交组；为空时明确写「未记录」
     */
    public String description(Requirement requirement, String conflictReportJson, String xrepoGroupId) {
        StringBuilder desc = new StringBuilder();
        desc.append("## 本需求涉及仓库\n");
        for (Repo r : involvedRepos(requirement.getId())) {
            desc.append("- ").append(r.getRepoKey()).append("（").append(r.getName()).append("）\n");
        }
        String json = (conflictReportJson == null || conflictReportJson.isBlank()) ? "{}" : conflictReportJson;
        desc.append("\n## 冲突预检结果\n```json\n").append(json).append("\n```\n");
        desc.append("\n## 关联 MR\n跨仓库统一提交组：")
                .append(xrepoGroupId == null || xrepoGroupId.isBlank() ? "（未记录）" : xrepoGroupId)
                .append("（关联 MR 占位，T05 互带回填）\n");
        desc.append("\n> 由平台模式A 自动生成；认领状态与提交身份见后续回填。\n");
        return desc.toString();
    }

    /** 该需求涉及的全部仓库（按 ReqRepoLink 顺序）。 */
    public List<Repo> involvedRepos(Long requirementId) {
        List<Repo> repos = new ArrayList<>();
        for (ReqRepoLink link : reqRepoLinkRepository.findByRequirementId(requirementId)) {
            repoRepository.findById(link.getRepoId()).ifPresent(repos::add);
        }
        return repos;
    }
}
