import React, { useEffect, useMemo, useState } from 'react';
import { Alert, Card, Space, Spin, Tag, Tooltip, message } from 'antd';
import { requirementApi } from '../../api';
import { formatTime, triggerWordOf } from '../../api/reject';
import type { DetailContext } from '../RequirementDetail';
import MarkdownView from '../../components/MarkdownView';
import ArtifactSignatureBar from '../../components/ArtifactSignatureBar';
import { SKILL_STAGES_OF_FLOW, useHumanConfirmFlag } from '../../hooks/useHumanConfirmFlag';
import { resolveHumanConfirm } from '../../utils/specPreReview';
import EvidenceAnchorCard, { EvidenceLevelBanner } from './EvidenceAnchorCard';

/**
 * ⑧ 测试报告：Markdown 在线查看 + 右上角「确认完成全流程」（确认后跳提测管理页）。
 *
 * <p>P1-1：打回不再「重写报告」，而是**退回 ⑤ 重跑后重新汇总**。因此本面板
 * 不提供任何「重写报告」语义的按钮，打回入口统一在 `ConfirmBar`（去向由后端
 * `rejectTarget` 语义驱动：全部重跑 / 指定故事重跑）。</p>
 */
export default function ReportPanel({ ctx }: { ctx: DetailContext }) {
  const { requirement } = ctx;
  const [report, setReport] = useState<any>(null);
  const [markdown, setMarkdown] = useState<string | null>(null);
  const [error, setError] = useState(false);
  const running = ctx.generation.running;

  // 与 SpecPanel 同源问题（缺陷 P1-1）：仅依赖 status/updatedAt 会在「重跑完成但字段未变」
  // 时漏刷新，因此同样挂上 `ctx.dataEpoch`，生成/重跑结束后强制重拉报告。
  useEffect(() => {
    setError(false);
    requirementApi.testReport(requirement.id)
      .then((resp) => {
        const data = resp.data.data || {};
        setReport(data);
        setMarkdown(data.markdown || '');
      })
      .catch(() => setError(true));
  }, [requirement.id, requirement.status, requirement.updatedAt, ctx.dataEpoch]);

  // 解析链 L4/L5 的「需人工确认」标记（后端 /ai/executions 提供，产物 VO 不含该字段）
  const humanFlag = useHumanConfirmFlag(
    requirement.id,
    SKILL_STAGES_OF_FLOW.TEST_REPORT || [],
    ctx.dataEpoch,
  );

  const revisionNote: string | null = useMemo(() => {
    if (report?.revisionNote) return String(report.revisionNote);
    const task = ctx.generation.status?.task;
    if (task?.revisionNote) return task.revisionNote;
    const latestWithNote = ctx.approvals.find((a) => a.revisionNote);
    return latestWithNote?.revisionNote ? String(latestWithNote.revisionNote) : null;
  }, [report, ctx.generation.status, ctx.approvals]);

  const version: number | null = typeof report?.version === 'number' ? report.version : null;
  const generatedAt = report?.generatedAt || report?.createdAt || report?.updatedAt || null;

  if (error) {
    return (
      <Alert
        type="info" showIcon message="测试报告尚未生成"
        description="⑤⑥⑦ 自闭环全部通过后，AI 将自动生成测试报告。"
      />
    );
  }

  return (
    <Card
      size="small"
      title={
        <Space wrap>
          <span>测试报告（在线查看）</span>
          <Tag color="blue">Markdown 渲染</Tag>
          {version != null && <Tag>v{version}</Tag>}
          <Tooltip title="该版本报告的生成/汇总时间">
            <Tag>生成时间：{formatTime(generatedAt)}</Tag>
          </Tooltip>
          {revisionNote && (
            <Tooltip title="触发本次生成/重跑的原因说明">
              <Tag color="geekblue" style={{ maxWidth: 420, overflow: 'hidden', textOverflow: 'ellipsis' }}>
                触发原因：{revisionNote}
              </Tag>
            </Tooltip>
          )}
        </Space>
      }
    >
      {/* v1.3：⑧ 的证据横幅。等级与身份锚两维由后端下发（levelStatement / anchorStatement），
          前端只做色调映射——同一句话写两份，迟早对不上。
          它只描述"平台核实到哪一步"，不参与任何放行判定。 */}
      <EvidenceLevelBanner requirementId={requirement.id} />

      {/* 8 阶段等级/锚一览：审计问"这份东西平台核实到哪一步"时，看这一张表就够了。
          两次 GET 都打同一个只读端点（后端零外部调用、零写入），不构成压力。 */}
      <EvidenceAnchorCard requirementId={requirement.id} style={{ marginBottom: 12 }} />

      {/* v1.2 §0.2 第 2 条：产物签名条（真实五要素 / Mock 固定文案）
          + 解析链 L4/L5 的「需人工确认」标记（数据源 /ai/executions） */}
      <ArtifactSignatureBar
        signature={report?.signature}
        aiMode={report?.aiMode}
        needsHumanConfirm={resolveHumanConfirm(humanFlag.needsHumanConfirm)}
        parseLevel={humanFlag.parseLevel}
      />
      {/* ⑧ 打回后：退回 ⑤ 重跑状态条（返工故事 / 轮次由后端 progressText 给出） */}
      {running && (
        <Alert
          type="info"
          showIcon
          icon={<Spin size="small" />}
          style={{ marginBottom: 12 }}
          message="已退回 ⑤ 重跑，重跑完成后会重新汇总出报告"
          description={
            <span style={{ fontSize: 12 }}>
              {ctx.generation.status?.task?.progressText
                || `触发来源：${triggerWordOf(ctx.generation.status?.task?.triggerType)}（全部重跑 / 指定故事重跑）；本页将自动刷新。`}
              {' '}报告正文在重跑完成前保持上一版内容，不会就地改写。
            </span>
          }
        />
      )}
      {!running && version != null && version > 1 && (
        <Alert
          type="success"
          showIcon
          style={{ marginBottom: 12 }}
          message={`当前为第 ${version} 版报告${revisionNote ? `（${revisionNote}）` : ''}`}
          description="当前为演示生成器：重跑后报告门禁数值不会变化，本次可见差异为版本号、返工故事与轮次记录。"
        />
      )}
      <MarkdownView markdown={markdown || ''} />
    </Card>
  );
}
