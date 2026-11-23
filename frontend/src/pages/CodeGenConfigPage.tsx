import React, { useCallback, useEffect, useState } from 'react';
import {
  Alert, Button, Card, Form, Input, InputNumber, Popconfirm, Radio, Select, Space, Switch, Tag, message,
} from 'antd';
import { ThunderboltOutlined, WarningOutlined } from '@ant-design/icons';
import { codeGenApi } from '../api/codeGen';
import { credentialApi } from '../api/credential';
import { claimApi, REMIND_CHANNEL_OPTIONS } from '../api/claim';
import { usePermission } from '../stores/auth';
import { useNavigate } from 'react-router-dom';
import {
  ConcurrencyCard, GitIdentityPolicyCard, InfrastructureCard, PLATFORM_CONFIG_READONLY_NOTICE,
  RepoIndexCard,
  VectorRetrievalCard, WebhookCard, usePlatformConfig,
} from '../components/PlatformConfigCards';
import { GitEmailDomainEditor } from '../components/GitEmailDomainEditor';

type PathKey = 'A' | 'B' | 'C';
const PATH_TO_ENUM: Record<PathKey, string> = { A: 'AUTO_PATH_A', B: 'FORCE_B', C: 'FORCE_C' };
const ENUM_TO_PATH: Record<string, PathKey> = { AUTO_PATH_A: 'A', FORCE_B: 'B', FORCE_C: 'C' };

/** CodeGenConfigPage 入参。 */
export interface CodeGenConfigPageProps {
  /**
   * 嵌入模式：作为「系统管理 → 代码生成配置」页签的子内容渲染时置 true。
   *
   * <p>嵌入模式**不再渲染**自身的页面外壳（`page-card` + 页面大标题 + 副标题），
   * 避免在页签里再套一层白卡片与重复标题；卡片内容与独立路由完全一致。
   * 默认 false，保持 `/codegen-config` 独立路由行为不变。</p>
   */
  embedded?: boolean;
}

/**
 * 代码生成配置页（路由 /codegen-config，仅 system:config 可见）。
 *
 * <p>对齐 07 增量架构 §9.7 / §21.6 接口 44 / 69，08 增量 PRD §6.8.4，原型 V5.0。
 * 提交身份路径 A/B/C（默认 A）、并发/GitLab 连接（敏感项掩码）/embedding/检索模式/多仓库策略/
 * 回退节点/重试次数、认领/催办配置、凭据加密配置、以及敏感开关
 * <code>allow-service-account-impersonation</code>（默认 false，开启须填授权引用，否则后端 400）。</p>
 *
 * <p>卡片顺序与原型「系统管理 → 代码生成配置」页签一致：基础设施接入 → 并发控制 →
 * GitLab 连接（资源与 GitLab 连接）→ Webhook 配置 → 向量检索 → 仓库索引策略 →
 * 提交身份与认领配置 → 提交身份路径 → 敏感开关 → 认领 / 催办配置 → 凭据加密配置。</p>
 */
