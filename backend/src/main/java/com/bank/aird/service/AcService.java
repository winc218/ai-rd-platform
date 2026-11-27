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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

        // 已验收的 AC 不允许直接再验收：否则 accept_round 加一，而上一轮的依据既没作废、
        // 也不属于当前轮 —— 变成一批"既未失效也不生效"的孤儿行，审计时没人答得出它算不算。
        // ★ 作用域只在这一段（门禁开启）：关闭态的 accept 改造前就是幂等的（再点一次只刷新
        //   acceptedBy/acceptedAt），加 409 就是行为变更，「关掉就是老系统」当场破。
        //   而且关闭态没有依据行，不存在孤儿问题。
        if (ac.getAcceptedAt() != null) {
            throw BusinessException.conflict("该验收条件已验收，如需重新验收请先取消验收");
        }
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
     * 补挂依据（{@code PUT /acs/{id}/bases}）：只追加到<b>当前轮</b>，不允许改既有行。
     *
     * <p><b>守卫顺序是语义，不是风格：最外层的原因先说</b>（lead 裁决）。</p>
     * <ol>
     *   <li><b>门禁关闭 → 400（第一道）</b>：关闭态下这套数据在本部署里根本不存在
     *       （{@code GET /acs/{id}/bases} 404、{@code /acceptance-summary} 404）。
     *       对一个不存在的资源做写入，正确答案是"不适用"，<b>与该 AC 是什么状态无关</b>。
     *       若让"未验收"排在前面，用户会先被告知"未验收的 AC 没有依据可挂"→ 去验收一遍 →
     *       再点补挂 → 才被告知"门禁未启用"：<b>试两次才知道根因是配置</b>。
     *       一个错误答案只该有一个原因，而且应该是最外层的原因。</li>
     *   <li>AC 已验收，否则 409；</li>
     *   <li><b>该次验收必须发生在开启状态</b>（{@code gate_at_accept == GATE_ON}），否则 409。</li>
     * </ol>
     *
     * <p><b>第三道不是"防误操作"，是"防绕过门禁"</b>：{@code classify} 的数据里，关闭期完成的验收是 E 态
     * （不满足门禁）。若允许给它补挂依据，"有依据 → C 态"就会成立，一次补挂把历史验收洗白、
     * 让 §5.5 要求的"必须重新验收"失效。这是两层防线的<b>第一层</b>（写入口）；
     * 第二层在 {@code AcAcceptanceStates.classify} 里——它先按 {@code gate_at_accept} 分流，
     * 即使数据被绕过写路径改出来，E 仍是 E。</p>
     *
     * @param acId       AC 主键
     * @param operatorId 操作人
     * @param inputs     依据清单
     * @return 该 AC（调用方再取 VO）
     */
    @Transactional
    public AcceptanceCriteria appendBasis(Long acId, Long operatorId, List<BasisInput> inputs) {
        if (!acceptanceConfig.isGateEnabled()) {
            // 第一道：关闭态这套数据不存在，写入一律"不适用"。不看 AC 状态（见方法注释）
            throw BusinessException.badRequest("门禁未启用时不采集验收依据"
                    + "（app.acceptance.gate.enabled=false）；如需采集请先开启");
        }
        AcceptanceCriteria ac = getOrThrow(acId);
        if (ac.getAcceptedAt() == null) {
            throw BusinessException.conflict("未验收的 AC 没有依据可挂");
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
        return toVOs(List.of(ac)).get(0);
    }

    /**
     * 一批 AC 的展示对象（{@code GET /user-stories/{id}/acs} 的响应元素）。
     *
     * <p><b>形状随开关变化（lead 最终裁决）</b>：</p>
     * <ul>
     *   <li><b>关闭态：恰好 12 个键</b>，与改造前逐字段相同——这是"关掉就是老系统"的硬要求
     *       （本仓无全局 {@code NON_NULL}、零 {@code @JsonInclude}，多一个 {@code put}
     *       响应就多一个字段，D0 的"key 集合逐字段相等"当场破）。</li>
     *   <li><b>开启态：12 + 4</b>（{@code acceptanceState} / {@code acceptanceStateLabel} /
     *       {@code basisCount} / {@code pendingReason}）。</li>
     * </ul>
     *
     * <p><b>为什么 {@code acceptanceStateLabel} 必须有</b>：与既有的 {@code status} → {@code statusLabel}
     * 完全同构——同一层的东西长得一样。若不给，前端只能自己把枚举名映射成中文，
     * 等于把状态文案搬进 {@code .tsx}（本仓前端零测试，任何落在组件里的文案都等于没有断言），
     * 以后改文案还要改代码。</p>
     *
     * <p><b>标签与原因的分工</b>：{@code acceptanceStateLabel} 说"现在是什么状态"（六态都有值），
     * {@code pendingReason} 说"你该做什么"（null ⟺ C/D，即已满足门禁）。C 态有标签、无原因，这是对的。</p>
     *
     * <p><b>为什么是条件扩展而不是"依据另走独立端点"</b>：迭代详情一屏 10 个故事 × 5 条 AC，
     * 独立取数就是 50 次请求。条件扩展额外请求为 0，且关闭态能做到字节级零漂移。</p>
     *
     * <p>{@code pendingReason} 的 null 语义是"没有待办"（{@code gateSatisfied} 的 C/D 两态）；
     * 非 null 时它就是那句可执行的说明，前端直接渲染，不在 .tsx 里重写。</p>
     *
     * @param acs 一批 AC（可以跨故事）
     * @return 与入参同序的 VO 列表
     */
    public List<Map<String, Object>> toVOs(List<AcceptanceCriteria> acs) {
        if (acs == null || acs.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>(acs.size());
        if (!acceptanceConfig.isGateEnabled()) {
            // 关闭态：12 键，一个不多；除主键外不发任何查询（依据、事实一概不碰）
            for (AcceptanceCriteria ac : acs) {
                result.add(legacyVO(ac));
            }
            return result;
        }
        Map<Long, Integer> activeCounts = acBasisService.activeCounts(acs);
        for (AcceptanceCriteria ac : acs) {
            Map<String, Object> vo = legacyVO(ac);
            int basisCount = activeCounts.getOrDefault(ac.getId(), 0);
            AcAcceptanceState state = AcAcceptanceStates.classify(
                    ac.getStatus(),
                    ac.getAcceptedAt(),
                    ac.getAcceptRound(),
                    basisCount,
                    ac.getExemptAt(),
                    ac.getGateAtAccept());
            vo.put("acceptanceState", state.name());
            vo.put("acceptanceStateLabel", state.getLabel());
            vo.put("basisCount", basisCount);
            vo.put("pendingReason",
                    AcAcceptanceStates.gateSatisfied(state) ? null : state.getStatement());
            result.add(vo);
        }
        return result;
    }

    /**
     * 单条 AC 的依据明细（{@code GET /acs/{id}/bases}）：抽屉里展示依据行、选依据时用。
     *
     * <p><b>关闭态 404</b>，与 {@code /acceptance-summary} 同口径：语义是"这套数据在本部署里不存在"，
     * 不是"这条 AC 查不到"。两个 404 的文案必须能区分开，否则排障时分不清是没开开关还是 id 错了。</p>
     *
     * @param acId          AC 主键
     * @param includeVoided true = 连作废行一并返回（审计对照）
     * @return 依据明细（无依据为 []）
     */
    public List<AcBasisVO> listBases(Long acId, boolean includeVoided) {
        if (!acceptanceConfig.isGateEnabled()) {
            throw BusinessException.notFound(
                    "验收核验未启用（app.acceptance.gate.enabled=false），本接口不提供数据");
        }
        AcceptanceCriteria ac = getOrThrow(acId);
        Long requirementId = userStoryRepository.findById(ac.getUserStoryId())
                .map(UserStory::getRequirementId).orElse(null);
        return acBasisService.toVOs(List.of(ac), requirementId, includeVoided)
                .getOrDefault(acId, List.of());
    }

    /**
     * 改造前那 12 个键（<b>顺序与值都必须一模一样</b>，顺序变了会让前端的字段序断言/快照对比失准）。
     */
    private Map<String, Object> legacyVO(AcceptanceCriteria ac) {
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
        return vo;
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
