package com.bank.aird.controller;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Repo;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RepoType;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RepoRepository;
import com.bank.aird.service.repo.RepoService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * QA 补充的<b>边界用例</b>：正文与时间的字段形状（AC1「逐字段相等」的毛边）。
 *
 * <p>三条判据的来历：</p>
 * <ol>
 *   <li><b>正文两个字段名</b>：REST 的 discussions 接口叫 {@code body}、webhook 事件叫 {@code note}。
 *       客户端两种都读，而 webhook 分支只读 {@code note}。本类把"只给 body / 都不给"的结果钉住，
 *       免得将来有人把两条路的容错口径调成不一致却没人发现。
 *       <b>2026-12-01 更新（QA 报口径分叉后统一）</b>：两处结论都变了，且现在两侧一致——
 *       ① 两个字段<b>都认</b>（顺序 {@code note} → {@code body}）：只给 {@code body} 的 payload
 *       也能落库，不再是"webhook 丢、REST 存"；
 *       ② 两个都没有 → 两侧<b>都丢弃</b>（webhook 计 MALFORMED、REST 计 failed），
 *       不再出现"REST 落一条空正文"。空正文在页面上只是"写得短"，但审计证据已经丢了。</li>
 *   <li><b>时间缺失/不可解析</b>：时间列 NOT NULL，猜 now 等于把"平台何时看见"写成"GitLab 何时写的"。
 *       本类验证两条路的结论一致：<b>整条丢弃</b>（不是落一条时间为空的行）。</li>
 *   <li><b>created_at 缺失但 updated_at 在</b>：实现里两者互为兜底，本类钉住这个兜底真的生效。</li>
 * </ol>
 *
 * <p>本类只做断言，不改产品代码；发现不一致在报告里分级，由工程师决定改不改。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.gitlab.webhook-secret=test-webhook-secret")
class MrReviewNotePayloadEdgeTest {

    private static final String WEBHOOK = "/api/v1/webhooks/gitlab/mr-approval";
    private static final String SECRET = "test-webhook-secret";
    /** 与 GitLabMrWebhookNoteTest(9900) 错开，避免两个类互相清理对方的夹具。 */
    private static final String PROJECT_ID = "9911";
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
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private IdGenerator idGenerator;

    private Repo repo;

    @BeforeEach
    void setUp() {
        cleanProject();
        gitLabApiClient.resetMock();
        repo = repoService.create(new RepoCreateRequest("评审意见边界仓库", "mr-note-edge-" + System.nanoTime(),
                "http://gitlab.intra/order/order-backend", PROJECT_ID, "main", "订单域后端服务",
                "Java17/SpringBoot3", RepoType.BACKEND, "TOKEN", null, null));
    }

    @Test
    @DisplayName("正文只在 body 字段 → 照常落库（note / body 两个字段名都认，顺序 note → body）")
    void webhookWithBodyFieldOnlyIsAccepted() throws Exception {
        JsonNode data = postNote(notePayload(6001L, "只看 body 的正文", "2024-05-06 09:12:31 UTC", false));

        assertEquals(1, data.path("stored").asInt(),
                "两个字段名都认：只认 note 会让这类 payload 整条丢掉，而 REST 侧同一条却能落库");
        assertEquals(1, countNotes());
        assertEquals("只看 body 的正文", jdbcTemplate.queryForObject(
                        "select body from mr_review_note where repo_id = ? and gitlab_note_id = ?",
                        String.class, repo.getId(), 6001L),
                "正文要原样落进来，不能因为字段名不同就落空");
    }

    @Test
    @DisplayName("正文两个字段都不给 → MALFORMED、0 行（webhook 侧结论）")
    void webhookWithoutAnyBodyIsMalformed() throws Exception {
        JsonNode data = postNote(notePayload(6002L, null, "2024-05-06 09:12:31 UTC"));

        assertEquals("MALFORMED", data.path("ignored").asText());
        assertEquals(0, countNotes());
    }

    @Test
    @DisplayName("REST 侧两个字段都不给 → 计 failed、一行不落（与 webhook 侧 MALFORMED 同一口径）")
    void restWithoutAnyBodyIsCountedFailed() {
        ObjectNode note = mapper.createObjectNode();
        note.put("id", 6003L);
        note.putObject("author").put("username", "reviewer.li");
        note.put("created_at", "2024-05-06T09:12:31.000Z");
        note.put("updated_at", "2024-05-06T09:12:31.000Z");
        note.put("system", false);
        note.put("resolvable", true);
        note.put("resolved", false);
        ObjectNode discussion = mapper.createObjectNode();
        discussion.put("id", "d-6003");
        discussion.putArray("notes").add(note);
        gitLabApiClient.simulateMockDiscussions(PROJECT_ID, String.valueOf(MR_IID), List.of(discussion));

        Map<?, ?> sync = postSync(createTask(String.valueOf(MR_IID)));

        assertEquals(0, ((Number) sync.get("inserted")).intValue(),
                "缺正文的那条不该落库：正文是审计证据，空串只是「看起来像一条短意见」");
        assertEquals(1, ((Number) sync.get("failed")).intValue(),
                "但要计入回执的 failed —— 否则用户只看到「少了 1 条」，只能怀疑平台丢数据");
        assertEquals(0, countNotes(), "一条空壳行都不该留下（与 webhook 侧 MALFORMED 同结论）");
    }

