import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert, Button, Card, Checkbox, Col, Empty, Form, Input, InputNumber, List, Modal,
  Popconfirm, Row, Select, Space, Table, Tag, Tooltip, message,
} from 'antd';
import {
  DeleteOutlined, DownloadOutlined, EditOutlined, HistoryOutlined, PlusOutlined, SwapOutlined,
  UndoOutlined,
} from '@ant-design/icons';
import {
  acApi, downloadBlob, featureApi, requirementApi, storyApi, userApi,
} from '../../api';
import { formatTime } from '../../api/reject';
import type { FeatureVersionVO } from '../../api/reject';
import { repoLinkApi, repoScopeApi } from '../../api/repo';
import { useSearchParams, useNavigate } from 'react-router-dom';
import { AcStatusTag, HasPermission } from '../../components/Common';
import ArtifactSignatureBar from '../../components/ArtifactSignatureBar';
import { ConfidenceTag, LinkSourceTag } from '../../components/LinkSourceTag';
import { SKILL_STAGES_OF_FLOW, useHumanConfirmFlag } from '../../hooks/useHumanConfirmFlag';
import { humanConfirmTriText, parseLevelLabel, resolveHumanConfirm } from '../../utils/specPreReview';
import RepoSelect from '../../components/RepoSelect';
import ModuleSelect from '../../components/ModuleSelect';
import { usePermission } from '../../stores/auth';
import type { DetailContext } from '../RequirementDetail';
import FeatureVersionCompareModal from './FeatureVersionCompareModal';

const TASK_TEMPLATE_OPTIONS = [
  { value: 0, label: '0 — 默认模板' },
  { value: 2997240, label: '2997240 — 前端+后端' },
  { value: 3008364, label: '3008364 — 仅前端' },
  { value: 3008363, label: '3008363 — 仅后端' },
];

/** 已提示过「版本接口不可用」的需求（避免 refetch 时刷屏）。 */
const warnedVersionReqs = new Set<number>();

/**
 * ④ 特性与用户故事：两张清单 + 增删改 + 牵头人下拉 + AC 澄清 + 导出 Excel 9 列。
 *
 * <p>P1-2 版本化改造（T04 需求项 4/6）：顶部版本切换器（当前版 / 历史版本），
 * 切到历史版本时<b>全部编辑类按钮置灰</b>（不删除按钮），并提示「历史版本，仅供查看」；
 * 提供「与上一版对比」（列表级差异）与「回滚到此版本」。</p>
 */
