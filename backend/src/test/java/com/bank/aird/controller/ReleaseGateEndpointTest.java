package com.bank.aird.controller;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.CodeGenVerifyRecord;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.CodeGenMode;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.infra.GitLabApiClient;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.CodeGenVerifyRecordRepository;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.repo.RepoService;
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

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 放行门槛只读端点（43b）的 HTTP 契约。
 *
 * <p><b>为什么 service 层用例不够</b>：{@code CrossRepoCoordinatorTest} 断言的是返回的 VO 对象，
 * 而人看到的是 JSON。record 加字段后若序列化被某个全局配置裁掉、或路径拼错，service 用例全绿，
 * 页面上却永远拿不到 {@code basis}——「就绪」两个字没有依据，和改动前一样说不清。</p>
 *
 * <p>刻意<b>不用类级 {@code @Transactional}</b>：{@code RANDOM_PORT} 下请求跑在另一个线程，
 * 未提交的事务对它不可见，用例会以「数据不存在」的假象失败。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReleaseGateEndpointTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;
    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;
    @Autowired
    private CodeGenVerifyRecordRepository codeGenVerifyRecordRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private GitLabApiClient gitLabApiClient;
    @Autowired
    private IdGenerator idGenerator;

    @BeforeEach
    void reset() {
        gitLabApiClient.resetMock();
    }

    private User dev() {
        return userRepository.findByUsername("dev").orElseThrow();
    }

    private ResponseEntity<Map> get(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return restTemplate.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), Map.class);
    }

    private String login(String username) {
        ResponseEntity<Map> resp = restTemplate.postForEntity(LOGIN_URL,
                Map.of("username", username, "password", "123456"), Map.class);
        assertEquals(200, resp.getStatusCode().value(), "登录失败：" + username);
        Map<?, ?> data = (Map<?, ?>) resp.getBody().get("data");
        assertNotNull(data, "登录响应缺少 data");
        return (String) data.get("token");
    }

    @Test
    @DisplayName("未登录 → 401（门槛清单含仓库键与状态，不是公开数据）")
    void anonymousIsRejected() {
        ResponseEntity<Map> resp = restTemplate.getForEntity(
                "/api/v1/requirements/1/code-gen/release-gate", Map.class);
        assertEquals(401, resp.getStatusCode().value());
    }

    @Test
    @DisplayName("响应里必须带 basis / basisLabel / artifactCount，且多产物取「已核对提交」那份")
    void responseCarriesBasisAndPicksVerifiedCommit() {
        User dev = dev();
        Repo repo = repoService.create(new RepoCreateRequest("门槛端点仓库", "rg-endpoint-" + System.nanoTime(),
                "http://gitlab.intra/x/rg-endpoint.git", null, "main", "职责", "Java17",
                RepoType.BACKEND, "TOKEN", null, dev.getId()));
        Requirement req = new Requirement();
        req.setId(idGenerator.nextId());
        req.setCode("REQ-RG-" + req.getId());
        req.setTitle("门槛端点用例");
        req.setStatus(RequirementStatus.CODE_GEN_REVIEWING);
        req.setCreatedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        requirementRepository.saveAndFlush(req);

        ReqRepoLink link = new ReqRepoLink();
        link.setId(idGenerator.nextId());
        link.setRequirementId(req.getId());
        link.setRepoId(repo.getId());
        link.setSource(LinkSource.MANUAL);
        link.setCreatedAt(Instant.now());
        link.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.saveAndFlush(link);

        // A：路径C 形态（平台不代 push → 终态 FAILED），人已提交并核对通过
        CodeGenTask verified = new CodeGenTask();
        verified.setId(idGenerator.nextId());
        verified.setRequirementId(req.getId());
        verified.setRepoId(repo.getId());
        verified.setMode(CodeGenMode.PLATFORM);
        verified.setStatus(CodeGenStatus.FAILED);
        verified.setBranchName("feature/" + req.getCode());
        verified.setCommitSha("deadbeef0000111122223333");
        verified.setOwnerId(dev.getId());
        verified.setOwnerName(dev.getName());
        verified.setCreatedAt(Instant.now());
        verified.setUpdatedAt(Instant.now());
        codeGenTaskRepository.saveAndFlush(verified);

        CodeGenVerifyRecord record = new CodeGenVerifyRecord();
        record.setId(idGenerator.nextId());
        record.setCodeGenTaskId(verified.getId());
        record.setRepoId(repo.getId());
        record.setBranchName(verified.getBranchName());
        record.setBranchExists(true);
        record.setCommitExists(true);
        record.setHeadCommit(verified.getCommitSha());
        record.setChangedFileCount(2);
        record.setPassed(true);
        record.setIdentityMatched(Boolean.TRUE);
        record.setVerifyTime(Instant.now());
        codeGenVerifyRecordRepository.saveAndFlush(record);

        // B：同仓库后来另一个人发起，id 更大，什么都没提交
        CodeGenTask pending = new CodeGenTask();
        pending.setId(idGenerator.nextId());
        pending.setRequirementId(req.getId());
        pending.setRepoId(repo.getId());
        pending.setMode(CodeGenMode.PLATFORM);
        pending.setStatus(CodeGenStatus.GENERATING);
        pending.setBranchName("feature/" + req.getCode());
        pending.setOwnerId(userRepository.findByUsername("admin").orElseThrow().getId());
        pending.setOwnerName("安平台");
        pending.setCreatedAt(Instant.now());
        pending.setUpdatedAt(Instant.now());
        codeGenTaskRepository.saveAndFlush(pending);

        ResponseEntity<Map> resp = get("/api/v1/requirements/" + req.getId() + "/code-gen/release-gate",
                login("dev"));
        assertEquals(200, resp.getStatusCode().value(), "端点应可访问：" + resp.getBody());

        Map<?, ?> data = (Map<?, ?>) resp.getBody().get("data");
        assertNotNull(data, "响应缺少 data");
        assertEquals(Boolean.TRUE, data.get("pass"), "已核对提交应让仓库就绪：" + data.get("message"));

        List<?> details = (List<?>) data.get("details");
        assertEquals(1, details.size(), "本需求只涉及 1 个仓库");
        Map<?, ?> item = (Map<?, ?>) details.get(0);

        // ★ 这三个键是新加的：一旦序列化被裁或字段名改了，页面上就没有「凭什么就绪」
        assertEquals("VERIFIED_COMMIT", item.get("basis"));
        assertEquals("已核对提交 deadbeef", item.get("basisLabel"));
        assertEquals(2, item.get("artifactCount"), "两份产物并存要如实摊出来");
        assertEquals(Boolean.TRUE, item.get("ready"));
        // 状态仍是失败：就绪依据不是状态，这两件事必须能同时出现在一行里
        assertEquals("FAILED", item.get("taskStatus"));
        assertTrue(String.valueOf(data.get("message")).contains("多份产物"),
                "结论页要说清有多份：" + data.get("message"));
    }
}
