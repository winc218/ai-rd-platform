package com.bank.aird.service;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.StageApproval;
import com.bank.aird.entity.User;
import com.bank.aird.enums.EscalationLevel;
import com.bank.aird.enums.RejectTarget;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.StageAction;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageApprovalRepository;
import com.bank.aird.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>同一毫秒内的多条打回，必须能稳定挑出「最近一条」</b>（B5 那条偶发的根因回归）。
 *
 * <p><b>复现证据</b>（全量跑到第 3 次红时抓的诊断）：</p>
 * <pre>
 * rejects=[… id=…438272, seq=3, level=WARN,          operateTime=2026-11-23T16:01:55.732849400Z,
 *           id=…438274, seq=4, level=FORCED_MANUAL,  operateTime=2026-11-23T16:01:55.732849400Z]
 * roles=[DEVELOPER]  status=SPEC_PENDING_REVIEW  todos=[STAGE_CONFIRM@…, CLAIM_APPROVE@…]
 * </pre>
 *
 * <p>seq=3 与 seq=4 的 {@code operateTime} <b>完全相同</b>（Windows 上 {@code Instant.now()} 粒度约 1ms，
 * 一次用例里连打回 4 次很容易撞上）。而取「最近一条打回」的查询只按 {@code operateTime DESC} 排序，
 * 没有兜底列 → 同一毫秒内谁在前由数据库物理顺序决定 → 挑到 seq=3（WARN）就<b>不产出</b>
 * 「达上限需人工介入」的待办，用例于是时红时绿（全量 8 次红 3 次、单跑恒绿）。</p>
 *
 * <p><b>本类怎么钉</b>：造 4 条 {@code operateTime} 完全相同的打回，<b>并且让 id 最大的那条先入库</b>
 * （所以「先入库 = 最近」这条假设在这里必然不成立），再断言聚合出来的待办里有 STAGE_ESCALATION。
 * 修法是给排序加 {@code id DESC} 兜底（雪花 id 单调递增）——它也是唯一能同时满足「时间相同也确定」的列。</p>
 */
@SpringBootTest
@Transactional
class TodoEscalationTieBreakTest {

    private static final String STAGE = "SPEC_REVIEW";
    /** 4 条打回共用的时刻：故意一模一样，复刻被复现出来的那种现场。 */
    private static final Instant SAME_INSTANT = Instant.parse("2026-11-23T16:01:55.732849400Z");

    @Autowired
    private TodoService todoService;
    @Autowired
    private StageApprovalRepository stageApprovalRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-TIE-" + r.getId());
        r.setTitle("同一毫秒多条打回");
        r.setStatus(RequirementStatus.SPEC_PENDING_REVIEW);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    /**
     * 造 4 条同一毫秒的打回：seq 1..4，最后一条 FORCED_MANUAL，<b>且它的 id 最大、却先入库</b>。
     *
     * @return 需求
     */
    private Requirement seedTiedRejects() {
        Requirement req = requirement();
        // 先按 seq 递增分配 id（雪花 id 随分配单调递增）……
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            ids.add(idGenerator.nextId());
        }
        // ……再倒着入库：这样「id 最大的那条」是物理上最先插入的，
        // 只按 operateTime 排序时就没有任何理由认为它会排在前面。
        User dev = userRepository.findByUsername("dev").orElseThrow();
        for (int seq = 4; seq >= 1; seq--) {
            StageApproval a = new StageApproval();
            a.setId(ids.get(seq - 1));
            a.setRequirementId(req.getId());
            a.setStage(STAGE);
            a.setAction(StageAction.REJECT);
            a.setOperatorId(dev.getId());
            a.setOperatorName(dev.getName());
            a.setOperatorRole("DEVELOPER");
            a.setOperateTime(SAME_INSTANT);
            a.setComment("第" + seq + "次");
            a.setRejectTarget(RejectTarget.MANUAL_EDIT);
            a.setTargetStage(STAGE);
            a.setRejectSeq(seq);
            a.setEscalationLevel(seq >= 4 ? EscalationLevel.FORCED_MANUAL
                    : seq == 1 ? EscalationLevel.NONE : EscalationLevel.WARN);
            stageApprovalRepository.save(a);
        }
        return req;
    }

    @Test
    @DisplayName("4 条打回同一毫秒：仍能挑出 seq=4（FORCED_MANUAL）→ 待办里出现 STAGE_ESCALATION")
    void escalationTodoSurvivesOperateTimeTies() {
        Requirement req = seedTiedRejects();
        User dev = userRepository.findByUsername("dev").orElseThrow();

        List<Map<String, Object>> todos = todoService.todosOf(dev);

        assertTrue(todos.stream().anyMatch(m -> "STAGE_ESCALATION".equals(m.get("type"))
                        && req.getId().equals(m.get("requirementId"))),
                "同一毫秒的多条打回里，最近一条是 seq=4(FORCED_MANUAL)，应产出升级待办；"
                        + "实际待办：" + todos.stream()
                        .map(m -> m.get("type") + "@" + m.get("requirementId")).toList());
    }

    @Test
    @DisplayName("仓储层：同一毫秒内按 operateTime DESC, id DESC 取「最近一条」是确定的")
    void latestRejectIsDeterministicWhenTimesTie() {
        Requirement req = seedTiedRejects();

        List<StageApproval> ordered = stageApprovalRepository
                .findByRequirementIdInAndActionOrderByOperateTimeDescIdDesc(
                        List.of(req.getId()), StageAction.REJECT);

        assertEquals(4, ordered.size());
        // 前提断言：4 条的时间确实一模一样，否则这条用例测不到「时间相同」的情形
        assertTrue(ordered.stream().allMatch(a -> SAME_INSTANT.equals(a.getOperateTime())),
                "前提被破坏：这批打回的时间并不相同");
        // 核心断言：最近一条 = 时间最新中 id 最大者 = seq 4
        assertEquals(4, ordered.get(0).getRejectSeq().intValue(),
                "同一毫秒内必须按 id 兜底取出最后写入的那条，实际取到 seq="
                        + ordered.get(0).getRejectSeq() + "，整段顺序="
                        + ordered.stream().map(StageApproval::getRejectSeq).toList());
        assertEquals(EscalationLevel.FORCED_MANUAL, ordered.get(0).getEscalationLevel(),
                "取到的必须是 FORCED_MANUAL 那条（否则升级待办会凭空消失）");
    }

    @Test
    @DisplayName("元断言：只按 operateTime 排序时，先入库的 id 最大者不保证在最前（这就是 bug 的形状）")
    void metaToyOrderingWouldPickTheOlderRow() {
        Requirement req = seedTiedRejects();

        // 只按时间排（等价于修前的查询）：时间全相同，顺序由物理行序决定；
        // 这里验证「id 升序」这一常见物理顺序会把 seq=1 排在最前——即修前会挑到 NONE 那条。
        List<StageApproval> byTimeOnly = stageApprovalRepository
                .findByRequirementIdAndStageOrderByOperateTimeAsc(req.getId(), STAGE);

        assertNotNull(byTimeOnly);
        assertEquals(4, byTimeOnly.size());
        assertTrue(byTimeOnly.stream().allMatch(a -> SAME_INSTANT.equals(a.getOperateTime())),
                "前提被破坏：这批打回的时间并不相同");
        assertTrue(byTimeOnly.get(0).getRejectSeq() != 4,
                "若只按时间（无 id 兜底），排在首位的不是 seq=4 —— 这正是修前会丢升级待办的原因。"
                        + "实际首位 seq=" + byTimeOnly.get(0).getRejectSeq());
    }
}
