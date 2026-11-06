package com.bank.aird.service;

import com.bank.aird.entity.Requirement;
import com.bank.aird.repository.RequirementRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 需求管理页 Tab 计数（修 Bug：「在办 / 已归档」数字一会儿有一会儿没有、数量还不对）。
 *
 * <p>口径约定：{@code counts()} 用数据库 COUNT 计算，必须与 {@link RequirementService#list(boolean)}
 * 的筛选条件逐字对应——{@code doing} == 在办列表条数、{@code archived} == 归档列表条数，
 * 二者之和 == 需求总行数（`archived` 列为 NOT NULL DEFAULT FALSE，无第三态）。
 * 这些断言同时锁死「不得回退成用当前 tab 的列表长度充当另一个 tab 的数字」。</p>
 */
@SpringBootTest
@Transactional
class RequirementCountsTest {

    @Autowired
    private RequirementService requirementService;
    @Autowired
    private RequirementRepository requirementRepository;

    /** doing / archived 两个数必须与 list 口径一致，key 顺序固定，且两者之和等于总条数。 */
    @Test
    void countsMatchListAndTotal() {
        Map<String, Object> counts = requirementService.counts();

        // key 固定为 doing / archived（LinkedHashMap 保序，前端按名取数）
        assertEquals(List.of("doing", "archived"), new ArrayList<>(counts.keySet()));

        long doing = ((Number) counts.get("doing")).longValue();
        long archived = ((Number) counts.get("archived")).longValue();

        assertEquals(requirementService.list(false).size(), doing, "doing 应等于在办列表条数");
        assertEquals(requirementService.list(true).size(), archived, "archived 应等于归档列表条数");
        assertEquals(requirementRepository.count(), doing + archived, "两数之和应等于需求总条数");

        // 演示数据的两个 tab 均非空，避免「都为 0 也算通过」的假绿
        assertTrue(doing > 0, "在办应有数据");
        assertTrue(archived > 0, "已归档应有数据");
    }

    /** 归档 / 取消归档后计数立即随之变化（数来源于数据库，不是上一次列表快照）。 */
    @Test
    void countsFollowArchiveToggle() {
        Requirement target = requirementRepository.findByArchived(false).stream().findFirst().orElseThrow();
        long doingBefore = ((Number) requirementService.counts().get("doing")).longValue();
        long archivedBefore = ((Number) requirementService.counts().get("archived")).longValue();

        requirementService.setArchived(target.getId(), true);
        assertEquals(doingBefore - 1, ((Number) requirementService.counts().get("doing")).longValue(),
                "归档后 doing 应 -1");
        assertEquals(archivedBefore + 1, ((Number) requirementService.counts().get("archived")).longValue(),
                "归档后 archived 应 +1");

        requirementService.setArchived(target.getId(), false);
        assertEquals(doingBefore, ((Number) requirementService.counts().get("doing")).longValue(),
                "取消归档后 doing 应复原");
        assertEquals(archivedBefore, ((Number) requirementService.counts().get("archived")).longValue(),
                "取消归档后 archived 应复原");
    }
}
