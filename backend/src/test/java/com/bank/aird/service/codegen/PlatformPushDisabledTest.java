package com.bank.aird.service.codegen;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.AuditLogRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>默认形态：平台只生成代码与补丁包，不推送</b>（用户 2026-12-03 决策）。
 *
 * <p>刻意<b>不</b>加 {@code @TestPropertySource}：本类要验证的就是默认值本身。
 * 加一句开关就把它变成路径A 的又一个用例，而「默认不推送」将永远没有回归——
 * 那正是风险最大的地方：短路点一旦被挪到落库之前，默认路径导出的补丁包会<b>静默变成空包</b>，
 * 页面照样显示「已生成」，人下载下来发现什么都没有，而所有路径A 的用例仍然全绿。</p>
 *
 * <p><b>为什么"不绑凭据也能成功"是断言的一部分</b>：这条路压根不 push，解析提交身份对它没有意义。
 * 如果哪天有人把短路点挪到身份解析之后，未绑凭据的开发会被 {@code IdentityUnresolvedException}
 * 以「身份未绑定」为名挡住一次<b>本该成功</b>的生成——用一个不存在的风险拒绝一件正常的事。</p>
 */
@SpringBootTest
@Transactional
class PlatformPushDisabledTest {

    @Autowired
    private PlatformGenCoordinator coordinator;
    @Autowired
    private PatchBundleService patchBundleService;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private com.bank.aird.service.identity.GitCredentialService gitCredentialService;
    @Autowired
    private com.bank.aird.infra.GitLabApiClient gitLabApiClient;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private AuditLogRepository auditLogRepository;

    @org.junit.jupiter.api.BeforeEach
    void resetMock() {
        gitLabApiClient.resetMock();
    }

    private Repo repo(String key) {
        // 刻意不配负责人 Git 身份、不绑个人凭据：默认路径不需要它们
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, null));
    }

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-NOPUSH-" + r.getId());
        r.setTitle("只生成不推送需求");
        r.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        Requirement saved = requirementRepository.save(r);
        UserStory s = new UserStory();
        s.setId(idGenerator.nextId());
        s.setCode("US-NOPUSH-" + s.getId());
        s.setRequirementId(saved.getId());
        s.setTitle(saved.getTitle() + " 特性故事");
        s.setCreatedAt(Instant.now());
        s.setUpdatedAt(Instant.now());
        userStoryRepository.save(s);
        return saved;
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

    private int count(String sql, Object... args) {
        Integer n = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    @Test
    @DisplayName("默认：停在「已生成」，无分支无提交无 MR，但产物已落库、补丁包不是空包")
    void defaultStopsAfterGenerationAndBundleIsNotEmpty() {
        Repo repo = repo("nopush");
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        User dev = userRepository.findByUsername("dev").orElseThrow();
        // **只读**凭据：导出补丁包要读基线才能判"新增/修改/删除"，这是路径C 的既有前提
        // （与"推送"无关——这里给的是读权限，不是写权限）。
        // 生成阶段本身不需要它，那是下面 unboundCredentialDoesNotBlockGeneration 证的事。
        gitCredentialService.bind(dev.getId(), repo.getId(), GitCredentialType.PAT, "glpat-nopush-read", null, null);
        // 预置默认分支：导出补丁包要用它当基线判断「新增/修改/删除」。
        // mock 客户端不会自动长出一条 main，这里显式建一条（等价于真实仓库本来就有默认分支）。
        String projectRef = repo.getProjectId() != null && !repo.getProjectId().isBlank()
                ? repo.getProjectId() : repo.getRepoKey();
        gitLabApiClient.createBranch(projectRef, "main", null, "glpat-nopush-read");

        List<CodeGenTask> tasks = coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName());
        assertEquals(1, tasks.size());
        CodeGenTask task = tasks.get(0);

        // 1. 停在生成：这是<正常终态>，不是失败。状态语义与「平台代 push 失败」必须能分开
        assertEquals(CodeGenMode.PLATFORM, task.getMode());
        assertEquals(CodeGenStatus.GENERATED, task.getStatus(),
                "默认路径应停在「已生成」；若走到 PUSHED/REVIEWING，说明短路点失效了");
        assertNull(task.getCommitSha(), "没推送就不该有提交 sha");
        assertNull(task.getMrIid(), "没推送就不该建 MR");

        // 2. 产物真的落库了 —— 补丁包唯一的素材来源
        assertTrue(count("select count(*) from code_gen_file where task_id = ?", task.getId()) > 0,
                "默认路径必须有产物，否则「平台只生成代码」这句话是空的");

        // 3. outbox 一行都不该有：短路点必须在 open() 之前。
        //    有 outbox 说明已经准备好推送（甚至可能推送过），那就不是「只生成」了
        assertEquals(0, count("select count(*) from codegen_publish_outbox where code_gen_task_id = ?", task.getId()),
                "默认路径不该留下推送开单");

        // 4. 补丁包能导出且非空（★ 短路点挪到 saveForTask 之前时，这一条立刻红）
        PatchBundleService.Bundle bundle = patchBundleService.export(task.getId(), dev.getId(), dev.getName());
        assertNotNull(bundle, "补丁包应能导出");
        assertTrue(bundle.fileCount() > 0, "补丁包里必须有文件：" + bundle);
        assertTrue(bundle.zip() != null && bundle.zip().length > 0, "zip 不能是空字节");

        // 5. 审计说得清「为什么停在这里」——否则运维只会看到一批「已生成」不动，不知道是配置
        //    用仓储查而不是裸 SQL：列名与实体映射由 JPA 负责，写错列名会让这条断言永远绿
        assertTrue(auditLogRepository.findAll().stream()
                        .anyMatch(a -> "CODEGEN_PUSH_SKIPPED".equals(a.getAction())
                                && req.getId().equals(a.getRequirementId())),
                "必须留一条「按配置跳过推送」的审计");
    }

    @Test
    @DisplayName("未绑个人凭据也不阻断：这条路不 push，用不着身份")
    void unboundCredentialDoesNotBlockGeneration() {
        Repo repo = repo("nopush2");
        Requirement req = requirement();
        link(req.getId(), repo.getId());
        User dev = userRepository.findByUsername("dev").orElseThrow();

        List<CodeGenTask> tasks = coordinator.run(req.getId(), List.of(repo.getId()), dev.getId(), dev.getName());

        // 这条用例的价值在"没抛异常"：路径A 在这里会 fail-closed 抛 IdentityUnresolvedException
        assertEquals(CodeGenStatus.GENERATED, tasks.get(0).getStatus());
        assertTrue(auditLogRepository.findAll().stream()
                        .noneMatch(a -> "CODEGEN_IDENTITY_BLOCKED".equals(a.getAction())
                                && req.getId().equals(a.getRequirementId())),
                "默认路径不该解析身份，也就不该有身份阻断留痕");
    }
}
