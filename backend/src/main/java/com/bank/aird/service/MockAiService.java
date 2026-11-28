package com.bank.aird.service;

import com.bank.aird.ai.AiCallContext;
import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.DecisionEnum;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.TaskTemplateEnum;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Mock AI 网关（默认模式）：全链路拟真产出，确定性伪随机（按需求 ID 散列），
 * 覆盖：可行性评审三档分布、需规生成、特性/故事/AC 生成、⑤⑥⑦ 文件级结果、测试报告。
 */
@Service
public class MockAiService {

    /** 评审输出数据结构。 */
    public record ReviewOutput(BigDecimal score, DecisionEnum decision, int p0Open, int p1Open,
                               List<Map<String, Object>> dimensions, List<String> p0Issues,
                               List<String> p1Issues, String reviewOpinion,
                               List<String> modificationSuggestions, List<String> clarificationQuestions) {
    }

    /** 特性/故事草稿。 */
    public record FeatureDraft(String name, String description, List<StoryDraft> stories) {
    }

    public record StoryDraft(String title, String description, List<String> acs,
                             int storyPoint, int taskTemplateId, int priority) {
    }

    private long seedOf(Long requirementId, int salt) {
        return (requirementId == null ? 7 : requirementId) * 31L + salt * 131L;
    }

    private boolean roll(long seed, int percent) {
        return Math.floorMod(seed * 1103515245L + 12345L, 100) < percent;
    }

    // ---------- ① 需求评审 ----------
    public ReviewOutput generateReview(Requirement req) {
        long seed = seedOf(req.getId(), 1);
        // 三档分布：~65% 绿标(80+)，~25% 60-79，~10% <60
        int bucket = (int) Math.floorMod(seed, 10);
        int score;
        if (bucket < 6) {
            score = 80 + (int) Math.floorMod(seed / 7, 18);       // 80~97
        } else if (bucket < 9) {
            score = 62 + (int) Math.floorMod(seed / 7, 16);       // 62~77
        } else {
            score = 42 + (int) Math.floorMod(seed / 7, 15);       // 42~56
        }
        DecisionEnum decision = DecisionEnum.fromScore(new BigDecimal(score));
        int p0 = decision == DecisionEnum.READY ? 0 : (decision == DecisionEnum.CONDITIONAL ? 1 : 2);
        int p1 = (int) Math.floorMod(seed / 13, 4);

        List<Map<String, Object>> dimensions = List.of(
                dim("业务价值", Math.min(100, score + 3), "业务目标清晰，价值可量化"),
                dim("需求完整性", score, "功能点拆解较完整，边界条件需补充"),
                dim("技术可行性", Math.max(40, score - 5), "现有技术栈可支撑，集成风险可控"),
                dim("验收可测性", Math.max(35, score - 8), "验收标准基本可测，部分指标需量化"));
        List<String> p0Issues = new ArrayList<>();
        if (p0 >= 1) p0Issues.add("核心业务流程的异常分支未定义（如支付超时/库存不足的处理路径）");
        if (p0 >= 2) p0Issues.add("缺少关键角色权限矩阵，存在越权操作风险");
        List<String> p1Issues = new ArrayList<>();
        if (p1 >= 1) p1Issues.add("报表统计口径未明确（按自然日还是工作日）");
        if (p1 >= 2) p1Issues.add("历史数据迁移策略未说明");
        if (p1 >= 3) p1Issues.add("并发量与性能指标未给出量化目标");

        String opinion = switch (decision) {
            case READY -> "需求整体质量较高，目标明确、范围清晰，具备直接开发条件，建议按计划推进。";
            case CONDITIONAL -> "需求主体可行，但存在 " + p0 + " 个 P0 级未闭环问题，建议补充澄清后启动开发。";
            case NOT_READY -> "需求存在关键缺口，暂不建议进入开发，请先闭环 P0 问题并重新送评。";
        };
        List<String> suggestions = new ArrayList<>();
        List<String> questions = new ArrayList<>();
        if (decision != DecisionEnum.READY) {
            suggestions.add("补充异常分支与边界条件的处理流程说明");
            suggestions.add("明确各角色的数据权限与操作权限矩阵");
            questions.add("批量操作场景下是否需要事务一致性保证？");
            questions.add("与行内既有系统的对接协议与频次如何约定？");
        }
        return new ReviewOutput(new BigDecimal(score), decision, p0, p1, dimensions,
                p0Issues, p1Issues, opinion, suggestions, questions);
    }

