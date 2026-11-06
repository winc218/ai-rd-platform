package com.bank.aird.service.claim;

import com.bank.aird.dto.claim.ConsistencyCheckResultVO;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.GitLabSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 认领一致性巡检（对齐 07 §18.8.2 / 接口 70）。
 *
 * <p>比对「平台认领状态」与「GitLab MR 实际状态」，不一致即<b>告警 + 审计留痕</b>；
 * 含「<b>未认领却已合并</b>」的绕过检测（{@code ClaimGate} 无法阻止绕过平台直接合并，只有事后巡检兜底）。</p>
 */
@Service
public class ClaimConsistencyInspector {

    private static final Logger log = LoggerFactory.getLogger(ClaimConsistencyInspector.class);

    private final CodeGenTaskRepository codeGenTaskRepository;
    private final GitLabSyncService gitLabSyncService;
    private final AuditLogService auditLogService;

    public ClaimConsistencyInspector(CodeGenTaskRepository codeGenTaskRepository,
                                     GitLabSyncService gitLabSyncService,
                                     AuditLogService auditLogService) {
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.gitLabSyncService = gitLabSyncService;
        this.auditLogService = auditLogService;
    }

    /**
     * 执行巡检。
     *
     * @param requirementId 按需求（可空，为空则全量）
     * @param repoId        按仓库（可空）
     */
    public ConsistencyCheckResultVO run(Long requirementId, Long repoId) {
        List<CodeGenTask> tasks = requirementId == null
                ? codeGenTaskRepository.findAll()
                : codeGenTaskRepository.findByRequirementId(requirementId);
        List<ConsistencyCheckResultVO.Finding> findings = new ArrayList<>();
        int checked = 0;
        boolean bypass = false;
        for (CodeGenTask task : tasks) {
            if (repoId != null && !Objects.equals(repoId, task.getRepoId())) {
                continue;
            }
            if (task.getMrIid() == null || task.getMrIid().isBlank()) {
                continue;
            }
            checked++;
            String platformClaimStatus = task.getClaimStatus() == null
                    ? null : task.getClaimStatus().name();
            boolean platformClaimed = Boolean.TRUE.equals(task.getClaimed())
                    || task.getClaimStatus() == ClaimStatus.CLAIMED;

            Boolean gitlabApproved = null;
            String mrState = "unknown";
            try {
                GitLabSyncService.MrApprovalResult approval =
                        gitLabSyncService.verifyMrApproval(task.getRepoId(), task.getMrIid());
                if (approval.supported()) {
                    gitlabApproved = approval.approved();
                }
                mrState = gitLabSyncService.getMrState(task.getRepoId(), task.getMrIid());
            } catch (Exception e) {
                log.warn("巡检任务 {} 读取 GitLab 状态失败：{}", task.getId(), e.getMessage());
            }
            boolean merged = "merged".equalsIgnoreCase(mrState);

            if (platformClaimed && Boolean.FALSE.equals(gitlabApproved)) {
                findings.add(finding(task, platformClaimStatus, gitlabApproved,
                        "平台已认领，但 GitLab MR 未 approve（状态不一致）", false));
            }
            if (!platformClaimed && Boolean.TRUE.equals(gitlabApproved)) {
                findings.add(finding(task, platformClaimStatus, gitlabApproved,
                        "GitLab 已 approve，但平台未认领（可能漏事件，建议手动刷新）", false));
            }
            if (!platformClaimed && merged) {
                bypass = true;
                findings.add(finding(task, platformClaimStatus, gitlabApproved,
                        "未认领却已合并（绕过平台直接合并，§18.8.2）", true));
            }
        }
        for (ConsistencyCheckResultVO.Finding f : findings) {
            auditLogService.log(f.requirementId(), null, "SYSTEM", "CLAIM_CONSISTENCY_INCONSISTENT",
                    null, null, Map.of("taskId", String.valueOf(f.taskId()),
                            "repoId", String.valueOf(f.repoId()),
                            "mrIid", String.valueOf(f.mrIid()),
                            "bypass", f.bypass(), "issue", f.issue()));
        }
        if (!findings.isEmpty()) {
            log.warn("认领一致性巡检发现 {} 处不一致（含绕过 {} 处），已告警并留痕",
                    findings.size(), findings.stream().filter(ConsistencyCheckResultVO.Finding::bypass).count());
        }
        return new ConsistencyCheckResultVO(checked, findings.size(), bypass, findings);
    }

    private ConsistencyCheckResultVO.Finding finding(CodeGenTask task, String platformClaimStatus,
                                                     Boolean gitlabApproved, String issue, boolean bypass) {
        return new ConsistencyCheckResultVO.Finding(task.getId(), task.getRequirementId(),
                task.getRepoId(), task.getMrIid(), task.getMrUrl(), platformClaimStatus,
                gitlabApproved, issue, bypass);
    }
}
