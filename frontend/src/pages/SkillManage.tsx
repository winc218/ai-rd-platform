import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert, Button, Card, Checkbox, Drawer, Form, Input, Modal, Popconfirm, Select, Space, Spin, Tooltip,
  Upload, message,
} from 'antd';
import { FileMarkdownOutlined, UploadOutlined } from '@ant-design/icons';
import { skillApi } from '../api';
import { formatTime } from '../api/reject';
import { SkillManifestView } from '../components/SkillManifestView';
import { SkillFingerprint } from '../components/SkillFingerprint';
import { usePermission } from '../stores/auth';
import {
  REBASELINE_BUTTON,
  REBASELINE_CONFIRM_BODY,
  REBASELINE_CONFIRM_TITLE,
  REBASELINE_PERMISSION,
  REBASELINE_TOOLTIP,
  REBASELINE_UNCHANGED_COPY,
  rebaselineDoneCopy,
} from '../utils/skillRebaseline';
import {
  VERSION_ADD_BUTTON,
  VERSION_DISABLE_BUTTON,
  VERSION_DISABLE_CONFIRM_BODY,
  VERSION_DISABLE_CONFIRM_TITLE,
  VERSION_ENABLE_BUTTON,
  VERSION_ENABLE_CONFIRM_BODY,
  VERSION_ENABLE_CONFIRM_TITLE,
  VERSION_OPS_PERMISSION,
  VERSION_SWITCH_BUTTON,
  VERSION_SWITCH_CONFIRM_BODY,
  VERSION_SWITCH_CONFIRM_TITLE,
  disabledDefaultWarnsNextRun,
  switchDoneCopy,
  versionStatusLabel,
  addVersionDoneCopy,
} from '../utils/skillVersionOps';

/**
 * Skill 管理（仅平台管理员）。
 *
 * 版式对齐 03-交互原型 V5.0「Skill 管理」页（原型 1870-1908 行 / CSS 1021-1070 行）：
 * 1. 顶部价值横幅 value-banner（OBS 统一存储 · 不发版即生效）；
 * 2. 紫色「阶段口径说明（重要）」：8 阶段（流程展示）vs 11 阶段（Skill 配置）的对应关系；
 * 3. 蓝色「拖拽改绑阶段」提示条 drag-hint；
 * 4. 卡片头：阶段筛选下拉（全部绑定阶段 + 11 阶段）+「上传 Skill」按钮；
 * 5. 11 个阶段分组**纵向堆叠**，每组 = 圆标阶段号 + 阶段名 + 「共 N 个 · 默认：X」+「同组唯一默认」提示；
 * 6. 组内为固定列宽表格（Skill 名称 / 版本 / 状态 / 更新时间 / 操作），行可拖拽改绑阶段；
 * 7. 卡片底部 obs-note：同组唯一默认 + OBS 版本目录不可变约束。
 *
 * 与后端的字段约定：
 * - 版本 => latestVersion（缺失降级为 '-'）；
 * - 状态 => enabled（可点击切换，切换启用/停用复用 skillApi.setStatus）；
 * - 更新时间 => 优先取 updatedAt / updateTime / updatedTime，均无则显示 '-'（不伪造数据）。
 *   V14 起后端 skill 表已有 created_at / updated_at，SkillService.toVO 返回
 *   `yyyy-MM-dd HH:mm:ss` 格式的 updatedAt（任何写操作——上传/改绑阶段/设默认/启停/改名——都会刷新）；
 * - 「已被流程引用」=> 列表接口无引用标记字段，故在删除被后端以 409 拒绝后于行内提示。
 */

/**
 * 版本列表项（后端 `SkillService#versionsOf` 的 VO）。
 *
 * 只声明页面真的读的字段——写成 `any` 时，后端漏回一个字段不会有任何编译期提示，
 * 界面就会安静地显示成「未记录」，看起来像"这条版本本来就没基线"，与"接口没给"没法区分。
 *
 * `templateSha256` 为空/缺失 = 该版本未采集正文基线（内置种子、或 V48 之前落库的历史版本），
 * 由 `SkillFingerprint` 显示「未记录」。
 */
interface SkillVersion {
  id: number;
  version: string;
  status: string;
  frontMatter?: string | null;
  manifest?: Record<string, any> | null;
  promptTemplate?: string;
  contentSha256?: string;
  templateSha256?: string;
}

