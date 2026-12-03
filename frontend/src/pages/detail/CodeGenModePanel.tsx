import React, { useCallback, useEffect, useState } from 'react';
import { Alert, Button, Card, Space, Table, Tag, Tooltip, theme, message } from 'antd';
import { useNavigate } from 'react-router-dom';
import { codeGenApi, MODE_A_STEPS, MODE_B_STEPS } from '../../api/codeGen';
import { statusLabel, verifyColumnLabel } from '../../utils/statusText';
import { repoLinkApi, repoScopeApi } from '../../api/repo';
import ModeRadios from '../../components/ModeRadios';
import ModeStatusBar from '../../components/ModeStatusBar';
import ConflictReportCard from '../../components/ConflictReportCard';
import { usePermission } from '../../stores/auth';
import type { DetailContext } from '../RequirementDetail';
import LocalBranchRegisterPanel from './LocalBranchRegisterPanel';
import GitLabVerifyPanel from './GitLabVerifyPanel';
import CodegenTemplateNotice from './CodegenTemplateNotice';
import CodegenCommitStatusCard from '../../components/CodegenCommitStatusCard';
import PatchBundleDownloadCard from '../../components/PatchBundleDownloadCard';
import FileRetryPanel from '../../components/FileRetryPanel';
import ChangePlanPanel from '../../components/ChangePlanPanel';
import MrReviewNotePanel from '../../components/MrReviewNotePanel';
import { codegenBadgeText, codegenBadgeTooltip, codegenModeAToast, provenanceInputFromTask, resolveCodegenProvenance } from '../../utils/codegenTemplate';
import { aiApi } from '../../api/ai';

/**
 * ⑤代码生成 · 双模式面板（对齐 08 增量 PRD §6.4 / §6.5、07 增量架构 §9.5，原型 V5.0）。
 *
 * <p>前置门禁（PRD §4H.5）：需求涉及仓库清单未确认 → 阻断，不展示模式选择。
 * 已确认则由用户在 <b>平台自动 PLATFORM / 本地 Agent LOCAL</b> 中<b>显式二选一</b>（无默认预选）。</p>
 *
 * <p><b>缺陷 B（展示层，2026-11-25）</b>：⑤ 已经完成（阶段节点 DONE 且已有产物）但涉及仓库为 0 时，
 * 旧实现仍按"无仓库就阻断"出「暂不能进入 ⑤」的告警——而 ⑤ 早就跑完了，同一屏上左轨写着 DONE、
 * 这里写着进不去，两个互斥结论并存。种子数据里 DONE + linkCount=0 是合法组合：r7/r8 走
 * {@code passAllAutoLoopStages()} 把 ⑤~⑧ 跑完，从没经过 ④ 门禁。</p>
 *
 * <p>判据取真实事实 {@code stageCompleted}（由 {@link CodeGenStagePanel} 算出并传入），
 * 与 {@link CommitIdentityPreview} 同一支判据：完成即降级为中性说明，不再拦人。
 * 阻断分支保留给"⑤ 未完成且无仓库"这一种情况。</p>
 */