    @Test
    @DisplayName("created_at 与 updated_at 都不可解析 → MALFORMED、0 行（不猜 now，也不落时间为空的行）")
    void unparseableTimeDropsWholeNote() throws Exception {
        JsonNode data = postNote(notePayload(6004L, "正文", "2024/05/06 09:12:31"));

        assertEquals("MALFORMED", data.path("ignored").asText(),
                "时间列 NOT NULL，猜 now 会让「平台何时看见」与「GitLab 何时写的」混成一个数");
        assertEquals(0, countNotes());
    }

    @Test
    @DisplayName("created_at 缺失但 updated_at 在 → 用 updated_at 兜底照常落库（不是丢弃）")
    void missingCreatedAtFallsBackToUpdatedAt() throws Exception {
        ObjectNode payload = notePayload(6005L, "只有 updated_at 的正文", null);
        JsonNode data = postNote(payload);

        assertEquals(1, data.path("inserted").asInt(), "两个时间互为兜底，缺一个不影响落库");
        Instant stored = jdbcTemplate.queryForObject(
                "select gitlab_created_at from mr_review_note where repo_id = ? and gitlab_note_id = ?",
                Timestamp.class, repo.getId(), 6005L).toInstant();
        assertEquals(Instant.parse("2024-05-06T09:12:31Z"), stored,
                "兜底后仍必须是 GitLab 侧时间，不能变成入库时间");
    }

    // ==================== 脚手架 ====================

    /**
     * 造一个 note 事件 payload。
     *
     * @param bodyFieldOk true → 正文写进 {@code note}（webhook 正确字段）；false → 写进 {@code body}（诱饵）
     */
    private ObjectNode notePayload(long noteId, String body, String createdAt) {
        return notePayload(noteId, body, createdAt, true);
    }

    private ObjectNode notePayload(long noteId, String body, String createdAt, boolean bodyFieldOk) {
        ObjectNode attrs = mapper.createObjectNode();
        attrs.put("id", noteId);
        if (body != null) {
            attrs.put(bodyFieldOk ? "note" : "body", body);
        }
        attrs.put("noteable_type", "MergeRequest");
        attrs.put("noteable_iid", MR_IID);
        attrs.put("system", false);
        attrs.put("resolvable", true);
        attrs.put("resolved", false);
        if (createdAt != null) {
            attrs.put("created_at", createdAt);
        } else {
            attrs.put("updated_at", "2024-05-06 09:12:31 UTC");
        }
        ObjectNode payload = mapper.createObjectNode();
        payload.put("object_kind", "note");
        payload.putObject("user").put("username", "reviewer.li");
        payload.putObject("project").put("id", Integer.parseInt(PROJECT_ID));
        payload.set("object_attributes", attrs);
        return payload;
    }

    /** 上面三个便捷方法里，正文故意走 note 字段；本方法用于"只给 body"那条用例。 */
    private JsonNode postNote(ObjectNode payload) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Gitlab-Token", SECRET);
        ResponseEntity<byte[]> resp = restTemplate.exchange(WEBHOOK, HttpMethod.POST,
                new HttpEntity<>(mapper.writeValueAsString(payload), headers), byte[].class);
        String text = new String(resp.getBody() == null ? new byte[0] : resp.getBody(), StandardCharsets.UTF_8);
        assertEquals(200, resp.getStatusCode().value(), text);
        return mapper.readTree(text).path("data");
    }

    private Map<?, ?> postSync(Long taskId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(login("admin"));
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/v1/code-gen/tasks/" + taskId + "/mr-review-notes/sync",
                HttpMethod.POST, new HttpEntity<>(headers), Map.class);
        assertEquals(200, resp.getStatusCode().value(), "同步应当成功：" + resp.getBody());
        Map<?, ?> body = resp.getBody();
        assertNotNull(body);
        Map<?, ?> data = (Map<?, ?>) body.get("data");
        assertNotNull(data, "成功回执必须有 data（页面靠 syncedAt 区分成功与失败）：" + body);
        return data;
    }

    private long countNotes() {
        Long n = jdbcTemplate.queryForObject(
                "select count(*) from mr_review_note where repo_id = ?", Long.class, repo.getId());
        return n == null ? 0L : n;
    }

    private Long createTask(String mrIid) {
        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(1L);
        task.setRepoId(repo.getId());
        task.setMode(CodeGenMode.PLATFORM);
        task.setStatus(CodeGenStatus.GENERATED);
        task.setBranchName("feature/mr-note-edge-" + task.getId());
        task.setMrIid(mrIid);
        task.setGitlabVerified(false);
        task.setRetryRound(0);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        return codeGenTaskRepository.save(task).getId();
    }

    private String login(String username) {
        ResponseEntity<Map> resp = restTemplate.postForEntity("/api/v1/auth/login",
                Map.of("username", username, "password", "123456"), Map.class);
        assertEquals(200, resp.getStatusCode().value(), "登录失败：" + username);
        Map<?, ?> body = resp.getBody();
        assertNotNull(body);
        Map<?, ?> data = (Map<?, ?>) body.get("data");
        assertNotNull(data);
        return (String) data.get("token");
    }

    private void cleanProject() {
        List<Long> stale = jdbcTemplate.queryForList(
                "select id from repo where project_id = ?", Long.class, PROJECT_ID);
        for (Long repoId : stale) {
            jdbcTemplate.update("delete from mr_review_note where repo_id = ?", repoId);
            jdbcTemplate.update("delete from code_gen_task where repo_id = ?", repoId);
            jdbcTemplate.update("delete from repo where id = ?", repoId);
        }
        assertTrue(repoRepository.findFirstByProjectId(PROJECT_ID).isEmpty());
    }
}