    private Map<String, Object> dim(String name, int score, String comment) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("score", score);
        m.put("comment", comment);
        return m;
    }

    // ---------- ② 需规生成 ----------
    /**
     * 首次生成（无打回上下文）：正文与改造前逐字一致，保证 218 个既有用例语义不漂移。
     */
    public String generateSpecMarkdown(Requirement req) {
        return generateSpecMarkdown(req, null);
    }

    /**
     * 需规生成（带生成上下文）。
     *
     * <p><b>Mock 的「真实可见差异」边界（诚实地只做文本级差异）</b>：带打回原因时，正文首段后插入
     * 「〇、本次修订说明（响应打回意见：{reason}）」章节并落版本说明；<b>其余章节模板固定不变</b>，
     * 不伪造「已按意见改写了功能章节」。接真实模型时替换本方法内的 prompt 拼装即可，
     * {@code ctx.reason()} 已是现成入参。</p>
     */
    public String generateSpecMarkdown(Requirement req, GenerationContext ctx) {
        String body = "# " + req.getTitle() + " 需求规格说明书\n\n"
                + "## 一、背景\n本需求旨在优化现有业务流程，提升处理效率与客户体验，"
                + "依据《" + req.getTitle() + "》需求说明书编制。\n\n"
                + "## 二、目标\n1. 打通线上线下环节，实现流程线上化；\n2. 建立统一的数据口径与操作规范；\n"
                + "3. 满足监管合规与审计留痕要求。\n\n"
                + "## 三、功能要求\n### 3.1 功能描述\n系统应支持业务的在线申请、审核、办理与查询全流程管理，"
                + "关键环节支持消息提醒与状态跟踪。\n\n### 3.2 用户范围及权限\n"
                + "- 业务经办：发起申请、查询本人业务；\n- 业务复核：审核申请、退回补充材料；\n"
                + "- 系统管理员：参数配置、用户管理。\n\n### 3.3 功能界面描述\n"
                + "提供列表页（条件筛选+分页）、详情页（分区块展示+操作区）、办理页（分步表单）。"
                + "[图片：功能界面示意图1]\n\n## 四、非功能要求\n"
                + "可用性 99.9%，核心接口响应 < 500ms，支持水平扩展。\n\n## 五、验收标准\n"
                // 验收标准里不再写「接口测试覆盖率 100%」：平台没有这条采集通道（本期未接入），
                // 一份演示需规却承诺它能达标，等于把平台的空白写成了成绩。
                + "按用户故事逐条验收，单元测试行覆盖率 ≥90%、分支覆盖率 100%，接口测试用例无阻断失败。\n";
        if (ctx == null || !ctx.hasRejectReason()) {
            return body;
        }
        String revision = "## 〇、本次修订说明（响应打回意见：" + ctx.reason() + "）\n"
                + "- 打回序号：第 " + ctx.rejectSeq() + " 次\n"
                + "- 原版本：v" + (ctx.versionFrom() == null ? "-" : ctx.versionFrom()) + "\n"
                + "- 本次修订要点：针对上述打回意见补充说明；其余章节沿用上一版模板"
                + "（Mock 模式不伪造功能章节内容变化）\n\n";
        // 插在 H1 标题之后、第一章之前
        int split = body.indexOf("\n\n");
        if (split < 0) {
            return body + "\n" + revision;
        }
        return body.substring(0, split + 2) + revision + body.substring(split + 2);
    }

    // ---------- ④ 特性与用户故事生成 ----------
    public List<FeatureDraft> generateFeaturesAndStories(Requirement req) {
        String base = req.getTitle().replaceAll("需求$", "");
        List<FeatureDraft> features = new ArrayList<>();
        String[][] featureNames = {
                {base + "受理管理", "业务在线受理与登记"},
                {base + "审核处理", "多级审核与办理"},
                {base + "查询统计", "进度查询与报表统计"}};
        String[][][] storyTitles = {
                {{"在线提交" + base + "申请", "作为业务经办，我希望在线提交申请，以便快速发起业务流程"},
                 {base + "申请草稿保存与再编辑", "作为业务经办，我希望暂存草稿，以便分次完成填报"}},
                {{base + "申请合规性审核", "作为复核人员，我希望在线审核申请，以便把控业务合规"},
                 {base + "审核意见与退回补充", "作为复核人员，我希望填写审核意见并退回，以便申请人补充材料"},
                 {base + "审核通过自动流转", "作为系统，我希望审核通过后自动流转下一环节，以便减少人工干预"}},
                {{base + "办理进度实时查询", "作为业务经办，我希望实时查询办理进度，以便掌握业务状态"},
                 {base + "业务量统计报表", "作为管理人员，我希望查看业务量统计报表，以便进行经营分析"}}};
        for (int f = 0; f < 3; f++) {
            List<StoryDraft> stories = new ArrayList<>();
            for (int s = 0; s < storyTitles[f].length; s++) {
                String title = storyTitles[f][s][0];
                String desc = storyTitles[f][s][1];
                List<String> acs = List.of(
                        "正常路径：输入合法数据提交后系统正确处理并返回明确结果",
                        "异常路径：必填项缺失/格式非法时系统给出明确错误提示且不产生脏数据",
                        "权限校验：无权限用户无法查看或操作该功能");
                long seed = seedOf(req.getId(), f * 10 + s + 2);
                int point = List.of(2, 3, 5, 8).get((int) Math.floorMod(seed, 4));
                int templateId = TaskTemplateEnum.judgeByContent(title + desc);
                stories.add(new StoryDraft(title, desc, acs, point, templateId, s + 1));
            }
            features.add(new FeatureDraft(featureNames[f][0], featureNames[f][1], stories));
        }
        return features;
    }

    // ---------- ⑤⑥⑦ 文件级结果（自闭环） ----------

    /**
     * 文件级重做时 Mock 的产出模式（P0-2）。
     *
     * <p><b>为什么要有"模式"而不是让 Mock 自己看着办</b>：本需求的三条关键判据
     * （未勾选行不动、重复回显不算越界、越界丢弃并记账）都需要<b>可控的</b>模型行为才能验。
     * 靠 {@code round} 碰巧产生某种输出，用例就不可复现；而不可复现的用例，下一个人的
     * 处理方式是"放宽断言把它弄绿"——防线就是这么被拆掉的。</p>
     *
     * <ul>
     *   <li>{@link #LEGACY}：<b>与改动前逐字节相同</b>。作用域为空时<b>强制</b>走这一条
     *       （保护既有的 1529 条基线，它们全部建立在 {@code generateLegacyFileResults} 的确定性输出上）。</li>
     *   <li>{@link #COMPLIANT}：只返回 {@code scope.files} 里的路径，内容由「旧内容 + round」派生。
     *       这是 J01/J03 的数据源。</li>
     *   <li>{@link #OVERREACH}：COMPLIANT + 额外返回一个未勾选路径且内容变了。
     *       这是越界丢弃（D&gt;0）用例的数据源。</li>
     * </ul>
     *
     * <p><b>注意 {@code forceBlockFile} 在三个模式下都不丢</b>：它今天用于阻断演示
     * （"这个故事的某个文件永不达标"）。COMPLIANT/OVERREACH 下若把它吞掉，
     * 阻断类用例会从"3 轮后 BLOCK"变成"一次就过"，症状是"阻断功能坏了"，排查成本极高。</p>
     */
    public enum FileRetryMockMode {
        /** 与改动前逐字节相同（默认；作用域为空时自动走这一条）。 */
        LEGACY,
        /** 只产出勾选路径，内容由旧内容 + round 派生。 */
        COMPLIANT,
        /** COMPLIANT + 一个未勾选且内容变了的路径（越界演示）。 */
        OVERREACH;

        /** 解析配置值；无法识别 → LEGACY（宁可与基线一致，也不静默换一套行为）。 */
        public static FileRetryMockMode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return LEGACY;
            }
            for (FileRetryMockMode mode : values()) {
                if (mode.name().equalsIgnoreCase(raw.trim())) {
                    return mode;
                }
            }
            return LEGACY;
        }
    }

    /**
     * 为某故事生成某合并阶段的文件级结果（按轮次 round 递进改善）。
     *
     * <p><b>本方法是"不传作用域"的入口，行为与改动前逐字节相同</b>：整任务生成（⑤）、
     * ⑥⑦ 自闭环、初始化数据（{@code DataInitializer}）、既有单测都调它。
     * 文件级重做请用 7 参重载。</p>
     *
     * @param forceBlockFile 该故事是否含「永不达标」文件（演示阻断用）
     */
    public List<Map<String, Object>> generateFileResults(Requirement req, UserStory story,
                                                         MergedStageEnum stage, int round,
                                                         boolean forceBlockFile) {
        return generateLegacyFileResults(req, story, stage, round, forceBlockFile);
    }

    /**
     * 文件级重做版（P0-2）：<b>把作用域与产出模式显式传进来</b>。
     *
     * <p>三件事必须同时成立，缺一条本需求的判据就不成立：</p>
     * <ol>
     *   <li><b>作用域为空 → 与 5 参入口逐字节相同</b>（哪怕 {@code mode} 被配成 COMPLIANT）。
     *       配置是全局的，而整任务生成天天在跑；让全局配置改变整任务生成的产出，
     *       等于用一次配置改动把所有既有用例的期望值全改掉。</li>
     *   <li><b>COMPLIANT/OVERREACH 只产出勾选路径</b>，未勾选路径<b>不出现</b>——
     *       这样"没勾的文件内容变了"在 Mock 下就不会发生，越界判定才有意义。</li>
     *   <li><b>{@code forceBlockFile} 映射到同一个文件</b>（legacy 里被标成"永不达标"的那个），
     *       于是阻断类用例在重做模式下依然可造。</li>
     * </ol>
     *
     * <p><b>已知能力边界（诚实标注）</b>：{@link AiCallContext.FileRetryScope} 只带<b>勾选路径</b>的
     * 旧内容，未勾选路径只有路径、没有内容。所以 Mock <b>无法</b>构造"把未勾选文件按旧内容回显一遍"
     * 这种输出（PRD AC3「重复回显不算越界」的夹具）。那条判据的夹具必须由测试直接构造模型返回，
     * 不能靠 Mock —— 硬让 Mock 造，就得把全量旧内容塞进作用域，那是另一种错误
     * （见 {@code AiCallContext.FileRetryScope} 的说明）。</p>
     *
     * @param scope         文件级重做作用域（可空；空 → 走 LEGACY）
     * @param mode          产出模式（可空 → LEGACY）
     * @return 模型文件级结果（每项含 fileName/metrics/detailText/passed；代码产物另含 content/changeType）
     */
    public List<Map<String, Object>> generateFileResults(Requirement req, UserStory story,
                                                         MergedStageEnum stage, int round,
                                                         boolean forceBlockFile,
                                                         AiCallContext.FileRetryScope scope,
                                                         FileRetryMockMode mode) {
        List<Map<String, Object>> legacy = generateLegacyFileResults(req, story, stage, round, forceBlockFile);
        // 作用域为空 = 本次不是文件级重做 → 无论配置成什么，行为都必须与改动前一致
        if (scope == null || scope.isEmpty()
                || mode == null || mode == FileRetryMockMode.LEGACY) {
            return legacy;
        }
        return generateScopedFileResults(legacy, scope, mode, round);
    }

    /**
     * 文件级重做模式下的产出：只给勾选路径（OVERREACH 另加一个未勾选路径）。
     *
     * @param legacy 同参数下 LEGACY 的产出（用来确定 {@code forceBlockFile} 命中的是哪个路径）
     */
    private List<Map<String, Object>> generateScopedFileResults(List<Map<String, Object>> legacy,
                                                                AiCallContext.FileRetryScope scope,
                                                                FileRetryMockMode mode, int round) {
        // legacy 里第一个文件就是被打了 forceBlockFile 的那个（见 generateLegacyFileResults）
        String blockedPath = legacy.isEmpty() ? null : String.valueOf(legacy.get(0).get("fileName"));
        List<String> selected = scope.paths();
        List<Map<String, Object>> files = new ArrayList<>(selected.size() + 1);
        for (String path : selected) {
            String previous = scope.previousContentOf(path);
            boolean passed = !path.equals(blockedPath);
            files.add(retriedFile(path, previous, round, passed, "UPDATE", null));
        }
        if (mode == FileRetryMockMode.OVERREACH) {
            String extra = overreachPath(selected, scope.knownPaths());
            // 未勾选路径的内容必然与库里那份不同：带一条独特注释，避免"恰好相同 → 不算越界"的偶发绿
            String content = "package com.bank.gen;\n"
                    + "\n"
                    + "/**\n"
                    + " * Mock 越界演示：模型擅自改动了未被勾选的文件。\n"
                    + " * 平台必须丢弃它（不落库）、并把它记进 extraDiscarded。\n"
                    + " */\n"
                    + "public class MockOverreachDemo {\n"
                    + "\n"
                    + "    public String describe() {\n"
                    + "        return \"overreach-round-" + round + "\";\n"
                    + "    }\n"
                    + "}\n";
            files.add(retriedFile(extra, null, round, true, "UPDATE", content));
        }
        return files;
    }

    /** 越界演示用路径：优先取"任务里已有但没勾"的第一个，没有就造一个不存在的路径。 */
    private String overreachPath(List<String> selected, List<String> knownPaths) {
        for (String path : knownPaths) {
            if (path != null && !path.isBlank() && !selected.contains(path.trim())) {
                return path.trim();
            }
        }
        return "src/main/java/com/bank/gen/MockOverreachDemo.java";
    }

    /** 重做产物的内容：由「旧内容 + round」派生（确定性，所以用例可复现）。 */
    private String retriedContent(String previousContent, int round) {
        String base = previousContent == null ? "" : previousContent;
        String marker = "\n// [file-level-retry] 第 " + round + " 轮按文件重做：只重写被勾选的路径\n";
        return base.endsWith("\n") || base.isEmpty() ? base + marker : base + "\n" + marker;
    }

    private Map<String, Object> retriedFile(String path, String previousContent, int round,
                                            boolean passed, String changeType, String contentOverride) {
        // contentOverride 为 null 时由「旧内容 + round」派生（勾选路径的正常来源）；
        // 越界演示那条路径没有旧内容可用，由调用方直接给内容。
        String content = contentOverride == null
                ? retriedContent(previousContent, round)
                : contentOverride;
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("blocker", passed ? 0 : 1);
        metrics.put("critical", passed ? 0 : 1);
        metrics.put("major", 0);
        metrics.put("minor", (int) Math.floorMod(path.hashCode() + round, 4));
        metrics.put("score", passed ? 92 + round : 55 + round * 10);
        String detail = passed
                ? "【AI 代码评审】" + path + "：按文件重做第 " + round + " 轮，无 Blocker/Critical 问题，评审通过。"
                : "【AI 代码评审】" + path + "：按文件重做第 " + round
                + " 轮仍发现 1 个 Blocker（空指针风险，第 48 行未判空）、1 个 Critical（事务边界缺失）。";
        Map<String, Object> f = file(path, metrics, detail, passed);
        f.put("content", content);
        f.put("changeType", changeType);
        return f;
    }
    /**
     * 为某故事生成某合并阶段的文件级结果（按轮次 round 递进改善）。
     *
     * <p>这是<b>改动前的那份实现，一行未改</b>：{@code LEGACY} 与"作用域为空"都直接走它，
     * 所以 1529 条基线不会因为本需求而漂移。</p>
     *
     * @param forceBlockFile 该故事是否含「永不达标」文件（演示阻断用）
     */
    private List<Map<String, Object>> generateLegacyFileResults(Requirement req, UserStory story,
                                                                MergedStageEnum stage, int round,
                                                                boolean forceBlockFile) {
        List<Map<String, Object>> files = new ArrayList<>();
        // P1#7：词根取自「需求标题 + 故事标题」的语义主题（语义优先），后缀用 storyId 保证唯一与重跑稳定
        String baseName = topicRootOf(req.getTitle() + " " + story.getTitle()) + story.getId();
        switch (stage) {
            case CODE_GEN_REVIEW -> {
                files.add(codeFile(req, story, baseName + "Service.java", round, forceBlockFile));
                files.add(codeFile(req, story, baseName + "Controller.java", round, false));
                files.add(codeFile(req, story, baseName + "Repository.java", round, false));
            }
            case UNIT_TEST_VERIFY -> {
                files.add(testFile(req, story, baseName + "ServiceTest.java", round, forceBlockFile));
                files.add(testFile(req, story, baseName + "ControllerTest.java", round, false));
            }
            case API_CASE_TEST -> {
                files.add(apiFile(req, story, baseName.toLowerCase(Locale.ROOT) + "_api_cases.json", round, forceBlockFile));
                files.add(apiFile(req, story, baseName.toLowerCase(Locale.ROOT) + "_api_edge_cases.json", round, false));
            }
            default -> throw new IllegalArgumentException("非自闭环阶段: " + stage);
        }
        return files;
    }

    /**
     * 代码文件产物。
     *
     * <p><b>为什么带 {@code content} 与仓库内路径</b>：⑤ 的产物现在要真的提交进仓库
     * （{@code PlatformGenCoordinator} 走 {@code ModelArtifactAdapter}）。适配器对「没有路径」
     * 和「内容为空」都按阻断处理——这是刻意的，空文件提交进仓库等于制造半截代码。
     * 所以 Mock 也必须产出**真的能提交的东西**，否则整条 Mock 链路会在适配器这一关全被拒，
     * 演示与测试都跑不通，而那种「跑不通」看起来像适配器的锅，其实是 Mock 在说谎。</p>
     *
     * <p>文件名从裸类名改成 {@code src/main/java/com/bank/gen/} 下的仓库内路径，包名与路径一致，
     * 这样提交进仓库的文件是能编译的形态，而不是仓库根下散着几个 {@code .java}。</p>
     */
    private Map<String, Object> codeFile(Requirement req, UserStory story, String fileName,
                                         int round, boolean neverPass) {
        long seed = seedOf(story.getId(), fileName.hashCode() & 0xff);
        // 首轮 70% 文件达标；每重试一轮通过率提升；第 2 轮后基本全部达标
        boolean passed = !neverPass && (roll(seed, 70 + round * 25) || round >= 2);
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("blocker", passed ? 0 : 1);
        metrics.put("critical", passed ? 0 : 1);
        metrics.put("major", (int) Math.floorMod(seed + round, 3));
        metrics.put("minor", (int) Math.floorMod(seed + round + 1, 4));
        metrics.put("score", passed ? 92 + round : 55 + round * 10);
        // 仓库内路径：⑤ 的产物要真的提交，fileName 就是仓库路径（适配器按 fileName → path 取）
        String repoPath = MOCK_CODE_ROOT + fileName;
        String detail = passed
                ? "【AI 代码评审】" + fileName + "：无 Blocker/Critical 问题，命名与分层规范，评审通过（评分 " + metrics.get("score") + "）。"
                : "【AI 代码评审】" + fileName + "：发现 1 个 Blocker（空指针风险，第 48 行未判空）、1 个 Critical（事务边界缺失）。"
                + "建议：1) 对入参与查询结果判空；2) 在写操作方法补充 @Transactional；3) 抽取公共校验逻辑。";
        return file(repoPath, metrics, detail, passed,
                codeContent(fileName, passed), "CREATE");
    }

    /** Mock 代码产物的仓库根目录。包名与目录一致，产物是能编译的形态而不是散在仓库根的 .java。 */
    private static final String MOCK_CODE_ROOT = "src/main/java/com/bank/gen/";

    /**
     * 产出一份**能编译**的 Java 源码。
     *
     * <p>不做成空壳字符串：这份内容会被真实提交进仓库（Mock 模式连的是假 GitLab，但链路是真的），
     * 空方法体提交上去在 ⑥ 单测阶段就没人能解释「为什么一开始就是空的」。</p>
     */
    private String codeContent(String fileName, boolean passed) {
        String className = fileName.endsWith(".java")
                ? fileName.substring(0, fileName.length() - ".java".length())
                : fileName;
        String note = passed ? "评审通过" : "评审发现 Blocker（空指针风险），本版待修正";
        if (className.endsWith("Controller")) {
            return "package com.bank.gen;\n"
                    + "\n"
                    + "import org.springframework.web.bind.annotation.PostMapping;\n"
                    + "import org.springframework.web.bind.annotation.RequestBody;\n"
                    + "import org.springframework.web.bind.annotation.RestController;\n"
                    + "\n"
                    + "/**\n"
                    + " * " + className + " —— ⑤ 代码生成产物（Mock 模式，" + note + "）。\n"
                    + " */\n"
                    + "@RestController\n"
                    + "public class " + className + " {\n"
                    + "\n"
                    + "    private final " + className.replace("Controller", "Service") + " service;\n"
                    + "\n"
                    + "    public " + className + "(" + className.replace("Controller", "Service") + " service) {\n"
                    + "        this.service = service;\n"
                    + "    }\n"
                    + "\n"
                    + "    @PostMapping(\"/api/v1/generated/execute\")\n"
                    + "    public String execute(@RequestBody String payload) {\n"
                    + "        return service.execute(payload);\n"
                    + "    }\n"
                    + "}\n";
        }
        if (className.endsWith("Repository")) {
            return "package com.bank.gen;\n"
                    + "\n"
                    + "/**\n"
                    + " * " + className + " —— ⑤ 代码生成产物（Mock 模式，" + note + "）。\n"
                    + " */\n"
                    + "public class " + className + " {\n"
                    + "\n"
                    + "    public String findById(String id) {\n"
                    + "        if (id == null || id.isEmpty()) {\n"
                    + "            throw new IllegalArgumentException(\"id 不能为空\");\n"
                    + "        }\n"
                    + "        return id;\n"
                    + "    }\n"
                    + "}\n";
        }
        return "package com.bank.gen;\n"
                + "\n"
                + "/**\n"
                + " * " + className + " —— ⑤ 代码生成产物（Mock 模式，" + note + "）。\n"
                + " */\n"
                + "public class " + className + " {\n"
                + "\n"
                + "    public String execute(String payload) {\n"
                + "        if (payload == null) {\n"
                + "            throw new IllegalArgumentException(\"payload 不能为空\");\n"
                + "        }\n"
                + "        return payload.trim();\n"
                + "    }\n"
                + "}\n";
    }

    private Map<String, Object> testFile(Requirement req, UserStory story, String fileName,
                                         int round, boolean neverPass) {
        long seed = seedOf(story.getId(), fileName.hashCode() & 0xff);
        boolean passed = !neverPass && (roll(seed, 65 + round * 30) || round >= 2);
        int caseCount = 8 + (int) Math.floorMod(seed, 8) + round * 2;
        double line = passed ? 90.0 + Math.floorMod(seed, 90) / 10.0 : 72.0 + round * 5.0;
        double branch = passed ? 100.0 : 78.0 + round * 6.0;
        double passRate = passed ? 100.0 : 82.0 + round * 5.0;
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("caseCount", caseCount);
        metrics.put("lineCoverage", round1(line));
        metrics.put("branchCoverage", round1(branch));
        metrics.put("passRate", round1(passRate));
        String detail = passed
                ? "【单测执行】" + fileName + "：用例 " + caseCount + " 个全部通过；行覆盖率 " + round1(line)
                + "% ≥ 90%，分支覆盖率 100%，门禁通过。"
                : "【单测执行】" + fileName + "：行覆盖率 " + round1(line) + "% < 90% 或分支覆盖率 "
                + round1(branch) + "% < 100%。失败用例：test_empty_input、test_timeout_branch。建议补充边界与异常分支用例。";
        return file(fileName, metrics, detail, passed);
    }

    /**
     * 接口测试产物（⑦ 口径：<b>只看用例有没有阻断失败</b>）。
     *
     * <p><b>不再产出 {@code apiCoverage}</b>（客户 2026-11-15 拍板接口覆盖率本期不接入、不作判定项）。
     * 演示数据里产这个指标，等于给客户看一个平台根本没有的东西——而且它与同一份报告里
     * 「本期未接入（平台无采集通道）」是自相矛盾的。删掉，不是改小、也不是改 0。</p>
     *
     * <p>保留 {@code caseCount} 与 {@code passRate}：这两个是真实可得的（用例数与通过率来自报告本身）。</p>
     */
    private Map<String, Object> apiFile(Requirement req, UserStory story, String fileName,
                                        int round, boolean neverPass) {
        long seed = seedOf(story.getId(), fileName.hashCode() & 0xff);
        boolean passed = !neverPass && (roll(seed, 70 + round * 28) || round >= 2);
        int caseCount = 6 + (int) Math.floorMod(seed, 6) + round;
        double passRate = passed ? 100.0 : 80.0 + round * 6.0;
        int failedCount = passed ? 0
                : Math.max(1, (int) Math.round(caseCount * (100.0 - passRate) / 100.0));
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("caseCount", caseCount);
        metrics.put("passRate", round1(passRate));
        String detail = passed
                ? "【接口测试】" + fileName + "：" + caseCount + " 个用例全部通过，无阻断失败。"
                : "【接口测试】" + fileName + "：" + caseCount + " 个用例中 " + failedCount
                + " 个失败：case_403_noauth（期望 403 实返 500）。";
        return file(fileName, metrics, detail, passed);
    }

    private Map<String, Object> file(String fileName, Map<String, Object> metrics, String detail, boolean passed) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("fileName", fileName);
        f.put("metrics", metrics);
        f.put("detailText", detail);
        f.put("passed", passed);
        return f;
    }

    /**
     * 带内容与变更类型的文件产物。
     *
     * <p>单列一个重载而不是给原方法加参数：⑥⑦ 的产物（测试、接口案例）也要落 {@code artifact_result}
     * 展示，它们的「内容」是另一套东西，先用原方法不强行统一。</p>
     */
    private Map<String, Object> file(String fileName, Map<String, Object> metrics, String detail,
                                    boolean passed, String content, String changeType) {
        Map<String, Object> f = file(fileName, metrics, detail, passed);
        f.put("content", content);
        f.put("changeType", changeType);
        return f;
    }

    private double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    /**
     * 语义主题词根表（P1#7）：**有序**匹配（长词/业务词优先），命中即返回。
     *
     * <p>顺序有意为之：先「转账/汇款/付款」再「审批/审核/受理」，避免「小微企业贷款线上审批」
     * 被泛化的「审批」抢走语义；「反欺诈」先于「欺诈」同理。</p>
     */
    private static final String[][] TOPIC_ROOTS = {
            {"转账", "Transfer"}, {"汇款", "Transfer"}, {"付款", "Transfer"},
            {"开户", "Account"}, {"账户", "Account"}, {"账号", "Account"},
            {"贷款", "Loan"}, {"信贷", "Loan"}, {"借款", "Loan"},
            {"支付", "Payment"}, {"缴费", "Payment"},
            {"存款", "Deposit"}, {"储蓄", "Deposit"},
            {"账单", "Billing"}, {"对账", "Billing"},
            {"反欺诈", "Risk"}, {"风控", "Risk"}, {"风险", "Risk"},
            {"订单", "Order"}, {"交易", "Order"},
            {"合同", "Contract"}, {"协议", "Contract"},
            {"客户", "Customer"},
            {"报表", "Report"}, {"统计", "Report"},
            {"报销", "Reimburse"},
            {"审批", "Review"}, {"审核", "Review"}, {"受理", "Review"},
            {"查询", "Query"}
    };

    /**
     * 语义主题词根（P1#7）：按 {@link #TOPIC_ROOTS} 有序匹配标题，命中即返回词根；
     * 无命中兜底 {@code Story}（诚实标注，不伪造语义）。
     *
     * @param title 匹配输入 = {@code 需求标题 + " " + 故事标题}（故事标题可能不含主题词）
     */
    private String topicRootOf(String title) {
        if (title != null) {
            for (String[] entry : TOPIC_ROOTS) {
                if (title.contains(entry[0])) {
                    return entry[1];
                }
            }
        }
        return "Story";
    }

    // ---------- ⑤ 前置：改动计划（P0-1） ----------

    /**
     * 演示模式下的「改动计划」：<b>路径与生成阶段的产出逐字一致</b>。
     *
     * <p>为什么必须一致：演示态下人要能端到端走完"出计划 → 确认 → 生成 → 看产物"。
     * 如果计划里写 A 三个文件、生成出来是 B 三个文件，那么"计划外一律丢弃"这条规则
     * 会把<b>全部产物都丢掉</b>，页面显示"什么都没生成"——看起来像功能坏了，其实是夹具在骗人。
     * 所以这里复用 {@link #generateLegacyFileResults} 的命名规则
     * （{@code topicRootOf(需求标题 + 故事标题) + storyId} + 三个后缀）。</p>
     *
     * <p><b>意图文案里必须带"演示模式（Mock）"</b>：它是平台造的文本，不是模型的分析。
     * 不带标识，人会把"补齐该故事的入口/编排/持久化职责"当成模型的判断依据。</p>
     *
     * @param req   需求
     * @param story 故事（模型一次处理一个故事，Mock 同口径）
     * @return 每项 {@code fileName / intent / changeType / storyId}
     */
    public List<Map<String, Object>> generateChangePlan(Requirement req, UserStory story) {
        String baseName = topicRootOf(req.getTitle() + " " + story.getTitle()) + story.getId();
        String[] suffixes = {"Service.java", "Controller.java", "Repository.java"};
        List<Map<String, Object>> out = new ArrayList<>(suffixes.length);
        for (String suffix : suffixes) {
            String path = MOCK_CODE_ROOT + baseName + suffix;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("fileName", path);
            item.put("intent", "演示模式（Mock）：为故事「" + story.getTitle() + "」新增 " + baseName + suffix
                    + "，承担该故事的入口 / 编排 / 持久化职责占位；未调用真实模型，意图为占位文本。");
            item.put("changeType", "create");
            item.put("storyId", story.getId());
            out.add(item);
        }
        return out;
    }

    // ---------- ⑧ 测试报告 ----------
    /**
     * 测试报告（Mock 模板）。
     *
     * <p><b>v1.2 修复两处硬编码</b>：</p>
     * <ol>
     *   <li>覆盖率数字不再是调用方写死的 {@code 93.5 / 100.0 / 100.0}，而是由
     *       {@code PipelineService} 从真实执行结果聚合后传入（无执行数据时为 0）。</li>
     *   <li><b>结论列不再是常量「达标」</b>：旧模板无论传入多少都写「达标」，传入 0% 也显示
     *       「0% 达标」——这本身就是伪造结论。现在按阈值真实比较。</li>
     * </ol>
     */
    public String generateTestReport(Requirement req, int totalStories, CoverageSummary coverage) {
        // 正文只有一份实现：TestReportRenderer。此前这里与 TestReportComposer 各存一份，
        // 靠注释互相提醒「口径要一致」——AC-38 那两条硬编码（「用例通过率：未采集」、
        // 「代码评审……达标」）正是这么分叉出来的：一处改了，另一处没跟上，
        // 同一个需求的两份报告给出两个说法。
        return TestReportRenderer.render(req.getTitle(), req.getCode(), totalStories, coverage);
    }

    /**
     * 门禁三态与渲染文字已提到 {@link CoverageGate}——⑧ 的真实链路要用同一份实现。
     *
     * <p>这里不再保留 {@code CoverageVerdict} 私有枚举与 {@code judge()}/{@code gateRow()}：
     * 留着它们就等于留下一条「顺手改这边、那边忘了」的分叉路径。</p>
     */
    public String toJson(Object o) {
        return JsonUtil.toJson(o);
    }
}
