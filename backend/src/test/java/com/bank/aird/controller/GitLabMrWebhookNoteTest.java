package com.bank.aird.controller;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Repo;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RepoType;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.repo.RepoService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>note 事件</b>的落库判据（AC1/AC2/AC4/AC5/AC6/AC7/AC8）。
 *
 * <p>为什么这些用例必须走 HTTP 而不是直接调 service：本类要钉住的核心是一条<b>响应语义</b>——
 * 「与平台无关的事件一律 200，绝不 4xx」。GitLab 对非 2xx 会重试，连续失败可能<b>自动禁用 hook</b>，
 * 所以一次「这条 Issue 评论与我无关」若落成 404，代价是整个集成停掉。
 * 断言 HTTP 状态码只能在 HTTP 层做；service 返回的是 {@code IngestResult}，看不出 200 还是 404。</p>
 *
 * <p>同时钉住一条<b>静默错误</b>：note 事件里 {@code object_attributes.iid} 是 note 自己的 iid。
 * 夹具里故意写了 {@code 9999}，正确答案是 {@code merge_request.iid=7}——
 * 用错了不会报错、不会告警，只会把评审意见挂到别人的 MR 上（设计 §八-4）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.gitlab.webhook-secret=test-webhook-secret")
class GitLabMrWebhookNoteTest {

    private static final String WEBHOOK = "/api/v1/webhooks/gitlab/mr-approval";
    private static final String SECRET = "test-webhook-secret";
    private static final String FIXTURES = "/fixtures/gitlab/";
    /** 固定 project.id：夹具是静态 JSON，只能钉一个值；每个用例前按它清理历史数据。 */
    private static final String PROJECT_ID = "9900";
    /** 夹具里 {@code object_attributes.iid} 的诱饵值：若被当成 MR iid，AC1 会立刻红。 */
    private static final long DECOY_NOTE_IID = 9999L;
    private static final int MR_IID = 7;

    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private RepoService repoService;
    @Autowired
    private IdGenerator idGenerator;

    private Repo repo;

    @BeforeEach
    void setUp() {
        cleanProject();
        repo = repoService.create(new RepoCreateRequest("评审意见测试仓库", "mr-note-" + System.nanoTime(),
                "http://gitlab.intra/order/order-backend", PROJECT_ID, "main", "订单域后端服务",
                "Java17/SpringBoot3", RepoType.BACKEND, "TOKEN", null, null));
    }

    @Test
    @DisplayName("AC1 行内意见逐字段落库，且 MR iid 取 merge_request.iid（不是 note 自己的 iid）")
    void diffNoteIsStoredFieldByField() throws Exception {
        JsonNode data = postWebhook("note-diff-new-line.json");

        assertEquals(1, data.path("stored").asInt(), "这条事件与平台有关，必须认下来");
        assertEquals(1, data.path("inserted").asInt());
        assertEquals(0, data.path("updated").asInt());
        assertTrue(data.path("ignored").isNull(), "正常处理时不应有 ignored 原因");

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "select * from mr_review_note where repo_id = ? and gitlab_note_id = ?", repo.getId(), 1244L);

