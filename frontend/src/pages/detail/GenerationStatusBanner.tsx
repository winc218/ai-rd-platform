import React, { useEffect, useState } from 'react';
import { Alert, Button, Space, Spin, Tag, message } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { requirementApi } from '../../api';
import {
  GENERATION_STATE_LABEL, STAGE_API_KEY, formatTime,
  triggerOpinionLabel, triggerWordOf,
} from '../../api/reject';
import type { DetailContext } from '../RequirementDetail';

/**
 * 生成完成提示文案（**唯一的文案出口**，供横幅与全局 message 共用）。
 *
 * <p>Mock 诚实纪律（附录 A 第 13 条 / 需求项 7）：一律使用
 * 「已生成第 N 版（本次为第 M 次{打回|退回|返工}触发的重新生成）」，
 * **禁止**出现「已按您的意见重写内容」这类暗示内容已变的表述。</p>
 *
 * @param version      本次生成的产物版本号（v{versionTo}）
 * @param rejectSeq    本次打回/退回在该阶段内的序号（第 M 次）
 * @param revisionNote 生成说明（可空）
 * @param triggerType  生成任务触发来源（`GenerationTask.triggerType`，可空）
 */
/**
 * 哪些 trigger_type 表示「这是一次重新生成」。
 *
 * <p>P1#4 根因：旧实现只要拿到 task 就无条件拼「本次为返工触发的重新生成」，
 * 首次生成（或历史任务没有 trigger_type）也被误标成返工。现在以
 * **触发来源 + 打回序号** 判定，两者都没有就按「首次生成」只报版本号。</p>
 */
const REGEN_TRIGGER_TYPES = new Set(['REJECT_REGENERATE', 'REJECT_RETEST', 'MANUAL_RETRY']);

export function isRegenTrigger(triggerType?: string | null): boolean {
  return REGEN_TRIGGER_TYPES.has(String(triggerType || '').toUpperCase());
}

export function buildGeneratedText(
  version: number | null,
  rejectSeq: number | null,
  revisionNote?: string | null,
  triggerType?: string | null,
): string {
  const base = version != null ? `已生成第 ${version} 版` : '已生成新版本';
  const note = revisionNote ? `，本次说明：${revisionNote}` : '';
  const isRegen = isRegenTrigger(triggerType) || (rejectSeq != null && rejectSeq > 0);
  if (!isRegen) {
    // 首次生成：只报版本号与说明，不臆断「返工 / 打回 / 退回 / 重新生成」。
    return `${base}${note}`;
  }
  const word = triggerWordOf(triggerType);
  const trigger = rejectSeq != null && rejectSeq > 0
    ? `（本次为第 ${rejectSeq} 次${word}触发的重新生成）`
    : `（本次为${word}触发的重新生成）`;
  return `${base}${trigger}${note}`;
}

/** ④⑧ 在 Mock 环境下内容不随意见变化，需要显式声明（不伪造差异）。 */
function mockHonestyNote(stageKey: string | undefined): string | null {
  if (stageKey === 'FEATURE_STORY') {
    return '当前为演示生成器，内容差异需接入真实 AI 后体现；本次可见差异为版本号、操作记录与生成说明。';
  }
  if (stageKey === 'TEST_REPORT') {
    return '当前为演示生成器，重跑后报告门禁数值不会变化；本次可见差异为版本号、返工故事与轮次记录。';
  }
  return null;
}

/**
 * 生成状态横幅（T04 验收标准 ③）。
 *
 * <p>三种形态：生成中（`Spin` + 进度文案）/ 失败（红条 + 重试）/ 完成（版本 + 响应说明）；
 * 接口不可用时不渲染任何内容，页面保持可用（优雅降级）。</p>
 */
