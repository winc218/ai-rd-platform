package com.bank.aird.support;

import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.TestReportIngest;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.AcStatus;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SourceEnum;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.TestReportIngestRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 验收核验用例的共用夹具：造"自有需求 + 自有故事 + 自有 AC + 自有事实记录"。
 *
 * <h3>为什么必须自造，不能借种子数据</h3>
 * <p>测试库被 {@code DataInitializer} 种满、{@code DB_CLOSE_DELAY=-1} 同 JVM 共享、零 {@code @Sql}
 * ——造不出空库。所以断言必须按<b>自己造的 id</b> 圈范围，禁止写"全库只有 N 行"。</p>
 *
 * <h3>为什么 id 从 9_600_000_000 起</h3>
 * <p>应用层雪花主键没有 {@code @GeneratedValue}，手写主键必须避开种子行与别的用例。
 * 这里用高位基数 + 进程内自增，既不与 {@code IdGenerator} 产生的时间戳区间重叠，
 * 也不会在同一个 JVM 的多次用例之间重复。</p>
 *
 * <h3>为什么不给 AC 写验收/依据</h3>
 * <p>默认关闭态的实证就是"种子库 0 条 AC 被验收过"（设计 §12.9）。
 * 夹具造出 F 态（已验收但无标记）时也只在用例内部显式设置，不靠种子。</p>
 */
public final class AcceptanceFixture {

    /** 高位基数：避开种子（雪花，1.7e18 量级）与其它用例。 */
    private static final AtomicLong SEQ = new AtomicLong(9_600_000_000L);

    private AcceptanceFixture() {
    }

    /** 下一个自造主键。 */
    public static long nextId() {
        return SEQ.incrementAndGet();
    }

    /** 造一条自有需求（⑧ 待确认之前的状态即可，本批不涉及 ⑧ 确认）。 */
    public static Requirement requirement(RequirementRepository repository, String tag) {
        long id = nextId();
        Requirement requirement = new Requirement();
        requirement.setId(id);
        requirement.setCode("REQ-ACC-" + id);
        requirement.setTitle("验收核验夹具-" + tag);
        requirement.setStatus(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM);
        requirement.setP0Unclosed(0);
        requirement.setP1Unclosed(0);
        requirement.setArchived(false);
        requirement.setCreatedAt(Instant.now());
        requirement.setUpdatedAt(Instant.now());
        return repository.save(requirement);
    }

    /** 造一条自有故事。 */
    public static UserStory story(UserStoryRepository repository, Long requirementId, String tag) {
        long id = nextId();
        UserStory story = new UserStory();
        story.setId(id);
        story.setCode("US-ACC-" + id);
        story.setRequirementId(requirementId);
        story.setTitle("验收核验夹具故事-" + tag);
        story.setDescription("夹具");
        story.setSource(SourceEnum.MANUAL_EDITED);
        story.setCreatedAt(Instant.now());
        story.setUpdatedAt(Instant.now());
        return repository.save(story);
    }

    /** 造一条 AC（默认已澄清：验收前置要求故事内 AC 全部澄清）。 */
    public static AcceptanceCriteria clarifiedAc(AcceptanceCriteriaRepository repository, Long storyId,
                                                String tag) {
        return ac(repository, storyId, tag, AcStatus.CLARIFIED, null);
    }

    /** 造一条 AC（指定澄清态）。 */
    public static AcceptanceCriteria ac(AcceptanceCriteriaRepository repository, Long storyId,
                                        String tag, AcStatus status, Long clarifierId) {
        return ac(repository, storyId, "AC-ACC-" + tag + "-" + nextId(), tag, status, clarifierId);
    }

    /**
     * 造一条 AC，编号形状与生产一致：{@code AC-{storyCode}-{seq}}（四段，如
     * {@code AC-US-REQ001-01-01}，见 {@code CodeGenerator.nextStoryCode} + {@code AcService.generateForStory}）。
     *
     * <p><b>为什么需要这个重载</b>：判断"409 文案里有没有 AC 编号"时，如果夹具的编号是随手编的
     * （{@code AC-ACC-tag-123}），断言就退化成"两个自造字符串相不相等"，
     * 证明不了"编号来自库、且形状与真实一致"。D24e 专门要这条形状。</p>
     */
    public static AcceptanceCriteria acOfStory(AcceptanceCriteriaRepository repository, UserStory story,
                                               String tag, AcStatus status, Long clarifierId) {
        List<AcceptanceCriteria> existing = repository.findByUserStoryIdOrderByCodeAsc(story.getId());
        String code = "AC-" + story.getCode() + "-" + String.format("%02d", existing.size() + 1);
        return ac(repository, story.getId(), code, tag, status, clarifierId);
    }

    private static AcceptanceCriteria ac(AcceptanceCriteriaRepository repository, Long storyId,
                                         String code, String tag, AcStatus status, Long clarifierId) {
        long id = nextId();
        AcceptanceCriteria ac = new AcceptanceCriteria();
        ac.setId(id);
        ac.setUserStoryId(storyId);
        ac.setCode(code);
        ac.setContent("验收条件正文（夹具）：" + tag);
        ac.setStatus(status);
        if (status == AcStatus.CLARIFIED) {
            ac.setClarifiedBy(clarifierId);
            ac.setClarifiedAt(Instant.now());
        }
        ac.setCreatedAt(Instant.now());
        ac.setUpdatedAt(Instant.now());
        return repository.save(ac);
    }

