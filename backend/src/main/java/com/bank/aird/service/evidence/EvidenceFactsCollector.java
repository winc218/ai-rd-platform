package com.bank.aird.service.evidence;

import com.bank.aird.dto.evidence.EvidenceAssessment;
import com.bank.aird.dto.evidence.EvidenceFacts;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.enums.ChangedCountSource;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.ReviewRecordRepository;
import com.bank.aird.repository.SpecDocumentRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 事实收集器：<b>只读库</b>，零外部调用、零写入（设计 §5.3）。
 *
 * <p><b>为什么这里不注入任何 Git 客户端</b>：「查一下等级」若会触发外部调用，列表页 8 阶段 × N 需求
 * 就是一次外部调用风暴，GitLab 限流会让整个需求详情页卡死。这个类的构造器里没有
 * {@code GitLabApiClient} / {@code GitHubApiClient} / {@code RepoArchiveReader}，
 * 所以「零外部调用」是结构性的，不靠自觉。</p>
 *
 * <p><b>不写库</b>：全部走 {@code find...} 查询。等级是派生量，不落表、不写 audit_log。</p>
 *
 * <p><b>多任务取哪一条</b>：一个需求可能对应多仓库多任务。这里取 <b>id 最大</b>（= 最近登记）且
 * {@code commit_sha} 非空的任务；没有带 commit 的任务时取 id 最大的任务。规则写死是为了让同一份数据
 * 每次得到同一个结论——「随便挑一条」会让等级在两次刷新之间跳变。</p>
 */
@Component
public class EvidenceFactsCollector {

    private final RequirementRepository requirementRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final CodeGenVerifyRecordRepository verifyRecordRepository;
    private final TestReportIngestRepository ingestRepository;
    private final StageApprovalRepository stageApprovalRepository;
    private final ReviewRecordRepository reviewRecordRepository;
    private final SpecDocumentRepository specDocumentRepository;
    private final UserStoryRepository userStoryRepository;
    private final RepoRepository repoRepository;
    private final EvidenceLevelResolver resolver;

    public EvidenceFactsCollector(RequirementRepository requirementRepository,
                                  CodeGenTaskRepository codeGenTaskRepository,
                                  CodeGenVerifyRecordRepository verifyRecordRepository,
                                  TestReportIngestRepository ingestRepository,
                                  StageApprovalRepository stageApprovalRepository,
                                  ReviewRecordRepository reviewRecordRepository,
                                  SpecDocumentRepository specDocumentRepository,
                                  UserStoryRepository userStoryRepository,
                                  RepoRepository repoRepository,
                                  EvidenceLevelResolver resolver) {
        this.requirementRepository = requirementRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.verifyRecordRepository = verifyRecordRepository;
        this.ingestRepository = ingestRepository;
        this.stageApprovalRepository = stageApprovalRepository;
        this.reviewRecordRepository = reviewRecordRepository;
        this.specDocumentRepository = specDocumentRepository;
        this.userStoryRepository = userStoryRepository;
        this.repoRepository = repoRepository;
        this.resolver = resolver;
    }

    /**
     * 一次取全 8 阶段（页面/导出用）。
     *
     * @param requirementId 需求
     * @return 阶段 → 结论（8 个阶段齐全，顺序按 {@link MergedStageEnum#values()}）
     */
    public Map<MergedStageEnum, EvidenceAssessment> collectAll(Long requirementId) {
        Map<MergedStageEnum, EvidenceAssessment> out = new EnumMap<>(MergedStageEnum.class);
        Requirement requirement = requirementRepository.findById(requirementId).orElse(null);
        if (requirement == null) {
            return out;
        }
        Base base = loadBase(requirement);

        // ⑥⑦ 先算：⑧ 需要它们的结果
        EvidenceAssessment verifyAssess = resolver.assess(buildFacts(base, MergedStageEnum.UNIT_TEST_VERIFY));
        EvidenceAssessment apiAssess = resolver.assess(buildFacts(base, MergedStageEnum.API_CASE_TEST));

        for (MergedStageEnum stage : MergedStageEnum.values()) {
            if (stage == MergedStageEnum.UNIT_TEST_VERIFY) {
                out.put(stage, verifyAssess);
            } else if (stage == MergedStageEnum.API_CASE_TEST) {
                out.put(stage, apiAssess);
            } else if (stage == MergedStageEnum.TEST_REPORT) {
                out.put(stage, resolver.assess(buildFactsForReportStage(base, List.of(verifyAssess, apiAssess))));
            } else {
                out.put(stage, resolver.assess(buildFacts(base, stage)));
            }
        }
        return out;
    }

