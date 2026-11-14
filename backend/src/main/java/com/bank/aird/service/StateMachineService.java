package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.claim.ClaimGate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 需求状态机：所有状态流转必须经 {@link #transition}，守卫函数统一校验。
 */
@Service
public class StateMachineService {

    /** 合法流转表。 */
    private static final Map<RequirementStatus, Set<RequirementStatus>> TRANSITIONS = Map.ofEntries(
            Map.entry(RequirementStatus.PENDING_REVIEW,
                    EnumSet.of(RequirementStatus.REVIEWED, RequirementStatus.SUPPLEMENTING)),
            Map.entry(RequirementStatus.SUPPLEMENTING,
                    EnumSet.of(RequirementStatus.PENDING_REVIEW)),
            Map.entry(RequirementStatus.REVIEWED,
                    EnumSet.of(RequirementStatus.SPEC_GENERATING)),
            Map.entry(RequirementStatus.SPEC_GENERATING,
                    EnumSet.of(RequirementStatus.SPEC_PENDING_REVIEW,
                            // v1.2 失败恢复：异步生成任务失败后必须能把需求从「生成中」拉回，
                            // 否则永久卡在「需规生成中」（用户既不能确认也不能打回）。
                            // 回到 REVIEWED 表示「① 已确认、② 未产出」，用户可重新触发 ② 或打回 ①。
                            RequirementStatus.REVIEWED,
                            RequirementStatus.SPEC_APPROVED,
                            RequirementStatus.BLOCKED)),
            // 【打回新增 ①】③ 打回 BACK_TO_PREV（退回 ① 需求补充材料）：
            // 复用既有「补充材料 → 重新提交」链路，下游全通
            Map.entry(RequirementStatus.SPEC_PENDING_REVIEW,
                    EnumSet.of(RequirementStatus.SPEC_APPROVED, RequirementStatus.SPEC_GENERATING,
                            RequirementStatus.SUPPLEMENTING)),
            Map.entry(RequirementStatus.SPEC_APPROVED,
                    EnumSet.of(RequirementStatus.FEATURE_STORY_GENERATING)),
            Map.entry(RequirementStatus.FEATURE_STORY_GENERATING,
                    EnumSet.of(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM,
                            // v1.2 失败恢复（同 SPEC_GENERATING）：回退到「③ 已确认、④ 未产出」。
                            RequirementStatus.SPEC_APPROVED,
                            RequirementStatus.BLOCKED)),
            // 【打回新增 ②】④ 打回 BACK_TO_PREV（退回 ③ 需规评审）；③ 再确认即触发 ④ 重生成
            Map.entry(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM,
                    EnumSet.of(RequirementStatus.FEATURE_STORY_CONFIRMED, RequirementStatus.FEATURE_STORY_GENERATING,
                            RequirementStatus.SPEC_PENDING_REVIEW)),
            Map.entry(RequirementStatus.FEATURE_STORY_CONFIRMED,
                    EnumSet.of(RequirementStatus.CODE_GEN_REVIEWING)),
            Map.entry(RequirementStatus.CODE_GEN_REVIEWING,
                    EnumSet.of(RequirementStatus.UNIT_TEST_VERIFYING, RequirementStatus.BLOCKED,
                            // v1.2 失败恢复：⑤⑥⑦⑧ 自闭环失败时回到「④ 待确认」，
                            // 用户可重新确认 ④ 重试，而不是永久停在「代码生成评审中」。
                            RequirementStatus.FEATURE_STORY_PENDING_CONFIRM)),
            Map.entry(RequirementStatus.UNIT_TEST_VERIFYING,
                    EnumSet.of(RequirementStatus.API_CASE_TESTING, RequirementStatus.BLOCKED)),
            Map.entry(RequirementStatus.API_CASE_TESTING,
                    EnumSet.of(RequirementStatus.REPORT_GENERATING, RequirementStatus.BLOCKED)),
            Map.entry(RequirementStatus.BLOCKED,
                    EnumSet.of(RequirementStatus.CODE_GEN_REVIEWING, RequirementStatus.UNIT_TEST_VERIFYING,
                            RequirementStatus.API_CASE_TESTING, RequirementStatus.REPORT_GENERATING,
                            RequirementStatus.TERMINATED)),
            Map.entry(RequirementStatus.REPORT_GENERATING,
                    EnumSet.of(RequirementStatus.REPORT_PENDING_CONFIRM)),
            // 【打回新增 ③】⑧ 打回 RETEST_ALL / RETEST_STORY：退回 ⑤ 重跑（不再原地重写报告）
            Map.entry(RequirementStatus.REPORT_PENDING_CONFIRM,
                    EnumSet.of(RequirementStatus.COMPLETED, RequirementStatus.REPORT_GENERATING,
                            RequirementStatus.CODE_GEN_REVIEWING)),
            // 【打回新增 ④】⑫⑬ 退回且 rejectTo=BACK_TO_SPEC_GEN：唯一从终态出边
            // （投产守卫：已 RELEASED 的投产计划引用 → 409，在 ReleaseGuardService 校验）
            Map.entry(RequirementStatus.COMPLETED,
                    EnumSet.of(RequirementStatus.CODE_GEN_REVIEWING)),
            Map.entry(RequirementStatus.TERMINATED, EnumSet.noneOf(RequirementStatus.class)));

    private final RequirementRepository requirementRepository;
    private final AuditLogService auditLogService;
    private final ClaimGate claimGate;

    public StateMachineService(RequirementRepository requirementRepository,
                               AuditLogService auditLogService,
                               ClaimGate claimGate) {
        this.requirementRepository = requirementRepository;
        this.auditLogService = auditLogService;
        this.claimGate = claimGate;
    }

    public boolean canTransition(RequirementStatus from, RequirementStatus to) {
        return TRANSITIONS.getOrDefault(from, Set.of()).contains(to);
    }

    /**
     * ⑤ 代码生成+评审阶段衔接入口（模式A/B 共用，对齐 07 §3.3）。
     *
     * <p><b>改造前的行为（本方法要修的那个洞）</b>：只在 {@code FEATURE_STORY_CONFIRMED} 时推进，
     * <b>其他状态直接 {@code return requirement}，不报错、不落库、也不留痕</b>。于是
     * {@code POST /api/v1/code-gen/tasks} 可以在需求还停在「特性故事待确认」（④ 卡点没确认）时
     * 直接跑完整条真实代码生成并推进状态——人工确认被静默绕过。实测一次绕过烧掉 429,602 token。
     * 「什么都不做也算成功」是最难发现的一类缺陷：调用方拿到正常的返回值，看不出发生过什么。</p>
     *
     * <p><b>改造后的三条规矩</b>：</p>
     * <ol>
     *   <li><b>能推进就推进</b>：来源状态满足 {@link #canTransition} 即走 {@link #transition}。</li>
     *   <li><b>同态放行</b>：已处于 {@code CODE_GEN_REVIEWING} 时幂等返回。
     *       {@code CODE_GEN_REVIEWING} 的出边集合不含自己，判断必须写成
     *       {@code current != CODE_GEN_REVIEWING && !canTransition(...)}，
     *       否则用户连点两次就会被自己的重入挡死。</li>
     *   <li><b>不能推进就抛 409</b>：消息一次说清当前状态、允许的四个来源、以及确需跳过时
     *       走哪个显式开关。<b>不再有「什么都不做也算成功」的返回。</b></li>
     * </ol>
     *
     * <p><b>判据必须来自 {@link #canTransition}，不许手写状态清单</b>：
     * {@code COMPLETED → CODE_GEN_REVIEWING} 是 ⑫⑬ 打回的唯一出边，手写清单漏一条就把功能挡死。
     * 同理，允许来源列表也从流转表里现算，不写死常量。</p>
     *
     * @param forceStageGate 显式强制通道：{@code true} 时跳过门禁，但会在审计与任务行上留痕。
     *                       默认 {@code false}，见 {@link StageEntry#bypassed()}。
     */
    public synchronized StageEntry ensureCodeGenReviewing(Requirement requirement, Long actorId, String actorName,
                                                          boolean forceStageGate) {
        RequirementStatus from = requirement.getStatus();

        // 幂等重入：已经在 ⑤ 里，重复发起不该被自己的门禁挡住。
        if (from == RequirementStatus.CODE_GEN_REVIEWING) {
            return StageEntry.idempotent(requirement, from);
        }

        if (canTransition(from, RequirementStatus.CODE_GEN_REVIEWING)) {
            Requirement advanced = transition(requirement, RequirementStatus.CODE_GEN_REVIEWING,
                    actorId, actorName, "AUTO_ADVANCE", "进入⑤代码生成+评审阶段");
            return StageEntry.advanced(advanced, from);
        }

        if (!forceStageGate) {
            throw BusinessException.conflict(illegalEntryMessage(from));
        }

        // 强制通道：状态照常推进，但把「跳过了 ④ 确认」这件事落到可查处。
        requirement.setStatus(RequirementStatus.CODE_GEN_REVIEWING);
        requirement.setUpdatedAt(Instant.now());
        requirementRepository.save(requirement);
        auditLogService.log(requirement.getId(), actorId, actorName, "CODEGEN_STAGE_GATE_BYPASSED",
                from.name(), RequirementStatus.CODE_GEN_REVIEWING.name(),
                Map.of("reason", "显式强制通道，跳过前置状态门禁",
                        "from", from.name(), "fromLabel", from.getLabel(),
                        "note", "本次未经过 ④ 特性故事确认等前置卡点，由操作人显式选择跳过"));
        return StageEntry.bypassed(requirement, from);
    }

    /**
     * 门禁拒绝时的错误消息：一次说清四件事，用户看完就知道下一步做什么。
     *
     * <p>只说「非法状态流转」是不够的——用户既不知道卡在哪，也不知道允许从哪进，
     * 更不知道确需跳过时该动哪个开关，只能去问人。</p>
     *
     * <p><b>为什么第四件事（强制通道的边界）不能省</b>：这道门禁只卡「状态」，而 ⑤ 前面
     * 还有第二道闸门（④ 的故事确认）。只承诺 {@code forceStageGate=true} 能过，用户照着做了，
     * 转身撞上第二道 409 —— 他不会认为「那是另一道门」，只会认为这个开关坏了，下次连试都不试。
     * 一句「不代替 ④」把两道门的分工当场讲清，代价是一句话，收益是用户不再把正常拦截当成故障。</p>
     */
    private String illegalEntryMessage(RequirementStatus from) {
        List<String> allowed = allowedEntryStatuses().stream()
                .map(s -> s.getLabel() + "(" + s.name() + ")")
                .toList();
        return "当前需求处于「" + from.getLabel() + "」(" + from.name()
                + ")，不能发起代码生成。允许的来源状态：" + String.join("、", allowed)
                + "。请先完成对应的前置确认；确需跳过卡点时，用显式强制通道"
                + "（请求体 forceStageGate=true），本次会留痕以便事后追溯。"
                + "注意：强制通道只跳过这道「状态」卡点，不代替 ④ 的特性故事确认——"
                + "两者都缺时，绕过本道门禁后仍会在发起 ⑤ 时被要求先完成故事拆分与确认。";
    }

    /**
     * 允许进入 ⑤ 的来源状态集合——<b>从流转表现算，不写死</b>。
     *
     * <p>写死一份清单就会出现「状态机加了边、门禁没跟着加」的漂移，而漂移的后果是把
     * 合法功能挡死。顺序按枚举声明序，只为了让错误消息稳定、不随 {@code EnumSet} 迭代顺序变。</p>
     */
    public List<RequirementStatus> allowedEntryStatuses() {
        return Arrays.stream(RequirementStatus.values())
                .filter(s -> s != RequirementStatus.CODE_GEN_REVIEWING)
                .filter(s -> canTransition(s, RequirementStatus.CODE_GEN_REVIEWING))
                .toList();
    }

    /**
     * 进入 ⑤ 的结果。
     *
     * <p><b>为什么要返回对象而不是原来那个裸 {@code Requirement}</b>：改造前调用方拿到的
     * 永远是同一个对象，无法区分「真的推进了」「本来就是同态重入」「强制跳过」。而这三者在
     * 页面上要显示成三句不同的话，任务行上也要记成不同的痕迹。</p>
     *
     * @param requirement 最新的需求（状态已变更）
     * @param from        进入前的状态
     * @param outcome     本次属于三种情形中的哪一种
     */
    public record StageEntry(Requirement requirement, RequirementStatus from, Outcome outcome) {

        /** 三种情形。 */
        public enum Outcome {
            /** 正常推进：来源状态合法。 */
            ADVANCED,
            /** 幂等重入：本来就在 ⑤ 里。 */
            IDEMPOTENT,
            /** 强制跳过：来源状态不合法，但操作人显式要求跳过。 */
            BYPASSED
        }

        static StageEntry advanced(Requirement r, RequirementStatus from) {
            return new StageEntry(r, from, Outcome.ADVANCED);
        }

        static StageEntry idempotent(Requirement r, RequirementStatus from) {
            return new StageEntry(r, from, Outcome.IDEMPOTENT);
        }

        static StageEntry bypassed(Requirement r, RequirementStatus from) {
            return new StageEntry(r, from, Outcome.BYPASSED);
        }

        public boolean advanced() {
            return outcome == Outcome.ADVANCED;
        }

        public boolean bypassed() {
            return outcome == Outcome.BYPASSED;
        }
    }

    /**
     * 状态流转（唯一入口）。守卫校验不通过抛 409。
     *
     * @param requirement 需求实体
     * @param to          目标状态
     * @param actorId     操作人 ID（AI 自动流转传 null）
     * @param actorName   操作人姓名（AI 自动流转传 "AI"）
     * @param action      审计动作
     * @param detail      审计明细
     */
    public synchronized Requirement transition(Requirement requirement, RequirementStatus to,
                                               Long actorId, String actorName, String action, Object detail) {
        RequirementStatus from = requirement.getStatus();
        if (!canTransition(from, to)) {
            throw BusinessException.conflict(
                    "非法状态流转：" + from.getLabel() + " → " + to.getLabel());
        }
        // 【T08】认领门禁：仅在「进入 8 阶段⑥ UNIT_TEST_VERIFY（UNIT_TEST_VERIFYING）」前校验，
        // 该需求所有涉及仓库任务 claimed=true 方放行（07 §18.5 / §16.7.2）；不影响其他 transition。
        if (to == RequirementStatus.UNIT_TEST_VERIFYING) {
            claimGate.assertClaimable(requirement.getId());
        }
        requirement.setStatus(to);
        requirement.setUpdatedAt(Instant.now());
        requirementRepository.save(requirement);
        auditLogService.log(requirement.getId(), actorId, actorName, action,
                from.name(), to.name(), detail);
        return requirement;
    }
}
