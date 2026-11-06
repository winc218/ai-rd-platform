import React, { useCallback, useEffect, useState } from 'react';
import { Alert, Button, Card, Space, Table, Tag, message } from 'antd';
import { useNavigate } from 'react-router-dom';
import { codeGenApi, CODEGEN_STATUS_LABEL, MODE_A_STEPS, MODE_B_STEPS } from '../../api/codeGen';
import { repoLinkApi } from '../../api/repo';
import ModeRadios from '../../components/ModeRadios';
import ConflictReportCard from '../../components/ConflictReportCard';
import { usePermission } from '../../stores/auth';
import { getDeliveryContract } from '../../utils/delivery';
import type { DetailContext } from '../RequirementDetail';
import LocalBranchRegisterPanel from './LocalBranchRegisterPanel';
import GitLabVerifyPanel from './GitLabVerifyPanel';

/**
 * ⑤代码生成 · 双模式面板（对齐 08 增量 PRD §6.4 / §6.5、07 增量架构 §9.5，原型 V5.0）。
 *
 * <p>前置门禁（PRD §4H.5）：需求涉及仓库清单未确认 → 阻断，不展示模式选择。
 * 已确认则由用户在 <b>平台自动 PLATFORM / 本地 Agent LOCAL</b> 中<b>显式二选一</b>（无默认预选）。</p>
 */
