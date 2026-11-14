package com.bank.aird.service.codegen;

import com.bank.aird.infra.ModelFilePathGate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 模型产物适配器：把 {@code AiGateway.fileResults} 给出的 {@code files[]} 换成可提交的
 * {@link PlatformGenCoordinator.GenArtifact}，<b>并在提交任何东西之前判完路径与内容</b>。
 *
 * <p><b>它与 {@code SkillOutputAdapter} 的区别，是本类存在的全部理由</b>：
 * {@code SkillOutputAdapter.resolveFileName:178-188} 在模型既没给 {@code fileName} 也没给
 * {@code path} 时补 {@code unknown-<i>}。那是为了让 {@code artifact_result.file_name NOT NULL}
 * 不炸——对「展示评审结果」够用，但拿它当仓库路径就是把兜底值当成事实：模型没给路径这件事
 * 被悄悄吞掉，页面上还显示「已生成」。本类<b>不抄那个兜底</b>：走完 {@code fileName}/{@code path}
 * 都没有，直接进 rejected，理由写「模型未给出文件路径」，由 {@link ModelFilePathGate} 的
 * 占位名规则与空路径规则一并兜住。</p>
 *
 * <h3>四个刻意的决定</h3>
 * <ol>
 *   <li><b>任一条不合格 → 整批抛异常</b>，不做「可信的先提交」。一次提交的原子单位是任务：
 *       一个特性的 Service + Controller + 测试互相引用，提交一半必然编译不过。</li>
 *   <li><b>{@code content} 为空也拒</b>。空文件提交进仓库等于制造半截代码，而页面会显示
 *       「已生成 N 个文件」。内容为空不是路径问题（{@link ModelFilePathGate} 明确不判），
 *       所以在这里单独判，理由另写一条，不与「路径不可信」混为一谈。</li>
 *   <li><b>{@code content} 逐字保留</b>，不 trim、不改行尾。这份代码要进的是银行的生产仓库，
 *       被改一行的就不是模型的输出了，出问题时无从复核。</li>
 *   <li><b>{@code changeType} 原样透传</b>（{@code "CREATE"}/{@code "MODIFY"}/SKILL 的
 *       {@code create}/{@code update}）。归一是 {@link com.bank.aird.infra.CommitFileActions}
 *       的职责，缺失时由它按仓库索引推断、推不出即阻断。在这里提前归一等于把「模型说的是什么」
 *       丢掉一次。</li>
 * </ol>
 *
 * <p><b>异常里为什么要带 {@code skillRunId}</b>：模型原文由
 * {@code AiRunRecorder.recordSuccess} 完整存进 {@code skill_execution_log.structured_output_json}
 * （不截断），{@code runId} 就是那一行的 id。用户在页面上看到阻断后能据此回查原文，
 * <b>不需要重新跑一次模型</b>——重跑既费钱，又可能产出不一样的东西。</p>
 */
@Component
public class ModelArtifactAdapter {

    /** 模型没给路径时的拒绝理由（{@link ModelFilePathGate} 对 null 路径给的是另一条，两者都保留）。 */
    static final String NO_PATH_REASON = "模型未给出文件路径（fileName 与 path 都缺失），不能作为仓库路径";

    /** 内容为空的拒绝理由。 */
    static final String EMPTY_CONTENT_REASON = "文件内容为空（模型未给出 content），提交进仓库等于制造半截代码";

