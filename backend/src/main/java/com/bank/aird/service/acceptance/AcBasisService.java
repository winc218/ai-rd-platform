package com.bank.aird.service.acceptance;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.acceptance.AcBasisVO;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.entity.AcceptanceBasis;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.enums.BasisKind;
import com.bank.aird.enums.BasisState;
import com.bank.aird.repository.AcceptanceBasisRepository;
import com.bank.aird.service.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 验收依据的读写（<b>只追加 + 按轮作废 + 只读展示</b>）。
 *
 * <h3>三条纪律（改这段代码前先读）</h3>
 * <ol>
 *   <li><b>没有"修改依据"的方法，也没有任何接口能改既有行</b>（{@code PUT /basis} 无 {@code basisId} 入参，
 *       从签名上就改不了）。唯一会改行的地方是 {@link #voidRound} 打的失效标记——
 *       它只写 {@code voided_by_unaccept / voided_at} 两列。</li>
 *   <li><b>撤销只作废"这一轮"</b>：{@code voidRound(acId, round)} 的 {@code round} 条件不是优化，
 *       是"撤销→重验收不会把上一轮的作废依据算回来"的全部实现。写成"作废该 AC 全部未作废行"
 *       在当前调用顺序下结果相同，但那是靠巧合。</li>
 *   <li><b>行数只增不减</b>：所有"清理"都只发生在删故事/清需求这类级联场景（{@link #deleteByAcIds}），
 *       撤销验收<b>不删行</b>。</li>
 * </ol>
 */
@Service
public class AcBasisService {

    /** 一次请求最多挂多少条依据（代码级 sanity 上限，不是产品阈值）。 */
    public static final int MAX_BASIS_PER_REQUEST = 20;

    /** 人工声明正文上限（{@code statement} 是 TEXT，这里只是防"整篇文档粘贴"的 sanity 上限）。 */
    public static final int MAX_STATEMENT_LENGTH = 2000;

    /** {@code ref_text} 的库侧长度上限。 */
    public static final int MAX_REF_TEXT_LENGTH = 256;

    private final AcceptanceBasisRepository basisRepository;
    private final BasisFacts basisFacts;
    private final IdGenerator idGenerator;
    private final UserService userService;

    public AcBasisService(AcceptanceBasisRepository basisRepository,
                          BasisFacts basisFacts,
                          IdGenerator idGenerator,
                          UserService userService) {
        this.basisRepository = basisRepository;
        this.basisFacts = basisFacts;
        this.idGenerator = idGenerator;
        this.userService = userService;
    }

    /**
     * 追加依据到指定轮次（挂载 / 补挂共用）。
     *
     * <p>序号取"该 AC 历史最大 seq + 1"，<b>作废行也占号</b>：作废行的 seq 被重用会让
     * "第 2 轮的第 1 条"与"第 1 轮的第 1 条"撞在一起，审计无法按序号指认。</p>
     *
     * @param acId          AC 主键
     * @param round         本轮轮次（调用方保证非 null：验收时 = 新轮次；补挂时 = 当前轮次）
     * @param inputs        依据清单（1..20 条，逐项校验）
     * @param operatorId    挂载人
     * @param requirementId 本 AC 所属需求（校验事实归属）
     * @return 落库后的行（按入参顺序）
     * @throws BusinessException 400：条数越界 / kind 非法 / 字段互斥被破坏 / 事实不存在或不属于本需求
     */
    @Transactional
    public List<AcceptanceBasis> append(Long acId, Integer round, List<BasisInput> inputs,
                                        Long operatorId, Long requirementId) {
        if (round == null) {
            throw BusinessException.conflict("该 AC 没有验收轮次，无法挂载依据（请先完成验收）");
        }
        List<BasisInput> normalized = validateInputs(inputs);
        int nextSeq = basisRepository.findFirstByAcIdOrderBySeqDesc(acId)
                .map(row -> row.getSeq() == null ? 1 : row.getSeq() + 1)
                .orElse(1);

        Instant now = Instant.now();
        List<AcceptanceBasis> rows = new ArrayList<>(normalized.size());
        for (BasisInput input : normalized) {
            BasisKind kind = BasisKind.parse(input.kind());
            AcceptanceBasis row = new AcceptanceBasis();
            row.setId(idGenerator.nextId());
            row.setAcId(acId);
            row.setAcceptRound(round);
            row.setSeq(nextSeq++);
            row.setKind(kind);
            if (kind.isFactual()) {
                row.setFactId(input.factId());
                row.setFactVerdictJson(basisFacts.snapshotFor(kind, input.factId(), requirementId));
                row.setStatement(null);
                row.setRefText(trimToNull(input.refText()));
            } else {
                row.setFactId(null);
                row.setFactVerdictJson(null);
                row.setStatement(input.statement().trim());
                row.setRefText(trimToNull(input.refText()));
            }
            row.setRecordedBy(operatorId);
            row.setRecordedAt(now);
            row.setVoidedByUnaccept(false);
            row.setVoidedAt(null);
            rows.add(row);
        }
        return basisRepository.saveAll(rows);
    }

    /**
     * 作废<b>某一轮</b>的全部未作废依据（撤销验收时调用）。
     *
     * @param acId  AC 主键
     * @param round 要作废的轮次（null = 从未验收过 → 没有可作废的行，返回 0）
     * @return 受影响行数（供审计的 {@code voidedBasisCount}）
     */
    @Transactional
    public int voidRound(Long acId, Integer round) {
        if (round == null) {
            return 0;
        }
        return basisRepository.voidRound(acId, round, Instant.now());
    }

    /**
     * 一批 AC 的"当前轮有效依据行"（{@code acId → 行}，按 seq 升序）。
     *
     * <p>口径与 {@link #toVOs} 完全一致：<b>当前轮 ∧ 未作废</b>。列表页只要条数、
     * 汇总页还要按 kind 拆"系统可核验 / 人工声明"，所以这里一次把行取回来，两个消费者共用。</p>
     *
     * @param acs 一批 AC
     * @return {@code acId → 依据行}；无依据的 AC 不出现在 Map 里
     */
    public Map<Long, List<AcceptanceBasis>> activeRows(Collection<AcceptanceCriteria> acs) {
        if (acs == null || acs.isEmpty()) {
            return Map.of();
        }
        Map<Long, Integer> roundByAcId = new LinkedHashMap<>();
        for (AcceptanceCriteria ac : acs) {
            roundByAcId.put(ac.getId(), ac.getAcceptRound());
        }
        Map<Long, List<AcceptanceBasis>> rows = new LinkedHashMap<>();
        for (AcceptanceBasis row : basisRepository
                .findByAcIdInAndVoidedByUnacceptFalseOrderByAcIdAscSeqAsc(roundByAcId.keySet())) {
            Integer currentRound = roundByAcId.get(row.getAcId());
            if (currentRound != null && currentRound.equals(row.getAcceptRound())) {
                rows.computeIfAbsent(row.getAcId(), key -> new ArrayList<>()).add(row);
            }
        }
        return rows;
    }

    /**
     * 一批 AC 的"当前有效依据条数"（{@code acId → count}）。
     *
     * <p>列表页只要这个数（判 C 态、显示"有依据 N 条"），不需要依据明细：
     * 走本方法可以避免为每一条 AC 组装 VO、解析事实快照、查事实表——那在"一次拉 50 条 AC"
     * 的列表上是几十倍的开销。</p>
     *
     * <p>它返回 0 的含义是"这一轮没有有效依据"，而不是"从来没挂过依据"
     * （作废行仍占号、仍可审计）。</p>
     *
     * @param acs 一批 AC
     * @return {@code acId → 条数}；无依据的 AC 不出现在 Map 里（调用方用 getOrDefault(…, 0)）
     */
    public Map<Long, Integer> activeCounts(Collection<AcceptanceCriteria> acs) {
        Map<Long, Integer> counts = new LinkedHashMap<>();
        activeRows(acs).forEach((acId, rows) -> counts.put(acId, rows.size()));
        return counts;
    }

    /**
     * 依据行的展示对象（按 AC 分组）。
     *
     * @param acs           一批 AC（同一需求）
     * @param requirementId 所属需求（渲染时复核事实归属）
     * @param includeVoided true = 连作废行一起返回（审计对照）；false = 只返回<b>当前轮未作废</b>的行
     * @return {@code acId → 依据 VO}，无依据的 AC 不出现在 Map 里
     */
    public Map<Long, List<AcBasisVO>> toVOs(Collection<AcceptanceCriteria> acs, Long requirementId,
                                            boolean includeVoided) {
        if (acs == null || acs.isEmpty()) {
            return Map.of();
        }
        Map<Long, AcceptanceCriteria> acById = new LinkedHashMap<>();
        for (AcceptanceCriteria ac : acs) {
            acById.put(ac.getId(), ac);
        }
        List<AcceptanceBasis> allRows = includeVoided
                ? basisRepository.findByAcIdInOrderByAcIdAscSeqAsc(acById.keySet())
                : basisRepository.findByAcIdInAndVoidedByUnacceptFalseOrderByAcIdAscSeqAsc(acById.keySet());

        // 当前轮过滤：非作废查询可能带回更早轮次的行（第 1 轮的行在第 2 轮验收后仍未作废时才会出现，
        // 正常情况下不会——但"当前有效依据"的定义写死在这里，而不是靠数据碰巧干净）。
        List<AcceptanceBasis> visible = new ArrayList<>(allRows.size());
        for (AcceptanceBasis row : allRows) {
            if (includeVoided) {
                visible.add(row);
                continue;
            }
            AcceptanceCriteria ac = acById.get(row.getAcId());
            if (ac != null && Objects.equals(ac.getAcceptRound(), row.getAcceptRound())) {
                visible.add(row);
            }
        }
        Map<Long, String> snapshots = basisFacts.currentSnapshots(visible, requirementId);

        Map<Long, List<AcBasisVO>> result = new LinkedHashMap<>();
        for (AcceptanceBasis row : visible) {
            result.computeIfAbsent(row.getAcId(), key -> new ArrayList<>()).add(toVO(row, snapshots));
        }
        return result;
    }

    /** 删故事 / 清需求的级联清理（否则依据成孤儿）。 */
    @Transactional
    public void deleteByAcIds(Collection<Long> acIds) {
        if (acIds == null || acIds.isEmpty()) {
            return;
        }
        basisRepository.deleteByAcIdIn(acIds);
    }

    /**
     * 入参校验（挂载与补挂共用），返回 trim 过的副本。
     *
     * <p>错误信息里必须点名"哪一条、哪个字段"，否则前端只能显示"参数错误"，
     * 而一次挂 20 条时用户无从知道是哪条不合法。</p>
     */
    private List<BasisInput> validateInputs(List<BasisInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            throw BusinessException.badRequest("至少需要一条验收依据");
        }
        if (inputs.size() > MAX_BASIS_PER_REQUEST) {
            throw BusinessException.badRequest("一次最多挂 " + MAX_BASIS_PER_REQUEST
                    + " 条验收依据（当前 " + inputs.size() + " 条）");
        }
        List<BasisInput> normalized = new ArrayList<>(inputs.size());
        for (int i = 0; i < inputs.size(); i++) {
            BasisInput input = inputs.get(i);
            String at = "第 " + (i + 1) + " 条依据";
            if (input == null) {
                throw BusinessException.badRequest(at + "为空");
            }
            BasisKind kind = BasisKind.parse(input.kind());
            if (kind == null) {
                throw BusinessException.badRequest(at + "的 kind 非法: " + input.kind()
                        + "（可选 REPORT_INGEST / COMMIT_VERIFY / MANUAL）");
            }
            if (kind.isFactual()) {
                if (input.factId() == null) {
                    throw BusinessException.badRequest(at + "（" + kind.name() + "）必须提供 factId");
                }
                if (input.statement() != null && !input.statement().isBlank()) {
                    throw BusinessException.badRequest(at + "（" + kind.name()
                            + "）是指向系统记录的依据，不能再带人工正文 statement；"
                            + "如需说明请改用 MANUAL 类型");
                }
            } else {
                if (input.factId() != null) {
                    throw BusinessException.badRequest(at + "（MANUAL）是人工声明，不能带 factId；"
                            + "如需挂系统记录请改用 REPORT_INGEST / COMMIT_VERIFY");
                }
                if (input.statement() == null || input.statement().trim().isEmpty()) {
                    throw BusinessException.badRequest(at + "（MANUAL）必须填写声明正文 statement");
                }
                if (input.statement().trim().length() > MAX_STATEMENT_LENGTH) {
                    throw BusinessException.badRequest(at + "的声明正文过长（上限 "
                            + MAX_STATEMENT_LENGTH + " 字）");
                }
            }
            if (input.refText() != null && input.refText().trim().length() > MAX_REF_TEXT_LENGTH) {
                throw BusinessException.badRequest(at + "的引用标识过长（上限 "
                        + MAX_REF_TEXT_LENGTH + " 字符）");
            }
            normalized.add(new BasisInput(kind.name(), input.factId(), input.statement(), input.refText()));
        }
        return normalized;
    }

    private AcBasisVO toVO(AcceptanceBasis row, Map<Long, String> snapshots) {
        BasisKind kind = row.getKind();
        String currentJson = row.getFactId() == null ? null : snapshots.get(row.getFactId());
        boolean factFound = currentJson != null;
        BasisState state = BasisStates.classify(kind, factFound,
                BasisFacts.sameVerdict(row.getFactVerdictJson(), currentJson));
        return new AcBasisVO(
                row.getId(),
                row.getAcceptRound(),
                row.getSeq(),
                kind == null ? null : kind.name(),
                kind == null ? null : kind.getLabel(),
                row.getFactId(),
                kind == null ? null : basisFacts.factLabel(kind, row.getFactId()),
                BasisFacts.parseVerdict(row.getFactVerdictJson()),
                BasisFacts.parseVerdict(currentJson),
                state.name(),
                state.getLabel(),
                state.getStatement(),
                Boolean.TRUE.equals(row.getVoidedByUnaccept()),
                row.getStatement(),
                row.getRefText(),
                row.getRecordedBy(),
                userService.nameOf(row.getRecordedBy()),
                row.getRecordedAt());
    }

    private static String trimToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