export default function CodeGenModePanel({ ctx, stageCompleted = false }: { ctx: DetailContext; stageCompleted?: boolean }) {
  const { requirement, reload } = ctx;
  const navigate = useNavigate();
  const reqId = requirement.id;
  const canRun = usePermission('codegen:run');
  const { token } = theme.useToken();

  const [tasks, setTasks] = useState<any[]>([]);
  const [links, setLinks] = useState<any[]>([]);
  const [scope, setScope] = useState<any>(null);
  const [loading, setLoading] = useState(false);
  /**
   * V52：代码产物按人隔离，默认只看自己那份。
   *
   * <p>加这个开关而不是"管理员自动看全部"：悄悄放开等于没隔离，
   * 而且"谁看了全部产物"应该留痕（后端 scope=all 要求 codegen:view-all）。</p>
   */
  const [viewAll, setViewAll] = useState(false);
  const canViewAll = usePermission('codegen:view-all');

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [t, l, s] = await Promise.all([
        codeGenApi.tasksOfRequirement(reqId, viewAll ? 'all' : 'mine').catch(() => null),
        repoLinkApi.listReq(reqId).catch(() => null),
        repoScopeApi.get(reqId).catch(() => null),
      ]);
      setTasks(t?.data?.data || []);
      setLinks(l?.data?.data || []);
      setScope(s?.data?.data || null);
    } finally {
      setLoading(false);
    }
  }, [reqId, viewAll]);

  useEffect(() => {
    load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [reqId, requirement.updatedAt]);

  // ⑤ 产出归属：两级证据，强证据优先。
  //
  // 强证据（逐任务事实）：CodeGenTaskVO.skillRunId → GET /ai/executions/{id} 读那一条留痕的
  //   aiMode / modelName。这是「这条任务当时到底走的哪个模式」，不是现在的配置。
  // 弱证据（阶段兜底）：GET /ai/runtime-status 的 mode + stageSkills[⑤].applied，
  //   只在老任务没有 skillRunId 时用。
  //
  // 两条都必须 silent 请求：404 / 网络失败是常态（老构建、老任务），
  // 不能把页面刷成红色错误提示。失败时按契约降级，不猜任何一种结论。
  const [aiStatus, setAiStatus] = useState<any>(null);
  useEffect(() => {
    let alive = true;
    aiApi.runtimeStatus()
      .then((resp: any) => { if (alive) setAiStatus(resp.data?.data || null); })
      .catch(() => { if (alive) setAiStatus(null); });
    return () => { alive = false; };
  }, [reqId]);

  // 留痕详情：把「有 id 但还没读回来」「读失败」严格区分开——
  // 前者是读取中（PENDING），后者要退到阶段兜底，否则页面永远停在「稍后给出结论」。
  //
  // 用 tasks[0] 是沿用本组件既有约定（下方 mode / status / curIdx 都读它），
  // 但「tasks[0] 是哪一条」已由接口层定死：`api/codeGen.ts` 的 tasksOfRequirement
  // 按最新在前排过序（见 utils/codegenTaskOrder.ts）。所以这里的 tasks[0] 就是
  // 「表格第一行」那条任务——徽标说的任务和表格显示的任务是同一个，
  // basis === 'TASK' 那句「本任务」才名副其实。
  const [execution, setExecution] = useState<any>(null);
  const [executionFailed, setExecutionFailed] = useState(false);
  const currentTask = tasks[0];
  const skillRunId = currentTask?.skillRunId ?? null;
  useEffect(() => {
    let alive = true;
    setExecution(null);
    setExecutionFailed(false);
    if (skillRunId == null) return () => { alive = false; };
    aiApi.execution(Number(skillRunId))
      .then((resp: any) => { if (alive) setExecution(resp.data?.data || null); })
      .catch(() => { if (alive) { setExecution(null); setExecutionFailed(true); } });
    return () => { alive = false; };
  }, [skillRunId]);

  const provenance = resolveCodegenProvenance(
    provenanceInputFromTask(skillRunId, execution, executionFailed, aiStatus),
  );

  // P0#2：阻断只认「涉及仓库为空」，状态真值来自后端 /repo-scope。
  // 「有仓库、待确认」不再拦人（旧实现用 localStorage.confirmed 直接阻断），只做中性提示，
  // 真正拦截由后端 ④ 确认时返回 409 决定。接口失败 → 状态未知，不阻断。
  const linkCount = scope ? Number(scope.linkCount || 0) : links.length;
  const scopeUnknown = !scope;
  // ⑤ 已完成时不再阻断：那时「有没有仓库」只是历史事实，不是进入条件。
  // 判据与 CommitIdentityPreview 同源（阶段节点 DONE + 已有产物），不另算一套。
  const stageDoneNoLink = stageCompleted && !scopeUnknown && linkCount === 0;
  const gateBlocked = !scopeUnknown && linkCount === 0 && !stageCompleted;
  const pendingConfirm = !scopeUnknown && linkCount > 0 && !scope.confirmed;
  const pendingNote = pendingConfirm ? (
    <div style={{ fontSize: 12, color: '#5a6b7f', margin: '8px 0' }}>
      涉及仓库待确认（不阻断操作）。④ 确认时后端会校验人工确认，可先去「交付设定」确认。
    </div>
  ) : null;

  // ⑤ 已完成但涉及仓库为 0：中性灰字说明，不出现「阻断」、不用红色。
  // 措辞对齐 CommitIdentityPreview 的那一段：先说清"已经完成"这个事实，
  // 再说清"如果还要重新发起生成才需要关联仓库"这个前提，用户才知道下一步。
  const stageDoneNoLinkNote = stageDoneNoLink ? (
    <div style={{ fontSize: 12.5, color: '#8a9bb0', lineHeight: 1.8, margin: '8px 0' }}>
      ⑤ 代码生成已完成（阶段节点为 DONE 且已有产物），本次记录里没有关联仓库——这是历史事实，不影响已完成的结果。如需重新发起代码生成，请先去「仓库与交付设定」关联仓库。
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
      const resp: any = await codeGenApi.create({ requirementId: reqId, mode: m });
      // 【P0-1】开关打开时，这一次调用只出了「改动计划」，一个文件都没生成。
      // 此时仍弹"已选择模式A"会让用户以为已经在跑了——而页面上那条任务其实在等人确认。
      // 判据取任务真实状态，不猜配置。
      const planPending = (resp?.data?.data || []).some((t: any) => t?.status === 'PLAN_PENDING');
      if (planPending) {
        message.success('已生成改动计划：请在下方勾选要改的文件并确认，确认后才会真正生成');
      } else {
        message.success(m === 'PLATFORM' ? codegenModeAToast(provenance) : '已选择模式B 本地 Agent 生成（流程阻断，请登记分支）');
      }
    } catch {
      /* 错误提示由全局拦截器统一弹，这里不重复弹 */
    } finally {
      // 【失败也要重取】409 不等于"什么都没发生"：路径C 下平台先生成、产物落库、再因提交身份
      // 阻断而返回 409，那时任务行已经是 FAILED 且带得出补丁包。不刷新的话页面仍停在"还没选模式"，
      // 用户既看不到这条任务、也看不到补丁包入口——看起来像"点了没反应"，库里其实已经有东西了。
      // 需求状态也可能已经变了（进入「代码生成评审中」），所以父级数据一并重取。
      await load();
      reload();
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
        {stageDoneNoLinkNote}
        {/* 选择之前就要知道模式A 的产出是什么——等选完再提示，用户已经按下去了。
            说法按后端运行时状态走：真实 / 演示 / 未确认三种，不写死。 */}
        <CodegenTemplateNotice mode="PLATFORM" provenance={provenance} />
        <div style={{ marginBottom: 12, fontSize: 12.5 }}>
          <b>本需求涉及仓库：</b>{' '}
          {links.map((l: any) => (
            <Tag key={l.id} style={{ fontSize: 11 }}>{l.repoKey || l.repoId}</Tag>
          ))}
        </div>
        <ModeRadios value={null} onChange={(m) => canRun && selectMode(m)} disabled={!canRun} provenance={provenance} />
        {!canRun && (
          <Alert type="warning" showIcon style={{ marginTop: 10 }} message="当前角色无 codegen:run 权限，不可发起代码生成（可查看）。" />
        )}
      </Card>
    );
  }

  const isA = mode === 'PLATFORM';

  // 标识配色按归属走：真实=绿（和「分支推送成功」的绿对得上，不再让人以为代码是假的）、
  // 演示=警示黄；读取中=中性灰（还没出结论，不该报警）、未确认=中性灰（不给颜色暗示，
  // 避免被读成任何一种结论）。
  const badgeTone = provenance.provenance === 'REAL'
    ? { border: '#52c41a', bg: '#f6ffed', fg: '#389e0d' }
    : provenance.provenance === 'DEMO'
      ? { border: token.colorWarning, bg: '#fff7e6', fg: token.colorWarning }
      : { border: '#d9d9d9', bg: '#fafafa', fg: '#8c8c8c' };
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
          {/* 模式与状态的中文/枚举名分流在 ModeStatusBar 里：正文只留中文，
              枚举名进浮层。改回内联会把技术标识重新拼进"状态"这个业务字段，
              由 scripts/visible-copy-contract.test.mjs 钉住。 */}
          <ModeStatusBar isA={isA} status={tasks[0]?.status} />
          {isA && (
            /* 产出归属三态：真实（绿）/ 演示（警示黄）/ 未确认（中性灰）。
               颜色不是装饰——真实态还用警示色，用户就会以为代码有问题。
               文案与 tooltip 真值都在 utils/codegenTemplate.ts，由契约断言守着。 */
            <Tooltip title={codegenBadgeTooltip(provenance)}>
              <span
                data-testid="codegen-template-badge"
                data-provenance={provenance.provenance}
                style={{
                  display: 'inline-flex',
                  alignItems: 'center',
                  height: 20,
                  lineHeight: '18px',
                  padding: '0 8px',
                  borderRadius: 999,
                  border: `1px solid ${badgeTone.border}`,
                  background: badgeTone.bg,
                  color: badgeTone.fg,
                  fontSize: 12,
                  whiteSpace: 'nowrap',
                  marginInlineStart: 4,
                }}
              >
                {codegenBadgeText(provenance)}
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

      {stageDoneNoLinkNote}

      {pendingNote}

      {/* 产物隔离（V52）：默认只显示自己发起的。这句必须写在页面上——
          否则"任务变少了"会被当成数据丢失；管理员要审计时才有必要显式切换。 */}
      <div style={{ display: 'flex', alignItems: 'center', gap: 8, margin: '2px 0 8px', fontSize: 12, color: '#8a9bb0' }}>
        <span>{viewAll ? '当前显示：所有人的代码产物' : '当前只显示：你自己发起的代码产物'}</span>
        {canViewAll && (
          <Button
            size="small"
            type="link"
            style={{ padding: 0 }}
            onClick={() => setViewAll((v) => !v)}
            data-testid="codegen-view-all-toggle"
          >
            {viewAll ? '只看我的' : '查看全部产物'}
          </Button>
        )}
      </div>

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
            { title: '状态', dataIndex: 'status', width: 150, render: (v: string) => <Tag>{statusLabel(v)}</Tag> },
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
            /* 三态：已通过 / 未通过 / —（还没到回查这一步）。
               真机上抓到过「待确认改动计划」（产物零行、分支都没建）却写「未通过」——
               那是把"还没查"说成"查不过"了，和"报告缺失 ≠ 测试没通过"同一条纪律。 */
            {
              title: '回查', dataIndex: 'gitlabVerified', width: 90,
              render: (v: boolean, t: any) => {
                const label = verifyColumnLabel(v, t.status);
                if (label === '已通过') {
                  return <Tag color="green">已通过</Tag>;
                }
                return label === '—' ? <span style={{ color: '#8a9bb0' }}>—</span> : <Tag>未通过</Tag>;
              },
            },
            {
              // 回查结论（V36）：原来只有「未通过」两个字，开发不知道该改什么——
              // 真正的原因（分支不存在 / 凭据无权 / 实际 vs 应为）只活在那次 verify 的响应里。
              // 这里显示落库的结论，长文本用原生 title 给全文，单元格不撑破表格。
              title: '回查结论', dataIndex: 'verifyReason', width: 320, ellipsis: { showTitle: true },
              render: (v: string, t: any) => {
                if (!v) {
                  // null 的含义是「没有结论」，不是「通过」。只有失败态才提示「未记录原因」，
                  // 其余（没回查过的任务）显示「—」，避免把「不知道」渲染成一句结论。
                  return t.status === 'BLOCKED_VERIFY_FAILED'
                    ? <span style={{ color: '#cf1322', fontSize: 12 }}>未记录原因（请重新回查一次）</span>
                    : <span style={{ color: '#8a9bb0' }}>—</span>;
                }
                return (
                  <Tooltip
                    title={
                      <span>
                        {v}
                        {t.verifyAt ? <><br />结论时间：{new Date(t.verifyAt).toLocaleString()}</> : null}
                      </span>
                    }
                  >
                    <span style={{ fontSize: 12 }}>{v}</span>
                  </Tooltip>
                );
              },
            },
          ]}
        />
      </Card>

      {/* P0-2 按文件重做：**在这里挂且只挂一次**。
          不放进 isA / else 两个分支——那样同一屏会出现两块勾选表格（模式A 一块、模式B 一块），
          而"能不能按文件重做"与任务状态机无关，只取决于库里的产物行数
          （后端由 FileLevelRetryService.filesAvailable 统一派生，前端判据也只用清单本身）。
          也不按 task 循环：一次重做的语义是"就在这一任务的产物上就地合并"，
          页面上同时摆 N 个仓库各一块勾选表，人分不清点的是哪一个。
          目标任务沿用本组件既有约定 tasks[0]（已由接口层定死"最新在前"，
          与上方状态条 / 徽标说的是同一条任务）。

          空产物时这里什么都不出（组件内部只留一句说明，不画按钮）：
          纯自动闭环 ④→⑧ 只写 artifact_result，code_gen_file 零行是正常形态。 */}
      {/* P0-1 改动计划：挂在 isA / else 之外，与 FileRetryPanel 同一条理由——
          "有没有计划"只取决于库里的计划行，与模式分支无关；挂进分支就会在模式B 上
          渲染出一块永远为空的计划面板。
          没有计划时组件返回 null（开关关闭 / 模式B / 未出计划都是正常形态），
          所以这里不需要外层再判一次。 */}
      {tasks[0] && <ChangePlanPanel task={tasks[0]} onDone={load} />}

      {/* P0-3 MR 评审意见：与上面两块同一个挂载理由——"有没有评审意见"只取决于库里的
          mr_review_note 行，与模式分支无关（模式B 的任务同样会被人在 MR 上评审）。
          挂进 isA / else 分支就会在另一半模式上永远看不到意见。
          组件内部按权限点 codegen:review-note:read 自行决定是否渲染（无权限返回 null），
          所以这里不需要外层再判一次。 */}
      {tasks[0] && <MrReviewNotePanel task={tasks[0]} onDone={load} />}

      {tasks[0] && <FileRetryPanel task={tasks[0]} onDone={load} />}

      {isA ? (
        <>
          {/* 产出归属按后端运行时状态走（真实 / 演示 / 未确认），不写死任何一种。
              旧文案写「提交的是类骨架模板」，依据是后端 SkillMeta=template-local；
              后端 6bd3e41 之后改成 aiGateway.fileResults 出模型产物并经 adapter 校验，
              那条依据已过期，继续写会把真代码诬告成模板。文案真值在 utils/codegenTemplate.ts，
              由 scripts/codegen-template-contract.test.mjs 守着（两个方向都守）。 */}
          <CodegenTemplateNotice mode="PLATFORM" provenance={provenance} />
          {tasks[0] && <ConflictReportCard reportJson={tasks[0]?.conflictReportJson} />}
          {/* 路径C 形态1 在这里出现——**这一行就是整个功能的可达性**。
              路径C 的真实形状是「模式A 生成 → 身份 fail-closed 阻断（没绑个人凭据）→ 任务 FAILED
              （失败的是平台代 push 那一步，生成本身成功）」，
              这是 PLATFORM 任务，走的就是上面那个 isA 分支；而 LocalBranchRegisterPanel 在 else
              （模式B）分支里。把下载按钮只放在那个面板里，等于在它唯一该出现的场景里不渲染。
              判据用 patchBundleAvailable（后端按 code_gen_file 有没有行算），不用 mode、不用 status：
              BLOCKED 在模式A 的身份阻断和模式B 的阻断上同名不同义，按状态猜必然有一边是错的；
              V42 之前的老任务没有产物，画出来就是一个"点了一定 409"的按钮。 */}
          {tasks.map((t) => t.patchBundleAvailable && (
            <PatchBundleDownloadCard key={`bundle-${t.id}`} task={t} />
          ))}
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