    /**
     * 单阶段事实（该阶段没有任何记录时返回 {@link EvidenceFacts#empty}）。
     *
     * @param requirementId 需求
     * @param stage         阶段
     * @return 事实篮子
     */
    public EvidenceFacts collect(Long requirementId, MergedStageEnum stage) {
        Requirement requirement = requirementRepository.findById(requirementId).orElse(null);
        if (requirement == null) {
            return EvidenceFacts.empty(stage, requirementId);
        }
        Base base = loadBase(requirement);
        if (stage == MergedStageEnum.TEST_REPORT) {
            EvidenceAssessment verifyAssess = resolver.assess(buildFacts(base, MergedStageEnum.UNIT_TEST_VERIFY));
            EvidenceAssessment apiAssess = resolver.assess(buildFacts(base, MergedStageEnum.API_CASE_TEST));
            return buildFactsForReportStage(base, List.of(verifyAssess, apiAssess));
        }
        return buildFacts(base, stage);
    }

    // ---------- 一次性载入的"公共底座" ----------

    /** 一个需求的公共事实（任务、回查、报告、确认留痕），避免每个阶段各查一遍。 */
    private record Base(Requirement requirement, CodeGenTask task, CodeGenVerifyRecord verifyRecord,
                        Repo repo, List<TestReportIngest> ingests, List<StageApproval> approvals) {
    }

    private Base loadBase(Requirement requirement) {
        Long rid = requirement.getId();
        CodeGenTask task = pickTask(rid);
        CodeGenVerifyRecord verifyRecord = task == null ? null
                : verifyRecordRepository.findByCodeGenTaskIdOrderByVerifyTimeDesc(task.getId()).stream()
                .findFirst().orElse(null);
        Repo repo = task == null || task.getRepoId() == null ? null
                : repoRepository.findById(task.getRepoId()).orElse(null);
        List<TestReportIngest> ingests = ingestRepository.findByRequirementIdOrderByIngestedAtDescIdDesc(rid);
        List<StageApproval> approvals = stageApprovalRepository.findByRequirementIdOrderByOperateTimeAsc(rid);
        return new Base(requirement, task, verifyRecord, repo, ingests, approvals);
    }

    /** 取「最近登记且带 commit」的任务；没有则取最近登记的任务。 */
    private CodeGenTask pickTask(Long requirementId) {
        List<CodeGenTask> tasks = codeGenTaskRepository.findByRequirementId(requirementId);
        CodeGenTask withCommit = null;
        CodeGenTask latest = null;
        for (CodeGenTask task : tasks) {
            if (latest == null || (task.getId() != null && latest.getId() != null && task.getId() > latest.getId())) {
                latest = task;
            }
            boolean hasCommit = task.getCommitSha() != null && !task.getCommitSha().isBlank();
            if (hasCommit && (withCommit == null || (task.getId() != null && withCommit.getId() != null
                    && task.getId() > withCommit.getId()))) {
                withCommit = task;
            }
        }
        return withCommit != null ? withCommit : latest;
    }

    // ---------- 事实组装 ----------

