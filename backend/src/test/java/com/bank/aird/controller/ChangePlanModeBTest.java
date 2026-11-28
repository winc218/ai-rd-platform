package com.bank.aird.controller;

import com.bank.aird.ai.AiGateway;
import com.bank.aird.ai.AiResult;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * <b>开关打开时的两条对照判据：模式A 出计划、模式B 一点反应都没有。</b>
 *
 * <h3>AC16 为什么要单独一条</h3>
 * <p>开关是全局的，而模式B 的代码由本地 Agent 生成（{@code LocalAgentGenCoordinator}），
 * 平台根本没有"生成前"这个时刻可拦。如果分叉只判 {@code planEnabled} 不判模式，
 * 模式B 会走进 {@code PlatformGenCoordinator} 的计划分支——或者在页面上渲染一块永远为空的计划面板。
 * 用户看到的是"我开了开关，模式B 就坏了"。所以这里必须<b>开关打开 + 模式B</b> 同时成立才测得到。</p>
 *
 * <h3>AC2 为什么也在这一条里</h3>
 * <p>它与 AC16 共用同一套夹具，只差一个 {@code mode}。放在一起，对照关系一眼可见：
 * 同一需求、同一开关，<b>PLATFORM 停在 PLAN_PENDING 且零产物，LOCAL 直接 BLOCKED 且零计划</b>。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.codegen.plan.enabled=true")
class ChangePlanModeBTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";
    private static final String PLAN_PATH = "src/main/java/com/bank/gen/PlannedService.java";
    private static final String PLAN_CONTENT = "package com.bank.gen;\n\npublic class PlannedService {\n}\n";

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private RepoService repoService;
    @Autowired
    private IdGenerator idGenerator;
    @Autowired
    private GitLabApiClient gitLabApiClient;

    @MockBean
    private AiGateway aiGateway;

    private Long requirementId;
    private Long repoId;

    @BeforeEach
    void seed() {
        gitLabApiClient.resetMock();

        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("dev@bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("dev-git");
        dev = userRepository.save(dev);

        Repo repo = repoService.create(new RepoCreateRequest("仓库plan-on", "plan-on",
                "http://gitlab.intra/x/plan-on.git", null, "main", "职责 plan-on",
                "Java17", RepoType.BACKEND, "TOKEN", null, dev.getId()));
        repoId = repo.getId();

        Requirement requirement = new Requirement();
        requirement.setId(idGenerator.nextId());
        requirement.setCode("REQ-PLAN-ON-" + requirement.getId());
        requirement.setTitle("开关打开用例");
        requirement.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        requirement.setCreatedAt(Instant.now());
        requirement.setUpdatedAt(Instant.now());
        requirementRepository.save(requirement);
        requirementId = requirement.getId();

        ReqRepoLink link = new ReqRepoLink();
        link.setId(idGenerator.nextId());
        link.setRequirementId(requirementId);
        link.setRepoId(repoId);
        link.setSource(LinkSource.MANUAL);
        link.setCreatedAt(Instant.now());
        link.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.save(link);

        UserStory story = new UserStory();
        story.setId(idGenerator.nextId());
        story.setCode("STORY-PLAN-ON-1");
        story.setTitle("出计划的用户故事");
        story.setRequirementId(requirementId);
        story.setPriority(3);
        story.setVersion(1);
        story.setActive(Boolean.TRUE);
        story.setCreatedAt(Instant.now());
        story.setUpdatedAt(Instant.now());
        userStoryRepository.save(story);

        // 计划调用：一条记录（路径 + 意图 + 变更类型 + 所属故事）
        when(aiGateway.planFiles(any(), any(), any())).thenReturn(AiResult.of(List.of(Map.of(
                "fileName", PLAN_PATH,
                "intent", "新增一个服务占位",
                "changeType", "create",
                "storyId", story.getId())), null));
    }

    @AfterEach
    void cleanup() {
        if (requirementId != null) {
            jdbcTemplate.update("delete from code_gen_plan_item where plan_id in "
                    + "(select id from code_gen_plan where task_id in "
                    + "(select id from code_gen_task where requirement_id = ?))", requirementId);
            jdbcTemplate.update("delete from code_gen_plan where task_id in "
                    + "(select id from code_gen_task where requirement_id = ?)", requirementId);
            jdbcTemplate.update("delete from code_gen_file where task_id in "
                    + "(select id from code_gen_task where requirement_id = ?)", requirementId);
            jdbcTemplate.update("delete from code_gen_task where requirement_id = ?", requirementId);
            jdbcTemplate.update("delete from req_repo_link where requirement_id = ?", requirementId);
            jdbcTemplate.update("delete from user_story where requirement_id = ?", requirementId);
            jdbcTemplate.update("delete from requirement where id = ?", requirementId);
        }
        if (repoId != null) {
            jdbcTemplate.update("delete from repo where id = ?", repoId);
        }
    }

    @Test
    @DisplayName("AC2 开关打开 + 模式A → 停在 PLAN_PENDING，落了计划行，code_gen_file 零行")
    void ac2PlatformWithPlanEnabledStopsAtPlanPending() throws Exception {
        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/tasks", login("admin"),
                Map.of("requirementId", requirementId, "mode", "PLATFORM"));
        assertEquals(200, resp.getStatusCode().value(), body(resp));

        List<Map<String, Object>> tasks = jdbcTemplate.queryForList(
                "select id, status from code_gen_task where requirement_id = ?", requirementId);
        assertEquals(1, tasks.size(), "应恰好一条任务：" + tasks);
        assertEquals("PLAN_PENDING", String.valueOf(tasks.get(0).get("status")),
                "开关打开时，模式A 必须停在'待确认改动计划'：" + tasks);

        Long taskId = ((Number) tasks.get(0).get("id")).longValue();
        assertEquals(1, count("select count(*) from code_gen_plan where task_id = ?", taskId),
                "每个任务一份当前计划");
        assertEquals(1, count("select count(*) from code_gen_plan_item i join code_gen_plan p "
                + "on i.plan_id = p.id where p.task_id = ?", taskId),
                "模型给了一条，就该落一行");
        // ★ AC2 的关键：这一步**一个文件都没生成**。落了产物就说明它偷偷跑了生成。
        assertEquals(0, count("select count(*) from code_gen_file where task_id = ?", taskId),
                "计划态必须是零产物——一旦落了文件，'确认后才生成'就是假话");
    }

    @Test
    @DisplayName("AC16 开关打开 + 模式B → 任务直接 BLOCKED，零计划、零 planFiles 调用")
    void ac16LocalModeIgnoresPlanSwitch() {
        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/tasks", login("admin"),
                Map.of("requirementId", requirementId, "mode", "LOCAL"));
        assertEquals(200, resp.getStatusCode().value(), body(resp));

        List<Map<String, Object>> tasks = jdbcTemplate.queryForList(
                "select id, status from code_gen_task where requirement_id = ?", requirementId);
        assertEquals(1, tasks.size(), "应恰好一条任务：" + tasks);
        assertEquals("BLOCKED", String.valueOf(tasks.get(0).get("status")),
                "模式B 的行为必须与开关无关：建任务即阻断：" + tasks);

        Long taskId = ((Number) tasks.get(0).get("id")).longValue();
        assertEquals(0, count("select count(*) from code_gen_plan where task_id = ?", taskId),
                "模式B 不该产生任何计划");
        verify(aiGateway, never()).planFiles(any(), any(), any());
    }

    // ---------- 小工具 ----------

    private int count(String sql, Long id) {
        Integer n = jdbcTemplate.queryForObject(sql, Integer.class, id);
        return n == null ? -1 : n;
    }

    private ResponseEntity<byte[]> post(String path, String token, Object payload) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return restTemplate.exchange(path, HttpMethod.POST, new HttpEntity<>(payload, headers), byte[].class);
    }

    private String body(ResponseEntity<byte[]> resp) {
        return new String(resp.getBody() == null ? new byte[0] : resp.getBody(), StandardCharsets.UTF_8);
    }

    private String login(String username) {
        ResponseEntity<Map> resp = restTemplate.postForEntity(LOGIN_URL,
                Map.of("username", username, "password", "123456"), Map.class);
        assertEquals(200, resp.getStatusCode().value(), "登录失败：" + username);
        Map<?, ?> body = resp.getBody();
        assertNotNull(body, "登录响应不应为空");
        Map<?, ?> data = (Map<?, ?>) body.get("data");
        assertNotNull(data, "登录响应缺少 data");
        return (String) data.get("token");
    }
}
