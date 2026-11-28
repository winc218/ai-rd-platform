package com.bank.aird.service.codegen;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 计划范围过滤（P0-1）：<b>确认清单之外的产物一律丢弃</b>。
 *
 * <h3>为什么必须有它，而不是"提示词说了模型就会照做"</h3>
 * <p>提示词不是判据。真实模型会多产出文件（跨故事复用、顺手新建一个工具类），
 * Mock 也会。只靠提示，用户会得到"我明明只留了 2 个文件，产物里却有 5 个"——
 * 而按文件重做、补丁包导出全都跟着这 5 个走。</p>
 *
 * <h3>与 P0-2 {@code FileLevelRetryService.sift()} 的关系：口径相同，逻辑<b>不合并</b></h3>
 * <table border="1">
 *   <caption>两者的差异是本质的，合进一个函数会把这个差异藏进 if</caption>
 *   <tr><th></th><th>{@code sift()}</th><th>本类</th></tr>
 *   <tr><td>输入</td><td>模型原始 Map（未适配）</td><td>已适配的 GenArtifact</td></tr>
 *   <tr><td>判据</td><td>勾选集 + <b>sha256 相同不算越界</b></td><td>确认清单（<b>内容无关</b>）</td></tr>
 *   <tr><td>原因</td><td>重复回显不是越界</td><td>计划阶段还没有内容可比</td></tr>
 * </table>
 * <p>合并的结果是下一个读的人以为计划阶段也要比 sha256，而那里根本没有可比的内容。</p>
 *
 * <h3>空清单 = 不过滤，且必须返回**同一个引用**</h3>
 * <p>开关关闭时 {@link ChangePlanScope#NONE} 的清单是空的。若这里改成
 * {@code List.copyOf(artifacts)}，语义上"没变"，但调用方一旦用 {@code assertSame} 盯
 * "一条都没动"就会红——而那条断言正是关闭态零影响的证据。
 * 更实际的理由：拷贝一份大列表在生成主路径上是白付的内存。</p>
 */
public final class PlanScopeFilter {

    private PlanScopeFilter() {
    }

    /**
     * 过滤结果。
     *
     * @param kept      保留的产物（顺序与入参一致）
     * @param discarded 被丢弃的路径（按出现顺序、去重）
     */
    public record Result(List<PlatformGenCoordinator.GenArtifact> kept, List<String> discarded) {

        /** 是否有东西被丢弃（决定要不要写 {@code extra_discarded} 与审计）。 */
        public boolean hasDiscarded() {
            return !discarded.isEmpty();
        }
    }

    /**
     * 按确认清单过滤。
     *
     * @param artifacts 模型产出的全部产物
     * @param keepPaths 确认保留的路径；<b>空 / null 表示不过滤</b>
     * @return 过滤结果（空清单时 {@code kept} 与入参同一个引用）
     */
    public static Result filter(List<PlatformGenCoordinator.GenArtifact> artifacts,
                                Collection<String> keepPaths) {
        if (artifacts == null) {
            return new Result(List.of(), List.of());
        }
        if (keepPaths == null || keepPaths.isEmpty()) {
            return new Result(artifacts, List.of());
        }
        Set<String> keep = new LinkedHashSet<>();
        for (String path : keepPaths) {
            if (path != null && !path.isBlank()) {
                keep.add(path.trim());
            }
        }
        List<PlatformGenCoordinator.GenArtifact> kept = new ArrayList<>(artifacts.size());
        Set<String> discarded = new LinkedHashSet<>();
        for (PlatformGenCoordinator.GenArtifact artifact : artifacts) {
            String path = artifact == null || artifact.filePath() == null ? null : artifact.filePath().trim();
            if (path != null && keep.contains(path)) {
                kept.add(artifact);
            } else if (path != null) {
                discarded.add(path);
            }
        }
        return new Result(kept, List.copyOf(discarded));
    }
}