export default function GenerationStatusBanner({ ctx }: { ctx: DetailContext }) {
  const { requirement, generation, currentStage } = ctx;
  const task = generation.status?.task || null;
  const stageKey = STAGE_API_KEY[currentStage?.stage || ''] || undefined;
  const [dismissedKey, setDismissedKey] = useState<string>('');
  const [retrying, setRetrying] = useState(false);

  // 新一轮任务出现时重置「已关闭」标记，保证完成提示能被看到
  const taskKey = task ? `${task.id}:${task.state}` : '';
  useEffect(() => {
    if (task && task.state !== 'SUCCESS') {
      setDismissedKey('');
    }
  }, [taskKey, task]);

  if (!task) {
    return null;
  }

  const rejectSeq = ctx.pendingRejectSeq ?? (ctx.rejectInfo.source === 'record' ? ctx.rejectInfo.consecutive : null);
  const honesty = mockHonestyNote(stageKey);

  /**
   * 最近一次打回是否「没有触发重新生成」（去向 = 退回上一节点 / 转人工编辑）。
   *
   * <p>这类打回不会新建生成任务，页面上的 `generation.status.task` 仍是上一次
   * （更早的）成功任务。若照常渲染「已生成」横幅，会出现两个错误表述：
   * 本次明明只是退回，却显示「已生成第 N 版」；并且把<b>本次</b>打回序号套到
   * <b>上一次</b>任务上（"本次为第 2 次打回触发的重新生成"）。
   * 判据用打回记录里的 `generationTaskId`：为空 = 没生成；再比对时间，确保该记录
   * 晚于任务完成时间（更早的退回记录不影响当前横幅）。</p>
   */
  const lastReject = ctx.rejectInfo.lastReject;
  const lastRejectWithoutGeneration = (() => {
    if (!lastReject || lastReject.action !== 'REJECT') return false;
    if (lastReject.generationTaskId) return false;
    const rejectAt = lastReject.operateTime ? new Date(lastReject.operateTime).getTime() : NaN;
    const taskAt = task?.finishedAt || task?.startedAt;
    const taskTime = taskAt ? new Date(taskAt).getTime() : NaN;
    if (Number.isNaN(rejectAt)) return true;
    if (Number.isNaN(taskTime)) return true;
    return rejectAt >= taskTime;
  })();

  /** 文案里的「第 M 次打回」以打回记录为准，避免把本次序号贴到上次任务上。 */
  const effectiveRejectSeq = lastReject?.rejectSeq ?? rejectSeq;

  // ---- 生成中 ----
  if (task.state === 'PENDING' || task.state === 'RUNNING' || generation.running) {
    const runningVersion = task.versionTo ?? (task.versionFrom != null ? task.versionFrom + 1 : '-');
    const runningIsRegen = isRegenTrigger(task.triggerType);
    return (
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 12 }}
        icon={<Spin size="small" />}
        message={
          <Space size={8}>
            {/* 用词跟随 trigger_type：只有确认是重生成时才说「按X重新生成」，
                首次生成 / 历史任务缺失该字段时只说「正在生成第 N 版」（P1#4）。 */}
            <b>
              {runningIsRegen
                ? `AI 正在按${triggerOpinionLabel(task.triggerType)}重新生成（第 ${runningVersion} 版），请稍候…`
                : `AI 正在生成第 ${runningVersion} 版，请稍候…`}
            </b>
            <Tag color="processing">{GENERATION_STATE_LABEL[task.state] || task.state}</Tag>
            {typeof generation.status?.pollAfterMs === 'number' && (
              <span style={{ fontSize: 11, color: '#8a9bb0' }}>
                每 {Math.max(1, Math.round(generation.status.pollAfterMs / 1000))}s 自动刷新
              </span>
            )}
          </Space>
        }
        description={
          <div style={{ fontSize: 12 }}>
            <div>
              {task.progressText
                || (runningIsRegen
                  ? `${triggerOpinionLabel(task.triggerType)}：${task.reason || '—'}；生成完成后本页将自动刷新。`
                  : '生成完成后本页将自动刷新。')}
            </div>
            {honesty && <div style={{ color: '#8a9bb0', marginTop: 4 }}>{honesty}</div>}
          </div>
        }
      />
    );
  }

  // ---- 生成失败 ----
  if (task.state === 'FAILED') {
    return (
      <Alert
        type="error"
        showIcon
        style={{ marginBottom: 12 }}
        message="AI 生成失败，需求停留在生成中状态"
        description={
          <div style={{ fontSize: 12 }}>
            <div>失败原因：{task.errorMessage || '未知原因'}</div>
            <div style={{ color: '#8a9bb0', marginTop: 4 }}>
              失败时间：{formatTime(task.finishedAt)}（重试会新建一个生成任务，不复用旧任务）
            </div>
            <Space style={{ marginTop: 8 }}>
              <Button
                size="small"
                type="primary"
                danger
                icon={<ReloadOutlined />}
                loading={retrying}
                onClick={async () => {
                  setRetrying(true);
                  try {
                    const resp = await requirementApi.retryGeneration(requirement.id, task.id);
                    const newTaskId = resp.data?.data?.generationTaskId;
                    message.success(`已提交重试${newTaskId ? `（新生成任务 #${newTaskId}）` : ''}，请稍候…`);
                    ctx.refreshGeneration();
                  } finally {
                    setRetrying(false);
                  }
                }}
              >
                重试
              </Button>
              <Button size="small" onClick={() => ctx.refreshGeneration()}>刷新状态</Button>
            </Space>
          </div>
        }
      />
    );
  }

  // ---- 生成完成 ----
  if (task.state === 'SUCCESS' && dismissedKey !== taskKey && !lastRejectWithoutGeneration) {
    return (
      <Alert
        type="success"
        showIcon
        closable
        style={{ marginBottom: 12 }}
        onClose={() => setDismissedKey(taskKey)}
        message={buildGeneratedText(
          task.versionTo ?? null,
          effectiveRejectSeq,
          task.revisionNote ?? null,
          task.triggerType ?? null,
        )}
        description={
          <div style={{ fontSize: 12 }}>
            <div>
              生成时间：{formatTime(task.finishedAt || task.startedAt)}
              {task.versionFrom != null && task.versionTo != null && (
                <span>（v{task.versionFrom} → v{task.versionTo}）</span>
              )}
            </div>
            {task.reason && isRegenTrigger(task.triggerType) && (
              <div style={{ color: '#8a9bb0', marginTop: 2 }}>
                {/* 与「生成中」横幅同源取词：退回场景不得写成「打回意见」；
                    首次生成没有触发来源，不展示「返工意见：—」这类无意义行（P1#4）。 */}
                {triggerOpinionLabel(task.triggerType)}：{task.reason}
              </div>
            )}
            {honesty && <div style={{ color: '#8a9bb0', marginTop: 4 }}>{honesty}</div>}
          </div>
        }
      />
    );
  }

  return null;
}