export default function SkillManage() {
  const [groups, setGroups] = useState<any[]>([]);
  /** 是否已完成首次加载（区分「还没加载」与「加载完确实为空」）。 */
  const [loaded, setLoaded] = useState(false);
  /** 列表加载失败文案（null = 无错误）。 */
  const [loadError, setLoadError] = useState<string | null>(null);
  const [stageFilter, setStageFilter] = useState<string>('');
  const [uploadOpen, setUploadOpen] = useState(false);
  const [detailOf, setDetailOf] = useState<any>(null);
  const [versions, setVersions] = useState<SkillVersion[]>([]);
  /**
   * 重建内容基线的权限（V50 的 skill:rebaseline，只授平台管理员）。
   * 无权限时不渲染这个按钮——而不是渲染后让接口回 403：
   * 一个"点了必然失败"的按钮会让人以为功能坏了。
   */
  const canRebaseline = usePermission(REBASELINE_PERMISSION);
  /**
   * 版本运维（换版 + 启停）的权限（V51 的 skill:version-ops，只授平台管理员）。
   * 与 canRebaseline 同样的理由：无权限就不渲染，而不是渲染出来必然 403。
   * 刻意不复用 skill:update——那个点开发也有，而启停会改变生产走哪个版本的提示词。
   */
  const canVersionOps = usePermission(VERSION_OPS_PERMISSION);
  /**
   * 追加版本的权限（skill:update）。与换版/启停分开：追加只是"多一个候选"，
   * 不改变哪一版在生效，所以不占用 skill:version-ops 这个更敏感的点。
   * 没有这个入口的话，每条 Skill 永远只有一个版本，换版就无从谈起。
   */
  const canAddVersion = usePermission('skill:update');
  const [editOf, setEditOf] = useState<any>(null);
  const [dragSkill, setDragSkill] = useState<any>(null);
  const [dragOverStage, setDragOverStage] = useState<string>('');
  /**
   * 被拖拽 Skill 的同步引用：HTML5 dragstart 与 drop 可能落在同一帧，
   * 仅靠 state 会在 drop 时读到旧值（null），故以 ref 作为判定依据。
   */
  const dragRef = useRef<any>(null);
  /** 删除被拒（被流程引用）后的行内标记：key = skill.id。 */
  const [referencedIds, setReferencedIds] = useState<Record<string, boolean>>({});
  const [form] = Form.useForm();
  const [editForm] = Form.useForm();

  const load = async () => {
    /**
     * v1.2 Bug 1：原先 `resp.data.data || []` 会把失败响应的 null 静默变成空数组，
     * 叠加 `load().catch(() => undefined)`，用户看到的是「无匹配 Skill」（像是系统里一个都没有），
     * 而不是「加载失败 / 请重新登录」。
     *
     * <p>现在区分三态：成功有数据 / 成功但确实为空 / 加载失败（含 401 由拦截器跳登录）。</p>
     */
    setLoadError(null);
    try {
      const resp = await skillApi.list();
      const data = resp.data?.data;
      setGroups(Array.isArray(data) ? data : []);
      setLoaded(true);
    } catch (err: any) {
      if (err?.__airdUnauthorized) {
        return;   // 拦截器已跳登录页
      }
      const status = err?.response?.status;
      setGroups([]);
      setLoaded(true);
      setLoadError(
        status
          ? `Skill 列表加载失败（HTTP ${status}）：${err?.response?.data?.message || '请稍后重试'}`
          : `Skill 列表加载失败：${err?.message || '网络异常'}`,
      );
      // eslint-disable-next-line no-console
      console.error('[skill-manage] 列表加载失败', err);
    }
  };

  useEffect(() => {
    load();
  }, []);

  /** 全部阶段选项（来自后端 11 阶段分组，保序）。 */
  const stageOptions = useMemo(
    () => groups.map((g) => ({
      value: g.stage as string,
      label: `${g.stageOrder}. ${g.stageName}`,
    })),
    [groups],
  );

  /** 当前展示的分组：命中筛选则仅展示该阶段。 */
  const visibleGroups = useMemo(
    () => (stageFilter ? groups.filter((g) => g.stage === stageFilter) : groups),
    [groups, stageFilter],
  );

  const doUpload = async (values: any) => {
    const file = values.file?.fileList?.[0]?.originFileObj || values.file?.[0]?.originFileObj;
    if (!file) {
      message.warning('请选择 SKILL.md 文件');
      return;
    }
    await skillApi.upload(values.skillCode, values.stage, file);
    message.success('Skill 已上传并登记（默认非默认启用）');
    setUploadOpen(false);
    form.resetFields();
    load();
  };

  const openDetail = async (skill: any) => {
    setDetailOf(skill);
    setVersions([]);
    try {
      const resp = await skillApi.versions(skill.id);
      setVersions(resp.data.data || []);
    } catch {
      /* 拦截器已提示 */
    }
  };

  /** 改绑阶段（拖拽 / 弹窗共用）。 */
  const rebind = async (skill: any, targetStage: string, makeDefault = false) => {
    await skillApi.rebindStage(skill.id, targetStage, makeDefault);
    message.success(`已移动到「${stageLabelOf(targetStage)}」分组`);
    load();
  };

  /**
   * 重建内容基线（P0-2b）。
   *
   * <p>这是本页唯一一个"承认既有内容"的动作：装配期发现库里的正文与基线不一致会 422 拦截，
   * 而在此之前产品里没有任何入口能把基线更新成当前内容。点它之前必须让管理员看清
   * "这会让现在这份正文变成合法基线"——所以确认文案走 utils 里的单一出处，不在这里手写。</p>
   */
  const rebaseline = async (versionId: number) => {
    if (!detailOf) return;
    try {
      const resp = await skillApi.rebaselineVersion(detailOf.id, versionId);
      const data = resp.data.data || {};
      message.success(data.changed === false
        ? REBASELINE_UNCHANGED_COPY
        : rebaselineDoneCopy(data.previousSha256, data.templateSha256));
      await openDetail(detailOf);
    } catch {
      /* 拦截器已提示（403 说明当前账号没有 skill:rebaseline） */
    }
  };

  /**
   * 版本启停（A7）。
   *
   * <p>停用的如果正是默认版本，用 warning 而不是 success：这不是"做完了"，
   * 是"做完了，但下一个需求会停下来"。用 success 一闪而过，操作者根本不会读到后果。</p>
   */
  const toggleVersion = async (version: any, enabled: boolean) => {
    if (!detailOf) return;
    try {
      const resp = await skillApi.setVersionStatus(detailOf.id, version.id, enabled);
      const data = resp.data.data || {};
      if (!enabled && data.blockedNextRun === true) {
        message.warning(disabledDefaultWarnsNextRun(version.version), 8);
      } else {
        message.success(enabled ? `v${version.version} 已启用` : `v${version.version} 已停用`);
      }
      await openDetail(detailOf);
    } catch {
      /* 拦截器已提示（403 权限 / 409 只剩一个启用版本） */
    }
  };

  /** 换版（A7「换版需确认」）。确认框由 Popconfirm 承担，这里只管调用与回执。 */
  const switchVersion = async (version: any) => {
    if (!detailOf) return;
    try {
      const resp = await skillApi.setDefaultVersion(detailOf.id, version.version);
      const data = resp.data.data || {};
      message.success(data.changed === false
        ? `默认版本已经是 v${version.version}，未做改动。`
        : switchDoneCopy(data.previousVersion, data.defaultVersion));
      await openDetail(detailOf);
    } catch {
      /* 拦截器已提示（403 权限 / 409 该版本已停用或不存在） */
    }
  };

  /**
   * 追加版本（A7 前置）。
   *
   * <p>回执必须说"还没生效"。只说"已上传"会让用户以为新提示词已经在跑，
   * 而下一个需求用的其实还是旧版本——那时他会去怀疑模型，而不是回来看默认版本。</p>
   */
  const addVersionFile = async (file: File) => {
    if (!detailOf) return false;
    try {
      const resp = await skillApi.addVersion(detailOf.id, file);
      const data = resp.data.data || {};
      message.success(addVersionDoneCopy(data.version, data.defaultVersion));
      await openDetail(detailOf);
    } catch {
      /* 拦截器已提示（409 版本号重复 / 400 清单不合法） */
    }
    return false;
  };

  const stageLabelOf = (stage: string) => {
    const hit = stageOptions.find((o) => o.value === stage);
    return hit ? hit.label.replace(/^\d+\.\s*/, '') : stage;
  };

  /** 状态切换（已启用 <-> 已停用）；默认 Skill 停用会被后端拒绝。 */
  const toggleStatus = async (skill: any) => {
    try {
      await skillApi.setStatus(skill.id, !skill.enabled);
      message.success(skill.enabled ? '已停用' : '已启用');
      load();
    } catch {
      /* 拦截器已提示（默认 Skill 不可停用） */
    }
  };

  /** 设为默认（同阶段唯一）。 */
  const setDefault = async (skill: any) => {
    try {
      await skillApi.setDefault(skill.id);
      message.success(`已设为「${stageLabelOf(skill.stage)}」阶段的默认 Skill`);
      load();
    } catch {
      /* 拦截器已提示 */
    }
  };

  /** 删除：被流程引用/默认 会被后端 409 拒绝，此时在行内标记「已被流程引用」。 */
  const removeSkill = async (skill: any) => {
    try {
      await skillApi.remove(skill.id);
      message.success('已删除');
      load();
    } catch (e: any) {
      const msg: string = e?.response?.data?.message || '';
      if (msg.includes('引用')) {
        setReferencedIds((prev) => ({ ...prev, [String(skill.id)]: true }));
      }
    }
  };

  /** 打开「修改」弹窗（改绑定阶段 + 可勾选设为默认）。 */
  const openEdit = (skill: any) => {
    setEditOf(skill);
    editForm.setFieldsValue({ stage: skill.stage, makeDefault: false });
  };

  const submitEdit = async (values: any) => {
    if (!editOf) return;
    const target: string = values.stage;
    const makeDefault: boolean = !!values.makeDefault;
    try {
      if (target === editOf.stage) {
        if (makeDefault) {
          await skillApi.setDefault(editOf.id);
          message.success('已设为该阶段默认 Skill');
        } else {
          message.info('未做任何变更（绑定阶段未变化）');
        }
      } else {
        await rebind(editOf, target, makeDefault);
      }
      setEditOf(null);
      load();
    } catch {
      /* 拦截器已提示（目标阶段已有默认等） */
    }
  };

  /** 行首字图标配色：按 skillCode 稳定散列（纯展示装饰，不涉及业务数据）。 */
  const iconColor = (code: string) => {
    const palette = ['#1b4a8b', '#7a4fd3', '#c88a1a', '#0d7f8a', '#c7363e', '#12a150', '#e8831a', '#3f6fb5'];
    let hash = 0;
    const text = code || '';
    for (let i = 0; i < text.length; i += 1) {
      hash = (hash * 31 + text.charCodeAt(i)) % 100000;
    }
    return palette[hash % palette.length];
  };

  /** 更新时间：统一走 formatTime（北京时间），后端未返回该字段时如实显示 '-'。 */
  const updatedText = (s: any): string | null => {
    const raw = s.updatedAt || s.updateTime || s.updatedTime || s.lastModifiedAt;
    if (!raw) return null;
    const text = formatTime(raw);
    return text === '—' ? null : text;
  };

  const groupMeta = (g: any) => {
    const list: any[] = g.skills || [];
    if (list.length === 0) return <span>暂无</span>;
    const def = list.find((s) => s.isDefault);
    return (
      <span>
        共 {list.length} 个 · 默认：
        {def ? def.name : <span style={{ color: '#d9363e' }}>未设置默认</span>}
      </span>
    );
  };

  /** 单个阶段分组内的表格（列宽由 .skill-table 的 nth-child 固定，保证 11 张表上下对齐）。 */
  const renderTable = (g: any) => {
    const list: any[] = g.skills || [];
    return (
      <table className="skill-table">
        <thead>
          <tr>
            <th>Skill 名称</th>
            <th>版本</th>
            <th>状态</th>
            <th>更新时间</th>
            <th className="col-ops">操作</th>
          </tr>
        </thead>
        <tbody>
          {list.map((s: any) => {
            const time = updatedText(s);
            const referenced = !!referencedIds[String(s.id)] || !!s.referenced || !!s.referencedByPipeline;
            return (
              <tr
                key={s.id}
                draggable
                className={`${s.isDefault ? 'is-default' : ''} ${dragSkill && dragSkill.id === s.id ? 'dragging' : ''}`}
                onDragStart={() => {
                  dragRef.current = s;
                  setDragSkill(s);
                }}
                onDragEnd={() => {
                  dragRef.current = null;
                  setDragSkill(null);
                  setDragOverStage('');
                }}
              >
                <td className="col-name">
                  <div className="st-name">
                    <span
                      className="st-ic"
                      style={{ background: `linear-gradient(135deg, ${iconColor(s.skillCode)}, ${iconColor(s.skillCode)}cc)` }}
                      title="点击查看详情"
                      onClick={() => openDetail(s)}
                    >
                      {(s.name || s.skillCode || '?').slice(0, 1)}
                    </span>
                    <span
                      className="st-nm"
                      title={`${s.name || ''} · 点击查看详情`}
                      onClick={() => openDetail(s)}
                    >
                      {s.name || s.skillCode}
                    </span>
                    {s.isDefault && <span className="tag blue">默认</span>}
                    <span className="st-code">{s.skillCode}</span>
                    {referenced && <span className="ref-hint">已被流程引用</span>}
                  </div>
                </td>
                <td className="col-ver">{s.latestVersion ? `v${s.latestVersion}` : '-'}</td>
                <td className="col-state">
                  <span
                    className={`tag ${s.enabled ? 'green' : 'gray'} clickable`}
                    title="点击切换启用/停用"
                    onClick={() => toggleStatus(s)}
                  >
                    <span className="dot" />
                    {s.enabled ? '已启用' : '已停用'}
                  </span>
                </td>
                <td className="col-time">
                  {time || (
                    <Tooltip title="后端 Skill 实体未提供更新时间字段（VO 未返回），故显示 '-'">
                      <span>-</span>
                    </Tooltip>
                  )}
                </td>
                <td className="col-ops">
                  <span className="ops-link">
                    <button
                      className="link-btn"
                      disabled={!!s.isDefault || !s.enabled}
                      title={s.isDefault ? '已是本阶段默认 Skill' : (!s.enabled ? '已停用的 Skill 不可设为默认' : '设为该阶段默认启用 Skill')}
                      onClick={() => setDefault(s)}
                    >
                      设为默认
                    </button>
                    <button className="link-btn" onClick={() => openEdit(s)}>修改</button>
                    <Popconfirm
                      title="删除该 Skill？"
                      description="被流程引用 / 默认启用的 Skill 将被拒绝删除"
                      okText="删除"
                      cancelText="取消"
                      onConfirm={() => removeSkill(s)}
                    >
                      <button className="link-btn danger">删除</button>
                    </Popconfirm>
                  </span>
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    );
  };

  return (
    <div>
      {/* ① 价值横幅 */}
      <div className="value-banner">
        <div className="vb-ic">
          <svg viewBox="0 0 24 24"><path d="M12 2l2.4 4.9 5.4.8-3.9 3.8.9 5.4-4.8-2.5-4.8 2.5.9-5.4L4.2 7.7l5.4-.8L12 2z" /></svg>
        </div>
        <div>
          <div className="vb-t">全公司共用同一套 Skill，保证同一需求经同一套流程产出一致</div>
          <div className="vb-d">
            Skill 包统一存于 <b>华为 OBS</b>（<code>obs://ai-rd-platform/skills/{'{skillCode}'}/{'{version}'}/SKILL.md</code>）；
            改 Prompt 只需更新 Skill，<b>不发版即生效</b>，能力可沉淀、可复用、可运营。
          </div>
        </div>
      </div>

      {/* ② 阶段口径说明（紫） */}
      <div className="alert-purple-note">
        <b>阶段口径说明（重要）：</b>需求「<b>流程展示</b>」用 <b>8 阶段</b>（面向用户，合并后）；Skill「<b>配置</b>」用 <b>11 阶段</b>（面向配置，区分「生成」与「评审」）。对应关系：8 阶段的 ⑤代码生成+评审 = 11 阶段的 ⑤代码生成 + ⑥代码评审；⑥单测生成+验证 = ⑦单测生成 + ⑧单测评审；⑦接口案例生成+测试 = ⑨接口案例生成 + ⑩接口测试；其余阶段一一对应。
      </div>

      {/* ③ 拖拽提示（蓝） */}
      <div className="drag-hint">
        <svg viewBox="0 0 24 24"><path d="M9 11.75c-.69 0-1.25.56-1.25 1.25s.56 1.25 1.25 1.25 1.25-.56 1.25-1.25-.56-1.25-1.25-1.25zm0-4c-.69 0-1.25.56-1.25 1.25S8.31 10.25 9 10.25s1.25-.56 1.25-1.25S9.69 7.75 9 7.75zM12.75 3v18h1.5V3h-1.5z" /></svg>
        <span>
          <b>拖拽改绑阶段：</b>按住任意 Skill 行，将其<b>拖到目标阶段分组</b>后松开，即把该 Skill 改绑到该阶段；也可点行内「修改」通过下拉选择调整绑定阶段。
        </span>
      </div>

      {/* ④ 卡片：Skill 列表（纵向分组 + 组内表格） */}
      <Card
        title="Skill 列表（按 11 个阶段分组）"
        extra={(
          <Space size={10} wrap>
            <Select
              size="small"
              style={{ width: 190 }}
              value={stageFilter || '__ALL__'}
              onChange={(v) => setStageFilter(v === '__ALL__' ? '' : String(v))}
              options={[
                { value: '__ALL__', label: '全部绑定阶段' },
                ...stageOptions.map((o) => ({ value: o.value, label: `${o.label.replace(/^\d+\.\s*/, '')}（${o.label.split('.')[0]}）` })),
              ]}
            />
            <Button type="primary" icon={<UploadOutlined />} onClick={() => setUploadOpen(true)}>
              上传 Skill
            </Button>
          </Space>
        )}
        styles={{ body: { padding: '14px 16px' } }}
      >
        {visibleGroups.map((g) => (
          <div
            key={g.stage}
            className={`skill-stage-group ${dragOverStage === g.stage ? 'drop-target' : ''}`}
            onDragOver={(e) => {
              e.preventDefault();
              if (dragOverStage !== g.stage) setDragOverStage(g.stage);
            }}
            onDragLeave={() => {
              if (dragOverStage === g.stage) setDragOverStage('');
            }}
            onDrop={async (e) => {
              e.preventDefault();
              setDragOverStage('');
              const moving = dragRef.current || dragSkill;
              dragRef.current = null;
              setDragSkill(null);
              if (moving && moving.stage !== g.stage) {
                try {
                  await rebind(moving, g.stage);
                } catch {
                  /* 拦截器已提示（目标阶段已有默认等） */
                }
              }
            }}
          >
            <div className="skg-head">
              <div className="skg-no">{g.stageOrder}</div>
              <div className="skg-name">{g.stageName}</div>
              <div className="skg-meta">{groupMeta(g)}</div>
              <div className="skg-right">
                {(g.skills || []).length > 1 && <span className="skg-hint">同组唯一默认</span>}
              </div>
            </div>
            <div className="skg-body">
              {(g.skills || []).length === 0
                ? <div className="skg-empty">该阶段暂无 Skill，请点击右上角「上传 Skill」并绑定到本阶段</div>
                : renderTable(g)}
            </div>
          </div>
        ))}
        {visibleGroups.length === 0 && (
          loadError ? (
            <Alert
              type="error" showIcon data-testid="skill-load-error"
              message="Skill 列表加载失败"
              description={loadError}
              action={(
                <Button size="small" type="primary" onClick={() => { setLoaded(false); load(); }}>
                  重试
                </Button>
              )}
            />
          ) : !loaded ? (
            <div className="skg-empty"><Spin size="small" /> 加载中…</div>
          ) : stageFilter ? (
            <div className="skg-empty">该阶段下暂无匹配的 Skill（当前筛选：{stageFilter}）</div>
          ) : (
            <div className="skg-empty">系统内暂无任何 Skill，请点击右上角「上传 Skill」</div>
          )
        )}
        {visibleGroups.length > 0 && (
          <div style={{ paddingTop: 2 }}>
            <div className="obs-note">
              <svg viewBox="0 0 24 24"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-6h2v6zm0-8h-2V7h2v2z" /></svg>
              <span>
                约束：<b>同一阶段分组下仅允许唯一一个「默认启用」Skill</b>（设为默认时，同组其他 Skill 自动取消默认）；
                存储位置 <b>华为 OBS</b> · bucket <code>ai-rd-platform</code> · 版本目录<b>不可变</b>。
              </span>
            </div>
          </div>
        )}
      </Card>

      {/* 上传弹窗 */}
      <Modal
        title="上传 Markdown 技能包（SKILL.md）"
        open={uploadOpen}
        onCancel={() => setUploadOpen(false)}
        onOk={() => form.submit()}
        destroyOnClose
      >
        <Form form={form} layout="vertical" onFinish={doUpload}>
          <Form.Item name="skillCode" label="Skill 编码（唯一）" rules={[{ required: true, message: '请输入编码' }]}>
            <Input placeholder="如 feasibility_review" />
          </Form.Item>
          <Form.Item name="stage" label="绑定阶段（11 阶段）" rules={[{ required: true, message: '请选择阶段' }]}>
            <Select options={stageOptions} placeholder="选择绑定阶段" />
          </Form.Item>
          <Form.Item name="file" label="SKILL.md 文件" rules={[{ required: true, message: '请上传文件' }]}>
            <Upload.Dragger beforeUpload={() => false} maxCount={1} accept=".md,.markdown">
              <p className="ant-upload-drag-icon"><FileMarkdownOutlined /></p>
              <p className="ant-upload-text">点击或拖拽 SKILL.md 到此上传</p>
              <p className="ant-upload-hint">
                front-matter 必填 name / stage / version，以及能力清单 provides（提供什么）与
                outputs（产出什么，写成 `- name: xxx` + `type: yyy`）；requires / inputs / apiRange 选填。
              </p>
            </Upload.Dragger>
          </Form.Item>
        </Form>
      </Modal>

      {/* 修改弹窗：改绑定阶段（可勾选设为默认） */}
      <Modal
        title={`修改 Skill — ${editOf?.name || ''}`}
        open={!!editOf}
        onCancel={() => setEditOf(null)}
        onOk={() => editForm.submit()}
        destroyOnClose
      >
        <Form form={editForm} layout="vertical" onFinish={submitEdit}>
          <Form.Item label="Skill 编码">
            <Input value={editOf?.skillCode} disabled />
          </Form.Item>
          <Form.Item label="当前绑定阶段">
            <Input value={editOf ? `${stageLabelOf(editOf.stage)}` : ''} disabled />
          </Form.Item>
          <Form.Item
            name="stage"
            label="改绑定阶段（11 阶段）"
            rules={[{ required: true, message: '请选择目标阶段' }]}
          >
            <Select options={stageOptions} placeholder="选择目标绑定阶段" />
          </Form.Item>
          <Form.Item name="makeDefault" valuePropName="checked">
            <Checkbox>同时设为该阶段默认启用 Skill（同阶段唯一默认）</Checkbox>
          </Form.Item>
        </Form>
      </Modal>

      {/* 详情抽屉：元数据 + 版本列表 */}
      <Drawer
        title={`Skill 详情 — ${detailOf?.name || ''}`}
        open={!!detailOf}
        onClose={() => setDetailOf(null)}
        width={640}
      >
        {detailOf && (
          <>
            <Card size="small" title="元数据" style={{ marginBottom: 12 }}>
              <p>编码：<code>{detailOf.skillCode}</code></p>
              <p>绑定阶段：{detailOf.stageName}　版本：{detailOf.latestVersion}</p>
              <p>状态：{detailOf.enabled ? '已启用' : '已停用'}{detailOf.isDefault ? '（本阶段默认）' : ''}</p>
              <p>
                存储路径（OBS 抽象，默认本地磁盘）：
                <code>{detailOf.obsPrefix || `skills/${detailOf.skillCode}/${detailOf.latestVersion}/`}</code>
              </p>
              <p>负责人：{detailOf.owner || '-'}</p>
              <p>
                更新时间：
                {updatedText(detailOf) || <Tooltip title="后端未返回更新时间字段"><span>-</span></Tooltip>}
              </p>
            </Card>
            <Card
              size="small"
              title="版本列表（Prompt 模板）"
              // 追加版本的入口。没有它，每条 Skill 永远只有一个版本（POST /skills 对已存在编码
              // 一律 409），"换版"就没有可换的对象——这是 A7 能成立的前提。
              extra={canAddVersion && detailOf ? (
                <Upload accept=".md,.markdown" showUploadList={false} beforeUpload={addVersionFile}>
                  <Button size="small" icon={<UploadOutlined />} data-testid="skill-version-add">
                    {VERSION_ADD_BUTTON}
                  </Button>
                </Upload>
              ) : null}
            >
              {versions.length === 0 && <div style={{ color: '#8a9bb0', fontSize: 12 }}>暂无版本记录</div>}
              {versions.map((v) => (
                <Card
                  key={v.id}
                  size="small"
                  type="inner"
                  // 状态与"是否当前默认"直接写在标题上：这两个信息决定用户下一步点哪个按钮。
                  // status 是 ENABLED/DISABLED 这种库里的值，页面上不许原样露出来。
                  title={`v${v.version} · ${versionStatusLabel(v.status)}`
                    + (detailOf?.defaultVersion === v.version ? ' · 当前默认' : '')}
                  style={{ marginBottom: 8 }}
                >
                  {/* 能力清单：提供能力 / 输出默认展开，依赖平台能力 / 输入可展开；
                      apiRange 不展示（平台没有对外版本号，见组件注释）。
                      manifest 缺失时组件自己用 frontMatter 降级解析，解析失败按空态处理。 */}
                  <SkillManifestView
                    manifest={v.manifest}
                    frontMatter={v.frontMatter}
                    builtin={detailOf?.builtin === true}
                  />
                  {/* 内容指纹：紧贴清单下方，一眼看出这条版本有没有采集过正文基线。
                      只说「记录 / 未记录」——比对只发生在装配那一刻，不替它背书。 */}
                  <SkillFingerprint templateSha256={v.templateSha256} />
                  {/* 版本运维（A7）：启停 + 换版。仅管理员可见；按钮名与文案同源
                      （都取自 utils/skillVersionOps），避免出现"文案让你点【换版】但按钮叫别的"。
                      换版做成 Popconfirm 而不是下拉框即时生效，是 A7 原文「换版需确认」的要求：
                      它改的是整条 Skill 的默认版本，之后所有新需求都受影响，不该一键滑过。 */}
                  {canVersionOps && (
                    <div style={{ margin: '4px 0 8px', display: 'flex', gap: 8, flexWrap: 'wrap' }}>
                      {v.status === 'ENABLED' ? (
                        <Popconfirm
                          title={VERSION_DISABLE_CONFIRM_TITLE}
                          description={
                            <div style={{ maxWidth: 380, whiteSpace: 'pre-wrap', fontSize: 12 }}>
                              {VERSION_DISABLE_CONFIRM_BODY}
                            </div>
                          }
                          okText="确认停用"
                          cancelText="取消"
                          onConfirm={() => toggleVersion(v, false)}
                        >
                          <Button size="small" danger data-testid={`skill-version-disable-${v.id}`}>
                            {VERSION_DISABLE_BUTTON}
                          </Button>
                        </Popconfirm>
                      ) : (
                        <Popconfirm
                          title={VERSION_ENABLE_CONFIRM_TITLE}
                          description={
                            <div style={{ maxWidth: 380, fontSize: 12 }}>
                              {VERSION_ENABLE_CONFIRM_BODY}
                            </div>
                          }
                          okText="确认启用"
                          cancelText="取消"
                          onConfirm={() => toggleVersion(v, true)}
                        >
                          <Button size="small" data-testid={`skill-version-enable-${v.id}`}>
                            {VERSION_ENABLE_BUTTON}
                          </Button>
                        </Popconfirm>
                      )}
                      <Tooltip title={v.status === 'ENABLED'
                        ? '把这个版本设为该 Skill 的默认版本（需确认）。'
                        : '已停用的版本不能设为默认；请先【启用版本】。'}>
                        <span>
                          <Popconfirm
                            title={VERSION_SWITCH_CONFIRM_TITLE(v.version)}
                            description={
                              <div style={{ maxWidth: 380, whiteSpace: 'pre-wrap', fontSize: 12 }}>
                                {VERSION_SWITCH_CONFIRM_BODY}
                              </div>
                            }
                            okText="确认换版"
                            cancelText="取消"
                            disabled={v.status !== 'ENABLED'}
                            onConfirm={() => switchVersion(v)}
                          >
                            <Button
                              size="small"
                              data-testid={`skill-version-switch-${v.id}`}
                              disabled={v.status !== 'ENABLED'}
                            >
                              {VERSION_SWITCH_BUTTON}
                            </Button>
                          </Popconfirm>
                        </span>
                      </Tooltip>
                    </div>
                  )}
                  {/* 重建基线（P0-2b）：仅管理员可见，且必须二次确认。
                      文案统一取自 utils/skillRebaseline，避免页面里出现第二份"会做什么"的说法。 */}
                  {canRebaseline && (
                    <div style={{ margin: '4px 0 8px' }}>
                      <Popconfirm
                        title={REBASELINE_CONFIRM_TITLE}
                        description={
                          <div style={{ maxWidth: 360, whiteSpace: 'pre-wrap', fontSize: 12 }}>
                            {REBASELINE_CONFIRM_BODY}
                          </div>
                        }
                        okText="确认重建"
                        cancelText="取消"
                        onConfirm={() => rebaseline(v.id)}
                      >
                        <Tooltip title={REBASELINE_TOOLTIP}>
                          <Button size="small" data-testid={`skill-rebaseline-${v.id}`}>
                            {REBASELINE_BUTTON}
                          </Button>
                        </Tooltip>
                      </Popconfirm>
                    </div>
                  )}
                  <pre style={{ whiteSpace: 'pre-wrap', fontSize: 12, maxHeight: 300, overflow: 'auto' }}>
                    {v.promptTemplate}
                  </pre>
                </Card>
              ))}
            </Card>
          </>
        )}
      </Drawer>
    </div>
  );
}
