package com.bank.aird.db;

import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.StageBlockRecordRepository;
import com.bank.aird.support.AcceptanceFixture;
import com.bank.aird.support.JsonKeyTree;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>D0 零漂移</b>：{@code GET /requirements/{id}/detail} 的响应形状必须与基线快照逐字段相等。
 *
 * <h3>这个类的存在顺序本身就是判据的一部分</h3>
 * <p>基线文件 {@code src/test/resources/baseline/detail-keys-v1.5.json} 是在<b>改任何生产代码之前</b>
 * 用一次真实 HTTP 调用导出的，并且单独提交在 T03 的代码改动<b>之前</b>。合并成一个 commit、
 * 或先改 {@code detail} 再导基线，都会让这条判据失效——因为"改完再导一次"能让它永远绿。</p>
 *
 * <h3>怎么重新生成（只在确认 detail 真的应该变时用）</h3>
 * <p>{@code mvn test -Dtest=AcceptanceDetailBaselineTest -Dacceptance.baseline.regenerate=true}
 * 会把当前形状写回基线文件。<b>这不是"让测试变绿"的手段</b>：关闭态下 {@code /detail} 的承诺是
 * "与升级前逐字节相同"，任何需要重新生成的情况都必须先在评审里说清为什么形状可以变。</p>
 *
 * <h3>这条判据<b>不</b>证明什么（必须写明，否则下一个人会以为它更强）</h3>
 * <ul>
 *   <li><b>不证明"每个字段的值类型稳定"</b>：类型比对时 null 是通配（见 {@code JsonKeyTree}），
 *       某字段若从"有值"变成"恒 null"，本判据看不出来。</li>
 *   <li><b>只覆盖这一份 fixture 数据的形状</b>：基线是"一条自造需求 + 一条未处置阻断行"下导出的。
 *       若某个字段只在别的数据形态下出现（例如"有测试报告时才有某个子对象"），基线里没有它，
 *       本判据也就管不到。<b>不追求全覆盖</b>是刻意的：全覆盖要求枚举数据形态，
 *       成本远超收益，而且会让基线随数据漂移——那样它就会从"契约"退化成"快照"。</li>
 * </ul>
 *
 * <h3>为什么用真实 HTTP 而不是直接调 service</h3>
 * <p>{@code detail()} 返回的是 {@code Map}，中间任何一层 {@code @JsonInclude}、VO 包装、
 * 全局序列化配置都会改变最终响应形状。只有从 HTTP 响应体上取 key 集合，才证明得了
 * "关掉就是老系统"这句话。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AcceptanceDetailBaselineTest {

    private static final String LOGIN_URL = "/api/v1/auth/login";
    private static final Path BASELINE = Path.of("src", "test", "resources", "baseline",
            "detail-keys-v1.5.json");
    private static final String REGENERATE_PROPERTY = "acceptance.baseline.regenerate";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private StageBlockRecordRepository blockRecordRepository;

    private Long requirementId;

    @BeforeEach
    void seed() {
        requirementId = AcceptanceFixture.detailFixture(requirementRepository, blockRecordRepository, "d0");
    }

    @AfterEach
    void cleanUp() {
        // 真实 HTTP 不入事务：自己种的行自己删（共享内存库）
        jdbc.update("delete from stage_block_record where requirement_id = ?", requirementId);
        jdbc.update("delete from requirement where id = ?", requirementId);
    }

    @Test
    @DisplayName("D0 /detail 的响应形状与基线逐字段相等（多一个键就红）")
    void detailShapeMatchesCommittedBaseline() throws Exception {
        SortedMap<String, String> actual = fetchDetailShape();

        if (Boolean.getBoolean(REGENERATE_PROPERTY)) {
            writeBaseline(actual);
            // ★ 重新生成**必须让构建失败**：能让人悄悄变绿的开关等于没有这条判据。
            //   CI 配错一行、或有人图快，就会绕过基线审阅，而"绕过去之后测试是绿的"没人会发现。
            fail("基线已重新生成并写回：" + BASELINE.toAbsolutePath() + "（" + actual.size() + " 条路径）。\n"
                    + "本次构建不算通过 —— 请人工 `git diff " + BASELINE
                    + "` 检查形状变化是否符合预期，确认后提交基线文件，再用默认模式重跑。");
        }

        assertTrue(Files.exists(BASELINE),
                "基线文件不存在：" + BASELINE.toAbsolutePath()
                        + "。D0 没有参照物 = 没有判据；先按类注释里的命令导出并提交");
        SortedMap<String, String> baseline = readBaseline();
        List<String> problems = JsonKeyTree.diff(baseline, actual);
        assertTrue(problems.isEmpty(),
                "关闭态 /detail 的响应形状与基线不一致（零漂移被破坏）：\n  "
                        + String.join("\n  ", problems)
                        + "\n基线共 " + baseline.size() + " 条路径，本次 " + actual.size() + " 条。"
                        + "\n若确实需要改形状，先看类注释里「重新生成」的前提");
    }

    @Test
    @DisplayName("D0 反向控制：往响应里多塞一个字段，判据必须红（证明它不是空跑）")
    void baselineDiffHasTeeth() throws Exception {
        SortedMap<String, String> actual = fetchDetailShape();

        // 模拟"后人往 detail 里 put 一个 acceptanceSummary"：直接改一份形状表，判据必须数得出来
        SortedMap<String, String> tampered = new java.util.TreeMap<>(actual);
        tampered.put("data.acceptanceSummary", "object");
        List<String> problems = JsonKeyTree.diff(actual, tampered);
        assertEquals(1, problems.size(),
                "判据数不出多出来的那个 key，那么 D0 的绿就是空跑。实际差异：" + problems);
        assertTrue(problems.get(0).startsWith("多了字段"),
                "差异描述必须说明是「多了字段」，实际：" + problems.get(0));
    }

    private SortedMap<String, String> fetchDetailShape() throws Exception {
        String token = login("admin");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        ResponseEntity<byte[]> resp = restTemplate.exchange(
                "/api/v1/requirements/" + requirementId + "/detail",
                HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
        assertEquals(200, resp.getStatusCode().value(),
                "/detail 调用失败：" + new String(resp.getBody() == null ? new byte[0] : resp.getBody(),
                        StandardCharsets.UTF_8));
        JsonNode body = objectMapper.readTree(new String(resp.getBody(), StandardCharsets.UTF_8));
        JsonNode data = body.get("data");
        assertNotNull(data, "响应体缺少 data：" + body);
        return JsonKeyTree.flatten(data);
    }

    private SortedMap<String, String> readBaseline() throws IOException {
        JsonNode root = objectMapper.readTree(Files.readString(BASELINE, StandardCharsets.UTF_8));
        JsonNode keys = root.get("keys");
        assertNotNull(keys, "基线文件缺少 keys 节点：" + BASELINE);
        SortedMap<String, String> baseline = new java.util.TreeMap<>();
        keys.fields().forEachRemaining(entry -> baseline.put(entry.getKey(), entry.getValue().asText()));
        return baseline;
    }

    private void writeBaseline(SortedMap<String, String> shape) throws IOException {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("_comment",
                "关闭态 GET /requirements/{id}/detail 的响应形状基线（路径 → JSON 类型）。"
                        + "由 AcceptanceDetailBaselineTest 在改任何生产代码之前导出；"
                        + "null 类型为通配（业务数据会变）。不要手工编辑。");
        ObjectNode keys = root.putObject("keys");
        shape.forEach(keys::put);
        Files.createDirectories(BASELINE.getParent());
        Files.writeString(BASELINE, objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(root),
                StandardCharsets.UTF_8);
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
