package com.bank.aird.service.acceptance;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.controller.EvidenceController;
import com.bank.aird.dto.acceptance.AcDeclaration;
import com.bank.aird.dto.acceptance.BasisInput;
import com.bank.aird.dto.evidence.EvidenceAssessment;
import com.bank.aird.entity.AcceptanceCriteria;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.repository.AcceptanceCriteriaRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.repository.UserStoryRepository;
import com.bank.aird.service.AcService;
import com.bank.aird.service.evidence.EvidenceFactsCollector;
import com.bank.aird.support.AcceptanceFixture;
import com.bank.aird.support.JsonKeyTree;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「验收依据」与既有「证据（evidence）」体系的<b>隔离</b>（设计 §7 / T05 的 E6~E8）。
 *
 * <h3>为什么要专门一组断言，而不是"看起来没关系就行"</h3>
 * <p>本仓已经有一整套叫 evidence 的东西：{@code EvidenceLevel} E0~E5、{@code StageEvidenceSpec}、
 * {@code EvidenceFactsCollector}、{@code GET /requirements/{id}/evidence}、21 列导出件。
 * 新做的"验收依据"（{@code basis}）如果被接进那套体系，会有三个后果，且都不是编译错误：</p>
 * <ol>
 *   <li><b>握手</b>：挂了依据 → 某阶段证据等级涨一档。等级是"平台能证明到什么程度"的口径，
 *       而依据只说"这次验收当时指了哪条记录"，两者不同维，混在一起等于让证据等级可以被人为抬高；</li>
 *   <li><b>混入</b>：依据混进 {@code /evidence} 响应或 21 列导出件，审计口径立刻出现第二套说法；</li>
 *   <li><b>同名</b>：新代码里出现 {@code evidence*} 标识符，此后 review 时谁也说不清
 *       "这个 evidence 是原来那套还是新那套"（lead 裁决 A 因此直接禁名）。</li>
 * </ol>
 *
 * <p>三条各一条断言：E6 比"完全相等"、E7 比"键集合"、E8 扫源码。前两条是<b>行为</b>，
 * 第三条是<b>结构</b>——结构断言的意义是：它拦得住"将来某人顺手复用"，
 * 而行为断言只拦得住"当前这条路径上真的改了值"。</p>
 */
@SpringBootTest(properties = "app.acceptance.gate.enabled=true")
@Transactional
class AcceptanceBasisNotEvidenceTest {

    private static final Long SPRINT_ID = 7_777_103L;

    /** 禁名规则：`evidence` 开头（不区分大小写）的任何标识符。 */
    private static final Pattern EVIDENCE_IDENTIFIER =
            Pattern.compile("(?i)\\bevidence[A-Za-z0-9_]*");

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private AcService acService;
    @Autowired
    private EvidenceFactsCollector evidenceFactsCollector;
    @Autowired
    private EvidenceController evidenceController;
    @Autowired
    private AcceptanceCriteriaRepository acRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private UserStoryRepository userStoryRepository;
    @Autowired
    private UserRepository userRepository;

    private Long operatorId;

    @BeforeEach
    void setUp() {
        operatorId = AcceptanceFixture.user(userRepository, "reqm").getId();
    }

    // ---------------------------------------------------------------- E6

    @Test
    @DisplayName("E6 不握手：写依据前后，8 个阶段的 EvidenceAssessment 完全相等")
    void basisDoesNotChangeEvidenceAssessments() {
        Requirement requirement = AcceptanceFixture.reportPending(requirementRepository, "not-evidence");
        UserStory story = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, "not-evidence");
        AcceptanceCriteria ac = AcceptanceFixture.clarifiedAc(acRepository, story.getId(), "not-evidence");

        Map<MergedStageEnum, EvidenceAssessment> before =
                evidenceFactsCollector.collectAll(requirement.getId());
        assertEquals(MergedStageEnum.values().length, before.size(),
                "必须拿到全部阶段（少一个阶段就等于少一条判据）：" + before.keySet());

        acService.accept(ac.getId(), operatorId, new AcDeclaration(
                List.of(new BasisInput("MANUAL", null, "演示会现场逐条走查，参与人：张三、李四", "MTG-7")),
                null));

        Map<MergedStageEnum, EvidenceAssessment> after =
                evidenceFactsCollector.collectAll(requirement.getId());

