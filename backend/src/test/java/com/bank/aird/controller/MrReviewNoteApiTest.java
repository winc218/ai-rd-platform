package com.bank.aird.controller;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.MrReviewNote;
import com.bank.aird.entity.Repo;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RepoType;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.MrReviewNoteRepository;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 两个新端点的 <b>HTTP 层</b>判据：AC13（无权限 403 / 未登录 401 / 不泄露正文）、
 * AC14（无 MR → 409 + 一条可执行出路）、AC18（调前调后 {@code code_gen_task} 一个字段都不动）。
 *
 * <p><b>为什么只能在 HTTP 层测</b>：</p>
 * <ul>
 *   <li>返回码是<b>响应</b>的属性，服务层返回的是对象，看不出 403 / 409 的区别；</li>
 *   <li>泄露发生在<b>序列化阶段</b>——服务层抛异常、控制器却已经把意见正文拼进了错误体，
 *       这种情况服务层断言照样绿，而响应里已经有评审正文了；</li>
 *   <li>AC18 是"接口没有副作用"，只有真的调一次接口才谈得上"调前调后"。</li>
 * </ul>
 *
 * <p><b>为什么用 QA 当无权限账号</b>：{@code codegen:review-note:read} 在 V49 里<b>故意</b>只授给
 * 平台管理员(1) 与开发人员(3)，QA(4) 天然没有。补授会让本类变红且没有替代账号——
 * 这条用例就是那次"不要好心补齐"的理由。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MrReviewNoteApiTest {

    private static final String PROJECT_ID = "9900";
    private static final String MR_IID = "7";
    /** 故意起一个"看一眼就知道是谁"的正文/路径：泄露断言比的是这两个子串。 */
    private static final String SECRET_BODY = "SECRET-REVIEW-BODY-不要外泄";
    private static final String SECRET_PATH = "src/main/java/com/bank/gen/SecretReviewTarget.java";

    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RepoRepository repoRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private MrReviewNoteRepository noteRepository;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private IdGenerator idGenerator;

    private Repo repo;
    private Long taskId;

    @BeforeEach
    void setUp() {
        cleanProject();
        gitLabApiClient.resetMock();
        repo = repoService.create(new RepoCreateRequest("评审意见接口仓库", "mr-note-api-" + System.nanoTime(),
                "http://gitlab.intra/order/order-backend", PROJECT_ID, "main", "订单域后端服务",
                "Java17/SpringBoot3", RepoType.BACKEND, "TOKEN", null, null));
        taskId = createTask(MR_IID).getId();
        seedNote(910L, MrReviewNote.TYPE_DIFF, SECRET_PATH, 42);
    }

    @Test
    @DisplayName("AC13 QA 无 codegen:review-note:read → 两个接口都 403，响应体不含正文与文件路径")
    void qaWithoutPermissionIsForbiddenAndNothingLeaks() {
        String token = login("qa");

        ResponseEntity<byte[]> read = exchange(HttpMethod.GET, path(), token);
        assertEquals(403, read.getStatusCode().value(), "QA 没有该权限点，读意见必须被拒");
        assertNoLeak(read, "GET /mr-review-notes");

        ResponseEntity<byte[]> sync = exchange(HttpMethod.POST, path() + "/sync", token);
        assertEquals(403, sync.getStatusCode().value(), "同步同样要拒：它会把评审正文写进库，然后下一次读就能看到");
        assertNoLeak(sync, "POST /mr-review-notes/sync");
    }

    @Test
    @DisplayName("AC13 未登录 → 401（与 403 分开：一个是「你是谁」，一个是「你能干什么」）")
    void anonymousIsUnauthorized() {
        assertEquals(401, exchange(HttpMethod.GET, path(), null).getStatusCode().value());
        assertEquals(401, exchange(HttpMethod.POST, path() + "/sync", null).getStatusCode().value());
    }

    @Test
    @DisplayName("AC14 任务没有 mrIid → 409、含「还没有关联 MR」、不含「同步即可获取」这类不可执行指引")
    void noMrIidIsConflictWithActionableCopy() throws Exception {
        CodeGenTask noMr = createTask(null);
        String token = login("admin");

        ResponseEntity<byte[]> read = exchange(HttpMethod.GET,
                "/api/v1/code-gen/tasks/" + noMr.getId() + "/mr-review-notes", token);
        assertEquals(409, read.getStatusCode().value(), "没 MR 是状态冲突，不是参数错（与 retry-files 同口径）");
        String readBody = body(read);
        assertTrue(readBody.contains("还没有关联 MR"), "文案要指名问题：" + readBody);
        assertFalse(readBody.contains("同步即可获取"),
                "禁用词：没 MR 就无从同步。这句会让人反复点【同步一次】而永远失败：" + readBody);

        ResponseEntity<byte[]> sync = exchange(HttpMethod.POST,
                "/api/v1/code-gen/tasks/" + noMr.getId() + "/mr-review-notes/sync", token);
        assertEquals(409, sync.getStatusCode().value());
        assertTrue(body(sync).contains("还没有关联 MR"), body(sync));
    }

    @Test
    @DisplayName("AC18 调用两个接口前后 code_gen_task 的 status / updated_at 一个字都不动")
    void endpointsDoNotTouchTaskRow() throws Exception {
        gitLabApiClient.simulateMockDiscussions(PROJECT_ID, MR_IID, List.of(diffDiscussion(911L, "同步进来的意见")));
        Map<String, Object> before = taskRow(taskId);
        String token = login("admin");

        JsonNode page = data(exchange(HttpMethod.GET, path(), token));
        assertEquals(1, page.path("total").asInt(), "读接口要真的读到东西，否则「没动任务行」是因为什么都没做");

        JsonNode sync = data(exchange(HttpMethod.POST, path() + "/sync", token));
        assertEquals(1, sync.path("inserted").asInt(), "同步要真的写库");
        assertNotNull(sync.path("syncedAt").textValue(), "成功回执带 syncedAt");

        Map<String, Object> after = taskRow(taskId);
        assertEquals(before.get("status"), after.get("status"), "评审意见回流不许推进任务状态");
        assertEquals(((Timestamp) before.get("updated_at")).toInstant(),
                ((Timestamp) after.get("updated_at")).toInstant(),
                "updated_at 被改，会让「这个任务什么时候被动过」永远说不清");
    }

    // ==================== 脚手架 ====================

    private String path() {
        return "/api/v1/code-gen/tasks/" + taskId + "/mr-review-notes";
    }

    private void assertNoLeak(ResponseEntity<byte[]> resp, String what) {
        String text = body(resp);
        // 403 体里带一条提示语是正常的；带<b>业务数据</b>才是泄露。
        assertFalse(text.contains("SECRET-REVIEW-BODY"), what + " 的 403 响应体里出现了评审正文：" + text);
        assertFalse(text.contains(SECRET_PATH), what + " 的 403 响应体里出现了文件路径：" + text);
        assertFalse(text.contains("SecretReviewTarget"), what + " 的 403 响应体里出现了类名：" + text);
        assertFalse(text.contains("\"total\""), what + " 的 403 响应体里出现了计数：" + text);
    }

    private ResponseEntity<byte[]> exchange(HttpMethod method, String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        headers.setContentType(MediaType.APPLICATION_JSON);
        return restTemplate.exchange(path, method, new HttpEntity<>(headers), byte[].class);
    }

    private JsonNode data(ResponseEntity<byte[]> resp) throws Exception {
        String text = body(resp);
        assertEquals(200, resp.getStatusCode().value(), text);
        return mapper.readTree(text).path("data");
    }

    private String body(ResponseEntity<byte[]> resp) {
        return new String(resp.getBody() == null ? new byte[0] : resp.getBody(), StandardCharsets.UTF_8);
    }

    private Map<String, Object> taskRow(Long id) {
        return jdbcTemplate.queryForMap("select status, updated_at from code_gen_task where id = ?", id);
    }

    private void seedNote(long noteId, String type, String filePath, Integer lineNumber) {
        Instant now = Instant.now();
        MrReviewNote note = new MrReviewNote();
        note.setId(idGenerator.nextId());
        note.setRepoId(repo.getId());
        note.setMrIid(Integer.valueOf(MR_IID));
        note.setGitlabNoteId(noteId);
        note.setDiscussionId("disc-" + noteId);
        note.setNoteType(type);
        note.setFilePath(filePath);
        note.setLineNumber(lineNumber);
        note.setAuthorUsername("reviewer.li");
        note.setAuthorIsPlatformUser(false);
        note.setBody(SECRET_BODY);
        note.setResolved(Boolean.FALSE);
        note.setSource(MrReviewNote.SOURCE_WEBHOOK);
        note.setGitlabCreatedAt(now);
        note.setGitlabUpdatedAt(now);
        note.setFetchedAt(now);
        note.setCreatedAt(now);
        note.setUpdatedAt(now);
        noteRepository.save(note);
    }

    private JsonNode diffDiscussion(long noteId, String body) {
        ObjectNode note = mapper.createObjectNode();
        note.put("id", noteId);
        note.put("body", body);
        note.putObject("author").put("username", "reviewer.li");
        note.put("created_at", "2024-05-06T09:12:31.000Z");
        note.put("updated_at", "2024-05-06T09:12:31.000Z");
        note.put("system", false);
        note.put("resolvable", true);
        note.put("resolved", false);
        ObjectNode position = note.putObject("position");
        position.put("old_path", "src/main/java/com/bank/order/pay/PayService.java");
        position.put("new_path", "src/main/java/com/bank/order/pay/PayService.java");
        position.put("new_line", 12);
        ObjectNode discussion = mapper.createObjectNode();
        discussion.put("id", "d" + noteId);
        discussion.putArray("notes").add(note);
        return discussion;
    }

    private CodeGenTask createTask(String mrIid) {
        CodeGenTask task = new CodeGenTask();
        task.setId(idGenerator.nextId());
        task.setRequirementId(1L);
        task.setRepoId(repo.getId());
        task.setMode(CodeGenMode.PLATFORM);
        task.setStatus(CodeGenStatus.GENERATED);
        task.setBranchName("feature/mr-note-api-" + System.nanoTime());
        task.setMrIid(mrIid);
        task.setGitlabVerified(false);
        task.setRetryRound(0);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        return codeGenTaskRepository.save(task);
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
