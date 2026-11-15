import React, { useCallback, useEffect, useState } from 'react';
import {
  Alert, Button, Card, Descriptions, Form, Input, Modal, Select, Space, Table, Tag, Tooltip, message,
} from 'antd';
import { ArrowLeftOutlined, LockOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { useNavigate, useParams } from 'react-router-dom';
import { requirementApi } from '../api';
import { crossRepoApi, identityApi, repoApi, repoLinkApi, repoScopeApi } from '../api/repo';
import { formatTime } from '../api/reject';
import { codeGenApi } from '../api/codeGen';
import RepoLinkPanel from './detail/RepoLinkPanel';
import { blockingTitleOf, isAllCredentialBlocked } from './detail/CommitIdentityPreview';
import RepoQuickLinkDrawer from '../components/RepoQuickLinkDrawer';
import RepoSelect from '../components/RepoSelect';
import { LeaderSourceTag, ReadonlyHint, SectionHead } from '../components/LinkSourceTag';
import { usePermission, useAuthStore } from '../stores/auth';
import { RepoProviderTag } from '../components/RepoTag';
import { providerMapOf } from '../utils/repoProvider';
import {
  confirmDeliveryContract, getDeliveryContract, getXrepoStrategy, resetDeliveryContract, setXrepoStrategy,
} from '../utils/delivery';

const DEP_TYPES = [
  { value: 'API_CONTRACT', label: '接口契约 API_CONTRACT' },
  { value: 'FIELD_SYNC', label: '字段同步 FIELD_SYNC' },
  { value: 'SCHEMA', label: '数据库结构 SCHEMA' },
  { value: 'OTHER', label: '其他 OTHER' },
];

const DEP_STATUS_COLOR: Record<string, string> = { PENDING: 'orange', SYNCED: 'green', IGNORED: 'default' };

/**
 * 阻断引导句 · <b>凭据类</b>（{@code CREDENTIAL_MISSING} / {@code CREDENTIAL_INVALID}）。
 *
 * <p>此时身份已解析成功，缺的只是个人凭据 —— 唯一正确的去处是「个人中心 · 我的 Git 凭据」绑 PAT/OAuth，
 * <b>绝不能</b>引导去「仓库管理」指定牵头人（牵头人已经有了，去了也白跑）。</p>
 */
const BLOCK_GUIDE_CREDENTIAL =
  '请牵头人到「个人中心 · 我的 Git 凭据」绑定 PAT/OAuth（scope 含 write_repository），绑定后点「刷新」重试。';

/**
 * 阻断引导句 · <b>身份类</b>（{@code NOT_MAINTAINED} / {@code MISMATCH} / 混合场景）。
 *
 * <p>牵头人三级皆空 → 去「仓库管理」指定仓库级牵头人；gitName/gitEmail 未维护、邮箱域不在白名单、
 * {@code gitEmailVerified=false} → 去「用户管理」补 Git 身份并过域校验。</p>
 */
const BLOCK_GUIDE_IDENTITY =
  '请到「仓库管理」指定仓库级牵头人，或到「用户管理」为牵头人维护 gitName/gitEmail（通过邮箱域校验）。';

/**
 * 红色阻断框的<b>引导句</b>：按 {@code checkResult} 分流到正确的自助入口。
 *
 * <p>判定复用 {@link isAllCredentialBlocked}（与红色标题 {@link blockingTitleOf} 同源）：
 * 全部凭据类 → 指向「我的 Git 凭据」；只要混入一条身份类（或 {@code null}）→ 指向「仓库管理」/「用户管理」。
 * 混合场景取「身份未维护」优先：先补身份，才有凭据可绑，顺序不可反。</p>
 *
 * @param blockedRepos 该需求被阻断的仓库行（含 {@code checkResult}）
 */
function blockingGuideOf(blockedRepos: ReadonlyArray<{ checkResult?: string | null }>): string {
  if (blockedRepos.length > 0 && isAllCredentialBlocked(blockedRepos)) {
    return BLOCK_GUIDE_CREDENTIAL;
  }
  return BLOCK_GUIDE_IDENTITY;
}

/**
 * 仓库与交付设定（需求级「交付契约」· 独立页面，PRD §6.8.1）。
 *
 * 三分区：① 涉及仓库 ② 提交身份 ③ 跨仓库变更协调。
 * 状态机：初期设定（可编辑）→ 确认（只读）→「重新设定」二次确认 + 变更原因留痕 → 再确认。
 */
export default function DeliverySetting() {
  const { id } = useParams();
  const reqId = Number(id);
  const navigate = useNavigate();
  const user = useAuthStore((s) => s.user);
  const canRun = usePermission('codegen:run');
  const canConfirm = usePermission('repo:link-confirm');

  const [req, setReq] = useState<any>(null);
  const [contract, setContract] = useState(getDeliveryContract(reqId));
  const [preview, setPreview] = useState<any>({ repos: [] });
  const [deps, setDeps] = useState<any[]>([]);
  const [strategy, setStrategy] = useState<'STRICT' | 'INDEPENDENT'>(getXrepoStrategy(reqId));
  const [resetOpen, setResetOpen] = useState(false);
  const [resetReason, setResetReason] = useState('');
  const [depOpen, setDepOpen] = useState(false);
  const [depFrom, setDepFrom] = useState<number | undefined>();
  const [depTo, setDepTo] = useState<number | undefined>();
  const [depForm] = Form.useForm();

  // P0#2/B1：只读与否以**后端门禁真值**为准（/repo-scope，含最近确认留痕）
  const [backendScope, setBackendScope] = useState<{
    known: boolean;
    confirmed: boolean;
    linkCount: number;
    manuallyConfirmed: boolean;
    confirmedAt: string | null;
    confirmedByName: string | null;
  }>({
    known: false, confirmed: false, linkCount: 0, manuallyConfirmed: false, confirmedAt: null, confirmedByName: null,
  });
  const [reqLinks, setReqLinks] = useState<any[]>([]);
  const [repoDrawerOpen, setRepoDrawerOpen] = useState(false);
  // B2：代码生成运行模式（只认后端任务返回的 PLATFORM/LOCAL，不硬编码）
  const [codegenMode, setCodegenMode] = useState<string | null>(null);
  /**
   * repoId → 平台信息。
   *
   * <p>「涉及仓库」(RepoLinkVO) 与「提交身份」(RepoIdentityPreviewVO) 两个后端 VO 都<b>不含</b>
   * provider 字段，取它们的接口拿不到平台。而本页在有 {@code repo:manage} 时空闲地调一次
   * {@code GET /repos}（同样的权限口径，无权限直接 403 静默跳过），按 repoId 建表补上。
   * 本页正是「选错平台整套交付动作都会失败」的地方，所以这里值得多一次请求。</p>
   */
  const [repoProviders, setRepoProviders] = useState<Record<number, { provider?: string; providerLabel?: string }>>({});
  const canManageRepo = usePermission('repo:manage');

  const readOnly = backendScope.known ? backendScope.confirmed : contract.confirmed;
  const linkCount = backendScope.known ? backendScope.linkCount : reqLinks.length;
  const aiLinkCount = reqLinks.filter((l) => l.source === 'AI' && !l.humanOverridden).length;
  // 「已自动确认」第二行只在能取到真实审计（操作人 + 时间）时显示
  const autoConfirmAuditKnown = !!backendScope.confirmedByName && !!backendScope.confirmedAt;

  const load = useCallback(async () => {
    const [r, p, d, s, l, t] = await Promise.all([
      requirementApi.detail(reqId).catch(() => null),
      identityApi.commitIdentityPreview(reqId, true).catch(() => null),
      crossRepoApi.dependencies(reqId).catch(() => null),
      repoScopeApi.get(reqId).catch(() => null),
      repoLinkApi.listReq(reqId).catch(() => null),
      codeGenApi.tasksOfRequirement(reqId).catch(() => null),
    ]);
    setReq(r?.data?.data || null);
    setPreview(p?.data?.data || { repos: [] });
    setDeps(d?.data?.data || []);
    setReqLinks(l?.data?.data || []);
    setCodegenMode((t?.data?.data || [])[0]?.mode || null);
    setContract(getDeliveryContract(reqId));
    // 平台补充表：无 repo:manage 时不发这个请求（会 403），本页照常工作，只是不显示平台。
    if (canManageRepo) {
      const reposResp = await repoApi.list().catch(() => null);
      setRepoProviders(providerMapOf(reposResp?.data?.data));
    }
    const scope: any = s?.data?.data;
    setBackendScope(scope
      ? {
          known: true,
          confirmed: !!scope.confirmed,
          linkCount: Number(scope.linkCount || 0),
          manuallyConfirmed: !!scope.manuallyConfirmed,
          confirmedAt: scope.confirmedAt ?? null,
          confirmedByName: scope.confirmedByName ?? null,
        }
      : {
          known: false, confirmed: false, linkCount: 0, manuallyConfirmed: false, confirmedAt: null, confirmedByName: null,
        });
  }, [reqId, canManageRepo]);

  useEffect(() => {
    load().catch(() => undefined);
  }, [load]);

  const refreshStatusBeforeConfirm = async (): Promise<{ ok: boolean; repoCount: number; lowOnly: boolean }> => {
    const linksResp = await repoLinkApi.listReq(reqId);
    const links = linksResp.data.data || [];
    const lowOnly = links.length > 0 && links.every((l: any) => l.confidence != null && Number(l.confidence) < 0.5);
    return { ok: links.length > 0, repoCount: links.length, lowOnly };
  };

  const doConfirm = async () => {
    const { ok, lowOnly } = await refreshStatusBeforeConfirm();
    if (!ok) {
      message.warning('请先添加至少一个涉及仓库再确认交付设定');
      return;
    }
    if (lowOnly) {
      message.warning('所有关联置信度低于阈值，仅作建议；请人工补充后再确认');
      return;
    }
    // 后端人工卡点：确认需求涉及仓库清单（写审计留痕）
    await repoLinkApi.confirmReq(reqId);
    confirmDeliveryContract(reqId);
    setContract(getDeliveryContract(reqId));
    message.success('交付设定已确认（涉及仓库 / 提交身份 / 跨仓库协调）· 页面转只读');
  };

  const doReset = () => {
    if (!resetReason.trim()) {
      message.warning('请填写变更原因（仅记录在本机，便于你回看）');
      return;
    }
    resetDeliveryContract(reqId, resetReason.trim(), user?.name);
    setContract(getDeliveryContract(reqId));
    setResetOpen(false);
    setResetReason('');
    // 这里原来说的是「（留痕：<原因>）」——那是一句**合规断言**，而这个动作并不成立它：
    // `resetDeliveryContract`（`src/utils/delivery.ts:50-59`）只写 localStorage，
    // 后端 `controller/` 下没有任何 delivery/reset 端点、审计动作表里也没有对应项。
    // 换句话说，解除的是**本机那个只读标记**，`RepoScope` 的确认状态后端一个字都没改。
    //
    // 银行场景里「已留痕」比「留痕失败」更危险：前者会让人停止自己留痕。
    // 所以改成如实描述；真要做合规留痕，得先让 ④ 门禁只认后端 `RepoScope`
    // （也就是让「解除只读」变成一次后端状态流转），那是另一笔，不是改文案能替代的。
    // 判据见 `scripts/delivery-copy-contract.test.mjs`：声称留痕 ⟺ 真的调了后端。
    message.success(
      `已解除只读，可重新设定交付契约（仅本机生效；变更原因已记录在本机，未写入后端审计）`,
    );
  };

  const changeStrategy = (v: 'STRICT' | 'INDEPENDENT') => {
    setXrepoStrategy(reqId, v);
    setStrategy(v);
    // 原先是 `message.success('统一提交策略 = 严格（…任一未就绪则整体阻断）')`——
    // 那句话在描述一个**没有发生过**的事实：这个值只写进了 localStorage
    // （`frontend/src/utils/delivery.ts:73-82` 的 `setItem`），后端一次都没收到。
    //
    // 证据链：`grep -rn "cross-repo-submit|crossRepoSubmit" frontend/src` = 0，
    // 即前端从未调用过 `POST /requirements/{id}/code-gen/cross-repo-submit`；
    // 而门禁预览走的是 `CrossRepoCoordinator.java:197` 那个单参重载（传 null），
    // 所以就算将来接上提交，**预览用的仍是默认 STRICT，不是用户选的这个值**。
    //
    // 用户在这里做的选择会决定「自己会不会被阻断」，toast 还逐字念了后果——
    // 这是今天唯一一处「决策没生效却报成功」的地方，其余缺陷都只是显示不对。
    // 所以先把它降级成诚实提示：**说清这个值到不了后端、会丢**。
    // 真接上 `cross-repo-submit`（并让预览吃到同一个值）是另一笔，需要落库，
    // 不能用 localStorage —— 预览与提交在时间上分开，只有落库才能让两者同源。
    message.warning(
      `${v === 'STRICT' ? '严格' : '独立'}：本次选择仅保存在本地，`
      + '不会随需求提交到后端；刷新或换设备后需重选',
    );
  };

  const addDependency = async (values: any) => {
    if (!depFrom || !depTo) {
      message.warning('请选择来源仓库与目标仓库');
      return;
    }
    if (depFrom === depTo) {
      message.warning('来源仓库与目标仓库不能相同');
      return;
    }
    await crossRepoApi.addDependency(reqId, {
      fromRepoId: depFrom,
      toRepoId: depTo,
      type: values.type || 'API_CONTRACT',
      description: values.description,
      contractRef: values.contractRef,
    });
    message.success('已登记跨仓库变更依赖');
    setDepOpen(false);
    setDepFrom(undefined);
    setDepTo(undefined);
    depForm.resetFields();
    load();
  };

  const repoRows: any[] = preview.repos || [];
  const blockedRepos = repoRows.filter((r) => r.blocked);
  // B2：预警分级只认后端 gitlabMock（代码生成运行模式），缺失时中性「模式未知」，不硬编码红色
  const gitlabMock: boolean | undefined = preview?.gitlabMock;
  const mockSoft = gitlabMock === true && codegenMode !== 'LOCAL';
  const leaderNames = Array.from(
    new Set(repoRows.filter((r) => !r.blocked && r.leaderName).map((r) => r.leaderName)),
  );
  const xrepoGroupId = `XRG-REQ-${reqId}`;

  return (
    <div>
      <div className="page-card" style={{ marginBottom: 12 }}>
        <Space align="center" style={{ width: '100%', justifyContent: 'space-between' }}>
          <Space align="center">
            <Button icon={<ArrowLeftOutlined />} type="text" onClick={() => navigate(`/requirements/${reqId}`)}>
              返回需求详情
            </Button>
            <span className="page-title" style={{ margin: 0 }}>
              仓库与交付设定{req ? ` · ${req.title}（${req.code || reqId}）` : ''}
            </span>
          </Space>
          {readOnly ? (
            <Tag color="green"><span className="dot" />已确认 · 只读</Tag>
          ) : linkCount === 0 ? (
            <Tag><span className="dot" />未关联仓库 · 可编辑</Tag>
          ) : (
            <Tag><span className="dot" />待确认 · 可编辑</Tag>
          )}
        </Space>
      </div>

      {/* 状态横幅（S0 未关联 / S1 待确认 / S2 已确认） */}
      {readOnly ? (
        <ReadonlyHint>
          <b>交付契约已确认（只读展示）。</b>
          {backendScope.known && (
            <div style={{ marginTop: 4 }}>
              已自动确认（人工指定即视为确认）
              {autoConfirmAuditKnown && (
                <div style={{ fontSize: 11.5, color: 'var(--aird-text-tertiary)' }}>
                  关联人：{backendScope.confirmedByName} · 时间：{formatTime(backendScope.confirmedAt)}
                </div>
              )}
            </div>
          )}
          本页为需求初期一次性设定的「交付契约」（涉及仓库 / 提交身份 / 跨仓库协调），低频变更；
          如需修改请点击下方「重新设定」（需二次确认并留痕）。
        </ReadonlyHint>
      ) : linkCount === 0 ? (
        <div className="deliv-readonly draft">
          <LockOutlined />
          <div style={{ marginLeft: 8 }}>
            <b>尚未关联涉及仓库。</b> 请先在 ① 涉及仓库 区关联至少 1 个仓库，再确认交付设定。
            <div style={{ marginTop: 8 }}>
              <Button size="small" type="primary" onClick={() => setRepoDrawerOpen(true)}>关联仓库</Button>
            </div>
          </div>
        </div>
      ) : (
        <div className="deliv-readonly draft">
          <LockOutlined />
          <div style={{ marginLeft: 8 }}>
            <b>交付契约待确认（可编辑）。</b>
            核对下方 ①②③ 三个分区后可点「确认交付设定」，确认后本页转只读并留痕；未人工确认时 ④ 确认可能被服务端校验拦下。
            {aiLinkCount > 0 && !backendScope.manuallyConfirmed && (
              <div style={{ marginTop: 8 }}>
                <span>待人工确认（AI 推测 {aiLinkCount} 个）</span>
                <Button size="small" style={{ marginLeft: 8 }} onClick={() => setRepoDrawerOpen(true)}>确认这些仓库</Button>
              </div>
            )}
          </div>
        </div>
      )}

      {/* 概览 */}
      <Card size="small" style={{ marginTop: 12 }}>
        <Space size={24} wrap style={{ fontSize: 13 }}>
          <span>需求：<b>{req?.title || '-'}</b></span>
          <span>涉及仓库：<b>{repoRows.length}</b> 个</span>
          <span>跨仓库依赖：<b>{deps.length}</b> 处</span>
          <span>提交身份链：<b>故事级 → 仓库级 → 需求级</b></span>
        </Space>
      </Card>

      {/* ① 涉及仓库 */}
      <SectionHead no="1" title="涉及仓库" sub="仓库清单 · AI 推测来源与置信度 · 人工指定入口 · 关联依据 · 确认状态" />
      <RepoLinkPanel
        requirementId={reqId}
        readOnly={readOnly}
        onChanged={load}
        repoProviders={repoProviders}
      />

      {/* ② 提交身份 */}
      <SectionHead no="2" title="提交身份" sub="牵头人解析结果（故事级 → 仓库级 → 需求级）· Git 身份（姓名/邮箱）· 凭据绑定状态" />
      <div data-testid="delivery-identity-zone">
      <Card size="small" style={{ marginBottom: 12 }}>
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 10 }}
          message={
            <span>
              <b>牵头人个人凭据绑定状态：</b>
              {leaderNames.length
                ? leaderNames.map((n) => {
                    const row = repoRows.find((r) => r.leaderName === n);
                    const bound = !!row?.credentialBound;
                    return (
                      <span key={n} style={{ marginRight: 16, whiteSpace: 'nowrap' }}>
                        {n}：{bound ? <span style={{ color: '#12a150' }}>✅ 已绑定个人凭据</span> : <span style={{ color: 'var(--aird-error)' }}>❌ 未绑定</span>}
                      </span>
                    );
                  })
                : <span style={{ color: 'var(--aird-text-tertiary)' }}>暂无牵头人</span>}
              <br />
              <span style={{ fontSize: 11.5, color: 'var(--aird-text-tertiary)' }}>
                提交身份主路径 = 牵头人本人凭据 push（push 账号 = author = committer = 牵头人本人）。请牵头人到「个人中心 · 我的 Git 凭据」自助绑定。
              </span>
            </span>
          }
        />
        {blockedRepos.length > 0 && (
          mockSoft ? (
            <Alert
              type="info"
              showIcon
              style={{ marginBottom: 10 }}
              message="Mock 演示模式：提交身份未就绪不会真正阻断代码生成"
              description={
                <span>
                  {blockedRepos.map((r) => (
                    <span key={r.repoId}>
                      • <b>{r.repoName}</b>：{r.blockReason || '该仓库未指定牵头人'}
                      {r.leaderSource === 'NONE' ? '（三级皆空：故事级/仓库级/需求级均无牵头人）' : ''}
                      <br />
                    </span>
                  ))}
                  接入真实 GitLab 后将按此规则阻断；演示环境可继续。
                </span>
              }
            />
          ) : gitlabMock === undefined ? (
            <Alert
              type="info"
              showIcon
              style={{ marginBottom: 10 }}
              message="运行模式未知（接口未返回 gitlabMock）"
              description={
                <span>
                  {blockedRepos.map((r) => (
                    <span key={r.repoId}>
                      • <b>{r.repoName}</b>：{r.blockReason || '该仓库未指定牵头人'}
                      <br />
                    </span>
                  ))}
                  当前无法确认是否为 Mock 环境，以下仅作明细展示；接入真实 GitLab 前请人工核对。
                </span>
              }
            />
          ) : (
            <Alert
              type="error"
              showIcon
              style={{ marginBottom: 10 }}
              message={
                <span>
                  <b>{codegenMode === 'LOCAL' ? '本地 Agent 模式（LOCAL）：' : ''}{blockingTitleOf(blockedRepos)}：</b>
                  <br />
                  {blockedRepos.map((r) => (
                    <span key={r.repoId}>
                      • <b>{r.repoName}</b>：{r.blockReason || '该仓库未指定牵头人'}
                      {r.leaderSource === 'NONE' ? '（三级皆空：故事级/仓库级/需求级均无牵头人）' : ''}
                      <br />
                    </span>
                  ))}
                  {blockingGuideOf(blockedRepos)}
                </span>
              }
            />
          )
        )}
        <Table
          rowKey="repoId"
          size="small"
          pagination={false}
          dataSource={repoRows}
          scroll={{ x: 'max-content' }}
          locale={{ emptyText: '本需求暂无涉及仓库，请先在 ① 涉及仓库 区确认仓库清单' }}
          rowClassName={(r: any) => (r.blocked ? 'ant-table-row-error' : '')}
          columns={[
            {
              title: '仓库', width: 220,
              render: (_: any, r: any) => {
                // 平台来自按 repoId 建的补充表（本 VO 不含 provider）；拿不到就不显示，不推测。
                const p = repoProviders[r.repoId];
                return (
                  <Space size={6} wrap>
                    <b>{r.repoName}</b>
                    {r.repoKey && <code style={{ fontSize: 11 }}>{r.repoKey}</code>}
                    {p?.provider && <RepoProviderTag provider={p.provider} label={p.providerLabel} />}
                  </Space>
                );
              },
            },
            {
              title: '牵头人（解析来源）', width: 260,
              render: (_: any, r: any) => (
                <Space size={6} wrap>
                  <span>{r.leaderName || r.authorName || '—'}</span>
                  <LeaderSourceTag source={r.leaderSource} />
                </Space>
              ),
            },
            {
              title: 'Git 身份（author = committer）', width: 340,
              ellipsis: { showTitle: true },
              render: (_: any, r: any) =>
                r.blocked ? (
                  mockSoft ? (
                    <span style={{ color: 'var(--aird-text-secondary)' }}>
                      未就绪（Mock 演示环境不阻断）：{r.leaderSource === 'NONE' ? '未指定牵头人（三级皆空）' : '牵头人未维护 Git 身份'}
                    </span>
                  ) : (
                    <span style={{ color: 'var(--aird-error)' }}>⛔ {r.leaderSource === 'NONE' ? '未指定牵头人（三级皆空）' : '牵头人未维护 Git 身份'}</span>
                  )
                ) : (
                  <span>
                    <code style={{ fontSize: 12 }}>
                      {r.authorName || r.leaderName} &lt;{r.authorEmail || '未维护'}&gt;
                    </code>
                    {r.domain && <Tag style={{ marginLeft: 6 }}>{r.domain}</Tag>}
                    {r.checkResult === 'OK' ? (
                      <Tag color="green" style={{ marginLeft: 6 }}>✓ 域校验通过</Tag>
                    ) : r.checkResult ? (
                      <Tag color="red" style={{ marginLeft: 6 }}>✗ 域校验未通过</Tag>
                    ) : null}
                  </span>
                ),
            },
            {
              title: '采用路径 / 凭据', width: 200,
              render: (_: any, r: any) => (
                <Space size={4} wrap>
                  {r.pathLabel && <Tag>{r.pathLabel}</Tag>}
                  {r.credentialBound ? <Tag color="green">个人凭据已绑定</Tag> : <Tag color="orange">未绑定个人凭据</Tag>}
                  {r.injectedByPlatform && <Tag color="blue">平台注入</Tag>}
                </Space>
              ),
            },
          ]}
        />
      </Card>
      </div>

      {/* ③ 跨仓库变更协调 */}
      <SectionHead no="3" title="跨仓库变更协调" sub="跨仓库依赖关系 · 统一提交策略 · 放行门槛" />
      <Card
        size="small"
        style={{ marginBottom: 12 }}
        title={<Space>统一提交策略（未接后端 · 仅本机记忆）<Tag color="default">{strategy === 'STRICT' ? '严格 STRICT' : '独立 INDEPENDENT'}</Tag></Space>}
      >
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 16 }}>
          <div>
            <div style={{ fontSize: 12, color: '#5d7894', marginBottom: 4 }}>提交策略</div>
            <Select
              style={{ width: '100%' }}
              value={strategy}
              disabled={readOnly}
              onChange={(v) => changeStrategy(v)}
              options={[
                { value: 'STRICT', label: '严格（统一提交组内全部仓库齐步提交，任一未就绪则整体阻断）' },
                { value: 'INDEPENDENT', label: '独立（各仓库独立提交，仅登记依赖关系，不强制齐步）' },
              ]}
            />
          </div>
          <div>
            <div style={{ fontSize: 12, color: '#5d7894', marginBottom: 4 }}>放行门槛</div>
            <span style={{ fontSize: 12, color: 'var(--aird-text-tertiary)' }}>
              {strategy === 'STRICT'
                ? '严格：跨仓库依赖全部 SYNCED + 统一提交组内全部仓库 MR 均 approve 认领，方可放行'
                : '独立：各仓库 MR 均 approve 认领即可，不要求依赖先同步'}
            </span>
          </div>
        </div>
        <Alert
          type="info"
          showIcon
          style={{ marginTop: 12 }}
          message={
            <span>
              <b>统一提交组：</b><code>{xrepoGroupId}</code>　同一需求的跨仓库变更成为「一组」，MR 描述自动关联相关仓库与相关 MR。
            </span>
          }
        />
      </Card>

      <Card
        size="small"
        style={{ marginBottom: 12 }}
        title="跨仓库变更依赖（RepoChangeDependency）"
        extra={
          !readOnly && (
            <Button size="small" type="primary" icon={<PlusOutlined />} disabled={!canRun} onClick={() => setDepOpen(true)}>
              登记依赖
            </Button>
          )
        }
      >
        <Table
          rowKey="id"
          size="small"
          pagination={false}
          dataSource={deps}
          scroll={{ x: 'max-content' }}
          locale={{ emptyText: '本需求为单仓库，无跨仓库变更依赖。' }}
          columns={[
            {
              title: '依赖流向', width: 260,
              render: (_: any, d: any) => (
                <span>
                  <code>{d.fromRepoKey || d.fromRepoId}</code> → <code>{d.toRepoKey || d.toRepoId}</code>
                </span>
              ),
            },
            { title: '类型', dataIndex: 'typeLabel', width: 120, render: (v: string, d: any) => <Tag>{v || d.type}</Tag> },
            {
              title: '说明 / 契约引用', width: 320,
              ellipsis: { showTitle: true },
              render: (_: any, d: any) => (
                <div>
                  <div style={{ fontSize: 12 }}>{d.description || '—'}</div>
                  {d.contractRef && <code style={{ fontSize: 11, color: 'var(--aird-text-tertiary)' }}>{d.contractRef}</code>}
                </div>
              ),
            },
            {
              title: '状态', width: 130,
              render: (_: any, d: any) => (
                <Tag color={DEP_STATUS_COLOR[d.status] || 'default'}>{d.statusLabel || d.status}</Tag>
              ),
            },
            {
              title: '操作', width: 140,
              render: (_: any, d: any) =>
                readOnly || d.status === 'SYNCED' ? (
                  <span style={{ fontSize: 12, color: 'var(--aird-text-tertiary)' }}>{d.status === 'SYNCED' ? '已同步' : '只读'}</span>
                ) : (
                  <Tooltip title="标记依赖已同步（目标态 SYNCED）">
                    <Button
                      type="link" size="small" disabled={!canRun}
                      onClick={async () => {
                        await crossRepoApi.updateStatus(d.id, 'SYNCED');
                        message.success('依赖状态已更新为 SYNCED');
                        load();
                      }}
                    >
                      标记已同步
                    </Button>
                  </Tooltip>
                ),
            },
          ]}
        />
      </Card>

      {/* 变更留痕 */}
      {contract.lastResetReason && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <span>
              <b>最近一次「重新设定」留痕：</b>
              操作人 {contract.lastResetBy || '—'} · 时间 {contract.lastResetAt || '—'} · 原因：{contract.lastResetReason}
            </span>
          }
        />
      )}

      {/* 底部操作 */}
      <Card size="small">
        <Space style={{ width: '100%', justifyContent: 'flex-end' }} wrap>
          <span style={{ marginRight: 'auto', fontSize: 12, color: 'var(--aird-text-tertiary)' }}>
            {readOnly
              ? '交付契约已确认 · 变更需点「重新设定」并二次确认'
              : '确认后本页转只读；后续变更需「重新设定」并二次确认'}
          </span>
          <Button onClick={() => navigate(`/requirements/${reqId}`)}>返回需求详情</Button>
          <Button icon={<ReloadOutlined />} onClick={() => load().then(() => message.success('已刷新'))}>刷新</Button>
          {readOnly ? (
            <Button danger onClick={() => setResetOpen(true)}>重新设定</Button>
          ) : (
            <Button type="primary" disabled={!canConfirm} onClick={doConfirm}>确认交付设定</Button>
          )}
        </Space>
        {!canConfirm && !readOnly && (
          <div style={{ textAlign: 'right', fontSize: 12, color: '#c88a1a', marginTop: 6 }}>
            需权限点 repo:link-confirm 方可确认交付设定
          </div>
        )}
      </Card>

      {/* 重新设定二次确认 */}
      <Modal
        title="重新设定交付契约 · 二次确认"
        open={resetOpen}
        onCancel={() => setResetOpen(false)}
        onOk={doReset}
        okText="确认重新设定"
        destroyOnClose
      >
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <span>
              <b>重新设定将解除只读：</b>「仓库与交付设定」是需求初期一次性设定的<b>交付契约</b>
              （涉及仓库 / 提交身份 / 跨仓库协调），低频变更。重新设定后需再次「确认交付设定」，并记录
              <b>变更留痕</b>（操作人 + 时间 + 原因）。
            </span>
          }
        />
        <Form layout="vertical">
          <Form.Item label="变更原因" required>
            <Input.TextArea
              rows={3}
              value={resetReason}
              onChange={(e) => setResetReason(e.target.value)}
              placeholder="如：新增「对账批处理」仓库，需补充跨仓库依赖"
            />
          </Form.Item>
        </Form>
      </Modal>

      {/* 登记跨仓库依赖 */}
      <Modal
        title="登记跨仓库变更依赖"
        open={depOpen}
        onCancel={() => setDepOpen(false)}
        onOk={() => depForm.submit()}
        destroyOnClose
      >
        <Form form={depForm} layout="vertical" onFinish={addDependency} initialValues={{ type: 'API_CONTRACT' }}>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 12 }}>
            <Form.Item label="来源仓库 fromRepoId" required>
              <RepoSelect value={depFrom} onChange={(v) => setDepFrom(v)} style={{ width: '100%' }} repoProviders={repoProviders} />
            </Form.Item>
            <Form.Item label="目标仓库 toRepoId" required>
              <RepoSelect value={depTo} onChange={(v) => setDepTo(v)} style={{ width: '100%' }} repoProviders={repoProviders} />
            </Form.Item>
          </div>
          <Form.Item name="type" label="依赖类型">
            <Select options={DEP_TYPES} />
          </Form.Item>
          <Form.Item name="description" label="说明">
            <Input.TextArea rows={2} placeholder="如：后端新增汇款报文接口字段 → 前端需同步表单与校验" />
          </Form.Item>
          <Form.Item name="contractRef" label="契约引用 contractRef">
            <Input placeholder="如：POST /api/v1/remit/convert" />
          </Form.Item>
        </Form>
      </Modal>
      {/* B1：① 区「关联仓库 / 确认这些仓库」抽屉（不离开本页） */}
      <RepoQuickLinkDrawer
        open={repoDrawerOpen}
        requirementId={reqId}
        scope={backendScope.known ? backendScope : null}
        onClose={() => setRepoDrawerOpen(false)}
        onLinked={load}
        repoProviders={repoProviders}
      />
    </div>
  );
}
