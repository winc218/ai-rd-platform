package com.bank.aird.ai;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.ai.AiExecutionVO;
import com.bank.aird.dto.repo.PageVO;
import com.bank.aird.entity.SkillExecutionLog;
import com.bank.aird.repository.SkillExecutionLogRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 执行留痕分页的 <b>total 口径</b>契约（真库验证，走真实 JPQL/派生查询）。
 *
 * <p><b>真缺陷</b>：旧实现先按 {@code requirementId} 整页查出来，再用 {@code stream().filter()}
 * 滤掉不匹配的 stage/aiMode，但 {@code total} 取的是<b>未过滤</b>的 {@code getTotalElements()}。
 * 表现：{@code GET /ai/executions?stage=REQUIREMENT_REVIEW&size=10} 在该需求有 25 条记录、
 * 其中只有 2 条是该阶段时，返回 {@code total=25 / records=2}——前端分页器据此算出 3 页，
 * 翻到第 2 页是空的，看起来像"数据丢了"。</p>
 *
 * <p>修好后的契约（本类逐条钉住）：{@code total} 必须与本页查询条件同口径；
 * 翻遍所有页拿到的行数必须等于 {@code total}，且中间不出现空页。</p>
 *
 * <p>用 {@code @SpringBootTest} 真跑：派生查询方法名与实体字段名的一致性只能靠真实
 * Spring Data 上下文验证（拼错字段名在 mock 里永远是绿的，启动时才炸）。</p>
 */
@SpringBootTest
@Transactional
class AiExecutionPagingStageFilterTest {

    @Autowired
    private AiRunQueryService queryService;
    @Autowired
    private SkillExecutionLogRepository logRepository;
    @Autowired
    private IdGenerator idGenerator;

    private static final String STAGE_REVIEW = "REQUIREMENT_REVIEW";
    private static final String STAGE_SPEC = "SPEC_GENERATE";

    /** 造 rows 条记录：前 reviewCount 条是评审阶段，其余是需规生成阶段。 */
    private Long seed(Long requirementId, int reviewCount, int specCount, String aiMode) {
        Instant base = Instant.now();
        for (int i = 0; i < reviewCount + specCount; i++) {
            SkillExecutionLog row = new SkillExecutionLog();
            row.setId(idGenerator.nextId());
            row.setRequirementId(requirementId);
            row.setStage(i < reviewCount ? STAGE_REVIEW : STAGE_SPEC);
            row.setAiMode(aiMode);
            row.setExecStatus(AiRunRecorder.STATUS_SUCCESS);
            row.setStartedAt(base.minusSeconds(i));
            row.setFinishedAt(base.minusSeconds(i).plusMillis(500));
            row.setLatencyMs(500);
            row.setRound(0);
            logRepository.save(row);
        }
        return requirementId;
    }

    @Test
    void totalFollowsStageFilterInsteadOfWholeRequirement() {
        Long requirementId = idGenerator.nextId();
        seed(requirementId, 2, 23, "REAL");   // 25 条，其中只有 2 条评审阶段

        PageVO<AiExecutionVO> page = queryService.page(requirementId, STAGE_REVIEW, null, 1, 10);

        assertEquals(2L, page.total(),
                "total 必须是本阶段条数；旧实现会给 25，前端据此算出空白的第 2、3 页");
        assertEquals(2, page.records().size());
        assertTrue(page.records().stream().allMatch(v -> STAGE_REVIEW.equals(v.stage())),
                "records 里不能混进别的阶段");
    }

    @Test
    void everyPageIsNonEmptyAndSumEqualsTotal() {
        Long requirementId = idGenerator.nextId();
        seed(requirementId, 12, 13, "REAL");   // 评审阶段 12 条，size=5 → 3 页

        List<AiExecutionVO> collected = new ArrayList<>();
        int lastPage = -1;
        for (int p = 1; p <= 5; p++) {
            PageVO<AiExecutionVO> page = queryService.page(requirementId, STAGE_REVIEW, null, p, 5);
            if (page.records().isEmpty()) {
                lastPage = p;
                break;
            }
            assertTrue(page.records().size() <= 5, "单页不得超过 size");
            collected.addAll(page.records());
        }

        assertEquals(12L, queryService.page(requirementId, STAGE_REVIEW, null, 1, 5).total());
        assertEquals(12, collected.size(), "翻遍所有页拿到的行数必须等于 total");
        assertEquals(4, lastPage, "12 条 / 每页 5 条 → 第 4 页才是第一个空页（不能被 total=25 误导成第 6 页）");
        assertEquals(12, collected.stream().map(AiExecutionVO::id).distinct().count(),
                "跨页不能重复");
    }

    @Test
    void stageAndModeFiltersCombine() {
        Long requirementId = idGenerator.nextId();
        seed(requirementId, 3, 0, "REAL");
        seed(requirementId, 4, 0, "MOCK");
        seed(requirementId, 0, 5, "REAL");

        assertEquals(7L, queryService.page(requirementId, STAGE_REVIEW, null, 1, 10).total());
        assertEquals(3L, queryService.page(requirementId, STAGE_REVIEW, "REAL", 1, 10).total(),
                "两个筛选同时给时必须按交集计数");
        assertEquals(4L, queryService.page(requirementId, STAGE_REVIEW, "MOCK", 1, 10).total());
        assertEquals(8L, queryService.page(requirementId, null, "REAL", 1, 10).total(),
                "只给模式时按模式过滤（3 评审 + 5 需规）");
    }

    @Test
    void noFilterStillReturnsWholeRequirement() {
        Long requirementId = idGenerator.nextId();
        seed(requirementId, 2, 3, "REAL");

        PageVO<AiExecutionVO> page = queryService.page(requirementId, null, null, 1, 10);

        assertEquals(5L, page.total(), "不筛选时口径不变（回归保护）");
        assertEquals(5, page.records().size());
    }

    @Test
    void blankFilterParamsAreTreatedAsNoFilter() {
        Long requirementId = idGenerator.nextId();
        seed(requirementId, 2, 3, "REAL");

        // 前端清空筛选时可能传空串而不是省略参数，不能因此查出 0 条
        assertEquals(5L, queryService.page(requirementId, "", "", 1, 10).total());
        assertEquals(5, queryService.page(requirementId, "  ", null, 1, 10).records().size());
    }

    @Test
    void unknownStageYieldsEmptyPageNotError() {
        Long requirementId = idGenerator.nextId();
        seed(requirementId, 2, 3, "REAL");

        PageVO<AiExecutionVO> page = queryService.page(requirementId, "NO_SUCH_STAGE", null, 1, 10);

        assertEquals(0L, page.total());
        assertTrue(page.records().isEmpty(), "查不到就返回空页，不 500");
    }
}