    /**
     * 适配一批模型产物。
     *
     * @param files      模型输出；可为 {@code null} / 空（按「模型没产出任何文件」阻断）
     * @param skillRunId 执行留痕 id（{@code skill_execution_log.id}），可为 {@code null}
     * @return 与入参<b>一一对应、顺序一致</b>的待提交产物
     * @throws ArtifactGateBlockedException 任一路径不可信、任一内容为空、或整体为空
     */
    public List<PlatformGenCoordinator.GenArtifact> adapt(List<Map<String, Object>> files, Long skillRunId) {
        if (files == null || files.isEmpty()) {
            throw blocked(
                    "模型未产出任何文件，本次没有可提交的内容（这不是提交成功，仓库未做任何改动）。"
                            + traceHint(skillRunId),
                    List.of(), 0, skillRunId);
        }

        int total = files.size();
        // 逐条先做本地判定（路径取值 + 内容空判），把结果按原始下标摆好，最后再按顺序合并。
        // 顺序必须稳定：页面要按顺序展示「第几个文件出了什么问题」，乱序等于让人对不上号。
        List<ModelFilePathGate.GateFile> candidates = new ArrayList<>(total);
        List<Integer> candidateIndexes = new ArrayList<>(total);
        List<ModelFilePathGate.Rejection> rejections = new ArrayList<>();
        List<Integer> rejectionIndexes = new ArrayList<>();

        for (int i = 0; i < total; i++) {
            Map<String, Object> entry = files.get(i);
            if (entry == null) {
                rejections.add(new ModelFilePathGate.Rejection("", "文件条目为空（模型返回了空对象）"));
                rejectionIndexes.add(i);
                continue;
            }
            String path = pathOf(entry);
            Object rawContent = entry.get("content");
            String content = rawContent == null ? null : String.valueOf(rawContent);
            if (content == null || content.isBlank()) {
                rejections.add(new ModelFilePathGate.Rejection(rawPathOf(entry), EMPTY_CONTENT_REASON));
                rejectionIndexes.add(i);
                continue;
            }
            if (path == null) {
                // 这里<b>不</b>补 unknown-<i>：让「模型没给路径」这件事一路传到页面上。
                rejections.add(new ModelFilePathGate.Rejection(rawPathOf(entry), NO_PATH_REASON));
                rejectionIndexes.add(i);
                continue;
            }
            candidates.add(new ModelFilePathGate.GateFile(path, content, textOf(entry.get("changeType"))));
            candidateIndexes.add(i);
        }

        ModelFilePathGate.Verdict verdict = ModelFilePathGate.validate(candidates);

        // 阻断判定必须把「本地预拒绝」算进去。只看 verdict.blocked() 会漏：当所有候选路径都可信、
        // 但有一部分因内容为空/没给路径被预拒绝时，verdict.blocked() 为 false——
        // 结果是「3 个文件里 2 个被悄悄丢掉，剩下 1 个照常提交」，正是本类要防的那种半截提交。
        if (!rejections.isEmpty() || verdict.blocked()) {
            List<ModelFilePathGate.Rejection> all = mergeRejections(
                    verdict, candidates, candidateIndexes, rejections, rejectionIndexes);
            throw blocked(blockedMessage(total, all.size(), skillRunId), all, total, skillRunId);
        }

        // 闸门保证 accepted 与 candidates 一一对应且顺序不变，因此可用 candidateIndexes 建索引。
        PlatformGenCoordinator.GenArtifact[] slot = new PlatformGenCoordinator.GenArtifact[total];
        for (int k = 0; k < verdict.accepted().size(); k++) {
            ModelFilePathGate.GateFile accepted = verdict.accepted().get(k);
            int original = candidateIndexes.get(k);
            slot[original] = new PlatformGenCoordinator.GenArtifact(
                    accepted.path(),
                    classNameOf(accepted.path(), files.get(original)),
                    accepted.content(),
                    isApiChange(accepted.path()),
                    accepted.action());
        }

        List<PlatformGenCoordinator.GenArtifact> out = new ArrayList<>(total);
        for (int i = 0; i < total; i++) {
            if (slot[i] != null) {
                out.add(slot[i]);
            }
        }
        return out;
    }

    /** 便捷重载：没有留痕 id 时用（例如离线单测）。 */
    public List<PlatformGenCoordinator.GenArtifact> adapt(List<Map<String, Object>> files) {
        return adapt(files, null);
    }

    // ==================== 内部 ====================

    /**
     * 把「预先判出的拒绝」与「闸门判出的拒绝」按原始下标合并成一条有序列表。
     *
     * <p>闸门的 {@code Verdict} 只给出 accepted/rejected，不带原始下标；由于 accepted 与
     * candidates 严格一一对应，可用「candidates 中被拒的那些」回填它们的原始位置。</p>
     */
    private List<ModelFilePathGate.Rejection> mergeRejections(
            ModelFilePathGate.Verdict verdict,
            List<ModelFilePathGate.GateFile> candidates,
            List<Integer> candidateIndexes,
            List<ModelFilePathGate.Rejection> preRejections,
            List<Integer> preIndexes) {
        // verdict.rejected() 的顺序 == 遍历 candidates 的顺序；用它把候选里的被拒项挑出来定位。
        Set<String> rejectedPaths = new LinkedHashSet<>();
        for (ModelFilePathGate.Rejection r : verdict.rejected()) {
            rejectedPaths.add(r.rawPath());
        }
        List<ModelFilePathGate.Rejection> gateRejections = new ArrayList<>(verdict.rejected());
        List<Integer> gateIndexes = new ArrayList<>();
        int cursor = 0;
        for (int k = 0; k < candidates.size() && cursor < gateRejections.size(); k++) {
            String raw = candidates.get(k).path();
            // 同批重复路径会产生相同 rawPath，按出现次数逐个消费
            if (rejectedPaths.contains(raw) && gateRejections.get(cursor).rawPath().equals(raw)) {
                gateIndexes.add(candidateIndexes.get(k));
                cursor++;
            }
        }
        // 兜底：定位不全时按候选顺序补齐，绝不丢记录（页面要看到全部，少一条就是骗人）
        while (gateIndexes.size() < gateRejections.size()) {
            gateIndexes.add(-1);
        }

        List<ModelFilePathGate.Rejection> merged = new ArrayList<>(preRejections.size() + gateRejections.size());
        int pi = 0;
        int gi = 0;
        while (pi < preRejections.size() || gi < gateRejections.size()) {
            int pIdx = pi < preRejections.size() ? preIndexes.get(pi) : Integer.MAX_VALUE;
            int gIdx = gi < gateRejections.size() ? gateIndexes.get(gi) : Integer.MAX_VALUE;
            if (pIdx <= gIdx) {
                merged.add(preRejections.get(pi));
                pi++;
            } else {
                merged.add(gateRejections.get(gi));
                gi++;
            }
        }
        return merged;
    }

