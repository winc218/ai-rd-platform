package com.bank.aird.controller;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.User;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 报告上传口的权限边界（真实 HTTP 链路：Spring Security 过滤器链 + 方法级 @PreAuthorize）。
 *
 * <p>这一笔改动把上传从「借用 report:confirm」换成独立的 {@code report:ingest}，
 * 所以这里必须同时守住三件事，缺一条这条改动就等于白做或者做过头：</p>
 * <ol>
 *   <li><b>产出报告的人能传得上去</b>：PRD 第 6/7 阶段的口径是「执行由开发人员本机或客户 CICD
 *       完成并回传报告」，V18 已把开发从 report:confirm 上摘掉，故 dev 必须是「不再 403」。
 *       只断言「有权限」而不真的发请求，测不出注解到底换没换（旧代码同样有权限，
 *       只是给了错的人）。</li>
 *   <li><b>不该传的人传不上去</b>：业务需求提出人（biz）与第 6/7 阶段无关；
 *       需求管理员（reqm）手里有放行权，是最容易被「顺手全授」带上的角色，单列一条守住。</li>
 *   <li><b>另一半没被顺手打开</b>：⑧ 的 {@code report:confirm} 仍只属于 QA。本笔改动的全部
 *       理由是「提交证据」与「确认结论」两个权限点分开，只测上传那半边，等于允许
 *       「拆开了又悄悄合回去」（比如把 menu 33 还给 dev）。</li>
 * </ol>
 *
 * <p><b>v1.4 起多了一道闸：横向归属</b>。上传原来只校验权限点 {@code report:ingest}（纵向：你干不干
 * 这类活），不校验归属（横向：这件事归不归你），于是任何有该权限的人都能往<b>任意</b>需求塞证据。
 * 现在 dev / qa 的上传用例都打在<b>本类自己造的一条需求</b>上（submitter=dev、currentOwner=qa），
 * 因此它们仍然证明「产出报告的人能传得上去」，但不再证明「谁都能往别人的需求里传」——
 * 后者现在由 {@code RequirementIngestAccessGuardTest} 反过来守着（无关的人必须 403）。</p>
 *
 * <p>关于断言口径：dev / qa 的上传<b>硬断言 200</b>（请求体已补齐 build-info.json + junit XML，
 * 所以业务上也会成功）。这一改是有意的：「不是 403」这种写法在权限点被改坏时也能绿，
 * 而 200 同时证明「权限点还在」「归属闸放行」「业务受理」三件事。403 发生在方法进入之前，
 * 与业务结果天然可区分。</p>
 *
 * <p>确认类用例额外守一条纪律：**不许靠「种子恰好不在待确认状态」侥幸**。本类走真实 HTTP、
 * 类上没有 {@code @Transactional}，一旦请求落在 {@code REPORT_PENDING_CONFIRM} 的需求上，
 * 用例会绿着把数据改掉（详见 {@link #confirmTargetRequirementId()}）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReportIngestPermissionTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RequirementRepository requirementRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private IdGenerator idGenerator;

    /**
     * 本类上传用例的专用需求：{@code submitterId=dev}、{@code currentOwnerId=qa}。
     *
     * <p><b>为什么必须自己造</b>：归属闸上线后，「随便挑一条种子需求上传」会被 403——那正是新规则
     * 要的效果。要证明「dev/qa 仍能上传」，就得给他们一条<b>与自己有关</b>的需求。
     * 种子需求不能借：本类走真实 HTTP、无 {@code @Transactional}，改动会留在共享内存库里。</p>
     */
    private Long ingestRequirementId;

    @BeforeEach
    void createIngestRequirement() {
        User dev = userRepository.findByUsername("dev").orElseThrow();
        User qa = userRepository.findByUsername("qa").orElseThrow();

        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-INGEST-PERM-" + r.getId());
        r.setTitle("报告上传权限边界用例专用需求");
        r.setStatus(RequirementStatus.UNIT_TEST_VERIFYING);
        r.setSubmitterId(dev.getId());        // dev 靠「提交人」放行
        r.setCurrentOwnerId(qa.getId());      // qa 靠「当前负责人」放行
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        ingestRequirementId = requirementRepository.save(r).getId();
    }

    /** 收拾自己造的数据：先删接收流水，再删需求（否则会往共享库里留孤儿行）。 */
    @AfterEach
    void removeIngestRequirement() {
        if (ingestRequirementId == null) {
            return;
        }
        jdbcTemplate.update("delete from test_report_ingest where requirement_id = ?", ingestRequirementId);
        jdbcTemplate.update("delete from requirement where id = ?", ingestRequirementId);
    }

    /** 上传 / 读流水用种子第一条需求（演示库有 8 条）。 */
    private Long requirementId() {
        return requirementRepository.findAll().stream()
                .findFirst()
                .map(r -> r.getId())
                .orElseThrow(() -> new IllegalStateException("种子数据里没有需求，无法构造请求"));
    }

    private String ingestUrl() {
        return "/api/v1/requirements/" + ingestRequirementId + "/reports/ingest";
    }

    private String reportsUrl() {
        return "/api/v1/requirements/" + requirementId() + "/reports";
    }

    private String reportConfirmUrl() {
        return "/api/v1/requirements/" + confirmTargetRequirementId() + "/stages/TEST_REPORT/confirm";
    }

    /**
     * ⑧ 确认类用例必须挑一条**不在待确认状态**的需求。
     *
     * <p>不能沿用「种子第一条」：{@code DataInitializer} 种了 R6（个人养老金账户开户）为
     * {@code REPORT_PENDING_CONFIRM}，而本类走真实 HTTP、类上没有 {@code @Transactional}
     * ——QA 那次请求一旦落在 R6 上就是**真提交**：用例绿着把状态改掉，全量里共享同一个
     * H2 mem 库的后续用例读到的是「已被确认」的数据。这类顺序敏感事故比断言失败更难查。</p>
     *
     * <p>挑非待确认的需求之后，QA 那条断言 409 会同时证明两件事：请求进到了业务层，
     * 且这次没有真的放行（409 来自「未处于待确认状态」的前置校验，早于任何写库）。</p>
     */
    private Long confirmTargetRequirementId() {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM requirement WHERE status <> 'REPORT_PENDING_CONFIRM' ORDER BY id LIMIT 1",
                Long.class);
        assertFalse(ids.isEmpty(), "种子数据里需要至少一条非待确认状态的需求");
        return ids.get(0);
    }

    /** 登录并取 JWT（演示账号密码均为 123456）。 */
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

    private HttpHeaders bearer(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return headers;
    }

    /** 上传报文里的 commit（与 build-info.json 里的必须一致，否则归属判 MISMATCH）。 */
    private static final String COMMIT = "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678";

    /**
     * 以 multipart 方式上传一份<b>业务上也会成功</b>的报告；token 为空表示匿名请求。
     *
     * <p><b>为什么要凑齐 build-info.json + junit XML</b>：这份报文原先是「随便一个 report.xml」，
     * 只能断言「不是 403」。归属闸上线后，放行用例需要断言 <b>200</b>（同时证明权限点还在、
     * 归属闸放行、业务受理），而缺 build-info.json 会在业务层被拒成 400——那是业务结果，
     * 会让 200 断言红在与权限无关的原因上。</p>
     *
     * <p>响应体用 {@code byte[]} 收：String 转换器在响应没有 charset 参数时会按 ISO-8859-1 解，
     * 中文业务提示会糊掉，而下面几条断言正是要读中文原文。</p>
     */
    private ResponseEntity<byte[]> upload(String token) {
        HttpHeaders headers = new HttpHeaders();
        // Content-Type 交给框架按 multipart 自动生成（含 boundary），手工设会写错边界。
        if (token != null) {
            headers.setBearerAuth(token);
        }

        ByteArrayResource report = named("TEST-demo.xml",
                "<testsuite name=\"demo.DemoTest\" tests=\"3\" failures=\"0\" errors=\"0\" skipped=\"0\">"
                        + "<testcase name=\"a\" classname=\"demo.DemoTest\" time=\"0.01\"/>"
                        + "<testcase name=\"b\" classname=\"demo.DemoTest\" time=\"0.01\"/>"
                        + "<testcase name=\"c\" classname=\"demo.DemoTest\" time=\"0.01\"/>"
                        + "</testsuite>");
        ByteArrayResource buildInfo = named("build-info.json",
                "{\"commitSha\":\"" + COMMIT + "\"}");

        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("stage", "UNIT_TEST_VERIFY");
        body.add("commitSha", COMMIT);
        body.add("files", report);
        body.add("files", buildInfo);

        return restTemplate.exchange(ingestUrl(), HttpMethod.POST,
                new HttpEntity<>(body, headers), byte[].class);
    }

    /** 具名 multipart 片段（报告内容用 UTF-8 字节，避免默认编码把中文/引号弄坏）。 */
    private ByteArrayResource named(String filename, String content) {
        return new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return filename;
            }
        };
    }

    /**
     * 只带 {@code stage}、不带任何 {@code files} part 的 multipart 请求。
     *
     * <p>必须显式声明 {@code multipart/form-data}：只含 String 值的 MultiValueMap 会被框架写成
     * {@code application/x-www-form-urlencoded}，那样请求根本到不了控制器（415），
     * 测的就变成「媒体类型不对」而不是「漏附件」。只给主类型、不给 boundary，
     * 边界由转换器补上——手工拼 boundary 是另一类假绿来源。</p>
     */
    private ResponseEntity<byte[]> uploadWithoutFiles(String token) {
        HttpHeaders headers = bearer(token);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("stage", "UNIT_TEST_VERIFY");
        return restTemplate.exchange(ingestUrl(), HttpMethod.POST,
                new HttpEntity<>(body, headers), byte[].class);
    }

    /** ⑧ 测试报告确认：走控制器内部的 RBAC 校验（不是 @PreAuthorize），403 由业务层抛出。 */
    private ResponseEntity<byte[]> confirmTestReport(String token) {
        HttpHeaders headers = bearer(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return restTemplate.exchange(reportConfirmUrl(), HttpMethod.POST,
                new HttpEntity<>("{}", headers), byte[].class);
    }

    private String text(ResponseEntity<byte[]> resp) {
        byte[] bytes = resp.getBody();
        return bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8);
    }

    // ---------- 一、匿名 ----------

    @Test
    @DisplayName("无 token 上传报告 → 401")
    void noTokenReturns401() {
        assertEquals(401, upload(null).getStatusCode().value());
    }

    // ---------- 二、不该传的人 ----------

    @Test
    @DisplayName("业务需求提出人 biz 上传报告 → 403（与 ⑥⑦ 执行无关，不授上传权）")
    void businessOwnerReturns403() {
        assertEquals(403, upload(login("biz")).getStatusCode().value());
    }

    @Test
    @DisplayName("需求管理员 reqm 上传报告 → 403（有放行权≠有取证权）")
    void requirementManagerIsForbidden() {
        assertEquals(403, upload(login("reqm")).getStatusCode().value(),
                "需求管理员负责计划与放行，不参与第 6/7 阶段取证；给他上传权等于允许"
                        + "「没跑测试的人替跑测试的人交料」");
    }

    // ---------- 三、该传的人 ----------

    @Test
    @DisplayName("开发人员 dev 上传报告 → 200（他是这条需求的提交人）")
    void developerIsNotForbidden() {
        // 这条以前能过，是因为当时没有归属校验——用哪条需求都能传。
        // 现在打在「本类自造的、submitterId=dev」的需求上：既守住「产出报告的人能传」，
        // 又不再隐含「谁都能传别人的需求」这层错误承诺。
        ResponseEntity<byte[]> resp = upload(login("dev"));
        assertEquals(200, resp.getStatusCode().value(),
                "开发人员是第 6/7 阶段的执行人与报告产出人，作为该需求提交人必须能传；实际响应=" + text(resp));
    }

    @Test
    @DisplayName("QA 上传报告 → 200（她是这条需求的当前负责人）")
    void qaIsNotForbidden() {
        // 同理：QA 能传是因为她是该需求的 currentOwnerId，不是「QA 身份天然能传任意需求」。
        ResponseEntity<byte[]> resp = upload(login("qa"));
        assertEquals(200, resp.getStatusCode().value(),
                "QA 作为该需求当前负责人应能上传；实际响应=" + text(resp));
    }

    /**
     * <b>本类新增的一条**反向**断言</b>（原类的初衷里没有它）：有权限点、但与该需求无关 → 403。
     *
     * <p>为什么放在 HTTP 层：{@code report:ingest} 是方法级注解，403 发生在方法进入之前；
     * 归属拒绝是业务层 403。两者都回 403，但只有真的发一次请求才能确认「403 不是因为缺权限点」。
     * 这里断言消息里出现归属文案（而不是「缺少权限点」），把两者区分开。</p>
     */
    @Test
    @DisplayName("dev 上传到一条与自己无关的需求 → 403，且理由是归属而不是权限点")
    void unrelatedDeveloperIsForbiddenByOwnership() {
        // 自己造一条与 dev 无关的需求（提交人 qa、负责人 biz、没有任何 code_gen_task / repo_leader）。
        // 不去种子数据里"挑一条看起来无关的"：种子仓库的 ownerId 与 repo_leader 行也会给 dev 放行，
        // 挑出来的那条是否真的无关，取决于种子细节——那种用例红一半绿一半，还查不出原因。
        User qa = userRepository.findByUsername("qa").orElseThrow();
        User biz = userRepository.findByUsername("biz").orElseThrow();
        Requirement other = new Requirement();
        other.setId(idGenerator.nextId());
        other.setCode("REQ-INGEST-OTHER-" + other.getId());
        other.setTitle("与 dev 无关的需求（越权用例）");
        other.setStatus(RequirementStatus.UNIT_TEST_VERIFYING);
        other.setSubmitterId(qa.getId());
        other.setCurrentOwnerId(biz.getId());
        other.setCreatedAt(Instant.now());
        other.setUpdatedAt(Instant.now());
        Long otherId = requirementRepository.save(other).getId();

        HttpHeaders headers = bearer(login("dev"));
        ByteArrayResource report = named("TEST-demo.xml",
                "<testsuite name=\"demo.DemoTest\" tests=\"1\" failures=\"0\" errors=\"0\"/>");
        ByteArrayResource buildInfo = named("build-info.json", "{\"commitSha\":\"" + COMMIT + "\"}");
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("stage", "UNIT_TEST_VERIFY");
        body.add("commitSha", COMMIT);
        body.add("files", report);
        body.add("files", buildInfo);

        ResponseEntity<byte[]> resp = restTemplate.exchange(
                "/api/v1/requirements/" + otherId + "/reports/ingest", HttpMethod.POST,
                new HttpEntity<>(body, headers), byte[].class);

        assertEquals(403, resp.getStatusCode().value(),
                "有 report:ingest 也不能往别人的需求里塞证据；实际响应=" + text(resp));
        assertTrue(text(resp).contains("不能为它提交测试证据"),
                "拒绝理由要说清是归属问题（不是缺权限点）：" + text(resp));
        assertFalse(text(resp).contains("缺少权限点"),
                "如果报「缺少权限点」，说明挂掉的是 @PreAuthorize 而不是归属闸：" + text(resp));

        // 本类无 @Transactional：自己造的行自己删。除了需求，还有那条 REPORT_INGEST_DENIED 审计——
        // 留着它会让别的用例（如归属闸的「404 不记账」）读到别人的行，红在与自己无关的原因上。
        jdbcTemplate.update("delete from audit_log where action = 'REPORT_INGEST_DENIED' and requirement_id = ?", otherId);
        jdbcTemplate.update("delete from requirement where id = ?", otherId);
    }

    // ---------- 四、漏附件要看到原因，而不是 500 ----------

    @Test
    @DisplayName("只传 stage、不带 files → 业务 400，且提示「未上传任何文件」")
    void missingFilesIsClientError() {
        // 用 QA 登录而不是 dev：这条守的是「附件校验」，不该在「权限点被改坏」时跟着红
        // （否则权限类变异会多红一条，报文是 400 拿到 403，看起来像附件校验坏了）。
        ResponseEntity<byte[]> resp = uploadWithoutFiles(login("qa"));
        int status = resp.getStatusCode().value();
        assertEquals(400, status,
                "漏附件是最常见的手滑，应由 validateFiles 统一拒收为业务 400（并照常写审计）；"
                        + "若这里变成 5xx，等于把用户的操作失误说成系统故障；实际状态=" + status);
        assertTrue(text(resp).contains("未上传任何文件"),
                "提示必须说清缺什么，否则用户只会反复点上传；实际响应=" + text(resp));
    }

    /**
     * 用 urlencoded 发上传请求 → <b>415</b>，不是 500。
     *
     * <p>典型现场：用 curl / Postman 忘了选 form-data，报文其实是 {@code application/x-www-form-urlencoded}。
     * 控制器 {@code consumes} 只声明 multipart，Spring 在进入方法前就抛
     * {@code HttpMediaTypeNotSupportedException}。旧代码没有这个 handler，落到兜底分支变成
     * 「500 系统内部错误：Content-Type ... is not supported」——用户会去查服务端日志，
     * 而真正要改的是他手里的请求。</p>
     */
    @Test
    @DisplayName("Content-Type 不是 multipart → 415（不是 500），且提示受理类型")
    void wrongContentTypeReturns415() {
        HttpHeaders headers = bearer(login("qa"));
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("stage", "UNIT_TEST_VERIFY");

        ResponseEntity<byte[]> resp = restTemplate.exchange(ingestUrl(), HttpMethod.POST,
                new HttpEntity<>(body, headers), byte[].class);

        assertEquals(415, resp.getStatusCode().value(),
                "媒体类型不对属调用方用法错误，绝不能报 500；实际响应=" + text(resp));
        assertTrue(text(resp).contains("multipart/form-data"),
                "提示必须说清本接口受理什么，用户才知道怎么改；实际响应=" + text(resp));
    }

    // ---------- 五、另一半：⑧ 的确认权仍只在 QA ----------
    @Test
    @DisplayName("开发人员 dev 确认测试报告 → 403（守住 V18：开发不具备 report:confirm）")
    void developerCannotConfirmTestReport() {
        ResponseEntity<byte[]> resp = confirmTestReport(login("dev"));
        assertEquals(403, resp.getStatusCode().value(),
                "⑧ 的判定权收归 QA 是 V18 的决定；dev 能确认就等于两个权限点又合回去了");
        assertTrue(text(resp).contains("report:confirm"),
                "拒绝原因应指明缺的是 report:confirm，便于运维定位；实际响应=" + text(resp));
    }

    @Test
    @DisplayName("QA 确认测试报告 → 409（进到业务层，且没有真的放行）")
    void qaCanReachTestReportConfirm() {
        // 断言 409 而不是「不是 403」：409 来自「未处于待确认状态」的前置校验（早于任何写库），
        // 既证明请求进了业务层，也证明这条用例没有把种子需求确认掉。
        // 需求由 confirmTargetRequirementId() 按状态挑，避免落到 R6（REPORT_PENDING_CONFIRM）上真提交。
        ResponseEntity<byte[]> resp = confirmTestReport(login("qa"));
        assertEquals(409, resp.getStatusCode().value(),
                "QA 是 ⑧ 的责任角色，应被放行到业务层；此处的 409 是「状态不符」，"
                        + "同时也说明这次请求没有改变任何状态；实际响应=" + text(resp));
    }

    // ---------- 六、种子数据 ----------

    @Test
    @DisplayName("迁移 V32：menu 104 = report:ingest，挂在需求详情下，授权 1/3/4 不含 2/5；且 V18 收回未被回滚")
    void ingestPermissionSeededToExpectedRoles() {
        Map<String, Object> menuRow = jdbcTemplate.queryForMap(
                "SELECT permission_code, type, parent_id FROM menu WHERE id = 104");
        assertEquals("report:ingest", String.valueOf(menuRow.get("permission_code")));
        // 结构字段也要断言：parent/type 写错时权限码照样生效，但权限管理页会把按钮挂到
        // 错误的节点下、甚至当成菜单渲染——这种错只有结构断言能抓。
        assertEquals("BUTTON", String.valueOf(menuRow.get("type")), "上传是按钮级权限点，不是菜单");
        assertEquals(7L, ((Number) menuRow.get("parent_id")).longValue(),
                "应挂在需求详情（menu 7）下，与 report:confirm 同域");

        List<Integer> granted = jdbcTemplate.queryForList(
                "SELECT role_id FROM role_menu WHERE menu_id = 104 ORDER BY role_id", Integer.class);
        assertEquals(List.of(1, 3, 4), granted,
                "上传权应给平台管理员/开发/QA。若本次是有意扩权，请同步更新断言并在提交说明里写清为什么；"
                        + "若是无意变化，说明有人被「顺手全授」带上了");

        // 单独再守一次：需求管理员（2）与业务（5）不得被顺手带上。
        Integer forbiddenRoleGrants = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM role_menu WHERE menu_id = 104 AND role_id IN (2, 5)", Integer.class);
        assertNotNull(forbiddenRoleGrants);
        assertEquals(0, forbiddenRoleGrants, "需求管理员/业务不参与第 6/7 阶段取证，不应获得上传权");

        // ---------- 配对的一半：V18 收回本身没被回滚 ----------
        // 「把上传从 report:confirm 拆出来」有两半：上传给谁（上面），以及确认权是否仍只在 QA。
        // developerCannotConfirmTestReport 靠「拒绝原因含 report:confirm」抓回滚，那条一旦改文案就
        // 红在错的原因、被删掉则守卫静默消失。权限层（缺少权限点：report:confirm）与服务层
        // （StageConfirmService 的「当前角色无权确认该阶段（需 QA）」）是两道闸，消息断言只证明了
        // 其中一道；这条 SQL 不吃任何文案，直接钉住「role 3 手里没有 menu 33」这件事本身。
        Integer devConfirmGrants = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM role_menu WHERE role_id = 3 AND menu_id = 33", Integer.class);
        assertNotNull(devConfirmGrants);
        assertEquals(0, devConfirmGrants,
                "V18 规定「开发不再具备测试报告确认权」：role 3 不得持有 menu 33(report:confirm)。"
                        + "若非 0，说明 V18 被回滚或被别的迁移「顺手」补回，此时上传与确认又合成一个点，"
                        + "本笔拆分的全部理由消失");
    }

    // ---------- 七、读流水不受上传权影响 ----------

    @Test
    @DisplayName("读流水接口不受上传权限影响：biz 也能查历史，且返回业务成功与数组")
    void historyStaysReadable() throws Exception {
        // 上传权拆分只应影响写入口；读流水保持「登录即可」，否则业务方看不到自己需求的取证过程。
        ResponseEntity<byte[]> resp = restTemplate.exchange(reportsUrl(), HttpMethod.GET,
                new HttpEntity<>(bearer(login("biz"))), byte[].class);
        assertEquals(200, resp.getStatusCode().value(), "读流水应保持登录即可访问");

        // 200 不代表业务成功（全局兜底也会包一层 200 壳），所以断言到 body 结构。
        JsonNode root = objectMapper.readTree(resp.getBody());
        assertEquals(0, root.path("code").asInt(),
                "业务响应码应为 0；实际 message=" + root.path("message").asText());
        assertTrue(root.path("data").isArray(), "data 应是接收流水数组");
    }
}