    private EvidenceFacts buildFacts(Base base, MergedStageEnum stage) {
        Requirement req = base.requirement();
        CodeGenTask task = base.task();
        CodeGenVerifyRecord vr = base.verifyRecord();
        StageEvidenceSpec spec = StageEvidenceSpec.of(stage);

        boolean product = hasProduct(base, stage);
        TestReportIngest ingest = spec.usesReportFacts() ? latestIngestOfStage(base, stage) : null;
        Integer changedCount = vr == null ? null : vr.getChangedFileCount();
        ChangedCountSource source = changedCount != null ? ChangedCountSource.COLUMN
                : (vr != null && Boolean.TRUE.equals(vr.getPassed()) ? ChangedCountSource.IMPLIED_BY_PASSED
                : ChangedCountSource.MISSING);

        return new EvidenceFacts(
                stage,
                req.getId(),
                task == null ? null : task.getRepoId(),
                base.repo() == null ? null : base.repo().getProvider(),
                task == null ? null : task.getBranchName(),
                task == null ? null : task.getCommitSha(),
                task == null ? null : task.getBaseRef(),
                task == null ? null : task.getBaseSha(),
                vr == null ? null : vr.getId(),
                vr == null ? null : vr.getVerifyTime(),
                vr == null ? null : vr.getBranchExists(),
                vr == null ? null : vr.getCommitExists(),
                vr == null ? null : vr.getHeadCommit(),
                changedCount,
                source,
                vr == null ? null : vr.getPassed(),
                vr == null ? null : vr.getAuthorName(),
                vr == null ? null : vr.getAuthorEmail(),
                vr == null ? null : vr.getIdentityMatched(),
                vr == null ? null : vr.getIdentityMismatchReason(),
                ingest == null ? null : ingest.getId(),
                ingest == null ? null : ingest.getStage(),
                ingest == null ? null : ingest.getIngestedAt(),
                ingest == null ? null : ingest.getCommitSha(),
                ingest == null ? null : ingest.getBuildInfoCommit(),
                ingest == null ? null : ingest.getOwnership(),
                ingest == null ? null : ingest.getOwnershipBasis(),
                ingest == null ? null : ingest.getReceiptState(),
                // 【V40】报告 ↔ 代码树的绑定：E3 的唯一事实来源。
                // 三态原样透传——null（历史行/没做过对账）与 false（查过、没通过）是两种处境，
                // 在这里归一化会让「历史数据」和「查过不一致」长得一样。
                ingest == null ? null : ingest.getReportCommit(),
                ingest == null ? null : ingest.getReportTreeVerified(),
                ingest == null ? null : ingest.getReportTreePaths(),
                ingest == null ? null : ingest.getReportTreeNote(),
                // 【V41】报告提交与代码提交的先后关系：E4 的唯一依据。
                // 三态原样透传：null = 没探测（V41 之前 / E3 没成立），
                // UNKNOWN = 探测了没查到，UNSUPPORTED = 这个平台没这项能力。三者不许归一化。
                ingest == null ? null : ingest.getAncestryState(),
                ingest == null ? null : ingest.getAncestryNote(),
                product,
                List.of(),
                // P7 差额：state 为 null 表示这一行产生于 P7 之前（没采集过），原样透传
                vr == null ? null : vr.getUnmatchedState(),
                vr == null ? null : countOf(vr.getUnmatchedFiles()));
    }

    /**
     * 差额路径文本 → 条数。
     *
     * <p>{@code null}（未知/历史行）→ {@code null}；空串（查过了，确实没有包外文件）→ {@code 0}。
     * 这两个必须分开：前者是"我不知道"，后者是"我查了，没有"。</p>
     */
    private static Integer countOf(String unmatchedFiles) {
        if (unmatchedFiles == null) {
            return null;
        }
        if (unmatchedFiles.isBlank()) {
            return 0;
        }
        return unmatchedFiles.split("、", -1).length;
    }