export default function CodeGenModePanel({ ctx }: { ctx: DetailContext }) {
  const { requirement, reload } = ctx;
  const navigate = useNavigate();
  const reqId = requirement.id;
  const canRun = usePermission('codegen:run');

  const [tasks, setTasks] = useState<any[]>([]);
  const [links, setLinks] = useState<any[]>([]);
  const [loading, setLoading] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [t, l] = await Promise.all([
        codeGenApi.tasksOfRequirement(reqId).catch(() => null),
        repoLinkApi.listReq(reqId).catch(() => null),
      ]);
      setTasks(t?.data?.data || []);
      setLinks(l?.data?.data || []);
    } finally {
      setLoading(false);
    }
  }, [reqId]);

  useEffect(() => {
    load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [reqId, requirement.updatedAt]);

  const contract = getDeliveryContract(reqId);
  // 前置门禁：仓库清单未确认（或为空）→ 阻断。
  const gateBlocked = !contract.confirmed || links.length === 0;

  if (gateBlocked) {
    return (
      <Card size="small" style={{ borderLeft: '3px solid #cf1322', marginBottom: 12 }}>
        <div style={{ fontSize: 15, fontWeight: 700, color: '#cf1322', marginBottom: 6 }}>
          ⛔ 前置门禁未通过 · 无法进入代码生成
        </div>
        <div style={{ fontSize: 12.5, color: '#5a6b7f', lineHeight: 1.8 }}>
          依据 PRD §4H.5，<b>进入代码生成阶段前必须确认本需求涉及仓库清单</b>（<code>ReqRepoLink</code>）。
          当前清单<b>未确认</b>，已阻断。请先到「<b>仓库与交付设定</b>」页确认仓库清单后重试。
        </div>
        <div style={{ marginTop: 10 }}>
          <Button type="primary" size="small" onClick={() => navigate(`/requirements/${reqId}/delivery-setting`)}>
            去「仓库与交付设定」确认清单
          </Button>
        </div>
      </Card>
    );
  }

  const mode: 'PLATFORM' | 'LOCAL' | null = (tasks[0]?.mode as any) || null;

  const selectMode = async (m: 'PLATFORM' | 'LOCAL') => {
    try {
      await codeGenApi.create({ requirementId: reqId, mode: m });
      message.success(m === 'PLATFORM' ? '已选择模式A 平台自动生成' : '已选择模式B 本地 Agent 生成（流程阻断，请登记分支）');
      await load();
      reload();
    } catch {
      /* 全局错误提示已处理 */
    }
  };

  if (!mode) {
    return (
      <Card size="small" style={{ marginBottom: 12 }}>
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <span>
              <b>代码生成双模式（阶段 5 · 决策1 / PRD §6.4）</b>：进入⑤阶段后由用户<b>二选一</b>，
              平台不预判、<b>无默认预选</b>。选择后状态变为 <code>MODE_SELECTED</code> 并进入对应分支。
            </span>
          }
        />
        <div style={{ marginBottom: 12, fontSize: 12.5 }}>
          <b>本需求涉及仓库（已确认）：</b>{' '}
          {links.map((l: any) => (
            <Tag key={l.id} style={{ fontSize: 11 }}>{l.repoKey || l.repoId}</Tag>
          ))}
        </div>
        <ModeRadios value={null} onChange={(m) => canRun && selectMode(m)} disabled={!canRun} />
        {!canRun && (
          <Alert type="warning" showIcon style={{ marginTop: 10 }} message="当前角色无 codegen:run 权限，不可发起代码生成（可查看）。" />
        )}
      </Card>
    );
  }

  const isA = mode === 'PLATFORM';
  const steps = isA ? MODE_A_STEPS : MODE_B_STEPS;
  const statusOf = (t: any): string => {
    if (t.status === 'BLOCKED_VERIFY_FAILED') return 'VERIFYING';
    return t.status;
  };
  const curIdx = (t: any) => {
    const i = steps.findIndex((s) => s.k === statusOf(t));
    return i < 0 ? 0 : i;
  };

  const resetMode = async () => {
    // 重新选择模式：对当前任务执行重试（回到 MODE_SELECTED / 重新登记）
    try {
      await Promise.all(tasks.map((t) => codeGenApi.retry(t.id)));
      message.success('已重置任务，可重新选择模式');
      await load();
      reload();
    } catch {
      /* 忽略 */
    }
  };

  return (
    <div style={{ marginBottom: 12 }}>
      <Card size="small" style={{ marginBottom: 12 }}>
        <Space wrap>
          <b>当前模式：</b>
          {isA ? (
            <Tag color="blue">模式A 平台自动生成 CodeGenMode.PLATFORM</Tag>
          ) : (
            <Tag color="orange">模式B 本地 Agent 生成 CodeGenMode.LOCAL</Tag>
          )}
          <span style={{ fontSize: 12, color: '#8a9bb0' }}>
            状态 <code>CodeGenStatus.{tasks[0]?.status || 'PENDING'}</code>
          </span>
          {canRun && (
            <Button size="small" style={{ marginLeft: 'auto' }} onClick={resetMode}>
              重新选择模式
            </Button>
          )}
        </Space>
      </Card>

      {/* 状态流转条（按首个任务） */}
      <div className="cg-status">
        {steps.map((s, i) => {
          const idx = curIdx(tasks[0] || {});
          const failed = ['BLOCKED_VERIFY_FAILED', 'FAILED'].includes(tasks[0]?.status);
          const cls = i < idx ? 'done' : i === idx ? (failed ? 'fail' : 'current') : 'wait';
          return (
            <div className={`cgs ${cls}`} key={s.k}>
              <div className="line" />
              <div className="n">{i < idx ? '✓' : i + 1}</div>
              <div className="l">{s.l}</div>
            </div>
          );
        })}
      </div>

      {/* 各仓库任务清单 */}
      <Card size="small" style={{ marginBottom: 12 }} title="代码生成任务（按仓库）">
        <Table
          rowKey="id"
          size="small"
          pagination={false}
          dataSource={tasks}
          scroll={{ x: 'max-content' }}
          locale={{ emptyText: loading ? '加载中…' : '暂无任务' }}
          columns={[
            { title: '仓库', dataIndex: 'repoName', width: 180, render: (v: string, t: any) => <span><b>{v || t.repoId}</b></span> },
            { title: '状态', dataIndex: 'status', width: 150, render: (v: string) => <Tag>{CODEGEN_STATUS_LABEL[v] || v}</Tag> },
            { title: '分支', dataIndex: 'branchName', width: 260, ellipsis: { showTitle: true }, render: (v: string) => (v ? <code style={{ fontSize: 11.5 }}>{v}</code> : <span style={{ color: '#8a9bb0' }}>待登记</span>) },
            {
              title: 'MR', width: 160,
              render: (_: any, t: any) =>
                t.mrUrl ? (
                  <a href={t.mrUrl} target="_blank" rel="noreferrer">!{t.mrIid} · 查看 MR</a>
                ) : (
                  <span style={{ color: '#8a9bb0' }}>待创建</span>
                ),
            },
            { title: '回查', dataIndex: 'gitlabVerified', width: 90, render: (v: boolean) => (v ? <Tag color="green">已通过</Tag> : <Tag>未通过</Tag>) },
          ]}
        />
      </Card>

      {isA ? (
        <>
          <Alert
            type="success"
            showIcon
            style={{ marginBottom: 12 }}
            message={
              <span>
                <b>模式A 说明：</b>由平台在容器内自动完成代码生成，自动推送 GitLab 分支并创建 MR；
                生成过程加<b>需求级分布式锁</b>（按 <code>reqCode</code>）+ 分配<b>需求级工作区</b>{' '}
                <code>{'{planCode}/{reqCode}'}</code>，<b>代码不持久化在容器</b>，产物直接落 GitLab。
              </span>
            }
          />
          {tasks[0] && <ConflictReportCard reportJson={tasks[0]?.conflictReportJson} />}
        </>
      ) : (
        <>
          {tasks.map((t) => (
            <div key={t.id} style={{ marginBottom: 12 }}>
              <LocalBranchRegisterPanel task={t} requirement={requirement} onChanged={load} />
            </div>
          ))}
          {tasks[0] && <GitLabVerifyPanel task={tasks[0]} onChanged={load} />}
        </>
      )}
    </div>
  );
}
