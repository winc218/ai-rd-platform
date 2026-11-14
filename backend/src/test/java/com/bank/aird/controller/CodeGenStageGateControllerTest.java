package com.bank.aird.controller;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.ReqRepoLink;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.Repo;
import com.bank.aird.enums.LinkSource;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.ReqRepoLinkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.service.repo.RepoService;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.enums.RepoType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ⑤ 前置状态门禁的端到端契约（真实 HTTP 链路：Spring Security 过滤器链 + 方法级 {@code @PreAuthorize}
 * + Jackson 反序列化 + 控制器透传）。
 *
 * <p><b>为什么这条用例必须存在</b>：{@code CodeGenStageGateTest} 只证明了
 * {@code StateMachineService} 的分寸对，它绕过了控制器。而强制通道是否真的通，取决于
 * {@code CodeGenTaskRequest} 有没有字段、控制器有没有往下传——中间任何一环断了，
 * 用户按 409 消息里的提示传 {@code forceStageGate=true} 都会被 <b>静默忽略</b>
 * （Jackson 对 record 的未知字段默认不报错），然后还是 409。
 * 错误消息承诺一个用不了的开关，比不承诺更糟。</p>
 *
 * <p>覆盖三件事：
 * <ol>
 *   <li>不传 {@code forceStageGate} 且需求停在「特性故事待确认」→ 409，且不产生任何任务行；</li>
 *   <li>显式 {@code forceStageGate=true} → 不再 409（进入生成流程），任务行上留下
 *       {@code stageGateBypassed=true} 与 {@code stageGateBypassFrom}；</li>
 *   <li>幂等重入（需求已在 {@code CODE_GEN_REVIEWING}）不受门禁影响。</li>
 * </ol>
 *
 * <p>模式用 {@code LOCAL}：它只登记待办、<b>不调模型、不建分支、不提交</b>，
 * 因此这条用例跑起来不花钱，也不会因为真实仓库凭据缺失而变红。门禁本身在模式 A/B 共用同一条
 * {@code StateMachineService} 路径，用它验透传是等价的。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CodeGenStageGateControllerTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";
    private static final String CREATE_URL = "/api/v1/code-gen/tasks";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private RequirementRepository requirementRepository;

    @Autowired
    private ReqRepoLinkRepository reqRepoLinkRepository;

    @Autowired
    private CodeGenTaskRepository codeGenTaskRepository;

    @Autowired
    private RepoService repoService;

    @Autowired
    private IdGenerator idGenerator;

    @Test
    @DisplayName("不传 forceStageGate 且停在特性故事待确认 → 409，且不产生任务行")
    void withoutForce_illegalSource_returns409_andNoTaskRow() {
        Requirement req = requirement(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM);
        Repo repo = repo("gate-a");
        link(req.getId(), repo.getId());

        ResponseEntity<String> resp = create(login("dev"), req.getId(), repo.getId(), null);

        assertEquals(409, resp.getStatusCode().value(),
                "模型未确认特性故事时不应放行，实际响应体：" + resp.getBody());
        assertTrue(codeGenTaskRepository.findByRequirementId(req.getId()).isEmpty(),
                "被门禁挡下时不应产生任何任务行");
    }

    @Test
    @DisplayName("显式 forceStageGate=true → 放行，且任务行留下跳过痕迹")
    void withForce_illegalSource_passes_andRecordsBypass() throws Exception {
        Requirement req = requirement(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM);
        Repo repo = repo("gate-b");
        link(req.getId(), repo.getId());

        ResponseEntity<String> resp = create(login("dev"), req.getId(), repo.getId(), Boolean.TRUE);

        assertEquals(200, resp.getStatusCode().value(),
                "强制通道必须真的通，实际响应体：" + resp.getBody());
        JsonNode data = objectMapper.readTree(resp.getBody()).path("data");
        assertEquals(1, data.size(), "应返回一个任务");
        assertEquals(Boolean.TRUE, data.get(0).path("stageGateBypassed").asBoolean(),
                "任务行必须留下「跳过了 ④ 确认」的痕迹");
        assertEquals(RequirementStatus.FEATURE_STORY_PENDING_CONFIRM.name(),
                data.get(0).path("stageGateBypassFrom").asText(),
                "要能看出从哪个状态跳过的");

        CodeGenTask task = codeGenTaskRepository.findByRequirementId(req.getId()).get(0);
        assertEquals(Boolean.TRUE, task.getStageGateBypassed());
        assertEquals("FEATURE_STORY_PENDING_CONFIRM", task.getStageGateBypassFrom());
    }

    @Test
    @DisplayName("合法来源不传 forceStageGate → 放行，且不留假痕迹")
    void legalSource_withoutForce_passes_withoutBypassTrace() throws Exception {
        Requirement req = requirement(RequirementStatus.FEATURE_STORY_CONFIRMED);
        Repo repo = repo("gate-c");
        link(req.getId(), repo.getId());

        ResponseEntity<String> resp = create(login("dev"), req.getId(), repo.getId(), null);

        assertEquals(200, resp.getStatusCode().value(),
                "特性故事已确认是合法来源，实际响应体：" + resp.getBody());
        JsonNode data = objectMapper.readTree(resp.getBody()).path("data");
        assertTrue(data.get(0).path("stageGateBypassed").isNull(),
                "正常推进不应留下「跳过」痕迹");
        assertNull(data.get(0).path("stageGateBypassFrom").textValue());
    }

    @Test
    @DisplayName("幂等重入：需求已在代码生成评审中，不带 force 也不应被门禁挡")
    void idempotentReentry_isNotBlocked() {
        Requirement req = requirement(RequirementStatus.CODE_GEN_REVIEWING);
        Repo repo = repo("gate-d");
        link(req.getId(), repo.getId());

        ResponseEntity<String> resp = create(login("dev"), req.getId(), repo.getId(), null);

        assertEquals(200, resp.getStatusCode().value(),
                "已在 CODE_GEN_REVIEWING 是幂等重入，不该被挡，实际响应体：" + resp.getBody());
    }

    // ==================== 脚手架 ====================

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

    private ResponseEntity<String> create(String token, Long requirementId, Long repoId, Boolean forceStageGate) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("requirementId", requirementId);
        payload.put("mode", "LOCAL");
        payload.put("repoIds", List.of(repoId));
        if (forceStageGate != null) {
            payload.put("forceStageGate", forceStageGate);
        }
        return restTemplate.exchange(CREATE_URL, HttpMethod.POST,
                new HttpEntity<>(objectMapper.valueToTree(payload), headers), String.class);
    }

    private Requirement requirement(RequirementStatus status) {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-GATE-" + r.getId());
        r.setTitle("门禁用例需求");
        r.setStatus(status);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private Repo repo(String key) {
        // repoKey 全库唯一，重复跑同一上下文时用 id 后缀避免撞键
        String uniqueKey = key + "-" + idGenerator.nextId();
        return repoService.create(new RepoCreateRequest("仓库" + uniqueKey, uniqueKey,
                "http://gitlab.intra/x/" + uniqueKey + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, null));
    }

    private void link(Long requirementId, Long repoId) {
        ReqRepoLink l = new ReqRepoLink();
        l.setId(idGenerator.nextId());
        l.setRequirementId(requirementId);
        l.setRepoId(repoId);
        l.setSource(LinkSource.MANUAL);
        l.setCreatedAt(Instant.now());
        l.setUpdatedAt(Instant.now());
        reqRepoLinkRepository.save(l);
    }
}
