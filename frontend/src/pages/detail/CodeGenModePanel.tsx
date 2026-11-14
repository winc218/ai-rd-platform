import React, { useCallback, useEffect, useState } from 'react';
import { Alert, Button, Card, Space, Table, Tag, Tooltip, theme, message } from 'antd';
import { useNavigate } from 'react-router-dom';
import { codeGenApi, CODEGEN_STATUS_LABEL, MODE_A_STEPS, MODE_B_STEPS } from '../../api/codeGen';
import { repoLinkApi, repoScopeApi } from '../../api/repo';
import ModeRadios from '../../components/ModeRadios';
import ConflictReportCard from '../../components/ConflictReportCard';
import { usePermission } from '../../stores/auth';
import type { DetailContext } from '../RequirementDetail';
import LocalBranchRegisterPanel from './LocalBranchRegisterPanel';
import GitLabVerifyPanel from './GitLabVerifyPanel';
import CodegenTemplateNotice from './CodegenTemplateNotice';
import CodegenCommitStatusCard from '../../components/CodegenCommitStatusCard';
import { CODEGEN_TEMPLATE_BADGE_TEXT, codegenModeAToast } from '../../utils/codegenTemplate';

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
  const { token } = theme.useToken();

  const [tasks, setTasks] = useState<any[]>([]);
  const [links, setLinks] = useState<any[]>([]);
  const [scope, setScope] = useState<any>(null);
  const [loading, setLoading] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [t, l, s] = await Promise.all([
        codeGenApi.tasksOfRequirement(reqId).catch(() => null),
        repoLinkApi.listReq(reqId).catch(() => null),
        repoScopeApi.get(reqId).catch(() => null),
      ]);
      setTasks(t?.data?.data || []);
      setLinks(l?.data?.data || []);
      setScope(s?.data?.data || null);
    } finally {
      setLoading(false);
    }
  }, [reqId]);

  useEffect(() => {
    load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [reqId, requirement.updatedAt]);

  // P0#2：阻断只认「涉及仓库为空」，状态真值来自后端 /repo-scope。
  // 「有仓库、待确认」不再拦人（旧实现用 localStorage.confirmed 直接阻断），只做中性提示，
  // 真正拦截由后端 ④ 确认时返回 409 决定。接口失败 → 状态未知，不阻断。
  const linkCount = scope ? Number(scope.linkCount || 0) : links.length;
  const scopeUnknown = !scope;
  const gateBlocked = !scopeUnknown && linkCount === 0;
  const pendingConfirm = !scopeUnknown && linkCount > 0 && !scope.confirmed;
  const pendingNote = pendingConfirm ? (
    <div style={{ fontSize: 12, color: '#5a6b7f', margin: '8px 0' }}>
      涉及仓库待确认（不阻断操作）。④ 确认时后端会校验人工确认，可先去「交付设定」确认。
    </div>
  ) : null;

  if (gateBlocked) {
    return (
      <Card size="small" style={{ marginBottom: 12 }}>
        <Alert
          type="warning"
          showIcon
          message="开始代码生成前，请先关联涉及仓库"
          description={
            <div style={{ fontSize: 12.5, lineHeight: 1.8 }}>
              代码生成需要至少 1 个涉及仓库作为输入。本需求当前还没有关联仓库，暂不能进入 ⑤；关联后即可选择生成模式。
              <div style={{ marginTop: 10 }}>
                <Button type="primary" size="small" onClick={() => navigate(`/requirements/${reqId}/delivery-setting`)}>
                  去「仓库与交付设定」关联仓库
                </Button>
              </div>
            </div>
          }
        />
      </Card>
    );
  }

  const mode: 'PLATFORM' | 'LOCAL' | null = (tasks[0]?.mode as any) || null;

  const selectMode = async (m: 'PLATFORM' | 'LOCAL') => {
    try {
      await codeGenApi.create({ requirementId: reqId, mode: m });
      message.success(m === 'PLATFORM' ? codegenModeAToast() : '已选择模式B 本地 Agent 生成（流程阻断，请登记分支）');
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
        {pendingNote}
        {/* 选择之前就要知道模式A 的产出是什么——等选完再提示，用户已经按下去了。 */}
        <CodegenTemplateNotice mode="PLATFORM" />
        <div style={{ marginBottom: 12, fontSize: 12.5 }}>
          <b>本需求涉及仓库：</b>{' '}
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
          {isA && (
            <Tooltip title="模式A 当前提交进仓库的是类骨架模板（空方法体），不是 AI 生成的业务代码。分支推送、MR 创建、commit SHA 都是真实的。">
              <span
                data-testid="codegen-template-badge"
                style={{
                  display: 'inline-flex',
                  alignItems: 'center',
                  height: 20,
                  lineHeight: '18px',
                  padding: '0 8px',
                  borderRadius: 999,
                  border: `1px solid ${token.colorWarning}`,
                  background: '#fff7e6',
                  color: token.colorWarning,
                  fontSize: 12,
                  whiteSpace: 'nowrap',
                  marginInlineStart: 4,
                }}
              >
                {CODEGEN_TEMPLATE_BADGE_TEXT}
              </span>
            </Tooltip>
          )}
          {canRun && (
            <Button size="small" style={{ marginLeft: 'auto' }} onClick={resetMode}>
              重新选择模式
            </Button>
          )}
        </Space>
      </Card>

      {pendingNote}

      {/* 提交结果状态卡：只在「需要用户看一眼」的状态下渲染（见组件内的 interesting 白名单）。
          红线：commitSha 为空时这里不会出现任何成功视觉——判定全在 utils/codegenStatusCopy.ts。 */}
      {tasks.map((t) => (
        <CodegenCommitStatusCard key={`commit-${t.id}`} task={t} onChanged={load} />
      ))}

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
          {/* 事实：当前模式A 提交进仓库的是空方法体模板（后端 SkillMeta=template-local）。
              原文案写「自动完成代码生成…产物直接落 GitLab」，配绿色对勾，用户打开仓库是两个空类。
              口径：分支是真的，里面的代码还是占位模板。文案真值在 utils/codegenTemplate.ts，
              由 scripts/codegen-template-contract.test.mjs 守着位置与措辞。 */}
          <CodegenTemplateNotice mode="PLATFORM" />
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
