package com.bank.aird.service.report;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.RepoLeader;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.LeaderSource;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RoleEnum;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RepoLeaderRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.AuditLogService;
import com.bank.aird.service.RbacService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 报告上传的<b>横向归属闸</b>：谁能往哪个需求里塞测试证据。
 *
 * <p><b>为什么要有它</b>：{@code POST /requirements/{id}/reports/ingest} 原来只校验
 * {@code @PreAuthorize("hasAuthority('report:ingest')")}——那是<b>纵向</b>权限（你干不干这类活），
 * 不校验<b>横向</b>归属（这件事归不归你）。结果是任何拿到该权限的人（开发人员就有）可以往
 * <b>任意</b> requirementId 上传报告，而报告是 ⑥⑦ 的放行依据——等于可以往别人的需求里塞证据。
 * 这类洞口不会自然暴露：接口返回 200，报告也真的入库了，只有出事复盘时才看得出「这份数字不是
 * 这个需求的负责人交的」。</p>
 *
 * <p><b>与 ingest 服务里的「归属」不是一回事</b>（同一个词，两个含义，别混）：
 * {@code TestReportIngestService} 判的是「这份报告是不是某次提交产出的」（commit 比对，
 * 结论落 {@code ownership}）；本类判的是「这个人有没有资格给这个需求交证据」。两者都要有，
 * 任何一边缺失都不构成一条完整证据。</p>
 *
 * <p><b>放行规则</b>（满足其一即可）：</p>
 * <ol>
 *   <li>平台管理员 / 需求管理员（沿用 {@link RbacService#roleCodesOf} 这套既有角色口径）；</li>
 *   <li>该需求的提交人（{@code submitterId}）；</li>
 *   <li>该需求的当前负责人（{@code currentOwnerId}）；</li>
 *   <li>该需求关联仓库的牵头人：{@code repo_leader} 中 {@code requirementId = 本需求} 的行，
 *       或该需求下 {@code code_gen_task.repoId} 对应仓库的<b>仓库级</b>牵头人
 *       （{@code requirementId is null} 且 {@code source=REPO}）；</li>
 *   <li>该需求关联仓库的负责人（{@code repo.ownerId}）。</li>
 * </ol>
 *
 * <p><b>关联仓库取不到时</b>（需求还没有 code_gen_task）：只认 1~3，<b>不因此拒绝</b>提交人/负责人
 * ——「还没有仓库」是正常进度状态，不是可疑行为；反过来把没仓库的需求全部拒掉，会让 ⑥ 之前
 * 想先传一份基线报告的人无路可走。</p>
 *
 * <p><b>拒绝要留痕</b>：403 之外还要写一条 {@code REPORT_INGEST_DENIED} 审计。往证据链里塞东西的
 * 尝试与「某人没有某个按钮权限」不是一回事——前者是可能的安全事件，需要事后可查。</p>
 */
@Service
public class RequirementIngestAccessGuard {

    private static final Logger log = LoggerFactory.getLogger(RequirementIngestAccessGuard.class);

    /** 拒绝审计的动作名（对外可检索）。 */
    public static final String DENIED_ACTION = "REPORT_INGEST_DENIED";

    /** 403 的统一开头（判据要按它断言，别在别处再造一句）。 */
    public static final String DENIED_MESSAGE_PREFIX =
            "你不是该需求的相关人员（提交人 / 负责人 / 牵头人），不能为它提交测试证据";

    private final RequirementRepository requirementRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final RepoLeaderRepository repoLeaderRepository;
    private final RepoRepository repoRepository;
    private final RbacService rbacService;
    private final AuditLogService auditLogService;

    public RequirementIngestAccessGuard(RequirementRepository requirementRepository,
                                        CodeGenTaskRepository codeGenTaskRepository,
                                        RepoLeaderRepository repoLeaderRepository,
                                        RepoRepository repoRepository,
                                        RbacService rbacService,
                                        AuditLogService auditLogService) {
        this.requirementRepository = requirementRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.repoLeaderRepository = repoLeaderRepository;
        this.repoRepository = repoRepository;
        this.rbacService = rbacService;
        this.auditLogService = auditLogService;
    }

    /**
     * 唯一入口：校验 {@code user} 是否可以往 {@code requirementId} 上传报告。
     *
     * <p><b>为什么先加载需求</b>：不存在时必须是 <b>404</b>（沿用 ingest 服务原有的行为）。
     * 若先判权限，会把「需求不存在」说成 403——那会让人以为是权限问题，去申请权限，
     * 而真正的原因是 id 写错了。</p>
     *
     * @param requirementId 需求 ID
     * @param user          当前登录用户
     * @param stage         本次上传的阶段（仅用于拒绝审计的明细，不参与判定）
     * @throws BusinessException 404（需求不存在）/ 403（无权为它提交证据）
     */
    public void assertCanIngest(Long requirementId, User user, MergedStageEnum stage) {
        Requirement requirement = requirementRepository.findById(requirementId)
                .orElseThrow(() -> BusinessException.notFound("需求不存在: " + requirementId));

        Optional<String> denyReason = denyReasonOf(requirement, user);
        if (denyReason.isEmpty()) {
            return;
        }
        String reason = denyReason.get();
        log.warn("拒绝报告上传：requirementId={}, userId={}, stage={}, 原因={}",
                requirementId, user == null ? null : user.getId(), stage, reason);
        auditDenied(requirementId, user, stage, reason);
        throw new BusinessException(403, DENIED_MESSAGE_PREFIX + "（原因：" + reason + "）");
    }

    /**
     * 判定核心（纯函数式：只读库、不写库、不抛业务异常）。
     *
     * @param requirement 需求
     * @param user        当前用户（null = 未登录，一律拒）
     * @return 拒绝原因；{@code Optional.empty()} 表示放行
     */
    private Optional<String> denyReasonOf(Requirement requirement, User user) {
        if (user == null || user.getId() == null) {
            return Optional.of("未登录或用户信息缺失");
        }
        Long userId = user.getId();

        // 1) 平台管理员 / 需求管理员
        Set<String> roles = rbacService.roleCodesOf(userId);
        if (roles.contains(RoleEnum.PLATFORM_ADMIN.name()) || roles.contains(RoleEnum.REQ_MANAGER.name())) {
            return Optional.empty();
        }

        // 2) 提交人 / 3) 当前负责人
        if (userId.equals(requirement.getSubmitterId())) {
            return Optional.empty();
        }
        if (userId.equals(requirement.getCurrentOwnerId())) {
            return Optional.empty();
        }

        // 4) 牵头人：先看挂在需求上的行（需求级/故事级），再看关联仓库的仓库级牵头人
        List<RepoLeader> byRequirement = repoLeaderRepository.findByRequirementId(requirement.getId());
        if (byRequirement.stream().anyMatch(l -> userId.equals(l.getLeaderId()))) {
            return Optional.empty();
        }

        List<Long> repoIds = relatedRepoIds(requirement.getId());
        if (!repoIds.isEmpty()) {
            List<RepoLeader> repoLevel = repoLeaderRepository
                    .findByRepoIdInAndRequirementIdIsNullAndSource(repoIds, LeaderSource.REPO);
            if (repoLevel.stream().anyMatch(l -> userId.equals(l.getLeaderId()))) {
                return Optional.empty();
            }

            // 5) 关联仓库的负责人
            boolean repoOwner = repoIds.stream()
                    .map(repoRepository::findById)
                    .flatMap(Optional::stream)
                    .anyMatch(repo -> userId.equals(repo.getOwnerId()));
            if (repoOwner) {
                return Optional.empty();
            }
        }

        return Optional.of("角色：" + (roles.isEmpty() ? "无" : String.join("/", roles))
                + "；既不是提交人(" + nvl(requirement.getSubmitterId())
                + ")、当前负责人(" + nvl(requirement.getCurrentOwnerId())
                + ")，也不是该需求关联仓库的牵头人或负责人"
                + (repoIds.isEmpty() ? "（该需求尚无关联仓库）" : "（关联仓库：" + repoIds + "）"));
    }

    /** 该需求关联的仓库（优先 code_gen_task；无任务时为空——此时退回只看需求上的牵头人行）。 */
    private List<Long> relatedRepoIds(Long requirementId) {
        List<Long> ids = new ArrayList<>();
        for (CodeGenTask task : codeGenTaskRepository.findByRequirementId(requirementId)) {
            Long repoId = task.getRepoId();
            if (repoId != null && !ids.contains(repoId)) {
                ids.add(repoId);
            }
        }
        return ids;
    }

    /**
     * 拒绝留痕。
     *
     * <p><b>stageFrom / stageTo 必须为 null</b>：这两列是 {@code VARCHAR(32)} 的「阶段流转」语义
     * （枚举名或 null）。本次根本没有流转发生，把 stage 塞进去只会让审计表出现一条假流转。
     * stage 属于<b>明细</b>，放 detail。</p>
     */
    private void auditDenied(Long requirementId, User user, MergedStageEnum stage, String reason) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("requirementId", requirementId);
        detail.put("stage", stage == null ? null : stage.name());
        detail.put("operatorId", user == null ? null : user.getId());
        detail.put("operatorName", user == null ? null : user.getName());
        detail.put("reason", reason);
        detail.put("decidedBy", "RequirementIngestAccessGuard");
        auditLogService.log(requirementId, user == null ? null : user.getId(),
                user == null ? null : user.getName(), DENIED_ACTION, null, null, detail);
    }

    private String nvl(Object value) {
        return value == null ? "空" : String.valueOf(value);
    }
}
