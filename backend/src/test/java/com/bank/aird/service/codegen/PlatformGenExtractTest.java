package com.bank.aird.service.codegen;

import com.bank.aird.ai.AiGateway;
import com.bank.aird.ai.AiMode;
import com.bank.aird.ai.AiResult;
import com.bank.aird.ai.AiRunMeta;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.enums.SourceEnum;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.GitLabSyncService;
import com.bank.aird.service.identity.GitCredentialService;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import com.bank.aird.support.PlatformPush;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.when;

/**
 * <b>j04：`runOne` 拆成 `publishInto` 之后，行为必须逐字不变。</b>
 *
 * <h3>为什么单列这一条</h3>
 * <p>P0-1 为了「确认后继续生成」把 {@code runOne} 的后半段切成了 {@code publishInto}。
 * 切分本身是<b>纯搬移</b>，但"搬移有没有搬错"这件事，<b>全量测试全绿分辨不出来</b>——
 * 顺序调换（先建分支再落库）不会让任何既有用例变红，却会造成：
 * 分支上已经有一次提交，而库里 {@code code_gen_file} 是空的（或反的），
 * 于是补丁包导出与对账从这一刻起各说一套。</p>
 *
 * <p>这与 P0-2 变异 M5 的教训同型：<b>行为等价必须有一条直接盯着顺序的断言</b>，
 * 不能靠"跑一遍没炸"来推断。</p>
 *
 * <h3>为什么断言这两步</h3>
 * <p>{@code saveForTask}（产物落库）必须在 {@code createBranch}（动远端）<b>之前</b>：
 * 落库是本地事实，建分支与提交是远端事实。远端一旦动了而本地没记，
 * 用户看到的就是"仓库里有、平台说没有"——这是最难解释的一类不一致。</p>
 */
// 路径A 声明：本类断言的是「平台建分支/提交/建 MR」，能力保留、默认已关（见 PlatformPush）。
@TestPropertySource(properties = PlatformPush.ENABLED)
@SpringBootTest
class PlatformGenExtractTest {

    @Autowired
    private PlatformGenCoordinator coordinator;
    @MockBean
    private AiGateway aiGateway;
    /** 落库这一步必须在动远端之前，用 spy 抓调用顺序。 */
    @SpyBean
    private GeneratedFileStore generatedFileStore;
    @SpyBean
    private GitLabSyncService gitLabSyncService;

    @Autowired
    private RepoService repoService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private GitCredentialService gitCredentialService;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private IdGenerator idGenerator;

    @BeforeEach
    void resetMockState() {
        gitLabApiClient.resetMock();
    }

    @Test
    @DisplayName("j04 产物落库必须先于建分支（抽取前后顺序一致）")
    void j04SaveForTaskHappensBeforeCreateBranch() {
        User leader = leader();
        Repo repo = repo("extract-order", leader);
        Requirement req = requirement();
        story(req, "抽取等价性");
        link(req.getId(), repo.getId());
        bindCredential(leader, repo);
        when(aiGateway.fileResults(any(), any(), any(), any(), anyInt(), anyBoolean()))
                .thenReturn(result(List.of(file("src/main/java/com/bank/gen/OrderProbeService.java",
                        "package com.bank.gen;\n\npublic class OrderProbeService {\n}\n", "CREATE"))));

        coordinator.run(req.getId(), List.of(repo.getId()), leader.getId(), "张开发");

        InOrder inOrder = inOrder(generatedFileStore, gitLabSyncService);
        inOrder.verify(generatedFileStore).saveForTask(anyLong(), anyList());
        inOrder.verify(gitLabSyncService).createBranch(anyLong(), anyString(), any());
    }

    // ---------- 夹具（与 PlatformGenRealInputTest 同一套，只保留本用例需要的） ----------

    private User leader() {
        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("extract-leader@abc-bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("extract-leader-git");
        return userRepository.save(dev);
    }

    private Repo repo(String key, User owner) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, owner == null ? null : owner.getId()));
    }

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-EXTRACT-" + r.getId());
        r.setTitle("抽取等价性需求");
        r.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private void story(Requirement req, String title) {
        UserStory s = new UserStory();
        s.setId(idGenerator.nextId());
        s.setCode("STORY-EXTRACT-" + req.getId());
        s.setRequirementId(req.getId());
        s.setTitle(title);
        s.setDescription(title + "的描述");
        s.setStoryPoint(3);
        s.setStoryPointSource("AI_ESTIMATED");
        s.setPriority(3);
        s.setSource(SourceEnum.AI_GENERATED);
        s.setVersion(1);
        s.setActive(true);
        s.setCreatedAt(Instant.now());
        s.setUpdatedAt(Instant.now());
        userStoryRepository.save(s);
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

    private void bindCredential(User user, Repo repo) {
        gitCredentialService.bind(user.getId(), repo.getId(), GitCredentialType.PAT,
                "glpat-abcdefghijklmnop", null, null);
    }

    private Map<String, Object> file(String path, String content, String changeType) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("fileName", path);
        f.put("content", content);
        f.put("changeType", changeType);
        return f;
    }

    private AiResult<List<Map<String, Object>>> result(List<Map<String, Object>> files) {
        AiRunMeta meta = new AiRunMeta(9_900_002L, AiMode.REAL, "test-model-extract", "code_generate",
                "3.2.0", 120L, 1000, 2000, "stop", Instant.now(), null);
        return AiResult.of(files, meta);
    }
}