export default function CodeGenConfigPage({ embedded = false }: CodeGenConfigPageProps) {
  const canConfig = usePermission('system:config');
  const navigate = useNavigate();
  // 5 张只读配置卡：模块级缓存，页签反复切换也只发一次 GET /system-config
  const { cfg: platformCfg, loading: platformLoading } = usePlatformConfig();
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);

  // 代码生成基础配置
  const [maxConcurrency, setMaxConcurrency] = useState<number>(4);
  const [gitlabEnabled, setGitlabEnabled] = useState<boolean>(false);
  const [gitlabMock, setGitlabMock] = useState<boolean>(true);
  const [gitlabEndpoint, setGitlabEndpoint] = useState<string>('');
  const [gitlabTokenMasked, setGitlabTokenMasked] = useState<string>('');
  const [gitlabToken, setGitlabToken] = useState<string>('');
  const [webhookMasked, setWebhookMasked] = useState<string>('');
  const [webhookSecret, setWebhookSecret] = useState<string>('');
  const [defaultBranch, setDefaultBranch] = useState<string>('main');
  const [embeddingEnabled, setEmbeddingEnabled] = useState<boolean>(false);
  const [retrievalMode, setRetrievalMode] = useState<string>('auto');
  const [multiRepoStrategy, setMultiRepoStrategy] = useState<string>('STRICT');
  const [rejectRollbackNode, setRejectRollbackNode] = useState<string>('AUTO_BY_DEFECT');
  const [retryDefault, setRetryDefault] = useState<number>(3);
  /**
   * 本次运行是否真的从库（codegen_config）读到了配置。
   * null = 还没加载；false = 当前显示的是 application.yml 默认值（首次运行 / 上次配置读不出来）。
   */
  const [configLoadedFromDb, setConfigLoadedFromDb] = useState<boolean | null>(null);

  // 提交身份路径 + 敏感开关
  const [identityPath, setIdentityPath] = useState<PathKey>('A');
  const [allowSa, setAllowSa] = useState<boolean>(false);
  const [authorizationRef, setAuthorizationRef] = useState<string>('');

  // 认领 / 催办
  const [enforceClaim, setEnforceClaim] = useState<boolean>(true);
  const [remindDays, setRemindDays] = useState<number>(2);
  const [remindIntervalHours, setRemindIntervalHours] = useState<number>(24);
  const [channels, setChannels] = useState<string[]>(['IN_APP', 'EMAIL']);
  const [ccAdmin, setCcAdmin] = useState<boolean>(true);
  const [requireAllRepos, setRequireAllRepos] = useState<boolean>(true);
  const [requiredApprovals, setRequiredApprovals] = useState<number>(1);

  // 凭据加密
  const [encryptionMode, setEncryptionMode] = useState<string>('LOCAL');
  const [aesKeyRef, setAesKeyRef] = useState<string>('');
  const [kmsKeyId, setKmsKeyId] = useState<string>('');

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [cg, cred, clm] = await Promise.all([
        codeGenApi.getConfig().catch(() => null),
        credentialApi.getConfig().catch(() => null),
        claimApi.getConfig().catch(() => null),
      ]);
      const c = cg?.data?.data;
      if (c) {
        setMaxConcurrency(c.maxConcurrency ?? 4);
        setGitlabEnabled(!!c.gitlab?.enabled);
        setGitlabMock(!!c.gitlab?.mock);
        setGitlabEndpoint(c.gitlab?.endpoint || '');
        setGitlabTokenMasked(c.gitlab?.tokenMasked || '');
        setWebhookMasked(c.gitlab?.webhookSecretMasked || '');
        setDefaultBranch(c.gitlab?.defaultBranch || 'main');
        setEmbeddingEnabled(!!c.embeddingEnabled);
        setRetrievalMode(c.retrievalMode || 'auto');
        setMultiRepoStrategy(c.multiRepoStrategy || 'STRICT');
        setRejectRollbackNode(c.rejectRollbackNode || 'AUTO_BY_DEFECT');
        setRetryDefault(c.retryDefault ?? 3);
        setConfigLoadedFromDb(c.configLoadedFromDb === true);
        setIdentityPath(ENUM_TO_PATH[c.identityPath || 'AUTO_PATH_A'] || 'A');
        setAllowSa(!!c.allowServiceAccountImpersonation);
        setAuthorizationRef(c.serviceAccountAuthorizationRef || '');
      }
      const cr = cred?.data?.data;
      if (cr) {
        setEncryptionMode(cr.encryptionMode || 'LOCAL');
        setAesKeyRef(cr.aesKeyRef || '');
        setKmsKeyId(cr.kmsKeyId || '');
      }
      const cl = clm?.data?.data;
      if (cl) {
        setEnforceClaim(!!cl.enforceClaim);
        setRemindDays(cl.remindDays ?? 2);
        setRemindIntervalHours(cl.remindIntervalHours ?? 24);
        setChannels(cl.channels || []);
        setCcAdmin(!!cl.ccAdmin);
        setRequireAllRepos(!!cl.requireAllRepos);
        setRequiredApprovals(cl.requiredApprovals ?? 1);
      }
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    load();
  }, [load]);

  const effectiveRetrieval = (): string => {
    if (retrievalMode === 'vector') return embeddingEnabled ? 'VECTOR' : 'KEYWORD';
    if (retrievalMode === 'keyword') return 'KEYWORD';
    return embeddingEnabled ? 'VECTOR' : 'KEYWORD';
  };

  /** 恢复默认：删掉落库配置，后端会把内存也回退到 application.yml（无需重启）。 */
  const resetToDefaults = async () => {
    setSaving(true);
    try {
      await codeGenApi.resetConfig();
      message.success('已删除库中已保存的配置，当前为配置文件（application.yml）默认值');
      await load();
    } catch {
      /* 全局错误提示已处理 */
    } finally {
      setSaving(false);
    }
  };

  const saveCodegen = async () => {
    // 敏感开关前端引导：开启时必须填写特例授权引用（否则后端 400）
    if (allowSa && !authorizationRef.trim()) {
      message.error('开启「服务账号代提交」必须填写特例授权引用（授权人 / 授权时间 / 授权范围），否则将被拒绝。');
      return;
    }
    setSaving(true);
    try {
      await codeGenApi.updateConfig({
        maxConcurrency,
        gitlab: {
          enabled: gitlabEnabled,
          mock: gitlabMock,
          endpoint: gitlabEndpoint,
          token: gitlabToken.trim() || undefined,
          webhookSecret: webhookSecret.trim() || undefined,
          defaultBranch,
        },
        embeddingEnabled,
        retrievalMode,
        multiRepoStrategy,
        rejectRollbackNode,
        retryDefault,
        claimRequireAllRepos: requireAllRepos,
        identityPath: PATH_TO_ENUM[identityPath],
        allowServiceAccountImpersonation: allowSa,
        authorizationRef: allowSa ? authorizationRef.trim() : undefined,
      });
      message.success('代码生成配置已保存');
      setGitlabToken('');
      setWebhookSecret('');
      await load();
    } catch {
      /* 全局错误提示（含敏感开关 400 的明确提示）已处理 */
    } finally {
      setSaving(false);
    }
  };

  const saveClaim = async () => {
    setSaving(true);
    try {
      await claimApi.updateConfig({
        enforceClaim,
        remindDays,
        remindIntervalHours,
        channels,
        ccAdmin,
        requiredApprovals,
        requireAllRepos,
      });
      message.success('认领 / 催办配置已保存');
    } catch {
      /* 全局提示 */
    } finally {
      setSaving(false);
    }
  };

  const saveCredential = async () => {
    setSaving(true);
    try {
      await credentialApi.updateConfig({ encryptionMode, aesKeyRef, kmsKeyId });
      message.success('凭据加密配置已保存');
    } catch {
      /* 全局提示 */
    } finally {
      setSaving(false);
    }
  };

  if (!canConfig) {
    const denied = (
      <Alert
        type="warning"
        showIcon
        style={{ marginTop: embedded ? 0 : 12 }}
        message="仅平台管理员（system:config）可见"
        description="本页涉及平台级资源（并发上限 / GitLab 连接凭据 / 检索策略 / 认领卡点），仅平台管理员可见与修改。"
      />
    );
    if (embedded) {
      // 嵌入模式：不重复渲染页面标题与外层白卡片
      return <div style={{ paddingTop: 4 }}>{denied}</div>;
    }
    return (
      <div className="page-card">
        <div className="page-title">代码生成配置</div>
        {denied}
      </div>
    );
  }

  /*
   * 卡片顺序与原型「系统管理 → 代码生成配置」页签完全一致：
   * 基础设施 → 并发控制 → GitLab 连接（资源与 GitLab 连接）→ Webhook → 向量检索 → 仓库索引 →
   * 提交身份与认领 → 提交身份路径 → 敏感开关 → 认领 / 催办 → 凭据加密。
   */
  const body = (
    <>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 12 }}
        message={PLATFORM_CONFIG_READONLY_NOTICE}
      />

      {/*
        配置没能从库里读出来时必须说出来：静默回落成 application.yml 默认值，
        正是「界面看起来都配好了、实际是默认值」的成因（曾因此把 mock 数据当真实数据）。
      */}
      {configLoadedFromDb === false && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message="本次运行使用的是配置文件默认值（上次保存的配置未能读取）"
          description={
            <span>
              两种可能：① 首次运行，库里还没有配置行；② 上次保存的配置读不出来（后端日志有 log.error 与原因）。
              改完点「保存代码生成配置」会重新落库；若确认上次配置已损坏，可点「恢复为配置文件默认值」删掉库里那一行。
              若怀疑连的不是同一个库，可在系统管理 →「数据库状态」查看当前数据文件路径。
            </span>
          }
          action={
            <Button size="small" onClick={() => navigate('/system-manage/dbstatus')}>
              去系统配置查看
            </Button>
          }
        />
      )}

      {/* ① 基础设施接入（只读 · 来自 GET /system-config） */}
      <InfrastructureCard cfg={platformCfg} loading={platformLoading} style={{ marginBottom: 12 }} />

      {/* ② 并发控制（只读） */}
      <ConcurrencyCard cfg={platformCfg} loading={platformLoading} style={{ marginBottom: 12 }} />

      {/* 资源与连接 */}
      <Card size="small" title="资源与 GitLab 连接" style={{ marginBottom: 12 }}>
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 16 }}>
          <Form.Item label="最大并发数 maxConcurrency" style={{ marginBottom: 12 }}>
            <InputNumber min={1} value={maxConcurrency} onChange={(v) => setMaxConcurrency(v || 1)} style={{ width: 140 }} />
          </Form.Item>
          <Form.Item label="重试次数（按阶段，默认 3）retryDefault" style={{ marginBottom: 12 }}>
            <InputNumber min={0} value={retryDefault} onChange={(v) => setRetryDefault(v ?? 3)} style={{ width: 140 }} />
          </Form.Item>
          <Form.Item label="GitLab 启用放行 enabled" style={{ marginBottom: 12 }}>
            <Switch checked={gitlabEnabled} onChange={setGitlabEnabled} />
          </Form.Item>
          <Form.Item label="Mock 模式 mock" style={{ marginBottom: 12 }}>
            <Switch checked={gitlabMock} onChange={setGitlabMock} />
          </Form.Item>
          <Form.Item label="GitLab URL endpoint（生产必配）" style={{ marginBottom: 12 }}>
            <Input value={gitlabEndpoint} onChange={(e) => setGitlabEndpoint(e.target.value)} placeholder="https://gitlab.intra" />
          </Form.Item>
          <Form.Item label="默认分支 defaultBranch" style={{ marginBottom: 12 }}>
            <Input value={defaultBranch} onChange={(e) => setDefaultBranch(e.target.value)} />
          </Form.Item>
          <Form.Item label="Access Token（掩码 · 生产必配）" style={{ marginBottom: 12 }}>
            <Input.Password
              value={gitlabToken}
              onChange={(e) => setGitlabToken(e.target.value)}
              placeholder={gitlabTokenMasked ? `已配置：${gitlabTokenMasked}（留空则保持原值）` : '尚未配置'}
            />
          </Form.Item>
          <Form.Item label="Webhook Secret（掩码 · 生产必配）" style={{ marginBottom: 12 }}>
            <Input.Password
              value={webhookSecret}
              onChange={(e) => setWebhookSecret(e.target.value)}
              placeholder={webhookMasked ? `已配置：${webhookMasked}（留空则保持原值）` : '尚未配置'}
            />
          </Form.Item>
          <Form.Item label="embedding 开关 embeddingEnabled" style={{ marginBottom: 12 }}>
            <Switch checked={embeddingEnabled} onChange={setEmbeddingEnabled} />
          </Form.Item>
          <Form.Item label="检索模式 retrievalMode" style={{ marginBottom: 12 }}>
            <Select
              value={retrievalMode}
              onChange={setRetrievalMode}
              style={{ width: 220 }}
              options={[
                { value: 'keyword', label: 'keyword 关键词' },
                { value: 'vector', label: 'vector 向量' },
                { value: 'auto', label: 'auto 自动' },
              ]}
            />
            <Tag color={effectiveRetrieval() === 'VECTOR' ? 'green' : 'orange'} style={{ marginLeft: 8 }}>
              生效：{effectiveRetrieval()}
            </Tag>
          </Form.Item>
          <Form.Item label="多仓库策略 multiRepoStrategy" style={{ marginBottom: 12 }}>
            <Select
              value={multiRepoStrategy}
              onChange={setMultiRepoStrategy}
              style={{ width: 260 }}
              options={[
                { value: 'STRICT', label: '严格 STRICT（齐步提交，任一未就绪整体阻断）' },
                { value: 'INDEPENDENT', label: '独立 INDEPENDENT（各仓库独立提交）' },
              ]}
            />
          </Form.Item>
          <Form.Item label="回退节点 rejectRollbackNode" style={{ marginBottom: 12 }}>
            <Input value={rejectRollbackNode} onChange={(e) => setRejectRollbackNode(e.target.value)} placeholder="AUTO_BY_DEFECT" />
          </Form.Item>
        </div>
      </Card>

      {/* ④ Webhook 配置（只读） */}
      <WebhookCard cfg={platformCfg} loading={platformLoading} style={{ marginBottom: 12 }} />

      {/* ⑤ 向量检索（只读） */}
      <VectorRetrievalCard cfg={platformCfg} loading={platformLoading} style={{ marginBottom: 12 }} />

      {/* ⑥ 仓库索引策略（只读） */}
      <RepoIndexCard cfg={platformCfg} loading={platformLoading} style={{ marginBottom: 12 }} />

      {/* v1.3：邮箱后缀白名单改为运行时配置（可编辑 + 落库 + 立即生效）；开关仍属部署配置 */}
      <GitEmailDomainEditor style={{ marginBottom: 12 }} />

      {/* 黑名单与「必填/已验证」口径的只读参考（这些不是运营数据，不给编辑入口） */}
      <GitIdentityPolicyCard cfg={platformCfg} loading={platformLoading} style={{ marginBottom: 12 }} />

      {/* 提交身份与认领策略 */}
      <Card size="small" title="提交身份与认领配置（决策A/B/C）" style={{ marginBottom: 12 }}>
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <span>
              <b>提交身份策略（决策A · §4L.1）：</b><code>author = committer = 牵头人真实身份</code>
              （真实姓名 + 真实企业邮箱，取自 <code>User.gitName</code>/<code>User.gitEmail</code>）；
              <b>禁止机器人账号</b>；「AI 生成」信息由 <b>commit message 元数据（Trailer）</b>承载（决策B）。
              <b>本项为固定策略，不可关闭。</b>
            </span>
          }
        />
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 16 }}>
          <Form.Item label="强制认领卡流程 enforceClaim" style={{ marginBottom: 12 }}>
            <Switch checked={enforceClaim} onChange={setEnforceClaim} checkedChildren="卡流程" unCheckedChildren="仅告警" />
            <span style={{ marginLeft: 8, fontSize: 12, color: '#8a9bb0' }}>
              默认强制（未 approve 不放行）；关闭则仅告警不阻断（不推荐）
            </span>
          </Form.Item>
          <Form.Item label="全仓库认领门槛 requireAllRepos" style={{ marginBottom: 12 }}>
            <Switch checked={requireAllRepos} onChange={setRequireAllRepos} checkedChildren="全仓库" unCheckedChildren="任一" />
            <span style={{ marginLeft: 8, fontSize: 12, color: '#8a9bb0' }}>
              本需求全部涉及仓库均 approve 认领后方放行（§18.6）
            </span>
          </Form.Item>
          <Form.Item label="允许 approve 范围" style={{ marginBottom: 12 }}>
            <Input
              disabled
              value="牵头人本人（强校验 approve 归属 · 架构 §18.7）"
            />
            <span style={{ fontSize: 11.5, color: '#8a9bb0' }}>
              平台侧不设 approve 按钮；approve 在 GitLab 端执行，平台仅回查感知（后端暂无「允许代 approve」独立开关）
            </span>
          </Form.Item>
          <Form.Item label="所需 approve 数 requiredApprovals" style={{ marginBottom: 12 }}>
            <InputNumber min={1} value={requiredApprovals} onChange={(v) => setRequiredApprovals(v || 1)} />
          </Form.Item>
        </div>
      </Card>

      {/* 提交身份路径 A/B/C */}
      <Card size="small" title="提交身份路径（app.codegen.identity-path）" style={{ marginBottom: 12 }}>
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <span>
              <b>提交身份路径：</b>决定「谁以什么身份 push 代码」。<b>路径 A 为默认推荐（零合规风险）</b>；
              路径 B 需行内特例授权，路径 C 为兜底。
            </span>
          }
        />
        <div className="idp-list">
          {([
            { k: 'A', t: '路径 A · 牵头人本人凭据（推荐）', d: 'push / author / committer 均为牵头人本人，平台以牵头人自助绑定的个人 Git 凭据 push：零合规风险，提交量可正常统计。' },
            { k: 'B', t: '路径 B · 服务账号 + 身份注入（需特例授权）', d: '由平台服务账号 push，再注入牵头人身份；需行内特例审批（含合规说明与审计要求）后方可启用。' },
            { k: 'C', t: '路径 C · 半自动 · 本地提交（兜底）', d: '平台产出 patch，由牵头人在本地完成提交；适用于个人凭据暂不可用的兜底场景。' },
          ] as { k: PathKey; t: string; d: string }[]).map((opt) => (
            <label
              className={`idp-opt ${identityPath === opt.k ? 'selected' : ''}`}
              key={opt.k}
              onClick={() => {
                setIdentityPath(opt.k);
                if (opt.k === 'B') {
                  message.warning('路径 B 需已完成行内特例授权 + 授权留痕（含合规说明与审计要求）后方可启用。');
                }
              }}
            >
              <Radio checked={identityPath === opt.k} />
              <div>
                <div className="iop-t">
                  {opt.t}
                  {opt.k === 'A' && <Tag color="green">默认</Tag>}
                </div>
                <div className="iop-d">{opt.d}</div>
              </div>
            </label>
          ))}
        </div>
      </Card>

      {/* 敏感开关 */}
      <Card
        size="small"
        title={<Space><WarningOutlined style={{ color: '#c88a1a' }} />敏感开关：服务账号代提交</Space>}
        style={{ marginBottom: 12, borderLeft: '3px solid #c88a1a' }}
      >
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <span>
              <code>allow-service-account-impersonation</code> 默认 <b>false</b>（默认禁止服务账号 push「author 非本人」）。
              <b>开启时必须填写「特例授权引用（authorizationRef）」</b>（授权人 / 授权时间 / 授权范围），
              否则后端将返回 <b>400</b> 并拒绝保存。
            </span>
          }
        />
        <Form.Item label="允许服务账号代提交 allowServiceAccountImpersonation" style={{ marginBottom: 12 }}>
          <Switch
            checked={allowSa}
            onChange={(v) => {
              setAllowSa(v);
              if (v) {
                message.warning('已开启敏感开关：请填写特例授权引用（授权人 / 授权时间 / 授权范围），否则无法保存。');
              }
            }}
          />
        </Form.Item>
        {allowSa && (
          <Form.Item
            label={<span>特例授权引用 authorizationRef <span style={{ color: '#cf1322' }}>*（开启时必填）</span></span>}
            style={{ marginBottom: 0 }}
          >
            <Input.TextArea
              rows={2}
              value={authorizationRef}
              onChange={(e) => setAuthorizationRef(e.target.value)}
              placeholder="如：合规特批编号 CMP-2026-0123；授权人：张三；授权时间：2026-07-01；授权范围：仅 order-backend 只读回查"
            />
          </Form.Item>
        )}
      </Card>

      <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, marginBottom: 16 }}>
        <Button onClick={load} loading={loading}>重置</Button>
        <Popconfirm
          title="删除库中已保存的配置，回落到配置文件（application.yml）默认值？"
          description="会删掉 codegen_config 里那一行，当前运行立即生效；不影响你正在编辑的表单内容。"
          onConfirm={resetToDefaults}
        >
          <Button danger loading={saving}>恢复为配置文件默认值</Button>
        </Popconfirm>
        <Button type="primary" icon={<ThunderboltOutlined />} loading={saving} onClick={saveCodegen}>
          保存代码生成配置
        </Button>
      </div>

      {/* 认领 / 催办配置 */}
      <Card size="small" title="认领 / 催办配置（app.claim.* / app.codegen.claim-*）" style={{ marginBottom: 12 }}>
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 16 }}>
          <Form.Item label="催办阈值 N（天）" style={{ marginBottom: 12 }}>
            <InputNumber min={1} value={remindDays} onChange={(v) => setRemindDays(v || 2)} style={{ width: 140 }} />
            <span style={{ marginLeft: 8, fontSize: 12, color: '#8a9bb0' }}>超 N 天未 approve 触发催办</span>
          </Form.Item>
          <Form.Item label="催办重复频率（小时）" style={{ marginBottom: 12 }}>
            <InputNumber min={1} value={remindIntervalHours} onChange={(v) => setRemindIntervalHours(v || 24)} style={{ width: 140 }} />
          </Form.Item>
          <Form.Item label="催办渠道" style={{ marginBottom: 12 }}>
            <Select
              mode="multiple"
              value={channels}
              onChange={setChannels}
              style={{ width: '100%' }}
              options={REMIND_CHANNEL_OPTIONS}
            />
          </Form.Item>
          <Form.Item label="抄送平台管理员 / 需求管理员 ccAdmin" style={{ marginBottom: 12 }}>
            <Switch checked={ccAdmin} onChange={setCcAdmin} />
          </Form.Item>
        </div>
        <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
          <Button type="primary" loading={saving} onClick={saveClaim}>保存认领 / 催办配置</Button>
        </div>
      </Card>

      {/* 凭据加密配置 */}
      <Card size="small" title="凭据加密配置（app.credential.*，AES-GCM + KMS）" style={{ marginBottom: 12 }}>
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 16 }}>
          <Form.Item label="加密模式 encryptionMode" style={{ marginBottom: 12 }}>
            <Select
              value={encryptionMode}
              onChange={setEncryptionMode}
              style={{ width: 200 }}
              options={[
                { value: 'LOCAL', label: 'LOCAL 本地密钥（环境变量注入）' },
                { value: 'KMS', label: 'KMS 托管密钥' },
              ]}
            />
          </Form.Item>
          <Form.Item label="密钥来源引用 aesKeyRef（环境变量名）" style={{ marginBottom: 12 }}>
            <Input value={aesKeyRef} onChange={(e) => setAesKeyRef(e.target.value)} placeholder="如：AES_KEY_REF（生产唯一合规来源）" />
          </Form.Item>
          <Form.Item label="KMS 主密钥 ID kmsKeyId" style={{ marginBottom: 12 }}>
            <Input value={kmsKeyId} onChange={(e) => setKmsKeyId(e.target.value)} placeholder="KMS 模式时必填" />
          </Form.Item>
        </div>
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message="密钥不得硬编码在代码中：本地模式密钥取自环境变量（aesKeyRef）；生产必须经环境变量注入强随机密钥；非 dev/test 且未提供外部密钥将 fail-closed。"
        />
        <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
          <Button type="primary" loading={saving} onClick={saveCredential}>保存凭据加密配置</Button>
        </div>
      </Card>
    </>
  );

  if (embedded) {
    // 嵌入模式：直接输出卡片，不套页面标题 / page-card 内边距；
    // 仍需挂 codegen-config-page 以命中 ≥1920 的 1400 限宽（系统管理页签入口）
    return <div className="codegen-config-page">{body}</div>;
  }

  return (
    <div className="page-card codegen-config-page">
      <div className="page-title">代码生成配置</div>
      <div className="page-sub">
        对齐 PRD §6.6 / §6.7D · 架构 §7 / §8 / §16 / §18 / §19；仅平台管理员（system:config）可见与修改。
      </div>
      {body}
    </div>
  );
}