    /** ⑧：把 ⑥⑦ 的评估挂进事实（等级由 resolver 取 min）。 */
    private EvidenceFacts buildFactsForReportStage(Base base, List<EvidenceAssessment> dependencies) {
        EvidenceFacts plain = buildFacts(base, MergedStageEnum.TEST_REPORT);
        return new EvidenceFacts(plain.stage(), plain.requirementId(), plain.repoId(), plain.provider(),
                plain.branchName(), plain.codeCommit(), plain.baseRef(), plain.baseSha(),
                plain.verifyRecordId(), plain.verifyTime(), plain.branchExists(), plain.commitExists(),
                plain.headCommit(), plain.changedFileCount(), plain.changedCountSource(), plain.passed(),
                plain.authorName(), plain.authorEmail(), plain.identityMatched(),
                plain.identityMismatchReason(), plain.ingestId(), plain.ingestStage(), plain.ingestedAt(),
                plain.declaredCommit(), plain.buildInfoCommit(), plain.ownership(), plain.ownershipBasis(),
                plain.receiptState(), plain.reportCommit(), plain.reportTreeVerified(),
                plain.reportTreePaths(), plain.reportTreeNote(), plain.ancestryState(), plain.ancestryReason(),
                plain.productPresent(), dependencies, plain.unmatchedState(), plain.unmatchedCount());
    }

    /** 该阶段是否已有"人写的或模型生成的"产物（E1 的唯一输入）。 */
    private boolean hasProduct(Base base, MergedStageEnum stage) {
        Long rid = base.requirement().getId();
        return switch (stage) {
            case REQUIREMENT_REVIEW -> !reviewRecordRepository
                    .findByRequirementIdOrderByCreatedAtDesc(rid).isEmpty();
            case SPEC_GENERATE, SPEC_REVIEW -> specDocumentRepository
                    .findTopByRequirementIdOrderByVersionDesc(rid).isPresent();
            case FEATURE_STORY -> !userStoryRepository.findByRequirementId(rid).isEmpty();
            case CODE_GEN_REVIEW -> base.task() != null;
            case UNIT_TEST_VERIFY, API_CASE_TEST -> latestIngestOfStage(base, stage) != null;
            case TEST_REPORT -> hasApproval(base, MergedStageEnum.TEST_REPORT)
                    || latestIngestOfStage(base, MergedStageEnum.UNIT_TEST_VERIFY) != null
                    || latestIngestOfStage(base, MergedStageEnum.API_CASE_TEST) != null;
        };
    }

    private boolean hasApproval(Base base, MergedStageEnum stage) {
        for (StageApproval approval : base.approvals()) {
            if (stage.name().equals(approval.getStage()) && approval.getAction() == StageAction.APPROVE) {
                return true;
            }
        }
        return false;
    }

    /**
     * 该阶段<b>最新一条</b>报告（{@code ingested_at DESC, id DESC}）。
     *
     * <p><b>最新一条不可信时不回落到更早的 VERIFIED 行</b>：与 {@code CoverageAggregator} 同一口径——
     * 最新证据不可信时结论是"不知道"，不是"用旧的"。回落会让一份已经作废的报告继续给放行背书。</p>
     */
    private TestReportIngest latestIngestOfStage(Base base, MergedStageEnum stage) {
        for (TestReportIngest row : base.ingests()) {
            if (row.getStage() == stage) {
                return row;
            }
        }
        return null;
    }

    /** 供控制器做 404 判定（避免控制器自己写查询）。 */
    public Optional<Requirement> findRequirement(Long requirementId) {
        return requirementRepository.findById(requirementId);
    }

    /** 便捷：把结论列表按阶段顺序摊平（导出/接口用）。 */
    public List<EvidenceAssessment> flatten(Map<MergedStageEnum, EvidenceAssessment> assessments) {
        List<EvidenceAssessment> list = new ArrayList<>();
        for (MergedStageEnum stage : MergedStageEnum.values()) {
            EvidenceAssessment one = assessments.get(stage);
            if (one != null) {
                list.add(one);
            }
        }
        return list;
    }
}
