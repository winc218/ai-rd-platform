import React, { useCallback, useEffect, useState } from 'react';
import {
  Alert, Button, Card, Descriptions, Empty, Form, Input, InputNumber, Modal, Popconfirm, Select, Space, Table, Tag, Tooltip, message,
} from 'antd';
import {
  ArrowLeftOutlined, DeleteOutlined, EditOutlined, ImportOutlined, PlusOutlined, UserAddOutlined,
} from '@ant-design/icons';
import { useNavigate, useParams } from 'react-router-dom';
import { repoApi, repoLeaderApi } from '../api/repo';
import { userApi } from '../api';
import { RepoProviderTag, RepoStatusTag, RepoTypeTag } from '../components/RepoTag';
import { providerLabelOf } from '../utils/repoProvider';
import { leaderGitIdentityOf, leaderGitTagColor } from '../utils/leaderGitIdentity';
import { LeaderSourceTag } from '../components/LinkSourceTag';
import { usePermission } from '../stores/auth';
import RepoMemoryPanel from './RepoMemoryPanel';

/**
 * 仓库详情（PRD §6.1 / 07 §9.1、§21.2）。
 *
 * 基本信息 / 模块清单（增删改 + 从索引自动导入）/ 牵头人列表（含解析来源 STORY/REPO/REQ +
 * 是否人工指定）/ 索引状态与变更记录。
 */