    /** 造一条测试报告接收记录（可核验事实之一）。 */
    public static Long reportIngest(TestReportIngestRepository repository, Long requirementId,
                                    TestReportIngest.ReceiptState receiptState) {
        TestReportIngest row = new TestReportIngest();
        row.setId(nextId());
        row.setRequirementId(requirementId);
        row.setStage(MergedStageEnum.TEST_REPORT);
        row.setCommitSha("abc1234");
        row.setBuildInfoCommit("abc1234");
        row.setOwnership(TestReportIngest.Ownership.VERIFIED);
        row.setReceiptState(receiptState);
        row.setCaseCount(42);
        row.setIngestedAt(Instant.now());
        return repository.save(row).getId();
    }

    /** 造一条代码提交校验记录（另一类可核验事实；归属经 code_gen_task.requirement_id）。 */
    public static Long verifyRecord(CodeGenVerifyRecordRepository repository,
                                    CodeGenTaskRepository taskRepository, Long requirementId,
                                    boolean passed) {
        CodeGenTask task = new CodeGenTask();
        task.setId(nextId());
        task.setRequirementId(requirementId);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        taskRepository.save(task);

        CodeGenVerifyRecord row = new CodeGenVerifyRecord();
        row.setId(nextId());
        row.setCodeGenTaskId(task.getId());
        row.setBranchExists(true);
        row.setCommitExists(true);
        row.setPassed(passed);
        row.setChangedFileCount(7);
        row.setIdentityMatched(true);
        row.setVerifyTime(Instant.now());
        return repository.save(row).getId();
    }

    /** 按用户名取种子用户（reqm / dev / qa 由 DataInitializer 创建）。 */
    public static User user(UserRepository repository, String username) {
        return repository.findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("种子用户缺失: " + username));
    }

    /** 造一条处于 ⑧ 待确认的需求（门禁用例的起点）。 */
    public static Requirement reportPending(RequirementRepository repository, String tag) {
        long id = nextId();
        Requirement requirement = new Requirement();
        requirement.setId(id);
        requirement.setCode("REQ-ACC-" + id);
        requirement.setTitle("验收门禁夹具-" + tag);
        requirement.setStatus(RequirementStatus.REPORT_PENDING_CONFIRM);
        requirement.setP0Unclosed(0);
        requirement.setP1Unclosed(0);
        requirement.setArchived(false);
        requirement.setCreatedAt(Instant.now());
        requirement.setUpdatedAt(Instant.now());
        return repository.save(requirement);
    }

    /** 造一条挂在指定迭代上的故事（{@code sprintId != null} 才有验收入口）。 */
    public static UserStory sprintStory(UserStoryRepository repository, Long requirementId,
                                        Long sprintId, String tag) {
        UserStory story = story(repository, requirementId, tag);
        story.setSprintId(sprintId);
        return repository.save(story);
    }

    /**
     * 造一条"形状完整"的需求，专门用于 {@code /detail} 的零漂移基线（D0）。
     *
     * <h3>为什么不能直接借种子需求</h3>
     * <p>种子主键是雪花 ID，每次启动都不同；而测试库还被别的用例写满，"取第一条"取到的
     * 是别人造的中间态数据，形状不稳定。D0 要的是<b>可重复的形状</b>，所以自己造。</p>
     *
     * <h3>为什么要造一条阻断记录</h3>
     * <p>{@code /detail.currentBlock} 在无阻断时是 {@code null}，里面有 6 个嵌套字段就永远不会被
     * 基线覆盖——"加字段"的改动可以只落在 currentBlock 里面而不被发现。造一条未处置的阻断行，
     * 让这 6 个字段进入基线。</p>
     *
     * @param requirementRepository 需求仓储
     * @param blockRepository       阻断记录仓储
     * @param tag                   区分同批多条的标签（进 code/title）
     * @return 自造需求的 id
     */
    public static Long detailFixture(RequirementRepository requirementRepository,
                                     com.bank.aird.repository.StageBlockRecordRepository blockRepository,
                                     String tag) {
        Requirement requirement = requirement(requirementRepository, "detail-" + tag);
        com.bank.aird.entity.StageBlockRecord block = new com.bank.aird.entity.StageBlockRecord();
        block.setId(nextId());
        block.setRequirementId(requirement.getId());
        block.setStage(MergedStageEnum.CODE_GEN_REVIEW);
        block.setReason("零漂移基线夹具：未处置的阻断");
        block.setRetryRounds(1);
        block.setMaxRetryRounds(3);
        block.setAction(null);          // action 为 null = 尚未处置 → currentBlock 会返回它
        block.setForcedPass(false);
        block.setCreatedAt(Instant.now());
        blockRepository.save(block);
        return requirement.getId();
    }
}
