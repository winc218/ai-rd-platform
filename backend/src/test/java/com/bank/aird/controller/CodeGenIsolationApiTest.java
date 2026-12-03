package com.bank.aird.controller;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.CodeGenFile;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.CodeGenFileRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 代码产物按个人隔离（V52）的判据。
 *
 * <p>为什么这组用例必须存在：V52 之前，同需求同仓库的所有人看到的是<b>同一份</b>产物，
 * 而且导出补丁包<b>完全不校验归属</b>（`PatchBundleService.export` 收了 actor 只写审计）。
 * 也就是说光把列表过滤掉是不够的——知道 taskId 就能拿走别人的完整源码。</p>
 *
 * <p>所以本类分三组：视图（列表）、动作（详情/导出）、显式放行（scope=all + 权限）。
 * 三组缺任何一组，"隔离"都只是看起来做了。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CodeGenIsolationApiTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private CodeGenFileRepository codeGenFileRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Requirement req;
    private CodeGenTask adminTask;
    private CodeGenTask devTask;
    private Long adminId;
    private Long devId;

    @BeforeEach
    void setUp() {
        adminId = userRepository.findByUsername("admin").orElseThrow().getId();
        devId = userRepository.findByUsername("dev").orElseThrow().getId();

        req = new Requirement();
        req.setId(idGenerator.nextId());
        req.setCode("REQ-ISO-" + req.getId());
        req.setTitle("隔离测试需求");
        req.setContentText("作为业务经办，我希望在线提交申请，以便快速发起业务流程。");
        req.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        req.setCreatedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        requirementRepository.save(req);

        adminTask = task(adminId, "安平台");
        devTask = task(devId, "邓开发");
        // 给 dev 的任务一条产物：否则导出会因为"没有素材"返回 409，测不出归属放行
        file(devTask.getId());
    }

    // ---------- 视图 ----------

    @Test
    @DisplayName("列表默认只返回自己的产物")
    void listDefaultsToMine() {
        ResponseEntity<Map> resp = get("/api/v1/requirements/" + req.getId() + "/code-gen/tasks", login("dev"));

        assertEquals(200, resp.getStatusCode().value());
        List<Map<String, Object>> data = (List<Map<String, Object>>) resp.getBody().get("data");
        assertNotNull(data);
        assertEquals(1, data.size(), "开发只该看到自己那一条，实际看到 " + data.size() + " 条");
        assertEquals(devTask.getId(), ((Number) data.get(0).get("id")).longValue());
    }

    @Test
    @DisplayName("管理员不显式要 all 时，也只看自己的")
    void listForAdminDefaultsToMine() {
        ResponseEntity<Map> resp = get("/api/v1/requirements/" + req.getId() + "/code-gen/tasks", login("admin"));

        List<Map<String, Object>> data = (List<Map<String, Object>>) resp.getBody().get("data");
        assertEquals(1, data.size(), "隔离对管理员同样生效：默认不是'全都能看'");
        assertEquals(adminTask.getId(), ((Number) data.get(0).get("id")).longValue());
    }

    // ---------- 显式放行 ----------

    @Test
    @DisplayName("管理员 scope=all → 看得到全部")
    void adminScopeAllSeesEverything() {
        ResponseEntity<Map> resp = get("/api/v1/requirements/" + req.getId() + "/code-gen/tasks?scope=all",
                login("admin"));

        List<Map<String, Object>> data = (List<Map<String, Object>>) resp.getBody().get("data");
        assertEquals(2, data.size(), "管理员显式要全部时应当看到两个人的产物");
    }

    @Test
    @DisplayName("开发要 scope=all → 403（不是静默降级为 mine）")
    void developerScopeAllRejected() {
        ResponseEntity<Map> resp = get("/api/v1/requirements/" + req.getId() + "/code-gen/tasks?scope=all",
                login("dev"));

        assertEquals(403, resp.getStatusCode().value(),
                "无权限要明确拒绝：静默按 mine 返回会让人以为自己看的是全部");
        assertTrue(String.valueOf(resp.getBody().get("message")).contains("codegen:view-all"),
                "文案要指出缺哪个权限：" + resp.getBody().get("message"));
    }

    // ---------- 动作 ----------

    @Test
    @DisplayName("看别人的任务详情 → 403")
    void detailOfOthersRejected() {
        ResponseEntity<Map> resp = get("/api/v1/code-gen/tasks/" + adminTask.getId(), login("dev"));

        assertEquals(403, resp.getStatusCode().value(), "详情里有产物路径与改动文件，对别人就是情报");
    }

    @Test
    @DisplayName("看自己的任务详情 → 200")
    void detailOfMineAllowed() {
        ResponseEntity<Map> resp = get("/api/v1/code-gen/tasks/" + devTask.getId(), login("dev"));
        assertEquals(200, resp.getStatusCode().value());
    }

    @Test
    @DisplayName("导出别人的补丁包 → 403，且不是'没产物'那种 403/409")
    void exportOfOthersRejected() {
        ResponseEntity<byte[]> resp = restTemplate.exchange(
                "/api/v1/code-gen/tasks/" + adminTask.getId() + "/patch-bundle",
                HttpMethod.POST, new HttpEntity<>(bearer(login("dev"))), byte[].class);

        // 权限点本身可能先拦（403），也可能是归属拦（403）——两者都是拒绝，但归属必须真的判过：
        // 若实现漏了 assertTaskAccessible，拥有 codegen:run 的开发会直接拿到 200/409
        assertEquals(403, resp.getStatusCode().value(),
                "补丁包是完整源码，必须拒绝；实际 " + resp.getStatusCode().value());
    }

    @Test
    @DisplayName("导出自己的补丁包 → 不被归属拦住")
    void exportOfMineAllowed() {
        ResponseEntity<byte[]> resp = restTemplate.exchange(
                "/api/v1/code-gen/tasks/" + devTask.getId() + "/patch-bundle",
                HttpMethod.POST, new HttpEntity<>(bearer(login("dev"))), byte[].class);

        // 本用例只验"归属这一关放行"，不验 zip 内容：补丁包还要去分支上比对真实内容，
        // 本机没有可达的 GitLab，所以后续可能返回 502/409。写死 200 会让用例依赖环境，
        // 而它要守的是"自己的产物不该被归属挡住"这一条。
        assertFalse(resp.getStatusCode().value() == 403,
                "自己的产物不该被归属拦住，实际 " + resp.getStatusCode().value());
    }

    // ---------- helpers ----------

    private CodeGenTask task(Long ownerId, String ownerName) {
        CodeGenTask t = new CodeGenTask();
        t.setId(idGenerator.nextId());
        t.setRequirementId(req.getId());
        t.setMode(CodeGenMode.PLATFORM);
        t.setStatus(CodeGenStatus.GENERATED);
        t.setBranchName("feature/iso-" + ownerId);
        t.setGitlabVerified(false);
        t.setRetryRound(0);
        t.setFileRetryRound(0);
        t.setOwnerId(ownerId);
        t.setOwnerName(ownerName);
        t.setCreatedAt(Instant.now());
        t.setUpdatedAt(Instant.now());
        return codeGenTaskRepository.save(t);
    }

    private void file(Long taskId) {
        CodeGenFile f = new CodeGenFile();
        f.setId(idGenerator.nextId());
        f.setTaskId(taskId);
        f.setFilePath("src/main/java/com/bank/iso/Demo.java");
        f.setContent("package com.bank.iso;\npublic class Demo {}\n");
        f.setChangeHint("TEXT");
        f.setCreatedAt(Instant.now());
        codeGenFileRepository.save(f);
    }

    private ResponseEntity<Map> get(String url, String token) {
        return restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(bearer(token)), Map.class);
    }

    private HttpHeaders bearer(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return headers;
    }

    private String login(String username) {
        ResponseEntity<Map> resp = restTemplate.postForEntity(LOGIN_URL,
                Map.of("username", username, "password", "123456"), Map.class);
        assertEquals(200, resp.getStatusCode().value(), "登录失败：" + username);
        Map<?, ?> data = (Map<?, ?>) resp.getBody().get("data");
        assertNotNull(data, "登录响应缺少 data");
        return (String) data.get("token");
    }
}