export default function RepoDetail() {
  const { id } = useParams();
  const repoId = Number(id);
  const navigate = useNavigate();
  const canManage = usePermission('repo:manage');

  const [repo, setRepo] = useState<any>(null);
  const [modules, setModules] = useState<any[]>([]);
  const [leaders, setLeaders] = useState<any[]>([]);
  const [users, setUsers] = useState<any[]>([]);

  const [modOpen, setModOpen] = useState(false);
  const [editingMod, setEditingMod] = useState<any>(null);
  const [modForm] = Form.useForm();

  const [leaderOpen, setLeaderOpen] = useState(false);
  const [leaderId, setLeaderId] = useState<number | undefined>();
  const [leaderForm] = Form.useForm();

  const load = useCallback(async () => {
    const [r, m, l, u] = await Promise.all([
      repoApi.detail(repoId),
      repoApi.modules(repoId),
      repoLeaderApi.list(repoId),
      userApi.options(),
    ]);
    setRepo(r.data.data);
    setModules(m.data.data || []);
    setLeaders(l.data.data || []);
    setUsers(u.data.data || []);
  }, [repoId]);

  useEffect(() => {
    load().catch(() => undefined);
  }, [load]);

  const openMod = (m: any) => {
    setEditingMod(m || null);
    modForm.resetFields();
    if (m) modForm.setFieldsValue({ ...m, sort: m.sort ?? 0 });
    else modForm.setFieldsValue({ sort: modules.length });
    setModOpen(true);
  };

  const saveMod = async (values: any) => {
    if (editingMod?.id) {
      await repoApi.updateModule(repoId, editingMod.id, values);
      message.success('模块已更新');
    } else {
      await repoApi.createModule(repoId, values);
      message.success('模块已新增');
    }
    setModOpen(false);
    load();
  };

  const importModules = async () => {
    const resp = await repoApi.importModules(repoId);
    message.success(`已从全量索引自动导入 ${(resp.data.data || []).length} 个模块（人工可再编辑）`);
    load();
  };

  const assignLeader = async () => {
    if (!leaderId) {
      message.warning('请选择牵头人');
      return;
    }
    const extra = leaderForm.getFieldsValue();
    await repoLeaderApi.assign(repoId, {
      leaderId,
      requirementId: extra.requirementId || undefined,
      userStoryId: extra.userStoryId || undefined,
    });
    message.success('已人工指定仓库级牵头人（LeaderSource=REPO，manualOverride=true）');
    setLeaderOpen(false);
    setLeaderId(undefined);
    leaderForm.resetFields();
    load();
  };

  if (!repo) {
    return <div style={{ padding: 40, textAlign: 'center' }}>加载中…</div>;
  }

  const leaderColumns: any[] = [
    {
      title: '牵头人', dataIndex: 'leaderName', width: 180,
      ellipsis: { showTitle: true },
      render: (n: string) => (
        <Space size={6}>
          <b>{n || '—'}</b>
          {/* 此格只放姓名。Git 身份的结论在下一列，由后端 RepoLeaderVO.git 驱动，
              **不许在这里硬编码 ok={true}**：这里曾以 ok={true} 凭空给出绿色
              「✓ Git 身份已维护」，触发条件只是「这一行有 leaderId」，而 VO 当时
              根本没有 gitName/gitEmail 字段——那是凭空结论（A1 口径要根治的毛病）。
              现状：已由后端状态驱动（LeaderGitIdentityResolver 判定 → VO.git.state），
              渲染统一走 utils/leaderGitIdentity.ts；前端只配色、不推断。 */}
        </Space>
      ),
    },
    {
      // 状态由后端判定（stateLabel/hint 也来自后端），本列只把 state 翻成颜色。
      // 未知状态显示「未知状态」并保底中性色——空白会被读成「没问题」。
      title: 'Git 身份', width: 130,
      render: (_: any, r: any) => {
        const view = leaderGitIdentityOf(r.git);
        return (
          <Tooltip title={view.tooltip}>
            <Tag color={leaderGitTagColor(view.tone)} style={{ fontSize: 11 }}>{view.label}</Tag>
          </Tooltip>
        );
      },
    },
    {
      title: '解析来源', width: 200,
      render: (_: any, r: any) => <LeaderSourceTag source={r.source} manualOverride={r.manualOverride} />,
    },
    {
      title: '作用域', width: 200,
      render: (_: any, r: any) => (
        <span style={{ fontSize: 12, color: '#5d7894' }}>
          {r.userStoryId ? `故事 #${r.userStoryId}` : r.requirementId ? `需求 #${r.requirementId}` : '仓库级'}
        </span>
      ),
    },
    { title: '匹配度', dataIndex: 'matchScore', width: 90, render: (s: number) => (s != null ? Number(s).toFixed(2) : '—') },
    {
      title: '操作', width: 100,
      render: (_: any, r: any) =>
        r.manualOverride ? (
          <Popconfirm
            title="移除人工指定（回退自动解析）？"
            onConfirm={async () => {
              await repoLeaderApi.remove(repoId, r.id);
              message.success('已移除人工指定，回退自动解析');
              load();
            }}
          >
            <Button type="link" size="small" danger disabled={!canManage}>移除</Button>
          </Popconfirm>
        ) : (
          <span style={{ fontSize: 12, color: '#8a9bb0' }}>自动解析</span>
        ),
    },
  ];

  const modColumns: any[] = [
    { title: '模块路径 modulePath', dataIndex: 'modulePath', width: 260, ellipsis: { showTitle: true }, render: (p: string) => <code style={{ fontSize: 12 }}>{p}</code> },
    { title: '模块名', dataIndex: 'moduleName', width: 160, ellipsis: { showTitle: true } },
    { title: '模块职责 responsibility', dataIndex: 'responsibility', width: 300, ellipsis: { showTitle: true }, render: (v: string) => <span style={{ fontSize: 12, color: '#5d7894' }}>{v || '—'}</span> },
    { title: '包前缀', dataIndex: 'packagePrefix', width: 200, ellipsis: { showTitle: true }, render: (v: string) => (v ? <code style={{ fontSize: 11 }}>{v}</code> : '—') },
    {
      title: '关键类摘要', dataIndex: 'keyClassesJson', width: 300, ellipsis: { showTitle: true },
      render: (v: string) => <span style={{ fontSize: 11, color: '#8a9bb0' }}>{v || '—'}</span>,
    },
    {
      title: '操作', width: 120,
      render: (_: any, m: any) => (
        <Space size={0}>
          <Button type="link" size="small" icon={<EditOutlined />} disabled={!canManage} onClick={() => openMod(m)} />
          <Popconfirm
            title="删除该模块？"
            onConfirm={async () => {
              await repoApi.removeModule(repoId, m.id);
              message.success('模块已删除');
              load();
            }}
          >
            <Button type="link" size="small" danger icon={<DeleteOutlined />} disabled={!canManage} />
          </Popconfirm>
        </Space>
      ),
    },
  ];

  return (
    <div>
      <div className="page-card" style={{ marginBottom: 12 }}>
        <Space align="center" style={{ marginBottom: 8 }}>
          <Button icon={<ArrowLeftOutlined />} type="text" onClick={() => navigate('/repos')} />
          <span className="page-title" style={{ margin: 0 }}>{repo.name}</span>
          <code style={{ fontSize: 12 }}>{repo.repoKey}</code>
          <RepoProviderTag provider={repo.provider} label={repo.providerLabel} />
          <RepoTypeTag type={repo.type} label={repo.typeLabel} />
          <RepoStatusTag status={repo.status} label={repo.statusLabel} />
        </Space>
        <Descriptions size="small" column={2} bordered>
          <Descriptions.Item label="托管平台">{providerLabelOf(repo)}</Descriptions.Item>
          <Descriptions.Item label="GitLab 地址">{repo.gitlabUrl}</Descriptions.Item>
          <Descriptions.Item label="默认分支">{repo.defaultBranch || '—'}</Descriptions.Item>
          <Descriptions.Item label="技术栈">{repo.techStack || '—'}</Descriptions.Item>
          <Descriptions.Item label="负责人">{repo.ownerName || '—'}</Descriptions.Item>
          <Descriptions.Item label="平台级凭据引用 credentialRef">
            <code style={{ fontSize: 11 }}>{repo.credentialRef || '—'}</code>
          </Descriptions.Item>
          <Descriptions.Item label="档案状态">
            {repo.hasConfirmedProfile ? <Tag color="green">已确认基线</Tag> : <Tag color="gold">未建立/待确认</Tag>}
            <Button type="link" size="small" onClick={() => navigate(`/repos/${repoId}/profile`)}>前往档案确认</Button>
          </Descriptions.Item>
          <Descriptions.Item label="功能与主要作用" span={2}>{repo.responsibility || '—'}</Descriptions.Item>
        </Descriptions>
      </div>

      <Card
        size="small"
        title={`模块 / 包清单（${modules.length}）`}
        style={{ marginBottom: 12 }}
        extra={
          <Space>
            <Button size="small" icon={<ImportOutlined />} disabled={!canManage} onClick={importModules}>
              从索引自动导入
            </Button>
            <Button size="small" type="primary" icon={<PlusOutlined />} disabled={!canManage} onClick={() => openMod(null)}>
              新增模块
            </Button>
          </Space>
        }
      >
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <span>
              <b>模块/包清单（RepoModule）</b>：记到<b>模块/包级 + 关键类摘要</b>；<b>模块职责是 AI 推测命中的关键依据</b>
              （PRD §4H.2）。维护方式：手工维护 / 从全量索引自动导入（人工可再编辑）。
            </span>
          }
        />
        {modules.length === 0 ? (
          <Empty description="暂无模块，请手工新增或从全量索引导入" />
        ) : (
          <Table rowKey="id" size="small" pagination={false} columns={modColumns} dataSource={modules} scroll={{ x: 'max-content' }} />
        )}
      </Card>

      <Card
        size="small"
        title="仓库级牵头人（RepoLeader）"
        style={{ marginBottom: 12 }}
        extra={
          <Button size="small" type="primary" icon={<UserAddOutlined />} disabled={!canManage} onClick={() => setLeaderOpen(true)}>
            指定牵头人
          </Button>
        }
      >
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <span>
              <b>3 级取值顺序（PRD §4L.3）：</b>① 故事级 <code>STORY</code> → ② 仓库级 <code>REPO</code>
              （可人工指定，<code>manualOverride=true</code> 优先）→ ③ 需求级 <code>REQ</code>；三级皆空 → <b>阻断</b>。
              人工指定直接覆盖自动解析。
            </span>
          }
        />
        {leaders.length === 0 ? (
          <Empty description="暂无牵头人记录（可在需求「仓库与交付设定」查看解析结果）" />
        ) : (
          <Table rowKey="id" size="small" pagination={false} columns={leaderColumns} dataSource={leaders} scroll={{ x: 'max-content' }} />
        )}
      </Card>

      <RepoMemoryPanel repoId={repoId} defaultBranch={repo.defaultBranch} />

      {/* 模块编辑 */}
      <Modal
        title={editingMod?.id ? '编辑模块' : '新增模块'}
        open={modOpen}
        onCancel={() => setModOpen(false)}
        onOk={() => modForm.submit()}
        destroyOnClose
      >
        <Form form={modForm} layout="vertical" onFinish={saveMod}>
          <Form.Item name="modulePath" label="模块路径 modulePath" rules={[{ required: true, message: '请输入模块路径' }]}>
            <Input placeholder="如：com.bank.order.pay" />
          </Form.Item>
          <Form.Item name="moduleName" label="模块名">
            <Input placeholder="如：支付/报文" />
          </Form.Item>
          <Form.Item name="responsibility" label="模块职责 responsibility">
            <Input.TextArea rows={2} placeholder="模块职责是 AI 推测命中的关键依据" />
          </Form.Item>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 12 }}>
            <Form.Item name="packagePrefix" label="包前缀 packagePrefix">
              <Input placeholder="com.bank.order" />
            </Form.Item>
            <Form.Item name="sort" label="排序 sort">
              <InputNumber min={0} style={{ width: '100%' }} />
            </Form.Item>
          </div>
          <Form.Item name="keyClassesJson" label="关键类摘要 keyClassesJson">
            <Input.TextArea rows={2} placeholder='[{"className":"PayService","role":"支付编排"}]' />
          </Form.Item>
        </Form>
      </Modal>

      {/* 指定牵头人 */}
      <Modal
        title="指定仓库级牵头人"
        open={leaderOpen}
        onCancel={() => setLeaderOpen(false)}
        onOk={assignLeader}
        destroyOnClose
      >
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <span>
              <b>仓库级牵头人（RepoLeader）：</b>保存后该仓库提交身份解析来源变为 <code>LeaderSource=REPO</code>；
              若牵头人<b>未维护 Git 身份</b>，提交身份预览将<b>醒目阻断</b>，需先到「用户管理」维护
              <code> gitName</code>/<code>gitEmail</code>。
            </span>
          }
        />
        <Form form={leaderForm} layout="vertical">
          <Form.Item label="指定牵头人" required>
            <Select
              style={{ width: '100%' }}
              showSearch
              optionFilterProp="label"
              placeholder="选择用户"
              value={leaderId}
              onChange={(v) => setLeaderId(v as number)}
              options={users.map((u: any) => ({ value: u.id, label: `${u.name}（${u.username}）` }))}
            />
          </Form.Item>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 12 }}>
            <Form.Item name="requirementId" label="需求级作用域（可空）">
              <InputNumber min={0} style={{ width: '100%' }} placeholder="requirementId" />
            </Form.Item>
            <Form.Item name="userStoryId" label="故事级作用域（可空）">
              <InputNumber min={0} style={{ width: '100%' }} placeholder="userStoryId" />
            </Form.Item>
          </div>
        </Form>
      </Modal>
    </div>
  );
}
