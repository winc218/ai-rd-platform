package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.config.AcceptanceConfig;
import com.bank.aird.dto.acceptance.AcBasisVO;
import com.bank.aird.dto.acceptance.AcDeclaration;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcAcceptanceState;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.AcceptGateState;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.acceptance.AcAcceptanceStates;
import com.bank.aird.service.acceptance.AcBasisService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * AC 服务：结构化生成 / 计划会澄清确认（两态）/ 演示会验收确认（独立记录，不改澄清态）
 * / 验收依据挂载 / 撤销验收（按轮作废）。
 *
 * <h3>零漂移约束（lead 裁决 B）</h3>
 * <p>核验开关关闭时，{@link #accept(Long, Long)} 的行为与升级前<b>逐字一致</b>：
 * 写 acceptedBy/acceptedAt、不改澄清态、不产生依据。仅有的差别是两个新增可空列的写入
 * （{@code accept_round=1}、{@code gate_at_accept=GATE_OFF}），它们不改变任何既有响应字段。</p>
 *
 * <h3>为什么"未表态"是 400 而不是 409</h3>
 * <p>409 在本仓语义是"当前状态不允许这个动作"；这里是"请求本身不完整"（先例
 * {@code StageConfirmService} 的必填校验）。用 409 会让人以为"再点一次可能就好了"。</p>
 *
 * <h3>为什么关闭态带表态也是 400</h3>
 * <p>静默忽略会让人以为依据存下来了——那比报错更糟。</p>
 */
@Service
public class AcService {

    /** 免证理由的占位符黑名单（PRD §4.1 明文：不得用这些词代替真实理由）。 */
    private static final Set<String> EXEMPT_PLACEHOLDERS =
            Set.of("无", "/", "-", "n/a", "na", "n.a.", "无。");

    private static final int MAX_EXEMPT_REASON_LENGTH = 512;

    private final AcceptanceCriteriaRepository acRepository;
    private final UserStoryRepository userStoryRepository;
    private final UserService userService;
    private final IdGenerator idGenerator;
    private final AcBasisService acBasisService;
    private final AcceptanceConfig acceptanceConfig;
    private final AuditLogService auditLogService;

    public AcService(AcceptanceCriteriaRepository acRepository,
                     UserStoryRepository userStoryRepository,
                     UserService userService,
                     IdGenerator idGenerator,
                     AcBasisService acBasisService,
                     AcceptanceConfig acceptanceConfig,
                     AuditLogService auditLogService) {
        this.acRepository = acRepository;
        this.userStoryRepository = userStoryRepository;
        this.userService = userService;
        this.idGenerator = idGenerator;
        this.acBasisService = acBasisService;
        this.acceptanceConfig = acceptanceConfig;
        this.auditLogService = auditLogService;
    }

    /** AI 生成结构化 AC（随用户故事生成）。 */
    @Transactional
    public void generateForStory(UserStory story, List<String> contents) {
        int seq = 1;
        for (String content : contents) {
            AcceptanceCriteria ac = new AcceptanceCriteria();
            ac.setId(idGenerator.nextId());
            ac.setUserStoryId(story.getId());
            ac.setCode("AC-" + story.getCode() + "-" + String.format("%02d", seq++));
            ac.setContent(content);
            ac.setStatus(AcStatus.NOT_CLARIFIED);
            ac.setCreatedAt(Instant.now());
            ac.setUpdatedAt(Instant.now());
            acRepository.save(ac);
        }
        // 同步概览摘要
        story.setAcceptanceCriteria(String.join("；", contents));
        userStoryRepository.save(story);
    }

    public List<AcceptanceCriteria> listByStory(Long storyId) {
        return acRepository.findByUserStoryIdOrderByCodeAsc(storyId);
    }

    /** 澄清确认（计划会，需求详情内）：两态切换。 */
    @Transactional
    public AcceptanceCriteria clarify(Long acId, boolean clarified, Long operatorId) {
        AcceptanceCriteria ac = getOrThrow(acId);
        ac.setStatus(clarified ? AcStatus.CLARIFIED : AcStatus.NOT_CLARIFIED);
        ac.setClarifiedBy(clarified ? operatorId : null);
        ac.setClarifiedAt(clarified ? Instant.now() : null);
        ac.setUpdatedAt(Instant.now());
        return acRepository.save(ac);
    }

    /** 编辑 AC 内容（计划会澄清修改）。 */
    @Transactional
    public AcceptanceCriteria updateContent(Long acId, String content) {
        AcceptanceCriteria ac = getOrThrow(acId);
        ac.setContent(content);
        ac.setUpdatedAt(Instant.now());
        return acRepository.save(ac);
    }

    /**
     * 验收确认（旧签名：不带表态）。
     *
     * <p>保留它是为了让既有调用点与既有断言零改动。门禁开启时它会因"未表态"被 400 拒绝——
     * 这正是设计要求的：开启后不接受"不表态的验收"。</p>
     */
    @Transactional
    public AcceptanceCriteria accept(Long acId, Long operatorId) {
        return accept(acId, operatorId, null);
    }

    /**
     * 验收确认（演示会，迭代故事清单内）：独立记录 acceptedBy/acceptedAt，不改变澄清状态。
     *
     * <p>前提：故事下所有 AC 均已澄清（未全澄清时前端置灰，后端同样校验）。</p>
     *
     * <p>门禁开启时<b>必须表态</b>：① 挂至少一条依据，或 ② 声明免证并填理由。两者必须恰好一类。</p>
     *
     * @param acId        AC 主键
     * @param operatorId  操作人
     * @param declaration 表态（可为 null / 空 body：门禁关闭时就是"没表态"，门禁开启时是 400）
     * @return 落库后的 AC
     */
    @Transactional
    public AcceptanceCriteria accept(Long acId, Long operatorId, AcDeclaration declaration) {
        AcceptanceCriteria ac = getOrThrow(acId);
        long total = acRepository.countByUserStoryId(ac.getUserStoryId());
        long clarified = acRepository.countByUserStoryIdAndStatus(ac.getUserStoryId(), AcStatus.CLARIFIED);
        if (total == 0 || clarified < total) {
            throw BusinessException.conflict("该故事下尚有 AC 未完成澄清确认，不可验收");
        }

        Instant now = Instant.now();
        UserStory story = userStoryRepository.findById(ac.getUserStoryId()).orElse(null);
        Long requirementId = story == null ? null : story.getRequirementId();
        boolean declares = declaration != null && declaration.hasAnyDeclaration();

        if (!acceptanceConfig.isGateEnabled()) {
            if (declares) {
                throw BusinessException.badRequest("门禁未启用时不采集验收依据"
                        + "（app.acceptance.gate.enabled=false）；如需采集请先开启");
            }
            int round = nextRound(ac);
            ac.setAcceptedBy(operatorId);
            ac.setAcceptedAt(now);
            ac.setAcceptRound(round);
            ac.setGateAtAccept(AcceptGateState.GATE_OFF);
            clearExemptDeclaration(ac);
            ac.setUpdatedAt(now);
            return acRepository.save(ac);
        }

        boolean hasBasis = declaration != null && declaration.basis() != null && !declaration.basis().isEmpty();
        boolean hasExempt = declaration != null && declaration.exempt() != null;
        if (hasBasis && hasExempt) {
            throw BusinessException.badRequest("挂依据与声明免证只能二选一");
        }
        if (!hasBasis && !hasExempt) {
            throw BusinessException.badRequest("门禁已启用（app.acceptance.gate.enabled=true），"
                    + "验收必须表态：①挂至少一条验收依据，或 ②声明本条不需要依据并填写理由");
        }

        int round = nextRound(ac);
        if (hasBasis) {
            acBasisService.append(acId, round, declaration.basis(), operatorId, requirementId);
            clearExemptDeclaration(ac);
        } else {
            String reason = requireExemptReason(declaration.exempt().reason());
            ac.setExemptReason(reason);
            ac.setExemptBy(operatorId);
            ac.setExemptAt(now);
        }
        ac.setAcceptedBy(operatorId);
        ac.setAcceptedAt(now);
        ac.setAcceptRound(round);
        ac.setGateAtAccept(AcceptGateState.GATE_ON);
        ac.setUpdatedAt(now);
        AcceptanceCriteria saved = acRepository.save(ac);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("acId", acId);
        detail.put("acCode", ac.getCode());
        detail.put("storyId", ac.getUserStoryId());
        detail.put("acceptRound", round);
        detail.put("gateAtAccept", AcceptGateState.GATE_ON.name());
        if (hasBasis) {
            List<BasisInput> inputs = declaration.basis();
            long factual = inputs.stream()
                    .filter(input -> input != null && input.factId() != null).count();
            detail.put("basisCount", inputs.size());
            detail.put("factualBasisCount", factual);
            detail.put("manualBasisCount", inputs.size() - factual);
        } else {
            detail.put("exemptReason", saved.getExemptReason());
        }
        audit(requirementId, operatorId, hasBasis ? "AC_ACCEPT" : "AC_EXEMPT", detail);
        return saved;
    }

    /**
     * 补挂依据（{@code PUT /acs/{id}/basis}）：只追加到<b>当前轮</b>，不允许改既有行。
     *
     * <p>两道前置（比设计的 §4.4 多第二道，理由是它挡的是一个真实的口子）：</p>
     * <ol>
     *   <li>AC 已验收，否则 409；</li>
     *   <li><b>门禁必须开启且该次验收发生在开启状态</b>（{@code gate_at_accept == GATE_ON}），否则拒绝。
     *       若不拦，就可以给"核验未启用期间完成的验收"（E 态）补挂依据，把它变成 C 态，
     *       于是 §5.5 要求的"必须重新验收"被绕过——依据本来是给那一轮验收留的证据，
     *       而那一轮验收发生时机制还不存在。</li>
     * </ol>
     *
     * @param acId       AC 主键
     * @param operatorId 操作人
     * @param inputs     依据清单
     * @return 该 AC（调用方再取 VO）
     */
    @Transactional
    public AcceptanceCriteria appendBasis(Long acId, Long operatorId, List<BasisInput> inputs) {
        AcceptanceCriteria ac = getOrThrow(acId);
        if (ac.getAcceptedAt() == null) {
            throw BusinessException.conflict("未验收的 AC 没有依据可挂");
        }
        if (!acceptanceConfig.isGateEnabled()) {
            throw BusinessException.badRequest("门禁未启用时不采集验收依据"
                    + "（app.acceptance.gate.enabled=false）；如需采集请先开启");
        }
        if (ac.getGateAtAccept() != AcceptGateState.GATE_ON) {
            throw BusinessException.conflict("该次验收不是在本核验启用期间完成的（gateAtAccept="
                    + (ac.getGateAtAccept() == null ? "null" : ac.getGateAtAccept().name())
                    + "），不能补挂依据；请重新验收并同时挂依据");
        }
        UserStory story = userStoryRepository.findById(ac.getUserStoryId()).orElse(null);
        Long requirementId = story == null ? null : story.getRequirementId();
        int appended = acBasisService.append(acId, ac.getAcceptRound(), inputs, operatorId, requirementId).size();
        ac.setUpdatedAt(Instant.now());
        AcceptanceCriteria saved = acRepository.save(ac);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("acId", acId);
        detail.put("acCode", ac.getCode());
        detail.put("acceptRound", ac.getAcceptRound());
        detail.put("appendedBasisCount", appended);
        audit(requirementId, operatorId, "AC_BASIS_APPEND", detail);
        return saved;
    }

    /**
     * 取消验收确认（误操作回退，仍不改澄清态）。
     *
     * <p>旧签名：不写人。保留以兼容既有调用点；审计只在新签名里写。</p>
     */
    @Transactional
    public AcceptanceCriteria unaccept(Long acId) {
        return unaccept(acId, null);
    }

    /**
     * 取消验收确认：<b>只作废这一轮的依据</b>（行数不减），并清掉"验收动作的属性"。
     *
     * <p>{@code acceptRound} <b>不清零</b>：保留"曾经验收到第几轮"这个事实，界面与排障都要它；
     * 再次验收时 = 原值 + 1。</p>
     *
     * @param acId       AC 主键
     * @param operatorId 操作人（null = 旧调用路径，不写审计）
     * @return 落库后的 AC
     */
    @Transactional
    public AcceptanceCriteria unaccept(Long acId, Long operatorId) {
        AcceptanceCriteria ac = getOrThrow(acId);
        int voided = acBasisService.voidRound(acId, ac.getAcceptRound());
        ac.setAcceptedBy(null);
        ac.setAcceptedAt(null);
        // 验收动作的属性随撤销一并清空；acceptRound 保留（见方法注释）
        ac.setGateAtAccept(null);
        clearExemptDeclaration(ac);
        ac.setUpdatedAt(Instant.now());
        AcceptanceCriteria saved = acRepository.save(ac);

        if (operatorId != null && acceptanceConfig.isGateEnabled()) {
            Long requirementId = userStoryRepository.findById(ac.getUserStoryId())
                    .map(UserStory::getRequirementId).orElse(null);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("acId", acId);
            detail.put("acCode", ac.getCode());
            detail.put("acceptRound", ac.getAcceptRound());
            detail.put("voidedBasisCount", voided);
            audit(requirementId, operatorId, "AC_UNACCEPT", detail);
        }
        return saved;
    }

    public AcceptanceCriteria getOrThrow(Long id) {
        return acRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("AC 不存在: " + id));
    }

    /** 单条 AC 的展示对象（既有调用点零改动：内部走批量实现）。 */
    public Map<String, Object> toVO(AcceptanceCriteria ac) {
        return toVOs(List.of(ac), false).get(0);
    }

    /** 一批 AC 的展示对象（默认只带当前轮有效依据）。 */
    public List<Map<String, Object>> toVOs(List<AcceptanceCriteria> acs) {
        return toVOs(acs, false);
    }

    /**
     * 一批 AC 的展示对象（{@code GET /user-stories/{id}/acs} 的响应元素）。设计 §4.7。
     *
     * <p><b>这是 additive 的接口变更</b>：关闭态也返回新字段。理由是前端要靠
     * {@code gateAtAccept is null} 与 {@code GATE_OFF} 的差别渲染"机制启用前"与
     * "未启用期间完成"两种文案——后端不给，前端就只能猜（设计 §10.2 已记入待确认项）。</p>
     *
     * @param acs           一批 AC（可以跨故事）
     * @param includeVoided true = 依据里连作废行一并返回（审计对照）
     * @return 与入参同序的 VO 列表
     */
    public List<Map<String, Object>> toVOs(List<AcceptanceCriteria> acs, boolean includeVoided) {
        if (acs == null || acs.isEmpty()) {
            return List.of();
        }
        Set<Long> storyIds = new LinkedHashSet<>();
        for (AcceptanceCriteria ac : acs) {
            storyIds.add(ac.getUserStoryId());
        }
        Map<Long, UserStory> storyById = new LinkedHashMap<>();
        for (UserStory story : userStoryRepository.findAllById(storyIds)) {
            storyById.put(story.getId(), story);
        }

        // 按需求分组取依据：不同故事的 AC 可能属于不同需求（详情页一次拉多个特性时会这样）
        Map<Long, List<AcceptanceCriteria>> byRequirement = new LinkedHashMap<>();
        for (AcceptanceCriteria ac : acs) {
            UserStory story = storyById.get(ac.getUserStoryId());
            Long requirementId = story == null ? null : story.getRequirementId();
            byRequirement.computeIfAbsent(requirementId, key -> new ArrayList<>()).add(ac);
        }
        Map<Long, List<AcBasisVO>> basisByAc = new LinkedHashMap<>();
        for (Map.Entry<Long, List<AcceptanceCriteria>> entry : byRequirement.entrySet()) {
            basisByAc.putAll(acBasisService.toVOs(entry.getValue(), entry.getKey(), includeVoided));
        }

        Map<Long, Boolean> storyAllClarified = new LinkedHashMap<>();
        List<Map<String, Object>> result = new ArrayList<>(acs.size());
        for (AcceptanceCriteria ac : acs) {
            UserStory story = storyById.get(ac.getUserStoryId());
            List<AcBasisVO> basis = basisByAc.getOrDefault(ac.getId(), List.of());
            AcAcceptanceState state = AcAcceptanceStates.classify(
                    ac.getStatus(),
                    ac.getAcceptedAt(),
                    ac.getAcceptRound(),
                    currentRoundActiveCount(basis, ac.getAcceptRound()),
                    ac.getExemptAt(),
                    ac.getGateAtAccept());

            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("id", ac.getId());
            vo.put("userStoryId", ac.getUserStoryId());
            vo.put("code", ac.getCode());
            vo.put("content", ac.getContent());
            vo.put("status", ac.getStatus());
            vo.put("statusLabel", ac.getStatus().getLabel());
            vo.put("clarifiedBy", ac.getClarifiedBy());
            vo.put("clarifiedByName", userService.nameOf(ac.getClarifiedBy()));
            vo.put("clarifiedAt", ac.getClarifiedAt());
            vo.put("acceptedBy", ac.getAcceptedBy());
            vo.put("acceptedByName", userService.nameOf(ac.getAcceptedBy()));
            vo.put("acceptedAt", ac.getAcceptedAt());
            // ---------- V45 新增（additive） ----------
            vo.put("acceptRound", ac.getAcceptRound());
            vo.put("gateAtAccept", ac.getGateAtAccept());
            vo.put("gateAtAcceptLabel", ac.getGateAtAccept() == null ? null : ac.getGateAtAccept().getLabel());
            vo.put("exemptReason", ac.getExemptReason());
            vo.put("exemptBy", ac.getExemptBy());
            vo.put("exemptByName", userService.nameOf(ac.getExemptBy()));
            vo.put("exemptAt", ac.getExemptAt());
            vo.put("state", state.name());
            vo.put("stateLabel", state.getLabel());
            vo.put("stateStatement", state.getStatement());
            vo.put("gateSatisfied", AcAcceptanceStates.gateSatisfied(state));
            vo.put("needsReaccept", state == AcAcceptanceState.E_ACCEPTED_GATE_OFF
                    || state == AcAcceptanceState.F_ACCEPTED_BEFORE_MECHANISM);
            boolean activeVersion = story == null || story.isActiveVersion();
            vo.put("canClarify", activeVersion);
            vo.put("canAccept", activeVersion && story != null
                    && storyAllClarified.computeIfAbsent(story.getId(), this::isAllAcClarified));
            vo.put("canAttachBasis", ac.getAcceptedAt() != null
                    && ac.getGateAtAccept() == AcceptGateState.GATE_ON);
            vo.put("basis", basis);
            result.add(vo);
        }
        return result;
    }

    /** 故事是否全部澄清（与 {@link UserStoryService#isAllAcClarified} 同口径）。 */
    private boolean isAllAcClarified(Long storyId) {
        long total = acRepository.countByUserStoryId(storyId);
        if (total == 0) {
            return false;
        }
        return acRepository.countByUserStoryIdAndStatus(storyId, AcStatus.CLARIFIED) == total;
    }

    /**
     * 当前轮的有效依据条数（判定 C 态的唯一输入）。
     *
     * <p>为什么不用 {@code basis.size()}：{@code includeVoided=true} 时列表里混着上一轮的作废行，
     * 直接数会把"已撤销的验收"算成"有依据"。</p>
     */
    private static int currentRoundActiveCount(Collection<AcBasisVO> basis, Integer acceptRound) {
        if (basis == null || basis.isEmpty() || acceptRound == null) {
            return 0;
        }
        int count = 0;
        for (AcBasisVO vo : basis) {
            if (vo.voidedByUnaccept()) {
                continue;
            }
            if (Objects.equals(acceptRound, vo.acceptRound())) {
                count++;
            }
        }
        return count;
    }

    private static int nextRound(AcceptanceCriteria ac) {
        return ac.getAcceptRound() == null ? 1 : ac.getAcceptRound() + 1;
    }

    private static void clearExemptDeclaration(AcceptanceCriteria ac) {
        ac.setExemptReason(null);
        ac.setExemptBy(null);
        ac.setExemptAt(null);
    }

    /**
     * 免证理由校验（PRD §4.1）：trim 非空、≤512、不得是占位符。
     *
     * <p>占位符黑名单是产品明确要求的——"无"这三个字一旦成为合法理由，
     * D 态就退化成"点一下就过"，免证声明也就没有存在意义。</p>
     */
    static String requireExemptReason(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw BusinessException.badRequest("声明免证必须填写理由（不能为空）");
        }
        String reason = raw.trim();
        if (reason.length() > MAX_EXEMPT_REASON_LENGTH) {
            throw BusinessException.badRequest("免证理由过长（上限 " + MAX_EXEMPT_REASON_LENGTH + " 字）");
        }
        if (EXEMPT_PLACEHOLDERS.contains(reason.toLowerCase(Locale.ROOT))) {
            throw BusinessException.badRequest("免证理由不能是占位符（" + reason
                    + "）；请写清本条为什么不需要验收依据");
        }
        return reason;
    }

    /** 写一条审计（只在核验开启时调用：关闭态不产生任何新的审计行，保持零漂移）。 */
    private void audit(Long requirementId, Long operatorId, String action, Map<String, Object> detail) {
        auditLogService.log(requirementId, operatorId, userService.nameOf(operatorId), action, null, null, detail);
    }
}