        // 逐阶段比（record 的 equals 是结构相等：等级、身份锚、理由码、整句、事实快照全都比到）
        for (MergedStageEnum stage : MergedStageEnum.values()) {
            assertEquals(before.get(stage), after.get(stage),
                    "★ 挂了验收依据后阶段 " + stage + " 的证据结论变了 —— 依据不得参与证据等级计算"
                            + "（依据说的是「这次验收当时指了哪条记录」，等级说的是「平台能证明到什么程度」，"
                            + "混在一起等于让等级可以被人为抬高）");
        }
        assertEquals(before, after, "整体也必须完全相等（防止新增一个阶段键却没被上面遍历到）");
    }

    // ---------------------------------------------------------------- E7

    @Test
    @DisplayName("E7 不混入：/evidence 响应体的 key 集合不因依据而变")
    void basisDoesNotAppearInEvidenceResponse() throws IOException {
        Requirement requirement = AcceptanceFixture.reportPending(requirementRepository, "not-evidence-api");
        UserStory story = AcceptanceFixture.sprintStory(userStoryRepository, requirement.getId(),
                SPRINT_ID, "not-evidence-api");
        AcceptanceCriteria ac = AcceptanceFixture.clarifiedAc(acRepository, story.getId(),
                "not-evidence-api");

        SortedMap<String, String> before = evidenceKeyTree(requirement.getId());
        assertTrue(before.size() > 10,
                "形状必须是一棵非平凡的树（只有几个键时，比对了也证明不了什么）：" + before);

        acService.accept(ac.getId(), operatorId, new AcDeclaration(
                List.of(new BasisInput("MANUAL", null, "演示会现场逐条走查，参与人：张三、李四", "MTG-8")),
                null));

        SortedMap<String, String> after = evidenceKeyTree(requirement.getId());
        assertEquals(new ArrayList<>(before.keySet()), new ArrayList<>(after.keySet()),
                "★ /evidence 的键集合不得因依据而变（混入等于给审计口径加了第二种说法）：差异="
                        + JsonKeyTree.diff(before, after));
        assertEquals(before, after, "连同类型也必须一致");
        assertFalse(after.keySet().stream().anyMatch(key -> key.toLowerCase().contains("basis")),
                "响应里不该出现任何 basis 字段：" + after.keySet());
    }

    // ---------------------------------------------------------------- E8

    @Test
    @DisplayName("E8 不同名：新增文件里没有 evidence 开头的标识符，验收包里没有 Evidence* 类")
    void newCodeDoesNotUseEvidenceIdentifiers() throws IOException {
        Path acceptancePackage = resolveSourceDir("service/acceptance");
        Path dtoPackage = resolveSourceDir("dto/acceptance");

        List<Path> files = new ArrayList<>();
        for (Path dir : List.of(acceptancePackage, dtoPackage)) {
            try (Stream<Path> stream = Files.list(dir)) {
                files.addAll(stream.filter(path -> path.toString().endsWith(".java"))
                        .collect(Collectors.toList()));
            }
        }
        // 防止"扫了 0 个文件所以永远绿"——那才是本轮一直在防的假测试
        assertTrue(files.size() >= 6,
                "验收核验包里的源文件不该少于 6 个（扫描路径错了会让这条断言恒真）：" + files);

        List<String> offendingFiles = files.stream()
                .map(path -> path.getFileName().toString())
                .filter(name -> name.contains("Evidence"))
                .collect(Collectors.toList());
        assertTrue(offendingFiles.isEmpty(),
                "验收核验包里出现了 Evidence* 类名（接错系统了，见设计 §7.4）：" + offendingFiles);

        Map<String, List<String>> offenders = new java.util.LinkedHashMap<>();
        for (Path file : files) {
            String code = stripComments(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
            Matcher matcher = EVIDENCE_IDENTIFIER.matcher(code);
            List<String> hits = new ArrayList<>();
            while (matcher.find()) {
                hits.add(matcher.group());
            }
            if (!hits.isEmpty()) {
                offenders.put(file.getFileName().toString(), hits);
            }
        }
        assertTrue(offenders.isEmpty(),
                "★ 新代码里出现了 evidence 开头的标识符（禁名，见设计 §7.4 lead 裁决 A）：" + offenders);

        // 正向控制：同一套扫描逻辑放到一个"确实含禁名"的样本上必须命中，
        // 否则本方法证明的只是"正则没写错时恰好没匹配到"。
        List<String> selfCheck = new ArrayList<>();
        Matcher matcher = EVIDENCE_IDENTIFIER.matcher(
                "private String evidenceLevel; // evidenceFact\n");
        while (matcher.find()) {
            selfCheck.add(matcher.group());
        }
        assertEquals(List.of("evidenceLevel", "evidenceFact"), selfCheck,
                "禁名扫描器本身必须能命中（否则 E8 是恒绿的假断言）");
    }

    // ---------------------------------------------------------------- helpers

    /** `/evidence` 响应的形状（key 路径 → 类型）。 */
    private SortedMap<String, String> evidenceKeyTree(Long requirementId) throws IOException {
        ApiResponse<List<EvidenceAssessment>> response =
                evidenceController.evidenceOfRequirement(requirementId);
        assertEquals(0, response.code(), "证据接口必须正常返回：" + response.message());
        List<EvidenceAssessment> data = response.data();
        assertTrue(data != null && !data.isEmpty(), "证据响应不应为空");
        JsonNode root = objectMapper.readTree(objectMapper.writeValueAsString(data));
        return JsonKeyTree.flatten(root);
    }

    /**
     * 定位 {@code src/main/java/com/bank/aird/<relative>}。
     *
     * <p>surefire 的工作目录是模块目录（{@code backend/}），但 IDE 里跑可能是仓库根。
     * 两条路径都试，都找不到就<b>直接失败</b>——静默返回一个空目录会让 E8 变成恒真断言。</p>
     */
    private static Path resolveSourceDir(String relative) {
        Path fromModule = Paths.get("src", "main", "java", "com", "bank", "aird")
                .resolve(relative.replace('/', java.io.File.separatorChar));
        Path fromRoot = Paths.get("backend", "src", "main", "java", "com", "bank", "aird")
                .resolve(relative.replace('/', java.io.File.separatorChar));
        if (Files.isDirectory(fromModule)) {
            return fromModule;
        }
        if (Files.isDirectory(fromRoot)) {
            return fromRoot;
        }
        throw new IllegalStateException("找不到源码目录：" + fromModule.toAbsolutePath()
                + " / " + fromRoot.toAbsolutePath() + "（E8 不能靠「扫不到文件」通过）");
    }

    /**
     * 去掉注释后再扫标识符。
     *
     * <p>为什么要去注释：{@code BasisKind} 的类注释里有一句"禁止出现任何 {@code evidence} 标识符"，
     * 那句<b>正是在写这条禁令本身</b>。把注释也算进去，会让守规则的代码被判成违规，
     * 下一个人只能删掉那句解释——而解释比断言更早被人读到。</p>
     */
    private static String stripComments(String source) {
        String withoutBlock = source.replaceAll("(?s)/\\*.*?\\*/", " ");
        return withoutBlock.replaceAll("//[^\\n]*", " ");
    }
}
