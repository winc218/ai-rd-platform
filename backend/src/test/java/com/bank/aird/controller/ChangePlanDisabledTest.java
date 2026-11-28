package com.bank.aird.controller;

import com.bank.aird.ai.AiGateway;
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

/**
 * <b>AC1：开关关闭时，P0-1 对系统的影响必须为零。</b>
 *
 * <h3>为什么这一条比功能本身重要</h3>
 * <p>本功能默认关闭。默认关闭的意义不是"少个功能"，而是<b>"合进去不影响任何人"</b>——
 * 一旦关闭态偷偷写了一张表、或者把任务推进到一个新状态，所有现有客户的行为都变了，
 * 而他们的页面上会多出一个没人认识的"待确认改动计划"。</p>
 *
 * <h3>判据怎么选</h3>
 * <p>不看返回码（这条 AF 的被测对象根本不是 HTTP 语义，而是"有没有走计划分支"）：</p>
 * <ol>
 *   <li>{@code aiGateway.planFiles} <b>一次都没被调用</b>——走了计划分支就必然调它；</li>
 *   <li>{@code code_gen_plan} / {@code code_gen_plan_item} <b>0 行</b>；</li>
 *   <li>任务状态<b>不出现</b> {@code PLAN_PENDING} / {@code PLAN_CONFIRMED}；</li>
 *   <li>请求不许被打成 <b>5xx</b>——关闭态新增的代码若在生成链路上抛异常，用户会看到"系统错误"。</li>
 * </ol>
 * <p>第 1 条是主判据：它直接盯着"有没有走那条新分支"，而不是从结果反推。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChangePlanDisabledTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";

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
    /** Mock 化的 GitLab：本用例不关心推送，只关心"有没有走计划分支"。 */
    @Autowired
    private GitLabApiClient gitLabApiClient;

    /** 计划调用是"走了计划分支"的唯一直接证据。 */
    @MockBean
    private AiGateway aiGateway;

    private Long requirementId;
    private Long repoId;
    private Long userId;

    @BeforeEach
    void seed() {
        gitLabApiClient.resetMock();

        User dev = userRepository.findByUsername("dev").orElseThrow();
        dev.setGitName("张开发");
        dev.setGitEmail("dev@bank.com");
        dev.setGitEmailVerified(true);
        dev.setGitAccountRef("dev-git");
        dev = userRepository.save(dev);
        userId = dev.getId();

        Repo repo = repoService.create(new RepoCreateRequest("仓库plan-off", "plan-off",
                "http://gitlab.intra/x/plan-off.git", null, "main", "职责 plan-off",
                "Java17", RepoType.BACKEND, "TOKEN", null, dev.getId()));
        repoId = repo.getId();

        Requirement requirement = new Requirement();
        requirement.setId(idGenerator.nextId());
        requirement.setCode("REQ-PLAN-OFF-" + requirement.getId());
        requirement.setTitle("关闭态用例");
        requirement.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        requirement.setCreatedAt(Instant.now());
        requirement.setUpdatedAt(Instant.now());
        requirementRepository.save(requirement);
        requirementId = requirement.getId();

        // 【必须有故事】第一版夹具没给故事，于是 createChangePlan 在调 planFiles 之前就抛了
        // "还没有确认的特性故事" —— 结果"没调 planFiles / 没写计划表"这三条**与开关无关地自动成立**。
        // 变异（强制走计划分支）照样全绿，说明判据当时在验空气。
        // 给了故事之后，变异会让 planFiles 真的被调到、计划表真的被写 → 断言才会红。
        UserStory story = new UserStory();
        story.setId(idGenerator.nextId());
        story.setCode("STORY-PLAN-OFF-1");
        story.setTitle("关闭态用例的故事");
        story.setRequirementId(requirementId);
        story.setPriority(3);
        story.setVersion(1);
        story.setActive(Boolean.TRUE);
        story.setCreatedAt(Instant.now());
        story.setUpdatedAt(Instant.now());
        userStoryRepository.save(story);

        ReqRepoLink link = new ReqRepoLink();
        link.setId(idGenerator.nextId());
        link.setRequirementId(requirementId);
        link.setRepoId(repoId);
        link.setSource(LinkSource.MANUAL);
        link.setCreatedAt(Instant.now());
        link.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.save(link);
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
    @DisplayName("AC1a/b 关闭态：不调 planFiles、不写计划表、任务状态不出现 PLAN_*、不打成 5xx")
    void ac1DisabledPlanLeavesNoTrace() {
        ResponseEntity<byte[]> resp = post("/api/v1/code-gen/tasks", login("admin"),
                Map.of("requirementId", requirementId, "mode", "PLATFORM"));

        // ① 主判据：计划分支一次都没走
        verify(aiGateway, never()).planFiles(any(), any(), any());

        // ② 计划表 0 行
        assertEquals(0, count("select count(*) from code_gen_plan where task_id in "
                + "(select id from code_gen_task where requirement_id = ?)"), "关闭态不许写计划表");
        assertEquals(0, count("select count(*) from code_gen_plan_item where plan_id in "
                + "(select id from code_gen_plan where task_id in "
                + "(select id from code_gen_task where requirement_id = ?))"), "关闭态不许写计划明细");

        // ③ 状态不出现新值（"没写表"但"把状态改了"同样是行为变更）
        List<String> statuses = jdbcTemplate.queryForList(
                "select status from code_gen_task where requirement_id = ?", String.class, requirementId);
        assertFalse(statuses.isEmpty(), "任务行应该已被创建（否则本用例什么都没测到）");
        assertFalse(statuses.contains("PLAN_PENDING"), "关闭态出现 PLAN_PENDING：" + statuses);
        assertFalse(statuses.contains("PLAN_CONFIRMED"), "关闭态出现 PLAN_CONFIRMED：" + statuses);

        // ④ 不许 5xx：关闭态新增代码若在生成链路上抛异常，用户会看到"系统错误"
        assertTrue(resp.getStatusCode().value() < 500,
                "关闭态把请求打成 5xx，等于给所有现有客户加了一个故障："
                        + resp.getStatusCode().value() + " " + body(resp));
    }

    @Test
    @DisplayName("AC1c 关闭态：计划读取接口返回 data=null（前端据此什么都不渲染）")
    void ac1PlanReadReturnsNullWhenDisabled() throws Exception {
        String token = login("admin");
        post("/api/v1/code-gen/tasks", token,
                Map.of("requirementId", requirementId, "mode", "PLATFORM"));

        List<Long> taskIds = jdbcTemplate.queryForList(
                "select id from code_gen_task where requirement_id = ?", Long.class, requirementId);
        assertFalse(taskIds.isEmpty(), "需要一条任务才能读它的计划");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        ResponseEntity<byte[]> resp = restTemplate.exchange(
                "/api/v1/code-gen/tasks/" + taskIds.get(0) + "/change-plan",
                HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
        assertEquals(200, resp.getStatusCode().value(), body(resp));
        assertEquals("null", body(resp).split("\"data\":")[1].trim().replaceAll("}$", ""),
                "没有计划时 data 必须是 null（不是 {}、不是 []）：" + body(resp));
    }

    // ---------- 小工具 ----------

    private int count(String sql) {
        Integer n = jdbcTemplate.queryForObject(sql, Integer.class, requirementId);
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