export default function FeatureStoryPanel({ ctx }: { ctx: DetailContext }) {
  const { requirement, reload } = ctx;
  const [features, setFeatures] = useState<any[]>([]);
  const [stories, setStories] = useState<any[]>([]);
  const [selectedFeature, setSelectedFeature] = useState<number | null>(null);
  const [users, setUsers] = useState<any[]>([]);
  const [editingStory, setEditingStory] = useState<any>(null);
  const [editingFeature, setEditingFeature] = useState<any>(null);
  const [acsOf, setAcsOf] = useState<any>(null);
  const [acs, setAcs] = useState<any[]>([]);
  const [storyForm] = Form.useForm();
  const [featureForm] = Form.useForm();
  const canEdit = usePermission('feature:edit');
  const canClarify = usePermission('ac:clarify');
  const canExport = usePermission('excel:export');
  const canLinkRepo = usePermission('codegen:run');
  const canRollback = usePermission('feature:version-rollback');
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  // ④ 前置门禁：本需求涉及仓库数量（null = 未知/接口不可用，不误报）
  const [repoLinkCount, setRepoLinkCount] = useState<number | null>(null);
  // ④ 门禁真值（后端 /repo-scope）：用于区分「未关联仓库」与「有仓库待确认」两态（P0#2）
  const [repoScope, setRepoScope] = useState<any>(null);
  // 迭代故事清单跳转定位：高亮目标故事行（storyId 锚点）
  const focusStoryId = searchParams.get('storyId') ? Number(searchParams.get('storyId')) : null;

  // ---- 版本化状态（§3.5）----
  const [versions, setVersions] = useState<FeatureVersionVO[]>([]);
  const [versionsUnavailable, setVersionsUnavailable] = useState(false);
  const [selectedVersion, setSelectedVersion] = useState<'latest' | number>('latest');
  const [compareOpen, setCompareOpen] = useState(false);
  const [compareFrom, setCompareFrom] = useState<number>(1);
  const [compareTo, setCompareTo] = useState<number>(1);
  const [rollbackVersion, setRollbackVersion] = useState<number | null>(null);
  const [rollbackReason, setRollbackReason] = useState('');
  const [rollingBack, setRollingBack] = useState(false);

  // 故事级仓库/模块关联（StoryRepoLink，精调到模块）
  const [linkStory, setLinkStory] = useState<any>(null);
  const [storyLinks, setStoryLinks] = useState<any[]>([]);
  const [newRepoId, setNewRepoId] = useState<number | undefined>();
  const [newModulePath, setNewModulePath] = useState<string | undefined>();
  const [newReason, setNewReason] = useState('');
  const [inferring, setInferring] = useState(false);

  // A2 脏检查：任一编辑/澄清/仓库关联弹窗打开时视为有未提交内容，状态推进不自动切走
  const unsavedEditing = Boolean(editingStory || editingFeature || acsOf || linkStory);
  useEffect(() => {
    ctx.registerStageDirty(unsavedEditing);
    return () => ctx.registerStageDirty(false);
  }, [unsavedEditing, ctx.registerStageDirty]);

  const activeVersion = useMemo(
    () => versions.find((v) => v.active)?.version ?? null,
    [versions],
  );
  const viewingVersion = selectedVersion === 'latest' ? activeVersion : selectedVersion;
  const isHistorical = viewingVersion != null && activeVersion != null && viewingVersion !== activeVersion;

  // ④ 页删掉 ParseLevelTag 之后（1f00f05），全页没有任何「需人工确认」提示。
  // 真值本来拿得到：本阶段 FEATURE_STORY_GENERATE 走 AiCallContext → AiRunRecorder 落留痕。
  // 与 ②⑪ 同一个 hook、同一个接口。
  const humanFlag = useHumanConfirmFlag(
    requirement.id,
    SKILL_STAGES_OF_FLOW.FEATURE_STORY || [],
    ctx.dataEpoch,
  );

  /**
   * ④ 页签名条的数据源：**只能从留痕里派生**，不能照抄 ②⑪ 的 `signature={spec?.signature}`。
   *
   * <p>为什么不能照抄：②⑪ 传的是产物 VO 自带的 `signature`，而 ④ 页的数据源是 Feature VO
   * （后端 `FeatureService.toVO` 只有 id/code/name/leader/…，**没有 signature 字段**）。
   * 照抄过去是 `undefined` → `ArtifactSignatureBar.tsx:98 if (!mode) return null`
   * 整体早退，**连 humanFlag 一起吞掉**。补了个看不见的东西，交付说明却会写「已补」。</p>
   *
   * <p>为什么不补一个写死的 `aiMode` 绕过早退：那会让这一页凭空显示「演示生成器」或
   * 「真实生成」，而特性清单的真实来源是留痕。为了有东西可看而编来源，正是这一批要治的病。</p>
   *
   * <p>留痕缺失时返回 `null`（不是空对象）——组件按「来源未知」不渲染，
   * 但「需人工确认」的三态由 `humanFlag` 单独承载，所以下面的标记不依赖这个对象。</p>
   */
  const storySignature = useMemo(() => {
    const e = humanFlag.execution;
    if (!e || !e.aiMode) {
      return null;
    }
    return {
      aiMode: e.aiMode,
      modelName: e.modelName ?? null,
      latencyMs: e.latencyMs ?? null,
      promptTokens: e.promptTokens ?? null,
      completionTokens: e.completionTokens ?? null,
      skillCode: e.skillCode ?? null,
      skillVersion: e.skillVersion ?? null,
      generatedAt: e.finishedAt ?? e.startedAt ?? null,
    };
  }, [humanFlag.execution]);

  // 三态标记：与 ②⑪ 同一套文案出口，不在这里自己拼字。
  // `false`（查实不需要）安静地不显示——那是查过之后的结论；
  // `null`（不知道）必须显示出来。
  const tri = resolveHumanConfirm(humanFlag.needsHumanConfirm);
  const triText = humanConfirmTriText(tri);

  const currentMeta = useMemo(
    () => versions.find((v) => v.version === viewingVersion) || null,
    [versions, viewingVersion],
  );
  // 历史版本只读：保留按钮但置灰（不删除任何既有操作入口）
  const editable = canEdit && !isHistorical;
  const clarifyEnabled = canClarify && !isHistorical;
  const linkEnabled = canLinkRepo && !isHistorical;

  const openStoryLinks = async (story: any) => {
    setLinkStory(story);
    setNewRepoId(undefined);
    setNewModulePath(undefined);
    setNewReason('');
    const resp = await repoLinkApi.listStory(story.id);
    setStoryLinks(resp.data.data || []);
  };
  const reloadStoryLinks = async () => {
    if (!linkStory) return;
    const resp = await repoLinkApi.listStory(linkStory.id);
    setStoryLinks(resp.data.data || []);
  };
  const inferStoryLinks = async () => {
    if (!linkStory) return;
    setInferring(true);
    try {
      const resp = await repoLinkApi.inferStory(linkStory.id);
      const d = resp.data.data;
      message.success(`AI 已精调故事级仓库/模块：落库 ${(d.persisted || []).length} 项、仅建议 ${(d.suggestions || []).length} 项`);
      reloadStoryLinks();
    } finally {
      setInferring(false);
    }
  };
  const addStoryLink = async () => {
    if (!linkStory || !newRepoId) {
      message.warning('请选择仓库');
      return;
    }
    await repoLinkApi.addStory(linkStory.id, { repoId: newRepoId, modulePath: newModulePath, reason: newReason || '人工指定' });
    message.success('已人工指定故事级仓库/模块关联（source=MANUAL）');
    setNewRepoId(undefined);
    setNewModulePath(undefined);
    setNewReason('');
    reloadStoryLinks();
  };
  const removeStoryLink = async (link: any) => {
    if (!linkStory) return;
    await repoLinkApi.removeStory(linkStory.id, link.id);
    message.success('已移除故事级关联');
    reloadStoryLinks();
  };

  /**
   * ④ 前置门禁提示数据：本需求涉及仓库数量（ReqRepoLink 条数）。
   *
   * <p>拉取失败时保持 null（不显示提示条），避免把「接口不可用」误报成「未关联仓库」。</p>
   */
  const loadRepoLinkCount = async () => {
    try {
      const [resp, scopeResp] = await Promise.all([
        repoLinkApi.listReq(requirement.id),
        repoScopeApi.get(requirement.id).catch(() => null),
      ]);
      setRepoLinkCount((resp.data.data || []).length);
      setRepoScope(scopeResp?.data?.data || null);
    } catch {
      setRepoLinkCount(null);
      setRepoScope(null);
    }
  };

  const load = async (version?: 'latest' | number) => {
    const target = version ?? selectedVersion;
    const versionParam = target === 'latest' ? undefined : target;
    const [f, s, u] = await Promise.all([
      requirementApi.features(requirement.id, versionParam),
      requirementApi.userStories(requirement.id, undefined, versionParam),
      userApi.options(),
    ]);
    setFeatures(f.data.data || []);
    setStories(s.data.data || []);
    setUsers(u.data.data || []);
  };

  const loadVersions = async () => {
    try {
      const resp = await requirementApi.featureVersions(requirement.id);
      const list = (resp.data?.data || []) as FeatureVersionVO[];
      setVersions(list);
      setVersionsUnavailable(false);
      // 当前版变化（重新生成出新版）时自动回到最新版视图
      const active = list.find((v) => v.active);
      setSelectedVersion((prev) => {
        if (prev === 'latest') return 'latest';
        if (active && prev === active.version) return 'latest';
        return prev;
      });
    } catch (err: any) {
      setVersions([]);
      setVersionsUnavailable(true);
      if (!warnedVersionReqs.has(requirement.id)) {
        warnedVersionReqs.add(requirement.id);
        // eslint-disable-next-line no-console
        console.warn(
          `[feature-versions] 版本接口不可用（HTTP ${err?.response?.status ?? '网络错误'}），`
          + `版本切换器降级隐藏：requirement=${requirement.id}`,
        );
      }
    }
  };

  // 与 SpecPanel 同源问题（缺陷 P1-1）：AI 重新拆解出 vN+1 后，若 `updatedAt` 未变
  // （或两次渲染落在同一毫秒），仅靠 `requirement.updatedAt` 不会重拉 → 继续显示旧版
  // 特性/故事。挂上 `ctx.dataEpoch` 后，生成完成/打回成功/reload 都会强制刷新。
  useEffect(() => {
    load().catch(() => undefined);
    loadVersions();
    loadRepoLinkCount();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [requirement.id, requirement.updatedAt, ctx.dataEpoch]);

  // 版本切换：只有用户实际改变版本时才重新拉清单（首帧由上面的 effect 负责）
  const versionSwitchInitRef = useRef(false);
  useEffect(() => {
    if (!versionSwitchInitRef.current) {
      versionSwitchInitRef.current = true;
      return;
    }
    setSelectedFeature(null);
    if (selectedVersion === 'latest') {
      load('latest').catch(() => undefined);
    } else {
      load(selectedVersion).catch(() => undefined);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedVersion]);

  const shownStories = useMemo(
    () => (selectedFeature ? stories.filter((s) => s.featureId === selectedFeature) : stories),
    [stories, selectedFeature],
  );

  const userOptions = users.map((u) => ({ value: u.id, label: `${u.name}（${u.username}）` }));

  const setFeatureLeader = async (feature: any, leaderId: number) => {
    await featureApi.update(feature.id, { leaderId });
    message.success('特性牵头人已更新');
    load();
  };
  const setStoryLeader = async (story: any, leaderId: number) => {
    await storyApi.update(story.id, { leaderId });
    message.success('故事牵头人已更新');
    load();
  };

  const openAcs = async (story: any) => {
    setAcsOf(story);
    const resp = await storyApi.acs(story.id);
    setAcs(resp.data.data || []);
  };

  const toggleClarify = async (ac: any, clarified: boolean) => {
    await acApi.clarify(ac.id, clarified);
    openAcs(acsOf);
    load();
  };

  /** 版本选择器（当前版 / 历史版本）。接口不可用时整行隐藏，页面其余功能不受影响。 */
  const versionBar = (
    <Row gutter={12} style={{ marginBottom: 12 }}>
      <Col span={24}>
        <Space size={8} wrap={false}>
          <Tag icon={<HistoryOutlined />} color="blue">特性与用户故事版本</Tag>
          {versions.length > 0 ? (
            <>
              <Select
                size="small"
                style={{ width: 260 }}
                value={viewingVersion ?? 'latest'}
                onChange={(v) => setSelectedVersion(v === 'latest' ? 'latest' : Number(v))}
                options={versions
                  .slice()
                  .sort((a, b) => b.version - a.version)
                  .map((v) => ({
                    value: v.version,
                    label: v.active
                      ? `v${v.version}（当前版）· ${v.storyCount ?? '-'} 个故事`
                      : `v${v.version}（历史版）· ${v.storyCount ?? '-'} 个故事`,
                  }))}
              />
              {currentMeta && (
                <span style={{ fontSize: 11, color: '#8a9bb0' }}>
                  生成时间：{formatTime(currentMeta.createdAt)}
                  {currentMeta.supersededAt ? ` · 被取代于 ${formatTime(currentMeta.supersededAt)}` : ''}
                  {currentMeta.revisionNote ? ` · 生成说明：${currentMeta.revisionNote}` : ''}
                </span>
              )}
              <Button
                size="small"
                icon={<SwapOutlined />}
                onClick={() => {
                  const sorted = versions.slice().sort((a, b) => a.version - b.version);
                  const to = viewingVersion ?? sorted[sorted.length - 1].version;
                  const previous = sorted.filter((v) => v.version < to).pop();
                  if (!previous) {
                    message.info('当前是首个版本，没有可对比的上一版');
                    return;
                  }
                  setCompareFrom(previous.version);
                  setCompareTo(to);
                  setCompareOpen(true);
                }}
              >
                与上一版对比
              </Button>
              {isHistorical && canRollback && (
                <Button
                  size="small"
                  danger
                  icon={<UndoOutlined />}
                  onClick={() => {
                    setRollbackVersion(viewingVersion);
                    setRollbackReason('');
                  }}
                >
                  回滚到此版本
                </Button>
              )}
            </>
          ) : (
            <span style={{ fontSize: 12, color: '#8a9bb0' }}>
              {versionsUnavailable
                ? '版本接口暂不可用（后端可能尚未部署），已按当前版展示，版本切换/对比功能隐藏'
                : '暂无版本信息（尚未生成或仅有一版）'}
            </span>
          )}
        </Space>
      </Col>
    </Row>
  );

  /**
   * ④ 前置门禁提示条（涉及仓库为 0 时才渲染；为 0 之外的任何情况都返回 null，不留空白占位）。
   *
   * <p>对应后端门禁：{@code StageConfirmService.confirm(FEATURE_STORY)} 在状态机流转前校验
   * {@code RepoScopeResolver.assertRepoScopeConfirmedBeforeFeatureConfirm}，未确认直接 409。</p>
   */
  const repoGateAlert = repoLinkCount === 0 ? (
    <Alert
      type="warning"
      showIcon
      style={{ marginBottom: 12 }}
      message="本需求还没有关联仓库"
      description={
        <Space size={8} wrap>
          <span>
            ④ 特性故事确认需要至少 1 个关联仓库且已完成人工确认；
            ⑤ 代码生成 / ⑥ 单测 / ⑦ 接口测试也会缺少输入。
          </span>
          <Button size="small" type="primary" onClick={() => ctx.openRepoDrawer()}>
            关联仓库
          </Button>
        </Space>
      }
    />
  ) : repoScope && !repoScope.confirmed && repoLinkCount != null && repoLinkCount > 0 ? (
    // S1：有仓库、未人工确认——中性提示，不阻断点击（真正拦截由后端 409 决定）
    <Alert
      type="info"
      showIcon
      style={{ marginBottom: 12 }}
      message="涉及仓库待确认"
      description={
        <Space size={8} wrap>
          <span>新增或调整关联后需人工确认；确认后会留下操作人与时间。</span>
          <Button size="small" onClick={() => ctx.openRepoDrawer()}>
            确认/关联仓库
          </Button>
        </Space>
      }
    />
  ) : repoScope?.confirmed ? (
    // S2：已确认——展示真实审计留痕（取不到操作人/时间则整段不显示，不兜底）
    <Alert
      type="success"
      showIcon
      style={{ marginBottom: 12 }}
      message="已自动确认（人工指定即视为确认）"
      description={
        repoScope.confirmedByName && repoScope.confirmedAt
          ? `关联人：${repoScope.confirmedByName} · 时间：${formatTime(repoScope.confirmedAt)}`
          : undefined
      }
    />
  ) : null;

  if (features.length === 0 && stories.length === 0) {
    return (
      <div>
        {repoGateAlert}
        {versionBar}
        <Empty description="特性与用户故事尚未生成（需规评审确认后由 AI 生成）" />
      </div>
    );
  }

  const storyColumns: any[] = [
    {
      title: '故事编号', dataIndex: 'code', width: 100,
      ellipsis: { showTitle: true },
      render: (c: string, s: any) => (
        <Space size={4}>
          <code style={{ fontSize: 12 }}>{c}</code>
          {typeof s.version === 'number' && <Tag style={{ marginInlineEnd: 0 }}>v{s.version}</Tag>}
        </Space>
      ),
    },
    {
      title: '故事名称', dataIndex: 'title', width: 180,
      ellipsis: { showTitle: true },
      render: (t: string, s: any) => <a onClick={() => openAcs(s)}>{t}</a>,
    },
    {
      title: '负责人', dataIndex: 'leaderId', width: 110,
      render: (_: any, s: any) => (
        <Select
          size="small" style={{ width: '100%' }} allowClear placeholder="选择负责人"
          value={s.leaderId ?? undefined} options={userOptions} showSearch optionFilterProp="label"
          disabled={isHistorical}
          onChange={(v) => setStoryLeader(s, v)}
        />
      ),
    },
    {
      title: '故事点', dataIndex: 'storyPoint', width: 61,
      render: (p: number, s: any) => (
        <Tag color={s.storyPointSource === 'AI_ESTIMATED' ? 'geekblue' : 'purple'}>
          {p ?? '-'} 点{s.storyPointSource === 'AI_ESTIMATED' ? '·AI' : '·人工'}
        </Tag>
      ),
    },
    {
      title: 'AC 状态', width: 100,
      render: (_: any, s: any) => (
        <a onClick={() => openAcs(s)}>
          <Tag color={s.clarifyStatus === '已澄清确认' ? 'green' : 'orange'}>{s.clarifyStatus}</Tag>
          <span style={{ fontSize: 12, color: 'var(--aird-text-tertiary)' }}>{s.acClarified}/{s.acTotal}</span>
        </a>
      ),
    },
    {
      title: '操作', width: 64,
      render: (_: any, s: any) => (
        <Space size={0}>
          {canEdit && (
            <Tooltip title={isHistorical ? '历史版本只读：请切回当前版再编辑' : ''}>
              <Button
                type="link" size="small" icon={<EditOutlined />}
                disabled={!editable}
                onClick={() => {
                  setEditingStory(s);
                  storyForm.setFieldsValue({
                    title: s.title, storyPoint: s.storyPoint,
                    taskTemplateId: s.taskTemplateId ?? 0, priority: s.priority,
                    featureId: s.featureId,
                  });
                }}
              />
            </Tooltip>
          )}
          {canEdit && (
            <Popconfirm
              title="删除该用户故事（含其 AC）？"
              disabled={!editable}
              onConfirm={async () => { await storyApi.remove(s.id); load(); }}
            >
              <Button type="link" size="small" danger icon={<DeleteOutlined />} disabled={!editable} />
            </Popconfirm>
          )}
        </Space>
      ),
    },
  ];

  return (
    <Row gutter={12}>
      <Col span={24}>
        {repoGateAlert}
        {versionBar}
        {/* v1.2 §0.2 第 2 条：产物签名条（真实元素 / 演示文案），数据从留痕派生。
            三态标记**故意不交给签名条渲染**：`ArtifactSignatureBar.tsx:98` 在来源缺失时
            整体 `return null`，会把标记一起吞掉。本页留痕可能没有 aiMode（历史行），
            而「需人工确认」是另一条独立事实，必须自己活下来。 */}
        <ArtifactSignatureBar signature={storySignature} />
        {tri !== false && (
          <Tooltip title={tri === null ? triText.hint : `解析链判定需人工核对（${parseLevelLabel(humanFlag.parseLevel, humanFlag.execution?.parseLevelState)}）；确认为最终结果前请先核对内容。`}>
            <span
              data-testid={tri === null ? 'story-human-unknown-tag' : 'story-needs-human-tag'}
              style={{
                display: 'inline-flex',
                alignItems: 'center',
                height: 20,
                lineHeight: '18px',
                padding: '0 8px',
                marginBottom: 10,
                borderRadius: 999,
                border: tri === null ? '1px dashed var(--aird-border)' : '1px solid #b45309',
                background: tri === null ? 'transparent' : '#fff7e6',
                color: tri === null ? 'var(--aird-text-tertiary)' : '#b45309',
                fontSize: 12,
                whiteSpace: 'nowrap',
              }}
            >
              {triText.tag}
            </span>
          </Tooltip>
        )}
        {isHistorical && (
          <Alert
            type="warning"
            showIcon
            style={{ marginBottom: 12 }}
            message={`历史版本，仅供查看（v${viewingVersion}${currentMeta?.supersededAt ? `，已被 v${activeVersion} 取代于 ${formatTime(currentMeta.supersededAt)}` : ''}）`}
            description="历史版本下所有编辑/删除/AC 澄清/关联仓库按钮均置灰；如需基于历史版本继续工作，请使用「回滚到此版本」。旧版数据不删除，人工成果（AC 澄清、手改故事点、仓库关联、牵头人）已按标题迁移到新版。"
          />
        )}
        {!isHistorical && (viewingVersion ?? 0) > 1 && (
          <Alert
            type="info"
            showIcon
            style={{ marginBottom: 12 }}
            message={`当前为第 ${viewingVersion} 版${currentMeta?.revisionNote ? `（生成说明：${currentMeta.revisionNote}）` : ''}`}
            description="当前为演示生成器，内容差异需接入真实 AI 后体现；本次可见差异为版本号、操作记录与生成说明。"
          />
        )}
      </Col>
      <Col span={24} style={{ marginBottom: 12 }}>
        <Card
          size="small"
          title="特性清单"
          extra={
            <HasPermission code="feature:edit">
              <Button
                size="small" icon={<PlusOutlined />} disabled={isHistorical}
                onClick={() => { setEditingFeature({}); featureForm.resetFields(); }}
              >
                新增
              </Button>
            </HasPermission>
          }
        >
          <List
            size="small"
            dataSource={features}
            renderItem={(f: any) => (
              <List.Item
                style={{
                  cursor: 'pointer', padding: '8px 10px', borderRadius: 6,
                  background: selectedFeature === f.id ? '#eef3fa' : undefined,
                }}
                onClick={() => setSelectedFeature(selectedFeature === f.id ? null : f.id)}
                actions={[
                  canEdit ? (
                    <Button
                      key="e" type="link" size="small" icon={<EditOutlined />}
                      disabled={!editable}
                      onClick={(e) => {
                        e.stopPropagation();
                        setEditingFeature(f);
                        featureForm.setFieldsValue({ name: f.name, description: f.description });
                      }}
                    />
                  ) : null,
                  canEdit ? (
                    <Popconfirm key="d" title="删除该特性（其故事将保留）？" disabled={!editable} onConfirm={async () => { await featureApi.remove(f.id); load(); }}>
                      <Button type="link" size="small" danger icon={<DeleteOutlined />} disabled={!editable} onClick={(e) => e.stopPropagation()} />
                    </Popconfirm>
                  ) : null,
                ]}
              >
                <List.Item.Meta
                  title={<span style={{ fontSize: 13 }}>{f.name}</span>}
                  description={
                    <div onClick={(e) => e.stopPropagation()}>
                      <div style={{ fontSize: 11, color: '#8a9bb0', marginBottom: 4 }}>
                        {f.code}
                        {typeof f.version === 'number' ? ` · v${f.version}` : ''}
                      </div>
                      <Select
                        size="small" style={{ width: '100%' }} allowClear placeholder="特性牵头人"
                        value={f.leaderId ?? undefined} options={userOptions} showSearch optionFilterProp="label"
                        disabled={isHistorical}
                        onChange={(v) => setFeatureLeader(f, v)}
                      />
                    </div>
                  }
                />
              </List.Item>
            )}
          />
          {selectedFeature && (
            <Button size="small" block onClick={() => setSelectedFeature(null)}>显示全部故事</Button>
          )}
        </Card>
      </Col>
      <Col span={24}>
        <Card
          size="small"
          title={`用户故事清单（${shownStories.length} 条${selectedFeature ? ' · 已按特性过滤' : ''}${isHistorical ? ` · 历史版 v${viewingVersion} 只读` : ''}）`}
          extra={
            <Space>
              <HasPermission code="feature:edit">
                <Button
                  size="small" icon={<PlusOutlined />} disabled={isHistorical}
                  onClick={() => {
                    setEditingStory({});
                    storyForm.resetFields();
                    storyForm.setFieldsValue({ featureId: selectedFeature, taskTemplateId: 0, priority: 3 });
                  }}
                >
                  新增故事
                </Button>
              </HasPermission>
              {canExport && (
                <Button
                  size="small" icon={<DownloadOutlined />}
                  onClick={async () => {
                    const resp = await requirementApi.exportExcel(requirement.id);
                    downloadBlob(resp.data, `${requirement.code}-清单.xlsx`);
                    message.success('已导出 9 列 Excel 清单（含指派人）');
                  }}
                >
                  导出 Excel（9 列）
                </Button>
              )}
            </Space>
          }
        >
          <Table
            className="b-table story-table"
            rowKey="id" size="small" columns={storyColumns}
            dataSource={shownStories} pagination={{ pageSize: 8 }}
            tableLayout="fixed"
            rowClassName={(s: any) => (s.id === focusStoryId ? 'ant-table-row-selected' : '')}
            onRow={(s: any) => ({
              id: s.id === focusStoryId ? 'focused-story-row' : undefined,
              ref: (el: any) => {
                if (s.id === focusStoryId && el) {
                  setTimeout(() => el.scrollIntoView?.({ behavior: 'smooth', block: 'center' }), 300);
                }
              },
            })}
          />
        </Card>
      </Col>

      {/* 故事编辑弹窗（故事点 / 任务模板 ID 可修改） */}
      <Modal
        title={editingStory?.id ? `编辑用户故事 — ${editingStory.code}` : '新增用户故事'}
        open={!!editingStory} onCancel={() => setEditingStory(null)}
        onOk={() => storyForm.submit()} destroyOnClose width={560}
      >
        <Form
          form={storyForm} layout="vertical"
          onFinish={async (values) => {
            if (editingStory?.id) {
              await storyApi.update(editingStory.id, values);
              message.success('故事已更新');
            } else {
              await storyApi.create({ ...values, requirementId: requirement.id });
              message.success('故事已新增');
            }
            setEditingStory(null);
            load();
          }}
        >
          <Form.Item name="title" label="故事名称" rules={[{ required: true, message: '请输入故事名称' }]}>
            <Input />
          </Form.Item>
          <Form.Item name="featureId" label="所属特性">
            <Select allowClear options={features.map((f) => ({ value: f.id, label: f.name }))} />
          </Form.Item>
          <Space size="large">
            <Form.Item name="storyPoint" label="故事点（计划会可修改）">
              <InputNumber min={0} max={100} />
            </Form.Item>
            <Form.Item name="taskTemplateId" label="任务模板 ID（AI 判定，可修正）">
              <Select style={{ width: 220 }} options={TASK_TEMPLATE_OPTIONS} />
            </Form.Item>
            <Form.Item name="priority" label="优先级">
              <InputNumber min={1} max={5} />
            </Form.Item>
          </Space>
        </Form>
      </Modal>

      {/* 特性编辑弹窗 */}
      <Modal
        title={editingFeature?.id ? '编辑特性' : '新增特性'}
        open={!!editingFeature} onCancel={() => setEditingFeature(null)}
        onOk={() => featureForm.submit()} destroyOnClose
      >
        <Form
          form={featureForm} layout="vertical"
          onFinish={async (values) => {
            if (editingFeature?.id) {
              await featureApi.update(editingFeature.id, values);
            } else {
              await featureApi.create({ ...values, requirementId: requirement.id });
            }
            setEditingFeature(null);
            load();
          }}
        >
          <Form.Item name="name" label="特性名称" rules={[{ required: true, message: '请输入特性名称' }]}>
            <Input />
          </Form.Item>
          <Form.Item name="description" label="特性描述">
            <Input.TextArea rows={3} />
          </Form.Item>
        </Form>
      </Modal>

      {/* AC 澄清抽屉（计划会：澄清确认）；历史版本只读 */}
      <Modal
        title={`验收条件（AC）— ${acsOf?.code || ''}${isHistorical ? ' · 历史版本只读' : ''}`}
        open={!!acsOf} onCancel={() => setAcsOf(null)} footer={null} width={640}
      >
        <List
          dataSource={acs}
          renderItem={(ac: any) => (
            <List.Item
              actions={[
                canClarify ? (
                  <Checkbox
                    key="c"
                    checked={ac.status === 'CLARIFIED'}
                    disabled={!clarifyEnabled}
                    onChange={(e) => toggleClarify(ac, e.target.checked)}
                  >
                    澄清确认
                  </Checkbox>
                ) : null,
              ]}
            >
              <List.Item.Meta
                title={
                  <Space>
                    <code style={{ fontSize: 12 }}>{ac.code}</code>
                    <AcStatusTag status={ac.status} />
                    {ac.acceptedBy && <Tag color="purple">已验收 · {ac.acceptedByName}</Tag>}
                  </Space>
                }
                description={
                  <div>
                    {ac.content}
                    {ac.clarifiedBy && (
                      <div style={{ fontSize: 12, color: '#8a9bb0', marginTop: 4 }}>
                        澄清人：{ac.clarifiedByName} · {formatTime(ac.clarifiedAt)}
                      </div>
                    )}
                  </div>
                }
              />
            </List.Item>
          )}
        />
      </Modal>

      {/* 故事级仓库/模块关联（StoryRepoLink：精调到模块 modulePath） */}
      <Modal
        title={`故事级仓库/模块关联 — ${linkStory?.code || ''}`}
        open={!!linkStory}
        onCancel={() => setLinkStory(null)}
        footer={null}
        width={720}
      >
        <div style={{ display: 'flex', gap: 8, marginBottom: 12, flexWrap: 'wrap' }}>
          <Button size="small" loading={inferring} disabled={!linkEnabled} onClick={inferStoryLinks}>
            AI 精调故事级仓库/模块
          </Button>
          <Tag color="blue">AI 推测</Tag>
          <Tag color="gold">人工指定</Tag>
        </div>
        <Table
          rowKey="id"
          size="small"
          pagination={false}
          dataSource={storyLinks}
          scroll={{ x: 'max-content' }}
          locale={{ emptyText: '暂无故事级仓库/模块关联，可「AI 精调」或下方人工指定' }}
          columns={[
            { title: '仓库', dataIndex: 'repoName', width: 160, render: (n: string, l: any) => <Space size={6}><b>{n}</b>{l.repoKey && <code style={{ fontSize: 11 }}>{l.repoKey}</code>}</Space> },
            { title: '命中模块 modulePath', dataIndex: 'modulePath', width: 280, ellipsis: { showTitle: true }, render: (m: string) => (m ? <code style={{ fontSize: 11 }}>{m}</code> : <Tag>未精确到模块</Tag>) },
            { title: '来源', dataIndex: 'source', width: 90, render: (s: string) => <LinkSourceTag source={s} /> },
            { title: '置信度', dataIndex: 'confidence', width: 100, render: (c: number) => <ConfidenceTag confidence={c} /> },
            {
              title: '操作', width: 80,
              render: (_: any, l: any) => (
                <Button type="link" size="small" danger disabled={!linkEnabled} onClick={() => removeStoryLink(l)}>
                  移除
                </Button>
              ),
            },
          ]}
        />
        {canLinkRepo && (
          <div style={{ marginTop: 12, borderTop: '1px solid #eef1f6', paddingTop: 12 }}>
            <div style={{ fontSize: 12, color: '#8a9bb0', marginBottom: 8 }}>
              人工指定故事级仓库/模块（source=MANUAL）{isHistorical ? ' · 历史版本只读' : ''}
            </div>
            <Space wrap>
              <RepoSelect value={newRepoId} onChange={(v) => { setNewRepoId(v); setNewModulePath(undefined); }} style={{ width: 220 }} />
              <ModuleSelect repoId={newRepoId} value={newModulePath} onChange={(v) => setNewModulePath(v)} style={{ width: 240 }} />
              <Input
                placeholder="关联说明 reason"
                style={{ width: 200 }}
                value={newReason}
                onChange={(e) => setNewReason(e.target.value)}
              />
              <Button type="primary" disabled={!linkEnabled} onClick={addStoryLink}>添加</Button>
            </Space>
          </div>
        )}
      </Modal>

      {/* 版本对比（按 carryKey 对齐的列表级差异） */}
      <FeatureVersionCompareModal
        open={compareOpen}
        requirementId={requirement.id}
        fromVersion={compareFrom}
        toVersion={compareTo}
        versions={versions}
        onClose={() => setCompareOpen(false)}
      />

      {/* 回滚到指定版本（权限点 feature:version-rollback） */}
      <Modal
        title={`回滚到 v${rollbackVersion ?? ''}`}
        open={rollbackVersion != null}
        confirmLoading={rollingBack}
        onCancel={() => setRollbackVersion(null)}
        onOk={async () => {
          if (!rollbackReason.trim()) {
            message.warning('请填写回滚原因（会写入操作记录）');
            return;
          }
          if (rollbackVersion == null) return;
          setRollingBack(true);
          try {
            const resp = await requirementApi.rollbackFeatureVersion(
              requirement.id, rollbackVersion, rollbackReason.trim(),
            );
            const activeNow = resp.data?.data?.activeVersion;
            message.success(`已回滚，当前生效版本为 v${activeNow ?? rollbackVersion}（不删除任何数据）`);
            setRollbackVersion(null);
            setSelectedVersion('latest');
            loadVersions();
            load('latest');
            reload();
            ctx.refreshApprovals();
          } finally {
            setRollingBack(false);
          }
        }}
        okText="确认回滚"
        okButtonProps={{ danger: true }}
      >
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message="回滚只切换「当前版」，不删除任何数据"
          description={`目标版将 active=true，其余版本 active=false 并记录 superseded_at；同时写入一条「版本回滚」操作记录。`}
        />
        <Input.TextArea
          rows={3}
          value={rollbackReason}
          onChange={(e) => setRollbackReason(e.target.value)}
          placeholder="回滚原因（必填），例如：v2 漏掉了监管报送故事"
        />
      </Modal>
    </Row>
  );
}
