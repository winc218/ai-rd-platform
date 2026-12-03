package com.bank.aird.service.claim;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.ClaimRemindRecord;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.ClaimRemindRecordRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.codegen.PlatformGenCoordinator;
import com.bank.aird.service.identity.GitCredentialService;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.bank.aird.support.PlatformPush;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 催办提醒（T09）：阈值触发 + 幂等去重（§19.3）+ 关联完成自动停止。
 */
// 路径A 声明：本类断言的是「平台建分支/提交/建 MR」，能力保留、默认已关（见 PlatformPush）。
@TestPropertySource(properties = PlatformPush.ENABLED)
@SpringBootTest
@Transactional
class ClaimReminderServiceTest {

    @Autowired
    private PlatformGenCoordinator platformGenCoordinator;
    @Autowired
    private ClaimReminderService claimReminderService;
    @Autowired
    private CodeGenClaimService codeGenClaimService;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private ClaimRemindRecordRepository claimRemindRecordRepository;
    @Autowired
    private com.bank.aird.infra.GitLabApiClient gitLabApiClient;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private GitCredentialService gitCredentialService;
    @Autowired
    private IdGenerator idGenerator;

    private User leader() {
        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("remind-leader@abc-bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("remind-leader-git");
        User saved = userRepository.save(dev);
        // P0 修复：默认路径A 须绑定个人凭据，否则 fail-closed 阻断（默认凭据覆盖全部仓库）
        gitCredentialService.bind(saved.getId(), null, GitCredentialType.PAT, "glpat-remind-abc", null, null);
        return saved;
    }

    private Repo repo(String key, User owner) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, owner.getId()));
    }

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-REMIND-" + r.getId());
        r.setTitle("催办需求");
        r.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        Requirement saved = requirementRepository.save(r);
        story(saved);
        return saved;
    }

    /**
     * 播种特性故事。
     *
     * <p>⑤ 改造后 {@code PlatformGenCoordinator} 按故事逐个调模型；本需求没有故事就 fail-closed
     * （{@code BusinessException.conflict("本需求还没有确认的特性故事…")}）。这些用例测的是提交与认领，
     * 与故事内容无关，但仍必须先有故事——否则测到的就不是它想测的那条路径了。</p>
     */
    private UserStory story(Requirement r) {
        UserStory s = new UserStory();
        s.setId(idGenerator.nextId());
        s.setCode("US-TEST-" + s.getId());
        s.setRequirementId(r.getId());
        s.setTitle(r.getTitle() + " 特性故事");
        s.setCreatedAt(Instant.now());
        s.setUpdatedAt(Instant.now());
        return userStoryRepository.save(s);
    }

    private void link(Long requirementId, Long repoId) {
        ReqRepoLink link = new ReqRepoLink();
        link.setId(idGenerator.nextId());
        link.setRequirementId(requirementId);
        link.setRepoId(repoId);
        link.setSource(LinkSource.MANUAL);
        link.setCreatedAt(Instant.now());
        link.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.save(link);
    }

    private String projectRef(Repo repo) {
        return repo.getProjectId() != null && !repo.getProjectId().isBlank()
                ? repo.getProjectId() : repo.getRepoKey();
    }

    @Test
    void autoRemindIsIdempotentWithinSameWindow() {
        User leader = leader();
        Repo repo = repo("remind-ok", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName());
        CodeGenTask task = codeGenTaskRepository.findById(tasks.get(0).getId()).orElseThrow();
        // 回拨进入认领卡点时间：3 天前（超默认阈值 2 天）
        task.setApproveWaitingSince(Instant.now().minus(3, ChronoUnit.DAYS));
        codeGenTaskRepository.save(task);

        assertTrue(claimReminderService.dueTasks().stream()
                .anyMatch(t -> t.getId().equals(task.getId())), "应命中催办阈值");

        claimReminderService.remindAuto(task.getId());
        List<ClaimRemindRecord> first = claimRemindRecordRepository.findByCodeGenTaskId(task.getId());
        assertFalse(first.isEmpty(), "应写入催办记录");

        // 同一时间窗口内再次调度 → 幂等，不重复发送
        claimReminderService.remindAuto(task.getId());
        List<ClaimRemindRecord> second = claimRemindRecordRepository.findByCodeGenTaskId(task.getId());
        assertEquals(first.size(), second.size(), "同轮次同渠道不得重复发送（§19.3 幂等）");

        // 手动催办为独立轮次，不影响自动轮次，可再次发送
        int beforeManual = second.size();
        claimReminderService.remindManual(task.getId(), leader.getId(), leader.getName());
        List<ClaimRemindRecord> after = claimRemindRecordRepository.findByCodeGenTaskId(task.getId());
        assertTrue(after.size() > beforeManual, "手动催办应新增记录（独立轮次）");
    }

    @Test
    void remindStopsAfterClaimed() {
        User leader = leader();
        Repo repo = repo("remind-stop", leader);
        Requirement req = requirement();
        link(req.getId(), repo.getId());

        List<CodeGenTask> tasks = platformGenCoordinator.run(req.getId(), List.of(repo.getId()),
                leader.getId(), leader.getName());
        CodeGenTask task = codeGenTaskRepository.findById(tasks.get(0).getId()).orElseThrow();
        task.setApproveWaitingSince(Instant.now().minus(3, ChronoUnit.DAYS));
        codeGenTaskRepository.save(task);

        // 认领完成
        gitLabApiClient.simulateMockMrApprove(projectRef(repo), task.getMrIid(),
                List.of("remind-leader-git"));
        codeGenClaimService.refreshClaim(task.getId(), CodeGenClaimService.SRC_MANUAL);
        assertEquals(ClaimStatus.CLAIMED, codeGenTaskRepository.findById(task.getId())
                .orElseThrow().getClaimStatus());

        // 认领完成 → 自动停止（返回空）
        assertTrue(claimReminderService.remindAuto(task.getId()).isEmpty());
    }
}
