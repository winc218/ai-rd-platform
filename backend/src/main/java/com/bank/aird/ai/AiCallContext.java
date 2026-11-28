package com.bank.aird.ai;

import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 一次 AI 调用的上下文（不可变）。
 *
 * @param skillStage       Skill 配置侧阶段（11 阶段粒度，决定取哪个 Skill 的 prompt）
 * @param mergedStage     流程展示侧阶段（8 阶段粒度，用于留痕与状态流转）
 * @param requirementId   需求 ID
 * @param rejectReason    打回意见（可空；非空时需注入 prompt）
 * @param round           轮次（0 = 首次；自闭环重跑时递增）
 * @param generationTaskId 生成任务 ID（可空）
 * @param fileRetry       文件级重做的指令（<b>永不为 null</b>；未重做时是空作用域）
 * @param planOnly        本次调用只要「改动计划」、不要文件内容（P0-1）。
 *                        <b>与 {@code fileRetry} 互斥</b>：计划阶段没有任何"上一版"，
 *                        重做阶段已经有产物、不需要再出计划。构造上不会同时为真。
 *                        （判据见 {@code PromptAssembler#appendPlanBlock} 与
 *                        {@code ChangePlanPromptBlockTest}。）
 *
 * <h3>为什么把「文件级重做」放在这里，而不是给 {@code fileResults} 加第 7 个参数</h3>
 * <p>{@code AiGateway.fileResults} 的 6 参签名被 25 处 Mockito stub 与
 * {@code AutoLoopOrchestrator}（⑥⑦ 自闭环）、{@code PlatformGenCoordinator}（⑤ 整任务生成）引用。
 * 加参数会让这些<b>编译期就红</b>，并顺手把本需求的手伸进 ⑥⑦ —— 那不在本笔范围内。
 * 本上下文本来就是"本次调用的特殊指令"的载体（{@code rejectReason} 就在这里），
 * 把文件级重做指令放进来语义最贴，且既有调用点<b>零改动</b>。</p>
 *
 * <h3>为什么 {@code fileRetry} 由紧凑构造器规范成"空作用域"而不是保留 null</h3>
 * <p>下游（prompt 装配、Mock 分发、真实网关）都要判断"这次是不是文件级重做"。
 * 若允许 null，每个下游都得写一层 {@code ctx != null && ctx.fileRetry() != null && ...}，
 * 漏一处就是 NPE 或"静默当成没传"，而"静默当成没传"在这里等于<b>模型看不到旧内容、从头重写一遍</b>
 * —— 付出两份 token 却仍叫"只改这一处"。规范成空作用域之后，判据只有
 * {@link #hasFileRetry()} 一个。</p>
 */
public record AiCallContext(SkillStageEnum skillStage, MergedStageEnum mergedStage,
                            Long requirementId, String rejectReason, int round,
                            Long generationTaskId, FileRetryScope fileRetry, boolean planOnly) {

    /** 紧凑构造器：把 null 规范成空作用域，下游永不做 null 判断。 */
    public AiCallContext {
        if (fileRetry == null) {
            fileRetry = FileRetryScope.EMPTY;
        }
    }

    /**
     * 【兼容构造器】既有 6 参调用点（{@code AiCallContext.of}、{@code RealAiGateway}、
     * {@code PlatformGenCoordinator}、{@code AutoLoopOrchestrator}）与 25 处 stub <b>一行不用改</b>。
     *
     * <p>删掉它会让全仓 30 余处编译失败 —— 那正是本设计"零改动能做到编译期保证"的落点。</p>
     */
    public AiCallContext(SkillStageEnum skillStage, MergedStageEnum mergedStage, Long requirementId,
                         String rejectReason, int round, Long generationTaskId) {
        this(skillStage, mergedStage, requirementId, rejectReason, round, generationTaskId, null, false);
    }

    /**
     * 【兼容构造器】7 参（P0-2 的调用点，{@code FileLevelRetryService}）——同样一行不用改，
     * {@code planOnly} 默认 false。
     */
    public AiCallContext(SkillStageEnum skillStage, MergedStageEnum mergedStage, Long requirementId,
                         String rejectReason, int round, Long generationTaskId, FileRetryScope fileRetry) {
        this(skillStage, mergedStage, requirementId, rejectReason, round, generationTaskId, fileRetry, false);
    }

    /** 首次调用（无打回意见）。 */
    public static AiCallContext of(SkillStageEnum skillStage, MergedStageEnum mergedStage, Long requirementId) {
        return new AiCallContext(skillStage, mergedStage, requirementId, null, 0, null);
    }

    /**
     * 本次调用是否携带「按文件重做」指令。
     *
     * <p><b>唯一判据</b>：prompt 的 RETRY 块、Mock 的三模式、体量护栏都只认它，
     * 不认 {@code round}（"靠轮次碰巧"是不可复现的：首次整任务生成的 round 也可能是 1）。</p>
     */
    public boolean hasFileRetry() {
        return fileRetry != null && !fileRetry.isEmpty();
    }

    /**
     * 【防漏字段】重建上下文时必须走它，<b>不许手写全参构造</b>。
     *
     * <p>为什么要有这个方法：{@code RealAiGateway.fileResults} 要把 ⑤⑥⑦ 的合并阶段换成
     * 生成/评审两个 Skill 阶段，只能重建上下文。手写重建时漏掉 {@code fileRetry} 的后果是
     * <b>编译通过、单测也大多通过</b>，只有真跑时才表现为"模型看不到上一版、从头写一遍"。
     * 让重建收敛到一个方法，这类漏字段在结构上就不存在了。</p>
     */
    public AiCallContext withStages(SkillStageEnum skillStage, MergedStageEnum mergedStage) {
        return new AiCallContext(skillStage, mergedStage, requirementId, rejectReason, round,
                generationTaskId, fileRetry, planOnly);
    }

    /**
     * 同上，但<b>显式指定轮次</b>。
     *
     * <p>为什么需要这个重载：{@code fileResults(ctx, ..., round, ...)} 的 {@code round} 是
     * <b>方法参数</b>，不保证等于 {@code ctx.round()}（今天两处调用点恰好相等，但那是巧合不是契约）。
     * 若重建时沿用 {@code ctx.round()}，一旦调用方传入不同的轮次，prompt 里的"{@code round}"
     * 与 Mock/真实产出就会与改动前不一致 —— 那是一次<b>无声的行为漂移</b>。
     * 传参重建与改动前"逐字节相同"。</p>
     */
    public AiCallContext withStages(SkillStageEnum skillStage, MergedStageEnum mergedStage, int round) {
        return new AiCallContext(skillStage, mergedStage, requirementId, rejectReason, round,
                generationTaskId, fileRetry, planOnly);
    }

    /**
     * 换掉（或清空）文件级重做作用域；传 {@code null} = 清空。
     *
     * <p><b>为什么需要"清空"这个动作</b>：{@code RealAiGateway.fileResults} 一次调用里跑两步
     * （生成 + 评审），两者对"上一版内容"的需求<b>相反</b>：</p>
     * <ul>
     *   <li>生成需要它 —— 不给就变成"从头写一遍"，付两份 token 却仍叫"只改这一处"；</li>
     *   <li>评审不需要它 —— 评审看的是"这一版对不对"，不是"上一版长什么样"。
     *       而 RETRY 块里那句「只输出这些路径；其余文件已存在且不会被采纳」对评审是<b>噪音</b>，
     *       评审的输出契约是评审结论 JSON，这句指令有把它带偏的风险；
     *       旧内容还会让评审那次调用多付一份 token。</li>
     * </ul>
     * <p>所以评审侧走 {@code withStages(...).withFileRetry(null)}：<b>保留 withStages 的防漏字段
     * 语义，同时不带 scope</b>。</p>
     */
    public AiCallContext withFileRetry(FileRetryScope fileRetry) {
        return new AiCallContext(skillStage, mergedStage, requirementId, rejectReason, round,
                generationTaskId, fileRetry, planOnly);
    }

    /**
     * 标记「本次只要改动计划、不要文件内容」（P0-1）。
     *
     * <p><b>为什么这个标记必须被 {@link #withStages} 带下去</b>：真实网关在调用前会重建上下文
     * （换 Skill 阶段）。漏带它的后果不是编译错误，而是<b>模型照旧输出整文件内容</b>——
     * 一次"计划"调用付了整份生成的钱，而页面上看起来一切正常。
     * 这与 P0-2 变异 M5（{@code withFileRetry(null)} 误用到生成那次）是同一类：
     * <b>只有直接盯住 {@code assemble} 入参的断言才能发现</b>，行为层面的用例全绿。</p>
     */
    public AiCallContext withPlanOnly(boolean planOnly) {
        return new AiCallContext(skillStage, mergedStage, requirementId, rejectReason, round,
                generationTaskId, fileRetry, planOnly);
    }

    /**
     * 一个待重写的文件：<b>路径 + 该路径的上一版内容</b>。
     *
     * <p>{@code previousContent} 可空：删除项与 {@code BINARY_UNSUPPORTED} 行没有内容。
     * 空值不是"空文件"，调用方（{@code FileLevelRetryService}）在取数阶段就把这两种
     * 情形拦成 409，不允许走到模型调用。</p>
     */
    public record RetryFile(String path, String previousContent) {

        /** 路径是否可用（非空白、已去首尾空格）。 */
        public boolean isValid() {
            return path != null && !path.isBlank();
        }

        /** 归一后的路径（去首尾空格；不合法时返回 null）。 */
        public String normalizedPath() {
            return isValid() ? path.trim() : null;
        }
    }

    /**
     * 文件级重做的作用域：待重写文件（带旧内容）+ 该任务已产出的全部路径。
     *
     * <p><b>为什么 {@code knownPaths} 只给路径、不给内容</b>：它的唯一用途是"防模型引用不存在的符号"。
     * 把全部旧内容带上会让输入体量按文件数线性膨胀（5 故事 15 文件 ≈ 数百 KB），
     * 直接撞 {@code app.ai.max-input-chars}；而只给路径已经能让模型知道"不要新建文件"。</p>
     *
     * <p>{@code knownPaths} 与 {@code files} 的关系是宽松的：{@code files} 里的路径理论上都在
     * {@code knownPaths} 里，但本类<b>不校验</b>——校验是业务判断（要 409 并点名），
     * 放在 {@code FileLevelRetryService} 里做，值的载体只负责不可变。</p>
     */
    public record FileRetryScope(List<RetryFile> files, List<String> knownPaths) {

        /** 空作用域（未做文件级重做）。 */
        public static final FileRetryScope EMPTY = new FileRetryScope(List.of(), List.of());

        /** 紧凑构造器：null → 空列表，并做防御性拷贝（调用方之后改原 list 不会影响本上下文）。 */
        public FileRetryScope {
            files = files == null ? List.of() : List.copyOf(files);
            knownPaths = knownPaths == null ? List.of() : List.copyOf(knownPaths);
        }

        /** 是否没有待重写文件（= 本次不是文件级重做）。 */
        public boolean isEmpty() {
            return files.isEmpty();
        }

        /** 待重写路径（顺序与 {@link #files} 一致，已去重、去空白）。 */
        public List<String> paths() {
            LinkedHashSet<String> ordered = new LinkedHashSet<>();
            for (RetryFile file : files) {
                String path = file == null ? null : file.normalizedPath();
                if (path != null) {
                    ordered.add(path);
                }
            }
            return List.copyOf(new ArrayList<>(ordered));
        }

        /**
         * 按路径取上一版内容。
         *
         * @param path 路径（调用前请先 {@code trim}）
         * @return 上一版内容；不存在该路径时返回 {@code null}
         */
        public String previousContentOf(String path) {
            if (path == null) {
                return null;
            }
            for (RetryFile file : files) {
                if (file != null && path.equals(file.normalizedPath())) {
                    return file.previousContent();
                }
            }
            return null;
        }
    }
}