        assertEquals(MR_IID, ((Number) row.get("mr_iid")).intValue(),
                "必须是 merge_request.iid=7；若为 " + DECOY_NOTE_IID + " 说明读了 object_attributes.iid —— "
                        + "那是 note 自己的 iid，意见会静默挂到别人的 MR 上");
        assertEquals("DIFF_NOTE", row.get("note_type"));
        assertEquals("src/main/java/com/bank/order/pay/PayService.java", row.get("file_path"));
        assertEquals(42, ((Number) row.get("line_number")).intValue());
        assertEquals("reviewer.li", row.get("author_username"));
        assertEquals("这里没有判空，orderId 为 null 时会 NPE。", row.get("body"), "正文必须原样，不截断不改写");
        assertEquals(Boolean.FALSE, row.get("resolved"), "GitLab 给 false 就存 false");
        assertEquals(Boolean.FALSE, row.get("author_is_platform_user"), "作者未在平台登记 → false（仅展示标记）");
        assertEquals("WEBHOOK", row.get("source"));
        assertNotNull(row.get("discussion_id"), "discussion_id 要留住，页面靠它归并同一条讨论");
        assertEquals(Instant.parse("2024-05-06T09:12:31Z"),
                ((Timestamp) row.get("gitlab_created_at")).toInstant(),
                "gitlab_created_at 是 GitLab 侧时间，不是入库时间");
        assertNotNull(row.get("fetched_at"));
        assertNotNull(row.get("created_at"));
    }

    @Test
    @DisplayName("AC2 同一 payload 投两次 → 仍 1 行，且 created_at 一个字都不动")
    void sameEventTwiceStaysOneRow() throws Exception {
        postWebhook("note-diff-new-line.json");
        Instant createdAtBefore = readInstant(1244L, "created_at");
        Instant fetchedAtBefore = readInstant(1244L, "fetched_at");

        JsonNode second = postWebhook("note-diff-new-line.json");

        assertEquals(1, second.path("stored").asInt(), "重投仍被认下来（GitLab 重投是常态）");
        assertEquals(0, second.path("inserted").asInt(), "不许新增行");
        assertEquals(0, second.path("updated").asInt(), "没有任何变化 → 不写库、不计数（AC9 同一条口径）");
        assertEquals(1, countNotes(), "行数恒为 1");
        assertEquals(createdAtBefore, readInstant(1244L, "created_at"), "created_at 永不变");
        assertEquals(fetchedAtBefore, readInstant(1244L, "fetched_at"), "fetched_at 是「首次入库」，永不更新");
    }

    @Test
    @DisplayName("AC4 Issue 评论与系统消息：200 + ignored + 0 行，且绝不允许 4xx")
    void nonMergeRequestAndSystemNotesAreIgnoredWithoutClientError() throws Exception {
        long before = countNotes();

        ResponseEntity<byte[]> issue = postWebhookRaw("note-issue-noteable.json");
        assertEquals(200, issue.getStatusCode().value(),
                "Issue 评论与平台无关：必须 200。返 4xx 会让 GitLab 重试、连续失败可能自动禁用 hook");
        assertEquals("NOT_MERGE_REQUEST_NOTE", data(issue).path("ignored").asText());

        ResponseEntity<byte[]> system = postWebhookRaw("note-system-added-commit.json");
        assertEquals(200, system.getStatusCode().value(), "系统消息同样必须 200");
        assertEquals("SYSTEM_NOTE", data(system).path("ignored").asText());

        assertEquals(before, countNotes(), "两种事件都一行不落");
    }

    @Test
    @DisplayName("AC6 project 映射不到仓库：200 + WARN + 0 行（不是 404）")
    void unknownProjectIsIgnoredNotRejected() throws Exception {
        long before = countNotes();

        ResponseEntity<byte[]> resp = postWebhookRaw("note-unknown-project.json");

        assertEquals(200, resp.getStatusCode().value(),
                "没有页面能展示它，但也不能 404——404 会让 GitLab 一直重投直到禁用 hook");
        assertEquals("UNKNOWN_PROJECT", data(resp).path("ignored").asText());
        assertEquals(before, countNotes(), "一行都不该落");
    }

    @Test
    @DisplayName("AC5 该 MR 还没有任务也照样落库；建好任务后 GET 能读到（关联走 repoId+mrIid，不是 task_id）")
    void noteIsStoredEvenBeforeTaskExists() throws Exception {
        postWebhook("note-diff-new-line.json");
        assertEquals(1, countNotes(), "webhook 到达时任务可能还不存在，意见不能因此丢掉");

        Long taskId = createTask("7");

        JsonNode page = getJson("/api/v1/code-gen/tasks/" + taskId + "/mr-review-notes", login("admin"));
        assertEquals(1, page.path("total").asInt(), "关联键是 (repoId, mrIid)，建任务之后就能看到");
        assertEquals("7", page.path("mrIid").asText());
        assertEquals(1, page.path("diffNotes").size());
        assertEquals("src/main/java/com/bank/order/pay/PayService.java",
                page.path("diffNotes").get(0).path("filePath").asText());
    }

    @Test
    @DisplayName("AC7 整体评论：OVERALL_NOTE + 文件/行号为 NULL、resolved 为 NULL（不是 false），且在 overall 分组里")
    void overallNoteIsKeptInOverallGroup() throws Exception {
        JsonNode data = postWebhook("note-overall-individual.json");
        assertEquals(1, data.path("stored").asInt(),
                "整体评论信息量最大（「整体方向不对」），丢掉它等于平台在最重要的判断上继续不知情");

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "select * from mr_review_note where repo_id = ? and gitlab_note_id = ?", repo.getId(), 1245L);
        assertEquals("OVERALL_NOTE", row.get("note_type"));
        assertNull(row.get("file_path"), "整体评论没有文件");
        assertNull(row.get("line_number"), "整体评论没有行号");
        assertNull(row.get("resolved"), "resolvable=false → 不适用。填 false 就是平台替 GitLab 判定「未解决」");
        assertEquals(MR_IID, ((Number) row.get("mr_iid")).intValue(), "merge_request.iid 缺失时用 noteable_iid 兜底");

        Long taskId = createTask("7");
        JsonNode page = getJson("/api/v1/code-gen/tasks/" + taskId + "/mr-review-notes", login("admin"));
        assertEquals(1, page.path("overallNotes").size(), "必须出现在 overall 分组里，不能被丢弃");
        assertEquals(0, page.path("diffNotes").size());
        assertTrue(page.path("overallNotes").get(0).path("resolved").isNull(),
                "序列化后仍要是 null：前端据此显示「不适用」而不是「未解决」");
    }

    @Test
    @DisplayName("AC8 resolved 由 false 翻成 true：更新同一行、行数不变、created_at 不变")
    void resolvedFlipsOnSameRow() throws Exception {
        postWebhook("note-diff-new-line.json");
        Instant createdAtBefore = readInstant(1244L, "created_at");
        assertEquals(Boolean.FALSE, readResolved(1244L));

        JsonNode update = postWebhook("note-diff-resolved.json");

        assertEquals(0, update.path("inserted").asInt());
        assertEquals(1, update.path("updated").asInt(), "resolved 变了 → 必刷");
        assertEquals(1, countNotes(), "同一条 note 不许变成两行");
        assertEquals(Boolean.TRUE, readResolved(1244L), "照抄 GitLab 的 true");
        assertEquals(createdAtBefore, readInstant(1244L, "created_at"), "created_at 永不变");
        assertTrue(readBody(1244L).contains("已补"), "gitlab_updated_at 变化 → 正文要跟着刷新");
    }

    @Test
    @DisplayName("AC3 secret 已配置但 token 错 → 403 且一行不落（note 事件同样不得放松校验）")
    void wrongTokenRejectsNoteEventWithoutWriting() throws Exception {
        long before = countNotes();

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Gitlab-Token", "wrong-token");
        ResponseEntity<byte[]> resp = restTemplate.exchange(WEBHOOK, HttpMethod.POST,
                new HttpEntity<>(fixtureText("note-diff-new-line.json"), headers), byte[].class);

        assertEquals(403, resp.getStatusCode().value(), "token 校验是第一句，note 分支不得绕过");
        assertEquals(before, countNotes(), "被拒的请求一条都不许落库");
    }

    // ==================== 脚手架 ====================

    private JsonNode postWebhook(String fixture) throws Exception {
        return data(postWebhookRaw(fixture));
    }

    private ResponseEntity<byte[]> postWebhookRaw(String fixture) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Gitlab-Token", SECRET);
        return restTemplate.exchange(WEBHOOK, HttpMethod.POST,
                new HttpEntity<>(fixtureText(fixture), headers), byte[].class);
    }

    private JsonNode data(ResponseEntity<byte[]> resp) throws Exception {
        String body = new String(resp.getBody() == null ? new byte[0] : resp.getBody(), StandardCharsets.UTF_8);
        assertEquals(200, resp.getStatusCode().value(), body);
        JsonNode root = mapper.readTree(body);
        assertEquals(0, root.path("code").asInt(), body);
        return root.path("data");
    }

    private String fixtureText(String name) throws Exception {
        try (InputStream in = getClass().getResourceAsStream(FIXTURES + name)) {
            assertNotNull(in, "夹具缺失：" + FIXTURES + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private long countNotes() {
        Long n = jdbcTemplate.queryForObject("select count(*) from mr_review_note where repo_id = ? and mr_iid = ?",
                Long.class, repo.getId(), MR_IID);
        return n == null ? 0L : n;
    }

    private Instant readInstant(long noteId, String column) {
        Timestamp ts = jdbcTemplate.queryForObject(
                "select " + column + " from mr_review_note where repo_id = ? and gitlab_note_id = ?",
                Timestamp.class, repo.getId(), noteId);
        return ts == null ? null : ts.toInstant();
    }

    private Boolean readResolved(long noteId) {
        return jdbcTemplate.queryForObject(
                "select resolved from mr_review_note where repo_id = ? and gitlab_note_id = ?",
                Boolean.class, repo.getId(), noteId);
    }

    private String readBody(long noteId) {
        return jdbcTemplate.queryForObject(
                "select body from mr_review_note where repo_id = ? and gitlab_note_id = ?",
                String.class, repo.getId(), noteId);
    }

    private Long createTask(String mrIid) {
        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(1L);
        task.setRepoId(repo.getId());
        task.setMode(CodeGenMode.PLATFORM);
        task.setStatus(CodeGenStatus.GENERATED);
        task.setBranchName("feature/mr-note-" + task.getId());
        task.setMrIid(mrIid);
        task.setGitlabVerified(false);
        task.setRetryRound(0);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        return codeGenTaskRepository.save(task).getId();
    }

    private JsonNode getJson(String path, String token) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        ResponseEntity<byte[]> resp = restTemplate.exchange(path, HttpMethod.GET,
                new HttpEntity<>(headers), byte[].class);
        String body = new String(resp.getBody() == null ? new byte[0] : resp.getBody(), StandardCharsets.UTF_8);
        assertEquals(200, resp.getStatusCode().value(), body);
        return mapper.readTree(body).path("data");
    }

    private String login(String username) {
        ResponseEntity<Map> resp = restTemplate.postForEntity("/api/v1/auth/login",
                Map.of("username", username, "password", "123456"), Map.class);
        assertEquals(200, resp.getStatusCode().value(), "登录失败：" + username);
        Map<?, ?> body = resp.getBody();
        assertNotNull(body, "登录响应不应为空");
        Map<?, ?> data = (Map<?, ?>) body.get("data");
        assertNotNull(data, "登录响应缺少 data");
        return (String) data.get("token");
    }

    /**
     * 清掉上一次运行留下的 project 9900 仓库（H2 内存库在同一个 JVM 里跨 Spring 上下文存活，
     * 不清就会「查出来 3 行」这类与顺序有关的幽灵失败）。
     */
    private void cleanProject() {
        List<Long> stale = jdbcTemplate.queryForList(
                "select id from repo where project_id = ?", Long.class, PROJECT_ID);
        for (Long repoId : stale) {
            jdbcTemplate.update("delete from mr_review_note where repo_id = ?", repoId);
            jdbcTemplate.update("delete from code_gen_task where repo_id = ?", repoId);
            jdbcTemplate.update("delete from repo where id = ?", repoId);
        }
        assertFalse(repoRepository.findFirstByProjectId(PROJECT_ID).isPresent(),
                "清理后不该还有 project_id=" + PROJECT_ID + " 的仓库");
    }
}
