import React, { useEffect, useMemo, useState } from 'react';
import { Alert, Button, Card, Space, Spin, Tag, Tooltip, message } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import { requirementApi } from '../../api';
import { formatTime } from '../../api/reject';
import type { DetailContext } from '../RequirementDetail';
import RichEditor from '../../components/RichEditor';
import ArtifactSignatureBar from '../../components/ArtifactSignatureBar';
import { SKILL_STAGES_OF_FLOW, useHumanConfirmFlag } from '../../hooks/useHumanConfirmFlag';
import ParseLevelTag from '../../components/ParseLevelTag';
import { usePermission } from '../../stores/auth';
import SpecPreReviewPanel from './SpecPreReviewPanel';

/**
 * ②③ 需规：富文本在线编辑 + 导出（有模板→Word 占位符填充；无模板→Markdown）。
 *
 * <p>P0-2 感知层：生成中顶部 `Alert + Spin`，编辑器只读，避免用户在旧版需规上误编辑；
 * 标题区补齐「版本号 + 生成时间 + 触发原因/生成说明」（T04 需求项 6）。</p>
 */
export default function SpecPanel({ ctx, readOnlyHint }: { ctx: DetailContext; readOnlyHint?: string }) {
  const { requirement, reload, bumpDataEpoch } = ctx;
  const [spec, setSpec] = useState<any>(null);
  const [html, setHtml] = useState('');
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState(false);
  const canExport = usePermission('spec:export');
  const running = ctx.generation.running;

  // A2 脏检查：编辑器正文与已保存版本不一致 → 视为有未提交内容，状态推进不自动切走
  const unsaved = Boolean(spec) && html !== (spec?.contentHtml || '');
  useEffect(() => {
    ctx.registerStageDirty(unsaved);
    return () => ctx.registerStageDirty(false);
  }, [unsaved, ctx.registerStageDirty]);

  // 依赖 `ctx.dataEpoch`（缺陷 P1-1 根因 A）：AI 重新生成出 v2 后，即使
  // `status`/`updatedAt` 未变（或两次渲染落在同一毫秒），数据代 +1 也一定会重拉，
  // 避免面板继续展示旧版 v1 正文（否则用户点保存就会覆盖掉 v2）。
  useEffect(() => {
    setError(false);
    requirementApi.spec(requirement.id).then((resp) => {
      setSpec(resp.data.data);
      setHtml(resp.data.data?.contentHtml || '');
    }).catch(() => setError(true));
  }, [requirement.id, requirement.status, requirement.updatedAt, ctx.dataEpoch]);

  // 需规生成（②）与需规评审（③）都会读同一份需规产物，取两阶段最近一条留痕的标记
  const humanFlag = useHumanConfirmFlag(
    requirement.id,
    [...(SKILL_STAGES_OF_FLOW.SPEC_GENERATE || []), ...(SKILL_STAGES_OF_FLOW.SPEC_REVIEW || [])],
    ctx.dataEpoch,
  );

  /** 生成说明/触发原因：优先后端字段，其次生成任务，最后打回记录（都为只读展示）。 */
  const revisionNote: string | null = useMemo(() => {
    if (spec?.revisionNote) return String(spec.revisionNote);
    const task = ctx.generation.status?.task;
    if (task && task.revisionNote && (task.versionTo == null || task.versionTo === spec?.version)) {
      return task.revisionNote;
    }
    const latestWithNote = ctx.approvals.find((a) => a.revisionNote);
    return latestWithNote?.revisionNote ? String(latestWithNote.revisionNote) : null;
  }, [spec, ctx.generation.status, ctx.approvals]);

  const generatedAt = spec?.generatedAt || spec?.createdAt || spec?.updatedAt || null;
  const triggerReason = revisionNote
    || (typeof spec?.version === 'number' && spec.version <= 1 ? 'AI 首次生成（无打回意见）' : '历史版本（无生成说明）');

  if (readOnlyHint) {
    return <Alert type="info" showIcon message={readOnlyHint} description="该阶段无需人工确认；需规内容请在「需规评审」节点查看与编辑。" />;
  }
  if (error) {
    return <Alert type="info" message="需规尚未生成" description="完成「需求评审」确认后，AI 将自动生成需求规格说明书。" />;
  }

  /**
   * 保存编辑（带乐观锁版本号）。
   *
   * <p>缺陷 P1-1 修复：携带「我正在编辑的版本」，后端比对最新版不一致时返回 409——
   * 说明期间 AI 已生成新版本。此时**不静默失败**，提示并自动重拉面板，
   * 让用户在新版本上重新编辑，杜绝「旧版正文覆盖新版」。</p>
   */
  const handleSave = async () => {
    setSaving(true);
    try {
      await requirementApi.saveSpec(
        requirement.id,
        html,
        typeof spec?.version === 'number' ? spec.version : undefined,
      );
      message.success('需规已保存');
      reload();
    } catch (err: any) {
      if (err?.response?.status === 409) {
        message.error('需规已更新到新版本，正在为你刷新…');
        // 推进数据代 → 本面板 effect 重跑，拉到最新版本与正文
        bumpDataEpoch();
      } else {
        // saveSpec 带 version 时请求为 silent，故此处补一次统一提示
        message.error(err?.response?.data?.message || '需规保存失败，请重试');
      }
    } finally {
      setSaving(false);
    }
  };

  return (
    <Card
      size="small"
      title={
        <Space wrap>
          需求规格说明书
          <Tag>v{spec?.version}</Tag>
          <Tooltip title="该版本的生成/最后更新时间">
            <Tag>生成时间：{formatTime(generatedAt)}</Tag>
          </Tooltip>
          <Tooltip title="触发本次生成的原因（打回意见的响应说明）">
            <Tag color="geekblue" style={{ maxWidth: 420, overflow: 'hidden', textOverflow: 'ellipsis' }}>
              触发原因：{triggerReason}
            </Tag>
          </Tooltip>
          <Tag color={spec?.exportType === 'docx' ? 'blue' : 'default'}>
            导出格式：{spec?.exportType === 'docx' ? 'Word（按模板占位符填充）' : 'Markdown（无模板）'}
          </Tag>
        </Space>
      }
      extra={
        <Space>
          <Tooltip title={running ? 'AI 正在按打回意见重写需规，期间不可保存' : ''}>
            <Button
              type="primary" size="small" loading={saving} disabled={running}
              onClick={handleSave}
            >
              保存编辑
            </Button>
          </Tooltip>
          {canExport && (
            <Button
              size="small" icon={<DownloadOutlined />}
              onClick={async () => {
                const resp = await fetch(`/api/v1/requirements/${requirement.id}/spec/export`, {
                  headers: { Authorization: `Bearer ${localStorage.getItem('aird_token')}` },
                });
                const blob = await resp.blob();
                const url = URL.createObjectURL(blob);
                const a = document.createElement('a');
                a.href = url;
                a.download = `spec-${requirement.code}.${spec?.exportType === 'docx' ? 'docx' : 'md'}`;
                a.click();
                URL.revokeObjectURL(url);
              }}
            >
              导出需规
            </Button>
          )}
        </Space>
      }
    >
      {/* v1.2 §0.2 第 2 条：产物签名条（真实五要素 / Mock 固定文案）
          + 解析链 L4/L5 的「需人工确认」标记（数据源 /ai/executions） */}
      <ArtifactSignatureBar
        signature={spec?.signature}
        aiMode={spec?.aiMode}
        needsHumanConfirm={humanFlag.needsHumanConfirm === true}
        parseLevel={humanFlag.parseLevel}
      />
      {running && (
        <Alert
          type="info"
          showIcon
          icon={<Spin size="small" />}
          style={{ marginBottom: 12 }}
          message={
            typeof ctx.generation.status?.task?.versionTo === 'number'
              ? `AI 正在按打回意见重写需规（第 ${ctx.generation.status.task.versionTo} 版），编辑器暂为只读…`
              : 'AI 正在按打回意见重写需规，编辑器暂为只读…'
          }
          description="生成完成后本页会自动刷新并展示新版本号与生成说明；如需修改请等待生成结束。"
        />
      )}
      <ParseLevelTag
        presetKey="spec_generate"
        onConfirm={(values) => message.success(`已人工校验并补录「需求规格说明书」· 采用人工修正值（字段级修改已留痕${Object.keys(values).length} 项）`)}
      />
      {/* ③ 需规评审：AI 预评审意见块（v1.2 §5.2）。
          只在评审阶段（无 readOnlyHint）出现；② 生成阶段还没进入评审，不提供入口。
          与下方正文编辑器并存：AI 意见要看，正文也要能改，两者不是替代关系。 */}
      {!readOnlyHint && (
        <SpecPreReviewPanel
          requirementId={requirement.id}
          specVersion={typeof spec?.version === 'number' ? spec.version : null}
          hasSpec={Boolean(spec)}
        />
      )}
      <RichEditor
        value={html}
        onChange={setHtml}
        readOnly={running}
        placeholder="需规内容（AI 生成后可在线编辑）…"
      />
    </Card>
  );
}
