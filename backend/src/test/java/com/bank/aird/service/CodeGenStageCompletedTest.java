package com.bank.aird.service;

import com.bank.aird.entity.ArtifactResult;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.ArtifactResultRepository;
import com.bank.aird.repository.RequirementRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ⑤「是否已完成」判定的三态语义：<b>阶段节点 DONE 不等于已有产物</b>。
 *
 * <p><b>为什么要钉住</b>：前端 {@code CodeGenStagePanel} 的
 * {@code stageCompleted = (节点 status === 'DONE') && hasArtifact} 是一个<b>合取</b>，
 * 其中前半段来自后端 {@link RequirementService#stages} 推导的节点状态，
 * 后半段来自 {@code /artifact-results} 的产物存在性。若哪天后端把「DONE」改成
 * 「有产物才 DONE」，或者前端把合取退化成只看节点状态，
 * ⑤ 已完成但没有产物的需求就会重新弹出红色「代码生成将阻断」——
 * 这正是缺陷 A 的复发路径（历史产物已落库、流程已推进，却仍喊将阻断）。</p>
 *
 * <p>因此这里把两个事实分别固定下来：</p>
 * <ol>
 *   <li>节点 DONE <b>只由需求状态推导</b>（{@code stage.order < currentOrder}），与产物无关；</li>
 *   <li>产物侧判定（{@link ArtifactResultService#groupByStory} /
 *       {@link ArtifactResultService#summary} / {@link ArtifactResultService#isStageAllPassed}）
 *       在产物为 0 时必须给出「空 / 未达标 / false」。</li>
 * </ol>
 * <p>二者合取即为 {@code stageCompleted=false} —— 即「⑤ DONE 但产物为 0 → 必须 false」。
 * 本条判定没有前端测试可承载（工程内无前端测试框架，不为此引入依赖），
 * 故按上述「后端两个事实 + 镜像合取」的方式在此覆盖。</p>
 */
@SpringBootTest
@Transactional
class CodeGenStageCompletedTest {

    private static final String STATUS_DONE = "DONE";

    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private RequirementService requirementService;
    @Autowired
    private ArtifactResultRepository artifactResultRepository;
    @Autowired
    private ArtifactResultService artifactResultService;
    @PersistenceContext
    private EntityManager entityManager;

    /** 取一个「已推进到 ⑤ 之后」的需求（此时 ⑤ 节点必为 DONE）。 */
    private Requirement requirementPastCodeGen() {
        return requirementRepository.findAll().stream()
                .filter(r -> r.getStatus() != null && r.getStatus().stageOrder() != null)
                .filter(r -> r.getStatus().stageOrder() > MergedStageEnum.CODE_GEN_REVIEW.getOrder())
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "演示数据中缺少已推进到 ⑤ 之后的需求，无法验证 ⑤ 完成态判定"));
    }

    /** ⑤ 节点的 status（后端推导值：DONE / IN_PROGRESS / WAITING_CONFIRM / BLOCKED / PENDING）。 */
    private String codeGenNodeStatus(Long requirementId) {
        return requirementService.stages(requirementId, null).stream()
                .filter(node -> MergedStageEnum.CODE_GEN_REVIEW.name().equals(node.get("stage")))
                .map(node -> String.valueOf(node.get("status")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("详情 stage 列表里没有 CODE_GEN_REVIEW 节点"));
    }

    /** 清空 ⑤ 产物，模拟「阶段 DONE 但产物为 0」的历史库。 */
    private void clearCodeGenArtifacts(Long requirementId) {
        List<ArtifactResult> existing = artifactResultRepository
                .findByRequirementIdAndStage(requirementId, MergedStageEnum.CODE_GEN_REVIEW);
        artifactResultRepository.deleteAll(existing);
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    @DisplayName("⑤ 节点 DONE 仅由需求状态推导，与产物是否存在无关")
    void stageNodeDoneIsDerivedFromStatusOnly() {
        Requirement requirement = requirementPastCodeGen();
        Long requirementId = requirement.getId();

        clearCodeGenArtifacts(requirementId);

        assertEquals(STATUS_DONE, codeGenNodeStatus(requirementId),
                "已推进到 ⑤ 之后的需求，⑤ 节点恒为 DONE（推导依据是 status.stageOrder()，不看产物）");
    }

    @Test
    @DisplayName("⑤ DONE 但产物为 0 → stageCompleted 必须为 false（产物侧判定必须为空/false）")
    void stageCompletedMustBeFalseWhenDoneButNoArtifact() {
        Requirement requirement = requirementPastCodeGen();
        Long requirementId = requirement.getId();
        clearCodeGenArtifacts(requirementId);

        // 产物侧三处判定的真实返回值
        List<Map<String, Object>> groups = artifactResultService
                .groupByStory(requirementId, MergedStageEnum.CODE_GEN_REVIEW);
        Map<String, Object> summary = artifactResultService
                .summary(requirementId, MergedStageEnum.CODE_GEN_REVIEW);
        boolean allPassed = artifactResultService
                .isStageAllPassed(requirementId, MergedStageEnum.CODE_GEN_REVIEW);

        assertTrue(groups.isEmpty(), "产物为 0 时分组结果必须为空");
        assertEquals(0, summary.get("totalStories"), "产物为 0 时故事数为 0");
        assertEquals(Boolean.FALSE, summary.get("allPassed"), "产物为 0 时 allPassed 必须为 false");
        assertFalse(allPassed, "产物为 0 时 isStageAllPassed 必须为 false（含无文件=false）");

        // 前端的合取判定（镜像 CodeGenStagePanel.tsx: stageCompleted = 节点 DONE && hasArtifact）
        boolean nodeDone = STATUS_DONE.equals(codeGenNodeStatus(requirementId));
        boolean hasArtifact = !groups.isEmpty();
        assertTrue(nodeDone, "前置条件：⑤ 节点此时确实是 DONE（否则本用例失去意义）");
        assertFalse(nodeDone && hasArtifact,
                "⑤ DONE 但产物为 0 时必须判定为「未完成」，否则红色「代码生成将阻断」会误报");
    }
}
