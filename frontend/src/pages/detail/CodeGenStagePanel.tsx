import React, { useCallback, useEffect, useState } from 'react';
import { codeGenApi } from '../../api/codeGen';
import { requirementApi } from '../../api';
import type { DetailContext } from '../RequirementDetail';
import CodeGenModePanel from './CodeGenModePanel';
import CommitIdentityPreview from './CommitIdentityPreview';
import CommitMetaPreview from './CommitMetaPreview';
import ClaimStatusPanel from './ClaimStatusPanel';

/**
 * ⑤代码生成阶段容器（就地嵌入需求详情）：
 * 提交身份预览 → 双模式面板（含模式B 登记/回查）→ commit 元数据预览 → ⑥认领卡点面板。
 *
 * <p>对齐 08 增量 PRD §6.4~§6.7、07 增量架构 §9.5/§9.6/§21，原型 V5.0。</p>
 *
 * <p><b>缺陷 A（展示层）</b>：⑤ 已完成（阶段节点 {@code DONE} 且已有产物）时，提交身份预览的
 * 红色「将阻断」警告降级为中性灰字说明 —— 此时产物已落库、流程已推进到 ⑥ 及之后，
 * 「代码生成将阻断」不再成立。判据取真实数据：阶段节点状态 + ⑤ 产物是否存在。</p>
 */
export default function CodeGenStagePanel({ ctx }: { ctx: DetailContext }) {
  const { requirement, reload, stages } = ctx;
  const reqId = requirement.id;
  const [primaryTaskId, setPrimaryTaskId] = useState<number | null>(null);
  /** ⑤ 是否已有产物（代码生成任务 或 自闭环产物结果），用于判定「完成且已有产物」。 */
  const [hasArtifact, setHasArtifact] = useState<boolean>(false);

  const refreshTask = useCallback(async () => {
    try {
      const [resp, artifacts] = await Promise.all([
        codeGenApi.tasksOfRequirement(reqId),
        // 只用于判断「有没有产物」：接口不可用时降级为「无产物」，不影响面板其他部分
        requirementApi.artifactResults(reqId, 'CODE_GEN_REVIEW').catch(() => null),
      ]);
      const tasks = resp.data?.data || [];
      setPrimaryTaskId(tasks[0]?.id ?? null);
      const groups = artifacts?.data?.data?.groups;
      setHasArtifact(tasks.length > 0 || (Array.isArray(groups) && groups.length > 0));
    } catch {
      setPrimaryTaskId(null);
      setHasArtifact(false);
    }
  }, [reqId]);

  useEffect(() => {
    refreshTask();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [reqId, requirement.updatedAt]);

  // ⑤ 阶段节点：DONE = 流程已推进到后续阶段（步骤条上显示「完成」）
  const codeGenNode = (stages || []).find((s: any) => s?.stage === 'CODE_GEN_REVIEW') || null;
  const stageCompleted = codeGenNode?.status === 'DONE' && hasArtifact;

  return (
    <div>
      {/* ① 提交身份预览（⑤ 已完成时警告降级为中性说明） */}
      <CommitIdentityPreview
        requirementId={reqId}
        stageCompleted={stageCompleted}
        style={{ marginBottom: 12 }}
      />

      {/* ② 双模式面板 + 模式B 登记/回查
          ⑤ 已完成但无关联仓库时，面板要能降级成中性说明而不是出阻断告警——
          stageCompleted 与①同一支判据，两处必须用同一个值，不能各算一套。 */}
      <CodeGenModePanel ctx={ctx} stageCompleted={stageCompleted} />

      {/* ③ commit 元数据（Trailer 8 字段）预览 */}
      {primaryTaskId && <CommitMetaPreview taskId={primaryTaskId} />}

      {/* ⑥ 认领卡点面板 */}
      <ClaimStatusPanel requirementId={reqId} onChanged={reload} />
    </div>
  );
}
