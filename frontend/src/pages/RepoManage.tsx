import React, { useCallback, useEffect, useState } from 'react';
import {
  Alert, Button, Card, Empty, Form, Input, Modal, Radio, Select, Space, Table, Tag, Tooltip, message,
} from 'antd';
import {
  DeleteOutlined, EditOutlined, PlusOutlined, ProfileOutlined, ReloadOutlined, ThunderboltOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { REPO_STATUS_OPTIONS, REPO_TYPE_OPTIONS, repoApi, repoIndexApi } from '../api/repo';
import { RepoProviderTag, EmbeddingModeTag, IndexStatusTag, ProfileStatusTag, RepoStatusTag, RepoTypeTag } from '../components/RepoTag';
import {
  REPO_PROVIDER_OPTIONS, providerPatchForSave, resolveEditProvider,
} from '../utils/repoProvider';
import { usePermission } from '../stores/auth';

/**
 * 仓库管理页（PRD §6.1 / 07 §9.1）。
 *
 * 仓库列表（名称/repoKey/类型/状态/技术栈/负责人/模块数/索引状态）+ 注册/编辑 +
 * 启停 + 删除（被引用不可删、二次确认、优先停用）+ 触发全量索引 + 索引状态展示。
 * 仅平台管理员（权限点 `repo:manage`）可操作。
 */
export default function RepoManage() {
  const [list, setList] = useState<any[]>([]);
  const [loading, setLoading] = useState(false);
  const [view, setView] = useState<'cards' | 'table'>('cards');
  const [typeFilter, setTypeFilter] = useState<string | undefined>();
  const [statusFilter, setStatusFilter] = useState<string | undefined>();
  const [keyword, setKeyword] = useState('');
  const [editOpen, setEditOpen] = useState(false);
  const [editing, setEditing] = useState<any>(null);
  const [form] = Form.useForm();
  const navigate = useNavigate();
  const canManage = usePermission('repo:manage');

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const resp = await repoApi.list({ keyword: keyword || undefined, type: typeFilter, status: statusFilter });
      setList(resp.data.data || []);
    } finally {
      setLoading(false);
    }
  }, [keyword, typeFilter, statusFilter]);

  useEffect(() => {
    load().catch(() => undefined);
  }, [load]);

  const openEdit = (r: any) => {
    if (!canManage) {
      message.warning('仅平台管理员（repo:manage）可维护仓库');
      return;
    }
    setEditing(r || null);
    form.resetFields();
    if (r) {
      form.setFieldsValue({
        name: r.name, repoKey: r.repoKey, gitlabUrl: r.gitlabUrl, responsibility: r.responsibility,
        techStack: r.techStack, type: r.type, defaultBranch: r.defaultBranch, ownerId: r.ownerId,
        // provider 必须取自这条记录本身，不能写死默认值：否则编辑一个 GitHub 仓库时
        // 表单显示 GitLab，用户不碰这一项直接保存，就把平台悄悄改回去了。
        provider: resolveEditProvider(r),
      });
    } else {
      form.setFieldsValue({ type: 'BACKEND', defaultBranch: 'main', provider: 'GITLAB' });
    }
    setEditOpen(true);
  };

  const save = async (values: any) => {
    const payload = { ...values };
    // 托管平台：编辑时未改动就不带这个字段（后端 update 里 null = 不修改，
    // 但显式传值会覆盖，所以「没改」必须是真的不带，而不是「带一个相同值」）。
    const providerPatch = providerPatchForSave(editing?.provider, values.provider, Boolean(editing?.id));
    delete payload.provider;
    Object.assign(payload, providerPatch);
    if (editing?.id) {
      delete payload.repoKey;
      await repoApi.update(editing.id, payload);
      message.success(`已更新仓库「${values.name}」`);
    } else {
      await repoApi.create(payload);
      message.success(`已新增仓库「${values.name}」（待触发全量索引建立仓库记忆）`);
    }
    setEditOpen(false);
    load();
  };

  const toggleStatus = async (r: any) => {
    const next = r.status === 'DISABLED' ? 'ACTIVE' : 'DISABLED';
    await repoApi.setStatus(r.id, next);
    message.success(`仓库「${r.name}」已${next === 'DISABLED' ? '停用' : '启用'}`);
    load();
  };

  const confirmDelete = (r: any) => {
    // 删除保护：优先停用；删除需二次确认（confirm=true）
    Modal.confirm({
      title: '删除仓库 · 二次确认',
      okText: '确认删除',
      okButtonProps: { danger: true },
      cancelText: '取消',
      icon: null,
      content: (
        <div>
          <Alert
            type="warning"
            showIcon
            style={{ marginBottom: 12 }}
            message={
              <b>
                该仓库若被需求/故事/代码生成任务引用则<b>不可删除</b>（提示"已被 N 个需求引用"）。
                删除后其模块清单、档案与仓库记忆将一并移除，操作不可撤销。<b>建议优先「停用」</b>。
              </b>
            }
          />
          <div style={{ fontSize: 13 }}>
            仓库：<b>{r.name}</b>（<code>{r.repoKey}</code>）
          </div>
        </div>
      ),
      onOk: async () => {
        try {
          await repoApi.remove(r.id, true);
          message.success('仓库已删除');
          load();
        } catch {
          /* 被引用 → 后端 409，拦截器已提示 */
        }
      },
    });
  };

  const triggerFullIndex = async (r: any) => {
    await repoIndexApi.full(r.id, r.defaultBranch);
    message.success(`已触发全量索引（${r.name}）`);
    load();
  };

  const indexOf = (r: any) => (
    <Space size={4} wrap>
      <IndexStatusTag status={r.status === 'INDEXING' ? 'INDEXING' : r.hasConfirmedProfile ? 'INDEXED' : 'NOT_INDEXED'} />
      <EmbeddingModeTag mode="KEYWORD" />
      <ProfileStatusTag status={r.hasConfirmedProfile ? 'CONFIRMED' : 'NONE'} />
    </Space>
  );

  const cardList = (
    <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill,minmax(360px,1fr))', gap: 12 }}>
      {list.map((r) => (
        <Card
          key={r.id}
          size="small"
          className={r.status === 'DISABLED' ? 'repo-card-disabled' : ''}
          title={
            <Space size={6} wrap>
              <b>{r.name}</b>
              <code style={{ fontSize: 11 }}>{r.repoKey}</code>
              <RepoProviderTag provider={r.provider} label={r.providerLabel} />
              <RepoTypeTag type={r.type} label={r.typeLabel} />
              <RepoStatusTag status={r.status} label={r.statusLabel} />
            </Space>
          }
        >
          <div style={{ fontSize: 12, color: '#5d7894', minHeight: 34 }}>{r.responsibility}</div>
          <div style={{ fontSize: 12, color: '#8a9bb0', margin: '4px 0 8px', wordBreak: 'break-all' }}>{r.gitlabUrl}</div>
          <div style={{ marginBottom: 8 }}>{indexOf(r)}</div>
          <div style={{ fontSize: 12, color: '#5d7894', display: 'flex', flexWrap: 'wrap', gap: 12 }}>
            <span>技术栈：<b>{r.techStack || '—'}</b></span>
            <span>模块数：<b>{r.moduleCount ?? 0}</b></span>
            <span>负责人：<b>{r.ownerName || '—'}</b></span>
          </div>
          <Space style={{ marginTop: 10 }} wrap>
            <Button size="small" type="primary" icon={<ProfileOutlined />} onClick={() => navigate(`/repos/${r.id}`)}>
              查看模块清单
            </Button>
            <Button size="small" icon={<EditOutlined />} disabled={!canManage} onClick={() => openEdit(r)}>
              编辑
            </Button>
            <Button size="small" icon={<ThunderboltOutlined />} disabled={!canManage} onClick={() => triggerFullIndex(r)}>
              全量索引
            </Button>
            <Button size="small" disabled={!canManage} onClick={() => toggleStatus(r)}>
              {r.status === 'DISABLED' ? '启用' : '停用'}
            </Button>
            <Button size="small" danger icon={<DeleteOutlined />} disabled={!canManage} onClick={() => confirmDelete(r)}>
              删除
            </Button>
          </Space>
        </Card>
      ))}
    </div>
  );

  const tableColumns: any[] = [
    {
      title: '仓库名称', dataIndex: 'name', width: 200,
      ellipsis: { showTitle: true },
      render: (n: string, r: any) => (
        <div>
          <a onClick={() => navigate(`/repos/${r.id}`)}><b>{n}</b></a>
          <div style={{ fontSize: 11, color: '#8a9bb0' }}>负责人 {r.ownerName || '—'}</div>
        </div>
      ),
    },
    { title: 'repoKey', dataIndex: 'repoKey', width: 150, render: (k: string) => <code style={{ fontSize: 12 }}>{k}</code> },
    {
      title: '平台', dataIndex: 'provider', width: 110,
      render: (p: string, r: any) => <RepoProviderTag provider={p} label={r.providerLabel} />,
    },
    { title: 'GitLab 地址', dataIndex: 'gitlabUrl', width: 240, ellipsis: { showTitle: true }, render: (u: string) => <span style={{ fontSize: 11.5 }}>{u}</span> },
    { title: '类型', dataIndex: 'type', width: 140, render: (t: string, r: any) => <RepoTypeTag type={t} label={r.typeLabel} /> },
    { title: '技术栈', dataIndex: 'techStack', width: 180, ellipsis: { showTitle: true }, render: (t: string) => <span style={{ fontSize: 12, color: '#5d7894' }}>{t || '—'}</span> },
    { title: '模块数', dataIndex: 'moduleCount', width: 80, render: (c: number) => <b>{c ?? 0}</b> },
    { title: '状态', dataIndex: 'status', width: 100, render: (s: string, r: any) => <RepoStatusTag status={s} label={r.statusLabel} /> },
    { title: '索引 / 档案', width: 240, render: (_: any, r: any) => indexOf(r) },
    {
      title: '操作', width: 300, fixed: 'right',
      render: (_: any, r: any) => (
        <Space size={0} wrap>
          <Button type="link" size="small" onClick={() => navigate(`/repos/${r.id}`)}>模块清单</Button>
          <Button type="link" size="small" onClick={() => navigate(`/repos/${r.id}/profile`)}>档案</Button>
          <Button type="link" size="small" icon={<EditOutlined />} disabled={!canManage} onClick={() => openEdit(r)}>编辑</Button>
          <Button type="link" size="small" onClick={() => toggleStatus(r)} disabled={!canManage}>
            {r.status === 'DISABLED' ? '启用' : '停用'}
          </Button>
          <Button type="link" size="small" danger icon={<DeleteOutlined />} disabled={!canManage} onClick={() => confirmDelete(r)}>删除</Button>
        </Space>
      ),
    },
  ];

  return (
    <div>
      {/* 价值横幅（对齐原型 1912-1919 行） */}
      <div className="value-banner">
        <div className="vb-ic">
          <svg viewBox="0 0 24 24"><path d="M4 4h16v4H4V4zm0 6h16v4H4v-4zm0 6h10v4H4v-4zm12 1.5a2.5 2.5 0 100 5 2.5 2.5 0 000-5z" /></svg>
        </div>
        <div>
          <div className="vb-t">仓库注册中心 · 让 AI 知道「改哪个仓库、哪个模块、怎么改」</div>
          <div className="vb-d">
            平台登记代码仓库（名称 / GitLab 地址 / 功能与主要作用 / 技术栈 / 模块清单）；<b>仓库档案</b>（结构化·权威"应然"）经 <b>AI 草拟 + 人工确认后固化</b>，作为推理基线；<b>仓库记忆</b>（非结构化·"实然"）记到<b>模块/包级 + 关键类摘要</b>，生成时<b>按需检索、不读全量</b>。
          </div>
        </div>
      </div>
      <div className="page-card" style={{ marginBottom: 12 }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 12, flexWrap: 'wrap' }}>
          <div>
            <div className="page-title">仓库管理</div>
            <div className="page-sub">仓库列表 · 卡片/表格双视图 · 删除前校验引用（被引用仓库不可删除，可「停用」替代）</div>
          </div>
          <Button type="primary" icon={<PlusOutlined />} disabled={!canManage} onClick={() => openEdit(null)}>
            新增仓库
          </Button>
        </div>
        <Alert
          type="info"
          showIcon
          style={{ marginTop: 12 }}
          message={
            <span>
              <b>仓库注册规则（PRD §4G）：</b>仓库业务键 <code>repoKey</code> <b>全局唯一</b>；模块清单（模块路径 /
              名称 / 职责 / 关键类）是 AI 推测命中的关键依据；<b>被需求/故事/任务引用的仓库不可删除</b>（提示"已被 N
              个需求引用"），可「停用」替代。
            </span>
          }
        />
      </div>

      <div className="page-card">
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10, marginBottom: 12, flexWrap: 'wrap' }}>
          <Space wrap>
            <Input.Search
              allowClear
              placeholder="搜索仓库名称 / repoKey"
              style={{ width: 220 }}
              onSearch={(v) => setKeyword(v)}
            />
            <Select
              allowClear
              placeholder="全部类型"
              style={{ width: 170 }}
              value={typeFilter}
              onChange={(v) => setTypeFilter(v)}
              options={REPO_TYPE_OPTIONS.map((o) => ({ value: o.value, label: o.label }))}
            />
            <Select
              allowClear
              placeholder="全部状态"
              style={{ width: 170 }}
              value={statusFilter}
              onChange={(v) => setStatusFilter(v)}
              options={REPO_STATUS_OPTIONS.map((o) => ({ value: o.value, label: o.label }))}
            />
            <Radio.Group value={view} onChange={(e) => setView(e.target.value)} optionType="button" size="small">
              <Radio.Button value="cards">卡片</Radio.Button>
              <Radio.Button value="table">表格</Radio.Button>
            </Radio.Group>
          </Space>
          <Space>
            <Tooltip title="刷新列表">
              <Button icon={<ReloadOutlined />} onClick={() => load()} />
            </Tooltip>
          </Space>
        </div>

        {list.length === 0 ? (
          <Empty description={loading ? '加载中…' : '无匹配仓库'} />
        ) : view === 'cards' ? (
          cardList
        ) : (
          <Table rowKey="id" size="small" columns={tableColumns} dataSource={list} pagination={false} scroll={{ x: 'max-content' }} />
        )}

        <div style={{ fontSize: 12, color: '#8a9bb0', paddingTop: 12 }}>
          共 <b>{list.length}</b> 个仓库 · 点击仓库查看<b>模块清单</b>与<b>档案</b> · 删除前校验引用（被引用仓库不可删除）
        </div>
      </div>

      {/* 新增/编辑仓库 */}
      <Modal
        title={`${editing ? '编辑' : '新增'}仓库 · 仓库注册中心`}
        open={editOpen}
        onCancel={() => setEditOpen(false)}
        onOk={() => form.submit()}
        destroyOnClose
        width={720}
      >
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <span>
              <b>仓库注册（Repo）：</b><code>repoKey</code> 全局唯一（供分支/MR 命名与关联引用）；<b>功能与主要作用</b>是档案来源之一。
              <span style={{ display: 'block', marginTop: 4 }}>
                <b>GitLab 凭据分两类（用途不同，勿混淆）：</b>① <b>平台级凭据</b>（<code>credentialRef</code>，存 K8s
                Secret）——用于仓库<b>只读同步 / 索引 / 回查</b>等平台自身动作；② <b>牵头人个人凭据</b>——用于
                <b>以本人身份推送代码</b>（见「个人中心 · 我的 Git 凭据」，本页不配置）。
              </span>
            </span>
          }
        />
        <Form form={form} layout="vertical" onFinish={save}>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 12 }}>
            <Form.Item name="name" label="仓库名称" rules={[{ required: true, message: '请输入仓库名称' }]}>
              <Input placeholder="如：订单服务后端" />
            </Form.Item>
            <Form.Item
              name="repoKey"
              label="仓库业务键 repoKey（唯一）"
              rules={[{ required: !editing, message: '请输入 repoKey' }]}
            >
              <Input placeholder="如：order-backend" disabled={!!editing} />
            </Form.Item>
          </div>
          <Form.Item
            name="provider"
            label="托管平台 provider"
            tooltip="决定下方地址的形态与平台后续调用的 API 协议（建分支/提交走哪套接口）。切换平台会换掉整套协议，请确认后再改。"
            rules={[{ required: true, message: '请选择托管平台' }]}
          >
            <Select options={REPO_PROVIDER_OPTIONS as any} />
          </Form.Item>
          <Form.Item
            name="gitlabUrl"
            label="GitLab 地址"
            rules={[{ required: true, message: '请输入 GitLab 地址' }]}
            tooltip="仓库地址；托管平台为 GitHub 时填 GitHub 仓库地址，字段名与校验沿用既有口径。"
          >
            <Input placeholder="http://gitlab.intra/group/repo.git" />
          </Form.Item>
          <Form.Item
            label="平台级凭据引用 credentialRef（仅存引用、不存明文）"
            tooltip="实际密钥由 K8s Secret / 环境变量注入；用途：仓库只读同步 / 索引 / 回查等平台自身动作（不用于推送代码）"
          >
            <Input
              disabled
              value={editing?.credentialRef || 'k8s:secret/{repoKey}-git-token'}
            />
          </Form.Item>
          <Form.Item name="responsibility" label="功能与主要作用" rules={[{ required: true, message: '请填写功能与主要作用' }]}>
            <Input.TextArea rows={3} placeholder="描述该仓库的功能与主要作用，作为仓库档案的来源之一" />
          </Form.Item>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 12 }}>
            <Form.Item name="techStack" label="技术栈">
              <Input placeholder="如：Java17 / SpringBoot3 / MySQL" />
            </Form.Item>
            <Form.Item name="type" label="类型 type">
              <Select options={REPO_TYPE_OPTIONS} />
            </Form.Item>
          </div>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 12 }}>
            <Form.Item name="defaultBranch" label="默认分支 defaultBranch">
              <Input placeholder="main" />
            </Form.Item>
            <Form.Item name="projectId" label="GitLab projectId（可空）">
              <Input placeholder="如 1024" />
            </Form.Item>
          </div>
        </Form>
      </Modal>
    </div>
  );
}
