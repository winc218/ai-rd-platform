package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.infra.ModelFilePathGate;

import java.util.List;

/**
 * 模型产物的路径/内容不可信时抛出：<b>整批阻断，仓库零改动</b>。
 *
 * <p>继承 {@link BusinessException} 是为了走既有的统一错误响应；额外带三项信息，页面才说得清
 * 「发生了什么、影响面多大、模型原文在哪」：</p>
 * <ul>
 *   <li>{@link #rejected()}：<b>全部</b>被拒文件与原因（不是一个），页面逐条展示；</li>
 *   <li>{@link #totalFiles()}：模型这次一共产出了多少文件，让「3 个里 2 个不可信」可读；</li>
 *   <li>{@link #skillRunId()}：执行留痕 id，对应 {@code skill_execution_log.id}。
 *       用户据此能回查模型原文，不必重新跑一次模型。</li>
 * </ul>
 */
public class ArtifactGateBlockedException extends BusinessException {

    private final transient List<ModelFilePathGate.Rejection> rejected;
    private final int totalFiles;
    private final Long skillRunId;

    public ArtifactGateBlockedException(int code, String message,
                                        List<ModelFilePathGate.Rejection> rejected,
                                        int totalFiles, Long skillRunId) {
        super(code, message);
        this.rejected = rejected == null ? List.of() : List.copyOf(rejected);
        this.totalFiles = totalFiles;
        this.skillRunId = skillRunId;
    }

    public List<ModelFilePathGate.Rejection> rejected() {
        return rejected;
    }

    public int totalFiles() {
        return totalFiles;
    }

    public Long skillRunId() {
        return skillRunId;
    }
}