    private ArtifactGateBlockedException blocked(String message,
                                                 List<ModelFilePathGate.Rejection> rejected,
                                                 int totalFiles, Long skillRunId) {
        // 409：这是「本次提交的内容不满足前置条件」，不是服务器故障。可重试（改完模型产出后）。
        return new ArtifactGateBlockedException(409, message, rejected, totalFiles, skillRunId);
    }

    /**
     * 阻断文案。
     *
     * <p>照 design §4.1 第 4 行的口径：先说<b>影响面</b>（N 个里 M 个），再说<b>仓库现状</b>
     * （零改动），最后说<b>下一步</b>（怎么改、原文在哪）。不出现「部分成功」「基本完成」——
     * 这类词会让人以为仓库里已经有东西了。</p>
     */
    private String blockedMessage(int total, int rejectedCount, Long skillRunId) {
        return "模型产出 " + total + " 个文件，其中 " + rejectedCount
                + " 个无法安全提交（路径不可信或内容为空）。已停止提交，仓库未做任何改动。"
                + "请修正这些文件后重试；" + traceHint(skillRunId);
    }

    private String traceHint(Long skillRunId) {
        if (skillRunId == null) {
            return "本次模型输出未能取得执行留痕 id，请从「AI 执行记录」里回查原文。";
        }
        return "模型输出已保存在执行留痕 " + skillRunId + " 中，不需要重新生成。";
    }

    /** {@code fileName} → {@code path}；都没有返回 {@code null}（<b>不</b>补 unknown-&lt;i&gt;）。 */
    private String pathOf(Map<String, Object> entry) {
        return textOf(entry.get("fileName")) != null
                ? textOf(entry.get("fileName"))
                : textOf(entry.get("path"));
    }

    /**
     * 回填到 {@link ModelFilePathGate.Rejection#rawPath()} 的原始名字：<b>不 trim</b>。
     *
     * <p>理由：{@code "   "}（全空白）和 {@code null} 对用户意味着不同动作——前者是模型给了个
     * 空壳名字，后者是模型根本没给。都 trim 成空白串就把这两种情况糊成一条，用户看到
     * 「路径为空」却分不清要不要去翻模型原文。只在这里保留原样，判定逻辑不受影响。</p>
     */
    private String rawPathOf(Map<String, Object> entry) {
        Object raw = entry.get("fileName");
        if (raw == null || String.valueOf(raw).isEmpty()) {
            raw = entry.get("path");
        }
        if (raw == null) {
            return "";
        }
        return String.valueOf(raw);
    }

    /** 类名：优先模型给的 {@code targetClass}，否则取文件名去掉扩展名。 */
    private String classNameOf(String path, Map<String, Object> entry) {
        String declared = entry == null ? null : textOf(entry.get("targetClass"));
        if (declared != null) {
            return declared;
        }
        int slash = path.lastIndexOf('/');
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /**
     * 是否算接口契约变更。模板路径这里是显式传的；模型路径没有该字段，
     * 只能按「Controller / api 相关文件」保守判定，宽判不漏报。
     */
    private boolean isApiChange(String path) {
        String p = path.toLowerCase(java.util.Locale.ROOT);
        return p.contains("controller") || p.contains("_api_cases") || p.contains("/api/");
    }

    private String textOf(Object v) {
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }
}
