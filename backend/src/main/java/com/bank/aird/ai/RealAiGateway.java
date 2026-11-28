package com.bank.aird.ai;

import com.bank.aird.ai.model.FeatureDraft;
import com.bank.aird.ai.model.ReviewOutput;
import com.bank.aird.ai.model.SpecReviewDraft;
import com.bank.aird.ai.model.StoryDraft;
import com.bank.aird.entity.ModelConfig;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.service.CoverageGate;
import com.bank.aird.service.CoverageSample;
import com.bank.aird.service.CoverageSummary;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.service.ModelConfigService;
import com.bank.aird.service.codegen.TestReportComposer;
import com.bank.aird.service.parse.AiStructuredOutputService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REAL 门面实现：Skill 装配 → {@link AiClient} 调用 → 解析链 → 留痕。
 *
 * <p><b>三条不可违反的约束</b>：</p>
 * <ol>
 *   <li><b>失败即失败（D5 + B2）</b>：真实模式任何一步失败都抛已分类异常；
 *       <b>绝不自动回退 Mock</b>，也绝不"解析失败就沿用解析前的对象"（那是伪造成功）。</li>
 *   <li><b>key 只在组 header 前一刻解密</b>：不缓存到字段、不写日志。</li>
 *   <li><b>无 Skill 不兜底</b>：{@link PromptAssembler} 找不到默认 Skill 就 409，
 *       绝不用代码常量冒充 Skill prompt。</li>
 * </ol>
 *
 * <p><b>⑤⑥⑦ 必须调用两次</b>（方案 §5.1）：这三个阶段各含「生成 + 评审」两个 Skill。
 * 只调一次会让 {@code CODE_REVIEW} / {@code UNIT_TEST_VERIFY} / {@code API_TEST} 永远不执行，
 * "11 阶段各自真实执行"就是假的。因此 {@link #fileResults} 先跑生成、再跑评审，
 * 评审不通过时把问题写进结果交回自闭环重试。</p>
 */
@Component
public class RealAiGateway implements AiGateway {

    private static final Logger log = LoggerFactory.getLogger(RealAiGateway.class);

    /**
     * 结构化输出（JSON）与长文档的 token 上限。
     *
     * <p><b>为什么从 4096 一路提到 65536（v1.2 真实验证）</b>：平台默认 Skill 换成
     * {@code docs/e2e-trial-20261109/skills} 那批 E2E 适配 Skill 后，输出契约显著变重。实测：</p>
     * <ul>
     *   <li>{@code max_tokens=4096} → 立刻 {@code finish_reason=length}；</li>
     *   <li>{@code max_tokens=16384} → 仍 {@code length}，且其中数千 token 是思维链；</li>
     *   <li>{@code max_tokens=32768} → 简单需求够用（实测 28K token 的 SRS 成功），
     *       但复杂需求（十部分 SRS + FR/NFR 全量 ID + RTM 追溯表）仍会超；</li>
     *   <li>{@code max_tokens=65536} → 给长文档留足余量。</li>
     * </ul>
     *
     * <p>{@code deepseek-flash} 的 {@code max_output_tokens} 为 393216，65536 安全。
     * 注意大 token 会显著拉长单次耗时（实测 134~162 秒），因此
     * {@code ModelConfig.timeout} 必须同步放大到 300 秒，否则会被超时切断。</p>
     */
    private static final int DEFAULT_MAX_TOKENS = 65536;
    private static final int LONG_DOC_MAX_TOKENS = 65536;

    private final AiClient aiClient;
    private final AiModeService aiModeService;
    private final ModelConfigService modelConfigService;
    private final AiRetryPolicyFactory retryPolicyFactory;
    private final PromptAssembler promptAssembler;
    private final AiStructuredOutputService structuredOutput;
    private final AiRunRecorder runRecorder;
    /** ⑧ 门禁表格由平台渲染，模型只写叙述。 */
    private final TestReportComposer testReportComposer;

    public RealAiGateway(AiClient aiClient, AiModeService aiModeService,
                         ModelConfigService modelConfigService,
                         AiRetryPolicyFactory retryPolicyFactory,
                         PromptAssembler promptAssembler,
                         AiStructuredOutputService structuredOutput,
                         AiRunRecorder runRecorder, TestReportComposer testReportComposer) {
        this.aiClient = aiClient;
        this.aiModeService = aiModeService;
        this.modelConfigService = modelConfigService;
        this.retryPolicyFactory = retryPolicyFactory;
        this.promptAssembler = promptAssembler;
        this.structuredOutput = structuredOutput;
        this.runRecorder = runRecorder;
        this.testReportComposer = testReportComposer;
    }

    @Override
    public AiMode mode() {
        return AiMode.REAL;
    }

    // ---------- ① 需求评审 ----------

    @Override
    public AiResult<ReviewOutput> review(AiCallContext ctx, Requirement requirement) {
        CallOutcome out = invoke(ctx, requirement, req -> req == null ? null : req.getContentText(),
                DEFAULT_MAX_TOKENS, true);
        AiStructuredOutputService.StageParseResult<ReviewOutput> parsed =
                structuredOutput.parseStage(AiStructuredOutputService.STAGE_REQ_REVIEW,
                        requirement.getId(), out.response.upstreamModel(), out.response.content(),
                        ReviewOutput.class, null, false);
        ReviewOutput value = requireParsedRecorded(ctx, out, parsed, "需求评审");
        // ① 的附加门禁：结论缺失即判失败。
        // 依据是一次真实事故的页面表现——解析链退到 L4 后绑定「成功」但字段残缺，结果是
        // 「78 分 / 决策灰色『-』/ P0 未闭环 0」，用户读成「78 分零问题」。而 p0Open=0 会写进
        // requirement.p0Unclosed，问题清单被系统性抹平。留痕层其实标了 VALIDATION_FAILED，
        // 但那个橙色小标签救不了一个看起来正常的评审结论——所以必须在产物层拦住。
        if (value.decision() == null) {
            runRecorder.recordFailure(ctx, out.assembled, AiErrorCode.AI_OUTPUT_INVALID,
                    "模型输出缺少可判读的评审结论（decision/conclusion 均缺失或无法识别，解析级别 L"
                            + parsed.level() + "），不能按「零问题」入库",
                    out.latencyMs(), out.startedAt(), out.meta(null), parsed.level());
            throw new AiOutputInvalidException("模型输出缺少可判读的评审结论（需求评审，解析级别 L"
                    + parsed.level() + "），请重试或改为人工评审");
        }
        Long runId = recordSuccess(ctx, out, parsed.level(), parsed.needsHumanConfirm(),
                parsed.retried());
        return new AiResult<>(value, out.meta(runId), parsed.needsHumanConfirm(), parsed.level());
    }

    // ---------- ② 需规生成 ----------

    @Override
    public AiResult<String> specMarkdown(AiCallContext ctx, Requirement requirement) {
        CallOutcome out = invoke(ctx, requirement, req -> null, LONG_DOC_MAX_TOKENS, false);
        requireNotTruncatedRecorded(ctx, out);
        // ② 是纯 Markdown 长文，不经分级解析链：没有级别、也没有修复重试可记。
        // 传 null 而不是 0：0 从来不是合法级别，它过去只用来冒充「没级别」，
        // 结果「没走解析链」和「解析出 L0」在库里长一个样。null 才是这句话的真话。
        Long runId = recordSuccess(ctx, out, null, null, null);
        return AiResult.of(out.response.content(), out.meta(runId));
    }

    // ---------- ③ 需规预评审 ----------

    @Override
    public AiResult<SpecReviewDraft> specReview(AiCallContext ctx, Requirement requirement,
                                                 SpecDocument spec) {
        CallOutcome out = invoke(ctx, requirement, req -> spec == null ? null : spec.getContentMarkdown(),
                DEFAULT_MAX_TOKENS, true);
        AiStructuredOutputService.StageParseResult<SpecReviewDraft> parsed =
                structuredOutput.parseStage(AiStructuredOutputService.STAGE_SPEC_REVIEW,
                        requirement.getId(), out.response.upstreamModel(), out.response.content(),
                        SpecReviewDraft.class, null, false);
        SpecReviewDraft value = requireParsedRecorded(ctx, out, parsed, "需规预评审");
        // ③ 的空壳门禁（与 ① 的 decision==null 同构，但判据不能照抄一条）。
        // SpecReviewDraftDeserializer 只要 root 是 JSON 对象就 new 一个真实例，不校验任何字段，
        // 于是 {"foo":"bar"} 也能绑成 score=null/decision=null/issues=[]/summary=null 的非 null 对象，
        // requireParsedRecorded 只看 value != null，就一路 recordSuccess。页面上那会是一条
        // 「预评审成功、零问题、零结论」的记录——用户读成「AI 看过了，没问题」。
        // 判据取两段或：① 结论缺失必拦；② 结论蒙对但内容全空也拦。
        // 不要求 score 必有：SKILL 里 score 只是可选提示，不能因为模型没给分数就判失败。
        if (isSpecReviewShell(value)) {
            runRecorder.recordFailure(ctx, out.assembled, AiErrorCode.AI_OUTPUT_INVALID,
                    "模型输出不是预评审结构（decision/summary/score/issues 均无可判读内容，解析级别 L"
                            + parsed.level() + "），不能按「零问题」入库",
                    out.latencyMs(), out.startedAt(), out.meta(null), parsed.level());
            throw new AiOutputInvalidException("模型输出不是约定的预评审结构（需规预评审，解析级别 L"
                    + parsed.level() + "），请重试或改为人工评审");
        }
        // ③ 的意见是「针对某一版需规」说的，版本号必须跟着留痕走：
        // 正文之后被 AI 重新生成成新版本时，反查出来的旧意见要能被判成「已过期」。
        // 拿不到文档（spec == null）就不写这个键 —— 不写表示「不知道」，写 0 会被读成「针对 v0」。
        Integer specVersion = spec == null ? null : spec.getVersion();
        Long runId = recordSuccess(ctx, out, parsed.level(), parsed.needsHumanConfirm(),
                parsed.retried(), specVersion);
        return new AiResult<>(value, out.meta(runId), parsed.needsHumanConfirm(), parsed.level());
    }

    /**
     * ③ 的空壳判定：结论缺失，或（分数、问题、摘要三者全空）。
     *
     * <p>为什么不是只判 {@code decision == null}：模型可能把 decision 蒙对（比如照抄示例里的 PASS），
     * 但一个字段都没真答——那种「壳子对了、内容全空」的结果比明显失败更危险，因为它长得像成功。
     * 为什么不要求 {@code score} 必有：SKILL 把 score 定义为可选提示，强制它会误伤正常输出。</p>
     */
    private static boolean isSpecReviewShell(SpecReviewDraft value) {
        if (value == null) {
            return true;
        }
        String decision = value.decision();
        if (decision == null || decision.isBlank()) {
            return true;
        }
        boolean scoreBlank = value.score() == null || value.score().isBlank();
        boolean issuesEmpty = value.issues() == null || value.issues().isEmpty();
        boolean summaryBlank = value.summary() == null || value.summary().isBlank();
        return scoreBlank && issuesEmpty && summaryBlank;
    }

    // ---------- ④ 特性与用户故事 ----------

    @Override
    public AiResult<List<FeatureDraft>> featureStories(AiCallContext ctx, Requirement requirement) {
        CallOutcome out = invoke(ctx, requirement, req -> null, LONG_DOC_MAX_TOKENS, true);
        // v1.2 SKILL 集成：E2E Skill 输出的是 {features[], userStories[], summary, ...}，
        // 与平台扁平的 FeatureDraft[] 字段名/层级都不同，直接反序列化必然 L5。
        // 先尝试结构适配；适配失败再走原有解析链（兼容仍输出扁平数组的 Skill）。
        List<FeatureDraft> adapted = SkillOutputAdapter.toFeatureDrafts(out.response.content());
        if (adapted != null && !adapted.isEmpty()) {
            // ④ 的结构化适配分支不走分级解析链（SkillOutputAdapter.toFeatureDrafts 直接映射），
            // 所以这里没有级别可报，retried 也无从谈起。原来那个 1 不是真值，它是
            // 「恰好合法的档位」——会把「没解析链」冒充成「L1 直出」，而且和真实的 L1 在库里
            // 无法区分。改成 null 之后，写侧才能如实贴出 NOT_APPLICABLE。
            Long runId = recordSuccess(ctx, out, null, null, null);
            return new AiResult<>(adapted, out.meta(runId), null, null);
        }
        AiStructuredOutputService.StageParseResult<FeatureDraft[]> parsed =
                structuredOutput.parseStage(AiStructuredOutputService.STAGE_FEATURE_STORY,
                        requirement.getId(), out.response.upstreamModel(), out.response.content(),
                        FeatureDraft[].class, null, false);
        if (parsed.value() == null) {
            // 解析未收敛也要留痕：真实模式下"失败"是有价值的事实，
            // 不留痕会让页面上看起来"这个阶段从没跑过"，反而更难排查。
            runRecorder.recordFailure(ctx, out.assembled, AiErrorCode.AI_OUTPUT_INVALID,
                    "模型输出无法解析为特性与故事结构（解析级别 L" + parsed.level() + "）",
                    out.latencyMs(), out.startedAt(), out.meta(null), parsed.level());
            throw new AiOutputInvalidException("模型输出无法解析为约定的结构（特性与用户故事，解析级别 L"
                    + parsed.level() + "），可重试或改为人工编辑");
        }
        FeatureDraft[] raw = parsed.value();
        // ④ 的空壳门禁：数组元素「全部」既没有 name 也没有 stories 时判失败。
        // 严格绑定链对 [{}] 这种输入不会抛异常，它老老实实绑出一个 name=null/stories=[] 的真元素，
        // 于是 parsed.value() != null 就算「解析成功」。放行的后果与 ③ 同类：页面上多出一批
        // 无名无内容的特性和故事，看起来像「AI 生成了」。
        // 判据必须是「全部为空」而不是「存在空」：合法的「只有特性没有故事」是 stories 空但 name 有值；
        // 一条有内容、另一条是空壳也属正常输出，整体判死会把正常结果也拦掉，那比不拦更糟。
        if (isFeatureStoryShell(raw)) {
            runRecorder.recordFailure(ctx, out.assembled, AiErrorCode.AI_OUTPUT_INVALID,
                    "模型输出不是特性故事结构（" + raw.length
                            + " 个元素均无 name/stories 内容，解析级别 L" + parsed.level() + "），不能按生成成功入库",
                    out.latencyMs(), out.startedAt(), out.meta(null), parsed.level());
            throw new AiOutputInvalidException("模型输出不是约定的特性故事结构（解析级别 L"
                    + parsed.level() + "），可重试或改为人工编辑");
        }
        List<FeatureDraft> value = normalizeFeatures(raw);
        Long runId = recordSuccess(ctx, out, parsed.level(), parsed.needsHumanConfirm(),
                parsed.retried());
        return new AiResult<>(value, out.meta(runId), parsed.needsHumanConfirm(), parsed.level());
    }

    /**
     * ④ 的空壳判定：所有元素都既无 {@code name} 也无 {@code stories}。
     *
     * <p>空数组也判为空壳（模型什么都没给），但只要有一个元素带 name 或 stories 就放行。</p>
     */
    private static boolean isFeatureStoryShell(FeatureDraft[] drafts) {
        if (drafts == null || drafts.length == 0) {
            return true;
        }
        for (FeatureDraft draft : drafts) {
            if (draft == null) {
                continue;
            }
            boolean hasName = draft.name() != null && !draft.name().isBlank();
            boolean hasStories = draft.stories() != null && !draft.stories().isEmpty();
            if (hasName || hasStories) {
                return false;
            }
        }
        return true;
    }

    // ---------- ⑤⑥⑦ 生成 + 评审（两次调用） ----------

    @Override
    public AiResult<List<Map<String, Object>>> fileResults(AiCallContext ctx, Requirement requirement,
                                                            UserStory story, MergedStageEnum stage,
                                                            int round, boolean forceBlockFile) {
        SkillStageEnum generateStage = generateStageOf(stage);
        SkillStageEnum reviewStage = reviewStageOf(stage);

        // 第一步：生成
        // 重建上下文必须走 withStages：手写全参构造时漏掉 fileRetry 的后果是编译通过、单测大多也通过，
        // 只有真跑时才表现为"模型看不到上一版、从头写一遍"（付两份 token，仍叫"只改这一处"）。
        // 轮次用方法参数 round 而不是 ctx.round()：这正是改动前的行为（两处调用点今天恰好相等，
        // 但那是巧合不是契约），传参重建与改动前逐字节相同。
        AiCallContext genCtx = ctx == null
                ? new AiCallContext(generateStage, stage, null, null, round, null)
                : ctx.withStages(generateStage, stage, round);
        CallOutcome genOut = invoke(genCtx, requirement, req -> story == null ? null : story.getTitle(),
                LONG_DOC_MAX_TOKENS, true);
        // 解析链算出的级别必须带出来：旧实现只取 .value()，level 被丢掉，
        // 于是 :285 只能 recordSuccess(..., files, 0, false) 硬写 0——
        // 而 0 不是解析链的合法级别（ResilientJsonParser 只有 L1–L5），
        // 结果是「解析链退到第 3 级」这种真实降级在留痕里变成一个不存在的档位，
        // 页面上看不到降级，L1–L5 分布里还会多出一个 0 号桶。
        ParsedFiles genParsed = parseFiles(genOut.response.content(),
                genOut.response.upstreamModel(), requirement.getId(), stage,
                () -> runRecorder.recordFailure(genCtx, genOut.assembled, AiErrorCode.AI_OUTPUT_INVALID,
                        "模型输出无法解析为文件级结果结构（" + stage.getLabel() + "）",
                        genOut.latencyMs(), genOut.startedAt(), genOut.meta(null)));
        List<Map<String, Object>> files = genParsed.files();
        Long genRunId = recordSuccess(genCtx, genOut, genParsed.level(),
                genParsed.needsHumanConfirm(), genParsed.retried());

        // 第二步：评审（必须真跑，否则 CODE_REVIEW / UNIT_TEST_VERIFY / API_TEST 永不执行）
        // 走 withStages 是为了"不许手工重建、防漏字段"；随后**显式清空 fileRetry**：
        // 评审看的是"这一版对不对"，不是"上一版长什么样"。把 RETRY 块带给它有两处代价——
        // ①那句「只输出这些路径」对"输出评审结论 JSON"是噪音，有把结论带偏的风险；
        // ②旧内容会让评审那次调用多付一份 token。两者都是纯损耗。
        AiCallContext revCtx = ctx == null
                ? new AiCallContext(reviewStage, stage, null, null, round, null)
                : ctx.withStages(reviewStage, stage, round).withFileRetry(null);
        String filesJson = com.bank.aird.common.JsonUtil.toJson(files);
        CallOutcome revOut = invoke(revCtx, requirement, req -> filesJson,
                DEFAULT_MAX_TOKENS, true);
        AiStructuredOutputService.StageParseResult<Map> revParsed =
                structuredOutput.parseStage(stage.name(), requirement.getId(),
                        revOut.response.upstreamModel(), revOut.response.content(), Map.class, null, false);
        Long revRunId = recordSuccess(revCtx, revOut, revParsed.level(),
                revParsed.needsHumanConfirm(), revParsed.retried());

        // 评审结论：必须经 SkillOutputAdapter 归一化后再读 passed。
        // SKILL（e2e_code_review/SKILL.md「输出约束」）给的是顶层 overallPassed，平台旧 schema 要 passed。
        // 直接用 verdict.get("passed") 会在模型照 SKILL 输出时恒为 null → 评审永远不通过且零痕迹（卡点 C）。
        //
        // 【有意的对外行为变更，非回归】「能解析成 JSON 但既无 overallPassed 也无 passed」这条路径，
        // 旧实现是 putAll 后 reviewPassed=false → 静默进入自闭环重试，用户只看到「一直不过」；
        // 新实现是 recordFailure + 抛 AiOutputInvalidException（502）→ 页面上是一条明确失败留痕，可转人工。
        // 依据：没有结论字段就等于没给结论，不该假装还能重试出一份结论来。
        Map<String, Object> verdict = revParsed.value() == null
                ? null
                : SkillOutputAdapter.toReviewVerdict(revParsed.value());
        if (verdict == null) {
            // 两种情形都 fail-closed，绝不假装通过，且必须先留痕再抛
            //（否则「调用成功、解析失败」在页面上完全看不到）：
            // ① 输出压根不可解析（revParsed.value() == null）；
            // ② 能解析成 JSON 但既无 overallPassed 也无 passed —— 没有结论字段就等于没给结论。
            String why = revParsed.value() == null
                    ? "模型输出无法解析为评审结构"
                    : "模型输出缺少评审结论字段（overallPassed / passed 均无）";
            runRecorder.recordFailure(revCtx, revOut.assembled, AiErrorCode.AI_OUTPUT_INVALID,
                    why + "（" + reviewStage.getLabel() + "，解析级别 L" + revParsed.level() + "）",
                    revOut.latencyMs(), revOut.startedAt(), revOut.meta(null), revParsed.level());
            throw new AiOutputInvalidException(why + "（" + reviewStage.getLabel()
                    + "），已重试仍失败，可退回人工处理");
        }
        // 注：该 map 目前无下游读取（仅留作观测线索），不要拿它当「已通过」的证据——
        // 放行判定在 AutoLoopOrchestrator 里按文件级 passed 逐条进行。
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("generateRunId", genRunId);
        summary.put("reviewRunId", revRunId);
        summary.put("reviewPassed", Boolean.TRUE.equals(verdict.get("passed")));
        summary.put("reviewIssues", verdict.get("issues"));
        summary.put("reviewSummary", verdict.get("summary"));
        summary.put("aiMode", AiMode.REAL.name());

        // 第三步：把评审的逐文件结论合并回生成侧 files（卡点 B）。
        // AutoLoopOrchestrator 的放行判据读的是 files 里每项的 passed，而生成侧 SKILL
        //（e2e_code_generate/SKILL.md）的 files[] 只有 fileName/changeType/content/storyRefs/taskRefs,
        // 根本没有 passed。不合并的话真实模式下 passed 恒 null → 每轮都判「未达标」→
        // 重试到 maxRetry 阻断，用户看到「代码质量不过」，实际是我们漏合字段。
        // 评审侧漏评的文件保持 passed 缺失（继续 fail-closed），适配器内已 WARN。
        files = SkillOutputAdapter.mergeFileVerdicts(files, verdict);

        AiRunMeta meta = genOut.meta(genRunId).withReview(revRunId, revOut.response);
        return new AiResult<>(files, meta, revParsed.needsHumanConfirm(), revParsed.level());
    }

    // ---------- ⑤ 前置：改动计划（P0-1） ----------

    /**
     * 真实模式下的「改动计划」：<b>一次调用，只要清单，不要正文</b>。
     *
     * <h3>为什么这里要重建上下文，而不是直接用传进来的 ctx</h3>
     * <p>要换 Skill 阶段（合并阶段 → 生成阶段），只能重建。重建必须走 {@code withStages}，
     * 然后<b>显式清空 fileRetry、显式置 planOnly</b>：
     * <ul>
     *   <li>清 fileRetry：计划阶段没有"上一版"；带着它会把 RETRY 块的「只输出这些路径」混进来，
     *       而 {@code appendPlanBlock} 在两者同时为真时会整段跳过（宁可退回生成语义，
     *       也不给模型两句打架的指令）；</li>
     *   <li>置 planOnly：<b>这是省钱的全部依据</b>。漏了它，模型照 Skill 输出整文件内容——
     *       一次"计划"调用付了整份生成的钱，而页面上一切正常。这类漏字段在编译期看不出来，
     *       只有直接盯 {@code assemble} 入参的断言能发现（与 P0-2 变异 M5 同一类）。</li>
     * </ul>
     *
     * <h3>为什么复用 {@code parseFiles}</h3>
     * <p>计划与生成的外层形状相同（{@code {"files":[...]}}），{@code parseFiles} 负责的
     * "取 files 数组 + fileName 归一化"对两者都成立；差别只在每一项里有没有 content，
     * 而计划本来就不读 content。</p>
     *
     * <h3>边界（如实）</h3>
     * <p>真实模型是否真的只给清单、不给正文，<b>本机无 key 未验证</b>。
     * 已验的是：桩 JSON 能解析成清单；坏 JSON → 抛 {@link AiOutputInvalidException}（502），不猜。</p>
     */
    @Override
    public AiResult<List<Map<String, Object>>> planFiles(AiCallContext ctx, Requirement requirement,
                                                         UserStory story) {
        AiCallContext planCtx = (ctx == null
                ? new AiCallContext(SkillStageEnum.CODE_GENERATE, MergedStageEnum.CODE_GEN_REVIEW,
                null, null, 0, null)
                : ctx.withStages(SkillStageEnum.CODE_GENERATE, MergedStageEnum.CODE_GEN_REVIEW))
                .withFileRetry(null)
                .withPlanOnly(true);

        CallOutcome out = invoke(planCtx, requirement,
                req -> story == null ? null : story.getTitle(), LONG_DOC_MAX_TOKENS, true);
        ParsedFiles parsed = parseFiles(out.response.content(), out.response.upstreamModel(),
                requirement.getId(), MergedStageEnum.CODE_GEN_REVIEW,
                () -> runRecorder.recordFailure(planCtx, out.assembled, AiErrorCode.AI_OUTPUT_INVALID,
                        "模型输出无法解析为改动计划结构（" + MergedStageEnum.CODE_GEN_REVIEW.getLabel() + "）",
                        out.latencyMs(), out.startedAt(), out.meta(null)));
        Long runId = recordSuccess(planCtx, out, parsed.level(),
                parsed.needsHumanConfirm(), parsed.retried());
        return new AiResult<>(parsed.files(), out.meta(runId),
                parsed.needsHumanConfirm(), parsed.level());
    }

    // ---------- ⑪ 测试报告 ----------

    @Override
    public AiResult<String> testReport(AiCallContext ctx, Requirement requirement,
                                       int totalStories, CoverageSummary coverage) {
        // 覆盖率数字来自真实执行结果（由调用方传入），不再有 93.5 这类字面量。
        // 未采集的项必须如实写「未采集」交给模型 —— 若这里传 0.0，模型会据此写出
        // 「实测 0%，未达标」这种把「没测」说成「测了没过」的结论。
        //
        // 接口覆盖率例外（v3.2）：它本期未接入，不是「这次没采到」。若照旧传「未采集」，
        // 同一份报告里表格写「未接入（平台无采集通道）」、模型叙述写「接口覆盖率未采集」，
        // 读者会以为是两种不同的采集失败——这正是「两份真值来源」的老病。所以这里直接把口径
        // 写死给模型，与 `TestReportRenderer.API_COVERAGE_ROW`、`AiPromptVars.coverageGate` 三处对齐。
        String execSummary = "用户故事数=" + totalStories + "，用例总数=" + coverage.totalCases()
                + "，行覆盖率=" + CoverageGate.promptText(coverage.line())
                + "，分支覆盖率=" + CoverageGate.promptText(coverage.branch())
                + "，接口测试覆盖率：本期未接入（平台无采集通道），不得在叙述中声称接口覆盖率达标或未采集"
                + "，用例通过率=" + CoverageGate.promptText(coverage.passRate())
                + "，失败用例数=" + (coverage.passRate().collected() ? coverage.failedCases() : "未采集")
                + "。门禁表格由平台生成，请不要在叙述里另写表格；"
                + "注意：标注「未采集」的项表示没有执行结果，既不是 0% 也不是未达标，"
                + "请在叙述中如实写「未采集」，不得推断为未达标或达标。";
        CallOutcome out = invoke(ctx, requirement, req -> execSummary, LONG_DOC_MAX_TOKENS, false);
        requireNotTruncatedRecorded(ctx, out);
        // ⑪ 与 ② 同形：纯叙述，不经分级解析链，级别与重试都不可知。
        Long runId = recordSuccess(ctx, out, null, null, null);

        // 门禁表格由平台渲染，模型只提供叙述：原来把模型写的 Markdown 原样当报告，
        // 等于让模型决定门禁结论——传入 0% 它照样能写出一张「全部达标」的表。
        String platformReport = testReportComposer.render(
                requirement == null ? null : requirement.getTitle(),
                requirement == null ? null : requirement.getCode(),
                totalStories, coverage);
        String report = testReportComposer.compose(platformReport, out.response.content());
        return AiResult.of(report, out.meta(runId));
    }

    // ---------- 调用编排 ----------

    /** 需要按调用计算 userContent 的钩子（产出依赖前一步结果）。 */
    private interface PrevOutputFn {
        String apply(Requirement requirement);
    }

    /** 一次完整调用：装配 → 调用 → 返回（失败时留痕并上抛）。 */
    private CallOutcome invoke(AiCallContext ctx, Requirement requirement, PrevOutputFn prevFn,
                               int maxTokens, boolean jsonMode) {
        AiModeService.Decision decision = aiModeService.decide();
        ModelConfig cfg = decision.config();
        if (cfg == null) {
            throw new AiUnavailableException(AiErrorCode.AI_UNKNOWN,
                    "当前没有可用的默认模型配置，请到「AI 模型配置」设置默认配置", false);
        }
        // 装配（无默认 Skill → 409，不兜底）
        PromptAssembler.Assembled assembled = promptAssembler.assemble(
                ctx.skillStage(), ctx, requirement, prevFn.apply(requirement));

        String apiKey = resolveApiKey(cfg);
        if (apiKey == null || apiKey.isBlank()) {
            throw new AiUnavailableException(AiErrorCode.AI_AUTH,
                    "模型服务鉴权失败：请到「AI 模型配置」检查 API Key 是否有效", false);
        }
        long start = System.currentTimeMillis();
        java.time.Instant callStart = java.time.Instant.now();
        try {
            AiRequest request = new AiRequest(cfg.getModel(), assembled.systemPrompt(),
                    assembled.userContent(),
                    cfg.getTemperature() == null ? 0.3 : cfg.getTemperature().doubleValue(),
                    maxTokens, jsonMode && Boolean.TRUE.equals(cfg.getSupportsJsonSchema()));
            AiResponse response = callWithRetry(cfg, apiKey, request);
            return new CallOutcome(response, assembled, cfg, start);
        } catch (AiUnavailableException e) {
            // 这两条 catch 里没有 CallOutcome（连响应都没有），但 cfg 就在作用域内——
            // 上游失败同样要能回答「用的是哪条配置」，所以这里自己拼一份 meta。
            runRecorder.recordFailure(ctx, assembled, e.getErrorCode(), e.getMessage(),
                    System.currentTimeMillis() - start, callStart, failureMeta(cfg, assembled, start, callStart));
            throw e;
        } catch (AiOutputInvalidException e) {
            runRecorder.recordFailure(ctx, assembled, AiErrorCode.AI_OUTPUT_INVALID, e.getMessage(),
                    System.currentTimeMillis() - start, callStart, failureMeta(cfg, assembled, start, callStart));
            throw e;
        } finally {
            apiKey = null;   // 用完即弃
        }
    }

    /**
     * 失败留痕的元数据（<b>没有响应</b>的那一类：鉴权 / 连接 / 超时 / 输出非法）。
     *
     * <p>与 {@link CallOutcome#meta(Long)} 的区别只在「没有 response 可读」：模型名与配置 id 来自
     * {@code cfg}（它是已知事实），token / finish_reason 一概留 null——没有响应就不编造。
     * 这一份不共享 {@code CallOutcome} 的原因是失败时压根没有那个对象，不是懒得复用。</p>
     *
     * @param cfg       本次使用的模型配置（可空：为空时配置 id 也留 null）
     * @param assembled 装配结果（可空；用于带上 skill 标识）
     * @param startMs   {@code System.currentTimeMillis()} 起点
     * @param startedAt 真实调用开始时刻
     * @return 可用于失败留痕的元数据
     */
    private AiRunMeta failureMeta(ModelConfig cfg, PromptAssembler.Assembled assembled,
                                  long startMs, java.time.Instant startedAt) {
        return new AiRunMeta(null, AiMode.REAL, cfg == null ? null : cfg.getModel(),
                assembled == null ? null : assembled.skillCode(),
                assembled == null ? null : assembled.skillVersion(),
                System.currentTimeMillis() - startMs,
                null, null, null, startedAt,
                cfg == null ? null : cfg.getId());
    }

    /**
     * 成功留痕的统一出口。
     *
     * <p><b>这里原先还有两个形参 {@code parseStage} 和 {@code value}，一个都没用上</b>
     * （stage 真值来自 {@code ctx.skillStage()}，落库原文来自 {@code out.response.content()}）。
     * 死形参的危害不在它本身，而在它给读代码的人「这里已经传了、已经在用了」的错觉——
     * 删掉比留着诚实。日后要把<b>解析后的结构化对象</b>也落库时，{@code value} 会作为
     * 真正的形参回来，那时它会写进 exec_result_json，而不是躺在这里冒充。</p>
     *
     * @param retried 解析链是否发生过修复重试；{@code null} = 该阶段没有解析链，不知道，别猜
     */
    private Long recordSuccess(AiCallContext ctx, CallOutcome out, Integer parseLevel,
                               Boolean needsHumanConfirm, Boolean retried) {
        return recordSuccess(ctx, out, parseLevel, needsHumanConfirm, retried, null);
    }

    /**
     * 成功留痕（带「产物针对的文档版本」）。
     *
     * <p><b>为什么版本号必须进留痕</b>：③ 预评审的结论是「针对某一版需规」说的。只把
     * {@code specVersion} 放在 HTTP 响应里，页面一刷新就没了；正文被重新生成成新版本后，
     * 反查到的旧意见会被当成对新正文的评估 —— 用户看到的是「AI 说这版可以过」，而那句话
     * 其实是在评价上一版。</p>
     *
     * <p><b>为什么零迁移</b>：{@code skill_execution_log.exec_result_json} 是 {@code LONGTEXT}
     * （{@code V1__init.sql:358}），本来就是自由 JSON，加一个键不需要新列、不需要迁移脚本。</p>
     *
     * <p><b>为什么 null 就不写键</b>：不写 = 不知道；写 {@code 0} 会被读侧当成
     * 「针对 v0 的意见」。这与 {@code retried} 的处理是同一条规则：拿不到事实时不要编一个数。</p>
     *
     * @param specVersion 该产物针对的需规版本；{@code null} = 本次调用与文档版本无关或拿不到
     */
    private Long recordSuccess(AiCallContext ctx, CallOutcome out, Integer parseLevel,
                               Boolean needsHumanConfirm, Boolean retried, Integer specVersion) {
        Map<String, Object> extra = new LinkedHashMap<>();
        // 三态一律「知道才写」：键缺失 = 不知道，与 false/null 的显式取值是两件事。
        // 之前 parseLevel 与 needsHumanConfirm 都是无条件写，于是 ④ 的假 1 和真 L1
        // 在留痕里无法区分；守卫比默认值诚实。
        if (parseLevel != null) {
            extra.put("parseLevel", parseLevel);
        }
        if (needsHumanConfirm != null) {
            extra.put("needsHumanConfirm", needsHumanConfirm);
        }
        // 只有真的知道才写：{} 里没有这个键 = 「不知道」，与 false = 「知道、没重试」是两件事。
        if (retried != null) {
            extra.put("retried", retried);
        }
        if (specVersion != null) {
            extra.put("specVersion", specVersion);
        }
        extra.put("finishReason", out.response.finishReason());
        String status = Boolean.TRUE.equals(needsHumanConfirm) ? AiRunRecorder.STATUS_HUMAN_CONFIRM
                : (parseLevel != null && parseLevel >= 3 ? AiRunRecorder.STATUS_DEGRADED
                        : AiRunRecorder.STATUS_SUCCESS);
        return runRecorder.recordSuccess(ctx, out.assembled, out.meta(null),
                out.response.content(), status, extra);
    }

    // ---------- 解析与失败处理 ----------

    /**
     * 解析失败 → <b>先写失败留痕，再上抛</b>。
     *
     * <p><b>为什么必须留痕（v1.2 实机缺陷）</b>：真实调用跑通了、但解析链停在 L4/L5 时，
     * {@code invoke()} 里已经返回成功（它只负责 HTTP 那一段），异常是在<b>这之后</b>的解析环节抛出的，
     * 于是失败留痕一条都没有。表现是：日志里明明有 502，{@code GET /ai/executions} 却返回
     * {@code total=0}，页面上看起来「这个阶段从没跑过」，事后完全无法排查。</p>
     *
     * <p>④ 特性故事的 {@code featureStories()} 一直在写这条留痕，①②③ 却没有——同一类失败
     * 两种口径。这里把「解析失败也要留痕」抽成唯一入口，<b>成功/失败两种出口都必须留痕</b>。</p>
     *
     * <p>注意：留痕写在<b>异常之前</b>，且 {@code AiRunRecorder} 用独立事务（REQUIRES_NEW），
     * 因此外层业务事务回滚也不会把这条失败记录冲掉。</p>
     */
    private <T> T requireParsedRecorded(AiCallContext ctx, CallOutcome out,
                                        AiStructuredOutputService.StageParseResult<T> parsed,
                                        String stageLabel) {
        if (parsed.value() == null) {
            runRecorder.recordFailure(ctx, out.assembled, AiErrorCode.AI_OUTPUT_INVALID,
                    "模型输出无法解析为约定的结构（" + stageLabel + "，解析级别 L" + parsed.level() + "）",
                    out.latencyMs(), out.startedAt(), out.meta(null), parsed.level());
            throw new AiOutputInvalidException("模型输出无法解析为约定的结构（" + stageLabel
                    + "，解析级别 L" + parsed.level() + "），可重试或改为人工编辑");
        }
        return parsed.value();
    }

    /**
     * 输出被截断 → 先留痕再抛。
     *
     * <p>与解析失败同理：截断发生在 HTTP 成功之后，{@code invoke()} 不会记这条失败，
     * 不留痕就会变成「页面显示该阶段从未执行」。②⑪ 的产物是长文档，截断是最常见的
     * 真实失败原因之一（历史事故：{@code max_tokens=4096} 时 {@code finish_reason=length}）。</p>
     */
    private void requireNotTruncatedRecorded(AiCallContext ctx, CallOutcome out) {
        if (out.response.isTruncated()) {
            runRecorder.recordFailure(ctx, out.assembled, AiErrorCode.AI_OUTPUT_INVALID,
                    "模型输出超长被截断（finish_reason=length），请调大 max_tokens 或拆分需求",
                    out.latencyMs(), out.startedAt(), out.meta(null));
            throw new AiOutputInvalidException("模型输出超长被截断，请调大 max_tokens 或拆分需求");
        }
    }

    /** ⑤⑥⑦ 对应的生成 Skill。 */
    private static SkillStageEnum generateStageOf(MergedStageEnum stage) {
        return switch (stage) {
            case CODE_GEN_REVIEW -> SkillStageEnum.CODE_GENERATE;
            case UNIT_TEST_VERIFY -> SkillStageEnum.UNIT_TEST_GENERATE;
            case API_CASE_TEST -> SkillStageEnum.API_CASE_GENERATE;
            default -> throw new AiSkillMissingException("阶段「" + stage.getLabel() + "」不产出文件级结果");
        };
    }

    /** ⑤⑥⑦ 对应的评审 Skill（这就是原本永远不执行的那 3 个）。 */
    private static SkillStageEnum reviewStageOf(MergedStageEnum stage) {
        return switch (stage) {
            case CODE_GEN_REVIEW -> SkillStageEnum.CODE_REVIEW;
            case UNIT_TEST_VERIFY -> SkillStageEnum.UNIT_TEST_VERIFY;
            case API_CASE_TEST -> SkillStageEnum.API_TEST;
            default -> throw new AiSkillMissingException("阶段「" + stage.getLabel() + "」不产出文件级结果");
        };
    }

    /**
     * 生成侧解析结果：把解析链真正算出来的三个事实一起带出来。
     *
     * <p>原来 {@code parseFiles} 的返回类型是 {@code List<Map<String,Object>>}，
     * 装不下 {@code level / needsHumanConfirm / retried}，调用点只能
     * {@code recordSuccess(..., files, 0, false)} 硬写——而 {@code AiRunRecorder}
     * 那边又把 {@code retried} 硬写成 {@code Boolean.FALSE}。等于同一条解析链跑了、
     * 三个事实都算出来了，一个都没被读走。</p>
     */
    private record ParsedFiles(List<Map<String, Object>> files, int level,
                               boolean needsHumanConfirm, boolean retried) {
    }

    @SuppressWarnings("unchecked")
    private ParsedFiles parseFiles(String content, String modelName, Long requirementId,
                                   MergedStageEnum stage, Runnable onFailure) {
        AiStructuredOutputService.StageParseResult<Map> parsed =
                structuredOutput.parseStage(stage.name(), requirementId, modelName, content, Map.class, null, false);
        if (parsed.value() == null) {
            onFailure.run();
            throw new AiOutputInvalidException("模型输出无法解析为文件级结果结构（" + stage.getLabel() + "）");
        }
        Object files = parsed.value().get("files");
        if (!(files instanceof List<?> list)) {
            onFailure.run();
            throw new AiOutputInvalidException("模型输出缺少 files 数组（" + stage.getLabel() + "）");
        }
        List<Map<String, Object>> raw = list.stream().filter(Map.class::isInstance)
                .map(o -> (Map<String, Object>) o).toList();
        // 文件名归一化必须在这里完成：下游 ArtifactResultService.upsertAll 里
        // artifact_result.file_name 是 NOT NULL，缺了就撞约束炸 500（第六个坑）。
        // SKILL 给 fileName、旧 schema 给 path、都没有则 unknown-<i>。
        return new ParsedFiles(SkillOutputAdapter.normalizeFileNames(raw),
                parsed.level(), parsed.needsHumanConfirm(), parsed.retried());
    }

    @SuppressWarnings("unchecked")
    private List<FeatureDraft> normalizeFeatures(FeatureDraft[] raw) {
        List<FeatureDraft> out = new ArrayList<>();
        for (FeatureDraft fd : raw) {
            List<StoryDraft> stories = new ArrayList<>();
            Object s = fd.stories();
            if (s instanceof List<?> list) {
                for (Object o : list) {
                    stories.add(toStory(o));
                }
            }
            out.add(new FeatureDraft(fd.name(), fd.description(), stories));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private StoryDraft toStory(Object o) {
        if (o instanceof StoryDraft sd) {
            return sd;
        }
        if (o instanceof Map<?, ?> m) {
            Object acs = m.get("acs");
            List<String> acList = acs instanceof List<?> l
                    ? l.stream().map(String::valueOf).toList() : List.of();
            return new StoryDraft(str(m.get("title")), str(m.get("description")), acList,
                    num(m.get("storyPoint"), 1), num(m.get("taskTemplateId"), 1), num(m.get("priority"), 3));
        }
        throw new AiOutputInvalidException("特性下的用户故事结构不符合约定，无法解析");
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static int num(Object o, int fallback) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(o));
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private String resolveApiKey(ModelConfig cfg) {
        if (cfg.getApiKeyEnc() != null && !cfg.getApiKeyEnc().isBlank()) {
            return modelConfigService.decryptApiKey(cfg.getApiKeyEnc());
        }
        return aiModeService.apiKeyFromEnv();
    }

    private AiResponse callWithRetry(ModelConfig cfg, String apiKey, AiRequest request) {
        AiRetryPolicy policy = retryPolicyFactory.forConfig(cfg);
        int attempt = 0;
        while (true) {
            try {
                return aiClient.chat(cfg.getBaseUrl(), apiKey,
                        cfg.getTimeout() == null ? 60 : cfg.getTimeout(), request);
            } catch (AiUnavailableException e) {
                boolean canRetry = policy.maxRetries() > attempt
                        && AiRetryPolicy.isRetryable(e.getErrorCode());
                if (!canRetry) {
                    throw e;
                }
                attempt++;
                log.warn("AI 调用失败（{}，第 {}/{} 次重试）：{}", e.getErrorCode(), attempt,
                        policy.maxRetries(), AiErrorSanitizer.sanitize(e.getMessage()));
                try {
                    policy.pause(attempt, null);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new AiUnavailableException(AiErrorCode.AI_UNKNOWN,
                            "模型服务调用被中断，请稍后再试", false);
                }
            }
        }
    }

    /** 一次调用的完整上下文（响应 + 装配结果 + 配置 + 起始时间）。 */
    private record CallOutcome(AiResponse response, PromptAssembler.Assembled assembled,
                               ModelConfig config, long startMs) {
        /** 端到端耗时（含解析前的时间）。 */
        long latencyMs() {
            return System.currentTimeMillis() - startMs;
        }

        /** 真实调用开始时刻（来自 HTTP 层）。 */
        java.time.Instant startedAt() {
            return response == null ? null : response.startedAt();
        }

        AiRunMeta meta(Long runId) {
            return new AiRunMeta(runId, AiMode.REAL, response.upstreamModel(),
                    assembled == null ? null : assembled.skillCode(),
                    assembled == null ? null : assembled.skillVersion(),
                    System.currentTimeMillis() - startMs,
                    response.promptTokens(), response.completionTokens(), response.finishReason(),
                    // 真实调用开始时刻：来自 HTTP 层（发请求前记录），不是留痕写入时刻
                    response.startedAt(),
                    // 本次真实使用的模型配置（{@code config} 这个分量此前一直备而不用）
                    config == null ? null : config.getId());
        }
    }
}
