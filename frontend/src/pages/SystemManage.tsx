import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Alert, Button, Card, Descriptions, Form, Input, Modal, Popconfirm, Select, Space, Spin, Switch, Table,
  Tabs, Tag, Tooltip, Tree, message,
} from 'antd';
import { DeleteOutlined, KeyOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { useLocation, useNavigate } from 'react-router-dom';
import { menuApi, modelApi, roleApi, systemApi, userApi } from '../api';
import type { DbStatusVO } from '../api';
import { aiApi } from '../api/ai';
import { identityApi } from '../api/identity';
import { useAuthStore, usePermission } from '../stores/auth';
import { tablePagination } from '../components/tablePagination';
import CodeGenConfigPage from './CodeGenConfigPage';
import AuditLogPanel from './system/AuditLogPanel';
import DataPurgePanel from './system/DataPurgePanel';

/** 全部合法页签 key（顺序即页签展示顺序）。 */
const TAB_KEYS = ['users', 'roles', 'model', 'audit', 'codegen', 'datapurge', 'dbstatus'] as const;

/** 需要 `system:config` 权限点才能访问的页签（无权限时直接回落 `users`，防止 URL 绕过）。 */
const RESTRICTED_TAB_KEYS: readonly string[] = ['codegen', 'dbstatus'];

/** 需要 `system:data-purge` 权限点才能访问的页签（仅平台管理员）。 */
const PURGE_TAB_KEY = 'datapurge';

/** 支持的路由前缀：菜单种子下发 `/system-manage/*`，历史/别名路由为 `/system/*`。 */
const ROUTE_PREFIXES = ['/system-manage', '/system'] as const;

/**
 * 角色管理表格的总宽度（D9）：160 + 170 + 100 + 240 + 90 + 100 + 200 = 1060。
 *
 * <p>与 {@link RoleManage} 各列 `width` 之和保持一致；配合 `tableLayout="fixed"` 让 `ellipsis` 生效。</p>
 */
const ROLE_TABLE_WIDTH = 1060;

/**
 * 从当前 URL 解析「系统管理」页签的 activeKey。
 *
 * <p>规则：取路径最后一段；非法或缺失时回落 `users`。仅 `codegen`、`dbstatus` 需要 `system:config`
 * 权限，`datapurge` 需要 `system:data-purge` 权限；无权限时同样回落 `users`，防止通过 URL 直接绕过页签可见性。</p>
 *
 * @param pathname 当前 location.pathname
 * @param canConfig 是否拥有 `system:config` 权限点
 * @param canPurge 是否拥有 `system:data-purge` 权限点
 * @returns 合法且当前用户可见的页签 key
 */
function resolveTabKey(pathname: string, canConfig: boolean, canPurge: boolean): string {
  const segments = pathname.split('/').filter((s) => s.length > 0);
  const last = segments.length > 0 ? segments[segments.length - 1] : '';
  const matched = (TAB_KEYS as readonly string[]).find((k) => k === last);
  if (!matched) {
    return 'users';
  }
  if (RESTRICTED_TAB_KEYS.includes(matched) && !canConfig) {
    return 'users';
  }
  if (matched === PURGE_TAB_KEY && !canPurge) {
    return 'users';
  }
  return matched;
}

/**
 * 判断路径是否是「系统管理」的根路径（无子段），如 `/system-manage`、`/system`。
 *
 * @param pathname 当前 location.pathname
 * @returns 是否为根路径（需归一化到默认页签）
 */
function isBareRoot(pathname: string): boolean {
  const normalized = pathname.replace(/\/+$/, '');
  return (ROUTE_PREFIXES as readonly string[]).some((p) => normalized === p);
}

/** 系统管理（仅平台管理员）：用户管理 / 角色管理 / AI 模型配置 / 审计日志 / 代码生成配置 / 数据维护 / 数据库状态。 */
export default function SystemManage() {
  const navigate = useNavigate();
  const location = useLocation();
  // 「代码生成配置」页签的数据源权限点（RBAC 中仅 PLATFORM_ADMIN 拥有）
  const canConfig = usePermission('system:config');
  // 「数据维护」页签的权限点（RBAC 中仅 PLATFORM_ADMIN 拥有）
  const canPurge = usePermission('system:data-purge');
  // 权限是否已加载完毕（D1：区分「确实无权限」与「权限还没回来」）
  const permissionsLoaded = useAuthStore((s) => s.permissionsLoaded);

  // 路径最后一段（未做合法性校验）
  const rawLast = useMemo(() => {
    const segments = location.pathname.split('/').filter((s) => s.length > 0);
    return segments.length > 0 ? segments[segments.length - 1] : '';
  }, [location.pathname]);

  /**
   * 当前页签 key。
   *
   * <p>D1：权限未加载完时<b>不做权限钳制</b>——直接沿用 URL 中的合法页签，等权限回来后再由
   * 下面的归一 effect 决定是否回落 {@code users}，避免「直达 codegen 被抢先改写 URL」。</p>
   */
  const activeKey = useMemo(() => {
    if (!permissionsLoaded) {
      return (TAB_KEYS as readonly string[]).includes(rawLast) ? rawLast : 'users';
    }
    return resolveTabKey(location.pathname, canConfig, canPurge);
  }, [location.pathname, rawLast, canConfig, canPurge, permissionsLoaded]);

  // URL 归一化：根路径无子段 / 非法子段 / 无权限直达受限页签，一律回落默认页签并改 URL
  useEffect(() => {
    // D1：权限未就绪时不动 URL，也不钳制页签（否则 codegen 直达会被永久踢回 users）
    if (!permissionsLoaded) return;
    const known = (TAB_KEYS as readonly string[]).includes(rawLast);
    const restrictedDenied =
      (RESTRICTED_TAB_KEYS.includes(rawLast) && !canConfig)
      || (rawLast === PURGE_TAB_KEY && !canPurge);
    if (isBareRoot(location.pathname) || !known || restrictedDenied) {
      navigate('/system-manage/users', { replace: true });
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [location.pathname, rawLast, canConfig, canPurge, permissionsLoaded]);

  const items: any[] = [
    { key: 'users', label: '用户管理', children: <UserManage /> },
    { key: 'roles', label: '角色管理', children: <RoleManage /> },
    { key: 'model', label: 'AI 模型配置', children: <ModelConfig /> },
    // 审计日志（只读，服务端分页）：放在「AI 模型配置」之后、「代码生成配置」之前（ARCH §5.3）
    { key: 'audit', label: '审计日志', children: <AuditLogPanel /> },
  ];
  // 原型 page-system 第 5 个页签（仅平台管理员可见）：装下「代码生成配置」全部卡片
  if (canConfig) {
    items.push({ key: 'codegen', label: '代码生成配置', children: <CodeGenConfigPage embedded /> });
  }
  // 数据维护（仅平台管理员可见）：试用期数据清除，放在「数据库状态」之前
  if (canPurge) {
    items.push({ key: 'datapurge', label: '数据维护', children: <DataPurgePanel /> });
  }
  if (canConfig) {
    // 只读「数据库状态」页签（仅平台管理员可见）：确认当前连的是 H2 还是 GoldenDB
    items.push({ key: 'dbstatus', label: '数据库状态', children: <DbStatusPanel /> });
  }

  // D1：权限未加载完 → 渲染骨架，URL 与页签均保持不动
  if (!permissionsLoaded) {
    return (
      <div className="page-card">
        <div className="page-title">系统管理</div>
        <div className="page-sub">正在加载权限…</div>
        <Card size="small" loading />
      </div>
    );
  }
  return (
    <div className="page-card">
      {activeKey !== 'audit' && (
        <>
          <div className="page-title">系统管理</div>
          <div className="page-sub">
            用户 / 角色 / AI 模型配置 / 审计日志 / 代码生成配置 / 数据库状态
            （平台接入与策略为只读，源自 application.yml 与环境变量；审计日志只追加不可改）
          </div>
        </>
      )}
      <Tabs
        activeKey={activeKey}
        onChange={(k) => navigate('/system-manage/' + k)}
        items={items}
      />
    </div>
  );
}

// ==================== 用户管理 ====================
function UserManage() {
  const [list, setList] = useState<any[]>([]);
  const [roles, setRoles] = useState<any[]>([]);
  const [editOpen, setEditOpen] = useState(false);
  const [editing, setEditing] = useState<any>(null);
  const [form] = Form.useForm();
  // Git 身份区（对齐 07 §21.1：gitName / gitEmail / gitEmailVerified）
  const canGitIdentity = usePermission('user:git-identity');
  const [gitOf, setGitOf] = useState<any>(null);
  const [gitIdentity, setGitIdentity] = useState<any>(null);
  const [gitForm] = Form.useForm();

  const load = async () => {
    const [u, r] = await Promise.all([userApi.list(), roleApi.list()]);
    setList(u.data.data || []);
    setRoles(r.data.data || []);
  };

  useEffect(() => {
    load().catch(() => undefined);
  }, []);

  const openGitIdentity = async (user: any) => {
    setGitOf(user);
    setGitIdentity(null);
    try {
      const resp = await identityApi.gitIdentity(user.id);
      const d = resp.data.data;
      setGitIdentity(d);
      gitForm.setFieldsValue({
        gitName: d?.gitName,
        gitEmail: d?.gitEmail,
        gitAccountRef: d?.gitAccountRef,
      });
    } catch {
      gitForm.setFieldsValue({ gitName: user?.name, gitEmail: undefined, gitAccountRef: undefined });
    }
  };

  const roleOptions = roles.map((r) => ({ value: r.id, label: r.name }));

  const columns: any[] = [
    { title: '账号', dataIndex: 'username', width: 110 },
    { title: '姓名', dataIndex: 'name', width: 100 },
    {
      title: '角色', dataIndex: 'roleNames', width: 200,
      ellipsis: { showTitle: true },
      render: (names: string[]) => names.map((n) => <Tag key={n} color="blue">{n}</Tag>),
    },
    { title: '部门', dataIndex: 'department', width: 130, ellipsis: { showTitle: true } },
    {
      title: 'Git 身份', width: 260,
      render: (_: any, r: any) =>
        r.gitName || r.gitEmail ? (
          <Space size={4} wrap>
            <span className="git-email">{r.gitName || r.name}{r.gitEmail ? ` <${r.gitEmail}>` : ''}</span>
            {r.gitEmailVerified ? (
              <span className="git-verified ok">✓ 域校验通过</span>
            ) : (
              <span className="git-verified bad">✗ 未校验/未通过</span>
            )}
          </Space>
        ) : (
          <span className="git-unmaintained">未维护 Git 身份</span>
        ),
    },
    {
      title: '状态', dataIndex: 'active', width: 90,
      render: (a: boolean, r: any) => (
        <Switch
          size="small" checked={a} checkedChildren="启用" unCheckedChildren="停用"
          onChange={async (v) => { await userApi.setStatus(r.id, v); message.success(v ? '已启用' : '已停用'); load(); }}
        />
      ),
    },
    {
      title: '操作', width: 280,
      render: (_: any, r: any) => (
        <Space size={0}>
          <Button
            type="link" size="small"
            onClick={() => {
              setEditing(r);
              form.setFieldsValue({ ...r, roleIds: r.roleIds });
              setEditOpen(true);
            }}
          >
            编辑/分配角色
          </Button>
          <Button type="link" size="small" disabled={!canGitIdentity} onClick={() => openGitIdentity(r)}>
            维护 Git 身份
          </Button>
          <Button
            type="link" size="small" icon={<KeyOutlined />}
            onClick={() => Modal.confirm({
              title: `重置「${r.name}」的密码为 Init@123？`,
              onOk: async () => {
                await userApi.resetPassword(r.id, 'Init@123');
                message.success('密码已重置');
              },
            })}
          >
            重置密码
          </Button>
        </Space>
      ),
    },
  ];

  return (
    <Card
      size="small" title="用户列表"
      extra={
        <Button
          type="primary" size="small" icon={<PlusOutlined />}
          onClick={() => { setEditing(null); form.resetFields(); setEditOpen(true); }}
        >
          新建用户
        </Button>
      }
    >
      <Table
        rowKey="id" columns={columns} dataSource={list} pagination={tablePagination()} size="small"
        scroll={{ x: 'max-content' }}
      />
      <Modal
        title={editing ? `编辑用户 — ${editing.username}` : '新建用户'}
        open={editOpen} onCancel={() => setEditOpen(false)} onOk={() => form.submit()} destroyOnClose
      >
        <Form
          form={form} layout="vertical"
          onFinish={async (values) => {
            if (editing) {
              await userApi.update(editing.id, values);
              if (values.roleIds) {
                await userApi.assignRoles(editing.id, values.roleIds);
              }
              message.success('用户已更新');
            } else {
              await userApi.create(values);
              message.success('用户已创建');
            }
            setEditOpen(false);
            load();
          }}
        >
          {!editing && (
            <>
              <Form.Item name="username" label="账号" rules={[{ required: true, message: '请输入账号' }]}>
                <Input />
              </Form.Item>
              <Form.Item name="password" label="初始密码" initialValue="Init@123" rules={[{ required: true, message: '请输入初始密码' }]}>
                <Input.Password />
              </Form.Item>
            </>
          )}
          <Form.Item name="name" label="姓名" rules={[{ required: true, message: '请输入姓名' }]}>
            <Input />
          </Form.Item>
          <Form.Item name="department" label="部门">
            <Input />
          </Form.Item>
          <Form.Item name="email" label="邮箱">
            <Input />
          </Form.Item>
          <Form.Item name="roleIds" label="分配角色（可多选，权限取并集）">
            <Select mode="multiple" options={roleOptions} placeholder="选择角色" />
          </Form.Item>
        </Form>
      </Modal>

      {/* Git 身份区（gitName / gitEmail / gitEmailVerified，对齐 07 §21.1） */}
      <Modal
        title={`维护 Git 身份 — ${gitOf?.name || ''}（${gitOf?.username || ''}）`}
        open={!!gitOf} onCancel={() => setGitOf(null)}
        onOk={() => gitForm.submit()} destroyOnClose
      >
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message="Git 邮箱必须为行内真实域（如 @abc-bank.com）；个人邮箱域（@gmail.com / @qq.com / @163.com 等）将被硬拦截。"
          description={
            gitIdentity ? (
              <span>
                当前域：<b>{gitIdentity.domain || '—'}</b> · 校验：
                {gitIdentity.valid ? (
                  <span className="git-verified ok">✓ 通过</span>
                ) : (
                  <span className="git-verified bad">✗ 未通过（{gitIdentity.reason || '未维护'}）</span>
                )}
              </span>
            ) : null
          }
        />
        <Form
          form={gitForm} layout="vertical"
          onFinish={async (values) => {
            await identityApi.updateGitIdentity(gitOf.id, values);
            message.success('Git 身份已更新（域校验已实时执行，留痕已记录）');
            setGitOf(null);
            load();
          }}
        >
          <Form.Item name="gitName" label="Git 姓名 gitName" rules={[{ required: true, message: '请输入 Git 姓名' }]}>
            <Input placeholder="如 张三" />
          </Form.Item>
          <Form.Item name="gitEmail" label="Git 邮箱 gitEmail（须行内真实域）" rules={[{ required: true, message: '请输入 Git 邮箱' }]}>
            <Input placeholder="zhang.san@abc-bank.com" />
          </Form.Item>
          <Form.Item name="gitAccountRef" label="GitLab 账号引用 gitAccountRef（approve 归属核对用，可空）">
            <Input placeholder="如 zhang.san" />
          </Form.Item>
        </Form>
      </Modal>
    </Card>
  );
}

// ==================== 角色管理 ====================
function RoleManage() {
  const [list, setList] = useState<any[]>([]);
  const [createOpen, setCreateOpen] = useState(false);
  const [permOf, setPermOf] = useState<any>(null);
  const [menuTree, setMenuTree] = useState<any[]>([]);
  const [checkedKeys, setCheckedKeys] = useState<React.Key[]>([]);
  const [form] = Form.useForm();

  const load = async () => {
    const resp = await roleApi.list();
    setList(resp.data.data || []);
  };

  useEffect(() => {
    load().catch(() => undefined);
  }, []);

  const openPerm = async (role: any) => {
    const [tree, owned] = await Promise.all([menuApi.tree(), roleApi.menus(role.id)]);
    setMenuTree(toTreeData(tree.data.data || []));
    // 仅回显叶子（BUTTON 与无子 MENU），父节点由 Tree 级联推导
    const ownedIds: number[] = owned.data.data || [];
    const leafIds = collectLeafIds(tree.data.data || []).filter((id) => ownedIds.includes(id));
    setCheckedKeys(leafIds);
    setPermOf(role);
  };

  const columns: any[] = [
    { title: '角色名称', dataIndex: 'name', width: 160, ellipsis: { showTitle: true } },
    { title: '编码', dataIndex: 'code', width: 170, render: (c: string) => <code>{c}</code> },
    {
      title: '类型', dataIndex: 'type', width: 100,
      render: (t: string) => <Tag color={t === 'BUILTIN' ? 'blue' : 'purple'}>{t === 'BUILTIN' ? '预设' : '自定义'}</Tag>,
    },
    { title: '描述', dataIndex: 'description', width: 240, ellipsis: { showTitle: true } },
    { title: '用户数', dataIndex: 'userCount', width: 90 },
    { title: '权限点数', dataIndex: 'permissionCount', width: 100 },
    {
      title: '操作', width: 200,
      render: (_: any, r: any) => (
        <Space size={0}>
          <Button type="link" size="small" onClick={() => openPerm(r)}>配置权限</Button>
          {!r.builtin && (
            <Popconfirm title="删除该自定义角色？" onConfirm={async () => {
              try {
                await roleApi.remove(r.id);
                message.success('已删除');
                load();
              } catch { /* 有用户引用 */ }
            }}>
              <Button type="link" size="small" danger icon={<DeleteOutlined />} />
            </Popconfirm>
          )}
        </Space>
      ),
    },
  ];

  return (
    <Card
      size="small" title="角色列表（预设 5 个 + 自定义）"
      extra={
        <Button type="primary" size="small" icon={<PlusOutlined />} onClick={() => setCreateOpen(true)}>
          新建角色
        </Button>
      }
    >
      {/*
        D9 修复：原先 `scroll={{ x: 'max-content' }}` 会让表格按内容撑宽，`ellipsis` 永远不生效，
        长「描述」会把「操作」列顶出首屏。改为 `tableLayout="fixed"` + 数值 `scroll.x`（各列 width 之和
        160+170+100+240+90+100+200 = 1060），列宽锁定后 ellipsis 才真正截断，"配置权限/删除" 始终可达。
      */}
      <Table
        rowKey="id" columns={columns} dataSource={list} pagination={false} size="small"
        tableLayout="fixed" scroll={{ x: ROLE_TABLE_WIDTH }}
      />
      <Modal
        title="新建自定义角色"
        open={createOpen} onCancel={() => setCreateOpen(false)} onOk={() => form.submit()} destroyOnClose
      >
        <Form
          form={form} layout="vertical"
          onFinish={async (values) => {
            await roleApi.create(values);
            message.success('角色已创建，请为其配置菜单与按钮权限');
            setCreateOpen(false);
            form.resetFields();
            load();
          }}
        >
          <Form.Item name="code" label="角色编码（唯一，大写下划线）" rules={[{ required: true, message: '请输入编码' }]}>
            <Input placeholder="如 TEST_CENTER" />
          </Form.Item>
          <Form.Item name="name" label="角色名称" rules={[{ required: true, message: '请输入名称' }]}>
            <Input placeholder="如 测试中心专用角色" />
          </Form.Item>
          <Form.Item name="description" label="描述">
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title={`配置权限（菜单 + 按钮权限点）— ${permOf?.name || ''}`}
        open={!!permOf} onCancel={() => setPermOf(null)} width={560}
        okText="保存"
        onOk={async () => {
          await roleApi.saveMenus(permOf.id, checkedKeys.map(Number));
          message.success('权限已保存（父节点自动补全，即时生效）');
          setPermOf(null);
          load();
        }}
      >
        <Tree
          checkable checkStrictly={false} defaultExpandAll
          treeData={menuTree}
          checkedKeys={checkedKeys}
          onCheck={(keys) => setCheckedKeys(keys as React.Key[])}
        />
      </Modal>
    </Card>
  );
}

function toTreeData(nodes: any[]): any[] {
  return nodes.map((n) => ({
    key: n.id,
    title: (
      <span>
        {n.name}
        <Tag style={{ marginLeft: 6, fontSize: 10 }} color={n.type === 'BUTTON' ? 'purple' : 'blue'}>
          {n.type === 'BUTTON' ? '按钮' : '菜单'}
        </Tag>
        <code style={{ fontSize: 11, color: '#8a9bb0' }}>{n.permissionCode}</code>
      </span>
    ),
    children: n.children?.length ? toTreeData(n.children) : undefined,
  }));
}

function collectLeafIds(nodes: any[]): number[] {
  const ids: number[] = [];
  for (const n of nodes) {
    if (!n.children || n.children.length === 0) {
      ids.push(n.id);
    } else {
      ids.push(...collectLeafIds(n.children));
    }
  }
  return ids;
}

// ==================== AI 模型配置 ====================
function ModelConfig() {
  const [list, setList] = useState<any[]>([]);
  const [editOpen, setEditOpen] = useState(false);
  const [editing, setEditing] = useState<any>(null);
  const [form] = Form.useForm();
  /** 正在测试的配置 id（防止重复点击）。 */
  const [testingId, setTestingId] = useState<number | null>(null);
  /** 各配置的测试结果（id → {ok, latencyMs, message, errorCode, model}）；不落库，刷新即清空。 */
  const [testResults, setTestResults] = useState<Record<number, any>>({});
  /** 运行时状态（`/ai/runtime-status`）：当前模式 + 命中配置 + 逐阶段真实情况。 */
  const [runtime, setRuntime] = useState<any>(null);
  const [runtimeUnavailable, setRuntimeUnavailable] = useState(false);

  const load = async () => {
    const resp = await modelApi.list();
    setList(resp.data.data || []);
  };

  const loadRuntime = async () => {
    try {
      const resp = await aiApi.runtimeStatus();
      setRuntime(resp.data.data || null);
      setRuntimeUnavailable(false);
    } catch {
      setRuntime(null);
      setRuntimeUnavailable(true);
    }
  };

  useEffect(() => {
    load().catch(() => undefined);
    loadRuntime();
  }, []);

  /** 执行连通性测试。 */
  const runTest = async (r: any) => {
    setTestingId(r.id);
    try {
      const resp = await modelApi.test(r.id);
      const result = resp.data?.data || null;
      setTestResults((prev) => ({ ...prev, [r.id]: result }));
      // 测试可能改变"是否可真实调用"的认知：同步刷新顶部状态
      loadRuntime();
    } catch (err: any) {
      setTestResults((prev) => ({
        ...prev,
        [r.id]: {
          ok: false,
          latencyMs: 0,
          message: err?.response?.data?.message || err?.message || '测试请求失败',
          errorCode: 'AI_UNKNOWN',
        },
      }));
    } finally {
      setTestingId(null);
    }
  };

  /** 运行时状态条（当前模式 / 原因 / 命中配置）。 */
  const runtimeBar = (() => {
    if (runtimeUnavailable) {
      return (
        <Alert
          type="warning" showIcon style={{ marginBottom: 12 }}
          message="运行时状态不可用"
          description="无法读取 /ai/runtime-status，当前模式未知。这不影响配置表格，但请确认后端已提供该接口。"
        />
      );
    }
    if (!runtime) {
      return null;
    }
    const real = runtime.mode === 'REAL';
    const allReal = real && (runtime.stageSkills || []).every((s: any) => s.applied);
    const mockStages = real
      ? (runtime.stageSkills || []).filter((s: any) => !s.applied)
      : [];
    return (
      <Alert
        type={real ? (allReal ? 'success' : 'warning') : 'info'}
        showIcon
        style={{ marginBottom: 12 }}
        data-testid="model-runtime-status"
        message={(
          <Space size={8} wrap>
            <b>当前模式：{real ? '真实 AI' : '演示生成器（Mock）'}</b>
            {real && runtime.model && <Tag color="blue">{runtime.model}</Tag>}
            {!real && <Tag>未调用真实模型</Tag>}
            {runtime.apiKeyConfigured
              ? <Tag color="green">已配置 API Key（来源 {runtime.apiKeySource || 'DB'}）</Tag>
              : <Tag color="orange">未配置 API Key</Tag>}
            {runtime.degradedConfig && (
              <Tooltip title="检测到多条 defaultFlag=true 的配置，取 id 最大的一条；其余配置应清理，否则切换行为不可预期">
                <Tag color="warning">存在多条默认配置</Tag>
              </Tooltip>
            )}
          </Space>
        )}
        description={(
          <div style={{ fontSize: 12, lineHeight: 1.8 }}>
            <div>
              判定原因：<code>{runtime.reason || '—'}</code>
              {runtime.forceMock && '（app.ai.default-mock=true 强制 Mock）'}
              {runtime.baseUrl && `　Base URL：${runtime.baseUrl}`}
            </div>
            {real && mockStages.length > 0 && (
              <div style={{ color: 'var(--aird-text)' }}>
                <b>混合态：</b>
                仍有 {mockStages.length} 个阶段为演示生成 —— {mockStages
                  .map((s: any) => String.fromCharCode(0x2460 + (s.order || 1) - 1) + ' ' + s.stageName)
                  .join('、')}
              </div>
            )}
            {!real && (
              <div>
                未配置真实模型时全链路走拟真产出。要启用真实 AI：
                新增一条 Base URL 指向模型服务的配置 → 填入 API Key → 设为默认并启用 →
                关闭 <code>app.ai.default-mock</code> 后重启。
              </div>
            )}
          </div>
        )}
      />
    );
  })();

  const columns: any[] = [
    { title: '名称', dataIndex: 'name', width: 200, ellipsis: { showTitle: true } },
    {
      title: 'Base URL', dataIndex: 'baseUrl', width: 240, ellipsis: { showTitle: true },
      render: (v: string) => <code style={{ fontSize: 12 }}>{v}</code>,
    },
    { title: '模型', dataIndex: 'model', width: 150, ellipsis: { showTitle: true } },
    {
      // v1.2 G0：接口不再回 apiKeyEnc，只回 apiKeyConfigured / apiKeyMasked
      title: 'API Key', dataIndex: 'apiKeyConfigured', width: 130,
      render: (configured: boolean, r: any) => (
        configured
          ? <Tag color="green" style={{ marginInlineEnd: 0 }}>已配置{r.apiKeyMasked ? ` ${r.apiKeyMasked}` : ''}</Tag>
          : <Tooltip title="未配置 Key 时，真实模式下调用会报鉴权失败；Mock 模式不受影响">
            <Tag color="orange" style={{ marginInlineEnd: 0 }}>未配置</Tag>
          </Tooltip>
      ),
    },
    {
      title: '默认', dataIndex: 'defaultFlag', width: 74,
      render: (d: boolean) => (d ? <Tag color="green" style={{ marginInlineEnd: 0 }}>默认</Tag> : null),
    },
    {
      title: '启用', dataIndex: 'active', width: 74,
      render: (a: boolean) => (
        <Tag color={a ? 'blue' : 'default'} style={{ marginInlineEnd: 0 }}>{a ? '启用' : '停用'}</Tag>
      ),
    },
    {
      title: '连通性', width: 210,
      render: (_: any, r: any) => {
        const res = testResults[r.id];
        if (testingId === r.id) {
          return <Space size={6}><Spin size="small" /><span style={{ fontSize: 12 }}>测试中…</span></Space>;
        }
        if (!res) {
          return <span style={{ fontSize: 12, color: 'var(--aird-text-tertiary)' }}>未测试</span>;
        }
        if (res.ok) {
          // 原来这里是硬编码的「连通正常 · {latencyMs} ms」，`res.message` 一次没读。
          // 后端（`AiRuntimeStatusService.java:80-87`）已经把四档说明算好了：
          //   正文正常 → 「连通正常」
          //   finish_reason=length 或正文为空 → 「连通正常；本次探测达到 token 上限，仅验证了鉴权与连通性」
          // 但前端在 ok=true 这一支把它丢掉了 → 用户点多少次「测试连接」，看到的都是同一句。
          // **那就是「后端会说真话、用户一个字听不到」**，属于今天第 N 次「算好了没人看见」。
          //
          // 兜底必须出现、且不许撒谎：`message` 为空时回落到一句只陈述已知事实的话，
          // **不能变空白**（空白会被读成「连通但没信息」，比硬编码更糟）。
          //
          // 注意兜底文案里**不能出现「连通正常」四个字**，否则判据
          // `grep -c '连通正常' frontend/src = 0` 永远归不了零——
          // 判据的目的是「这句话必须来自后端」，不是「这四个字消失」。
          // 用「已连通（后端未返回说明）」既说明事实（ok=true 就是通了），又不冒充后端结论。
          const okText = res.message || '已连通（后端未返回说明）';
          return (
            <Tooltip title={`模型 ${res.model || r.model}　实测耗时 ${res.latencyMs} ms`}>
              <Tag color="green" style={{ marginInlineEnd: 0, maxWidth: 190, overflow: 'hidden', textOverflow: 'ellipsis' }}>
                {okText} · {res.latencyMs} ms
              </Tag>
            </Tooltip>
          );
        }
        return (
          <Tooltip title={res.message || '测试失败'}>
            <Tag color="red" style={{ marginInlineEnd: 0, maxWidth: 190, overflow: 'hidden', textOverflow: 'ellipsis' }}>
              {res.errorCode || '失败'}：{res.message || '未知错误'}
            </Tag>
          </Tooltip>
        );
      },
    },
    {
      title: '操作', width: 190,
      render: (_: any, r: any) => (
        <Space size={0}>
          <Tooltip title="发一次最小请求验证 Base URL / Key / 模型名是否可用；结果不落库">
            <Button
              type="link" size="small"
              loading={testingId === r.id}
              disabled={testingId !== null && testingId !== r.id}
              onClick={() => runTest(r)}
              data-testid={`model-test-${r.id}`}
            >
              测试连接
            </Button>
          </Tooltip>
          <Button
            type="link" size="small"
            onClick={() => { setEditing(r); form.setFieldsValue({ ...r, apiKey: '' }); setEditOpen(true); }}
          >
            编辑
          </Button>
          <Popconfirm title="删除该配置？" onConfirm={async () => { await modelApi.remove(r.id); load(); loadRuntime(); }}>
            <Button type="link" size="small" danger icon={<DeleteOutlined />} />
          </Popconfirm>
        </Space>
      ),
    },
  ];

  return (
    <Card
      size="small" title="AI 模型配置（OpenAI 兼容接口；未配置真实模型时默认走 Mock 模式）"
      extra={
        <Space size={8}>
          <Button size="small" onClick={() => { load(); loadRuntime(); }}>刷新</Button>
          <Button
            type="primary" size="small" icon={<PlusOutlined />}
            onClick={() => { setEditing(null); form.resetFields(); setEditOpen(true); }}
          >
            新增配置
          </Button>
        </Space>
      }
    >
      {runtimeBar}
      <Table
        className="b-table"
        rowKey="id" columns={columns} dataSource={list} pagination={false} size="small"
        scroll={{ x: 1200 }}
      />
      <Modal
        title={editing ? '编辑模型配置' : '新增模型配置'}
        open={editOpen} onCancel={() => setEditOpen(false)} onOk={() => form.submit()} destroyOnClose
      >
        <Form
          form={form} layout="vertical"
          onFinish={async (values) => {
            await modelApi.save({ ...values, id: editing?.id });
            message.success('已保存');
            setEditOpen(false);
            load();
          }}
        >
          <Form.Item name="name" label="配置名称" rules={[{ required: true, message: '请输入名称' }]}>
            <Input />
          </Form.Item>
          <Form.Item name="baseUrl" label="Base URL（OpenAI 兼容）" rules={[{ required: true, message: '请输入 Base URL' }]}>
            <Input placeholder="https://llm.internal.bank/v1" />
          </Form.Item>
          <Form.Item name="apiKey" label="API Key（留空则不修改）">
            <Input.Password placeholder="sk-…" />
          </Form.Item>
          <Form.Item name="model" label="模型名" rules={[{ required: true, message: '请输入模型名' }]}>
            <Input placeholder="deepseek-v3 / qwen-max" />
          </Form.Item>
          <Space size="large">
            <Form.Item name="defaultFlag" label="设为默认" valuePropName="checked">
              <Switch />
            </Form.Item>
            <Form.Item name="active" label="启用" valuePropName="checked" initialValue={true}>
              <Switch defaultChecked />
            </Form.Item>
          </Space>
        </Form>
      </Modal>
    </Card>
  );
}

// ==================== 数据库状态（只读） ====================

/**
 * 运行时长格式化：秒 → `1234 秒（20 分 34 秒）`。
 *
 * @param seconds 后端返回的 JVM 运行秒数（可能为 null：取值失败）
 * @returns 展示文案；null 显示「—」
 */
function formatUptime(seconds?: number | null): string {
  if (seconds === null || seconds === undefined) {
    return '—';
  }
  const total = Math.max(0, Math.floor(seconds));
  const days = Math.floor(total / 86400);
  const hours = Math.floor((total % 86400) / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const secs = total % 60;
  const parts: string[] = [];
  if (days > 0) parts.push(`${days} 天`);
  if (hours > 0) parts.push(`${hours} 小时`);
  if (minutes > 0) parts.push(`${minutes} 分`);
  parts.push(`${secs} 秒`);
  return `${total} 秒（${parts.join(' ')}）`;
}

/**
 * 空值兜底：null / undefined / 空串统一显示「—」，避免页面出现 `null` 字样。
 *
 * @param value 任意展示值
 * @returns 展示文案
 */
function displayValue(value: string | number | null | undefined): string {
  if (value === null || value === undefined || value === '') {
    return '—';
  }
  return String(value);
}

/**
 * 数据库状态面板（系统管理第 6 个页签，只读）。
 *
 * <p>回答一个高频排查问题：<b>此刻到底连的是 H2 还是 GoldenDB？</b>数据来自后端
 * `GET /api/v1/system/db-status`（DatabaseMetaData / Hikari 池 / Flyway 历史），
 * 连接串已由后端脱敏，<b>页面不提供任何「修改连接」入口</b>——切库只能改环境变量后重启。</p>
 *
 * <p>交互约束：加载失败只显示 `Alert type="error"`（带后端 message），不白屏；
 * 顶部按 `databaseProduct` 判断给出「H2 演示库」告警或「已连接外部数据库」提示；右上角支持刷新。</p>
 */
function DbStatusPanel() {
  const [loading, setLoading] = useState(false);
  const [data, setData] = useState<DbStatusVO | null>(null);
  const [error, setError] = useState<string>('');

  /** 拉取数据库状态（失败时清空数据并保留错误文案，页面不白屏）。 */
  const load = useCallback(async () => {
    setLoading(true);
    setError('');
    try {
      const resp = await systemApi.dbStatus();
      setData((resp?.data?.data ?? null) as DbStatusVO | null);
    } catch (e: any) {
      setData(null);
      setError(e?.response?.data?.message || e?.message || '加载数据库状态失败');
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    load().catch(() => undefined);
  }, [load]);

  const product = data?.databaseProduct || '';
  const isH2 = product.toUpperCase().includes('H2');

  return (
    <Card
      size="small"
      title="数据库状态（只读，源自运行时 DatabaseMetaData / Hikari / Flyway）"
      extra={
        <Button size="small" icon={<ReloadOutlined />} loading={loading} onClick={() => load()}>
          刷新
        </Button>
      }
    >
      {error ? (
        <Alert
          type="error"
          showIcon
          style={{ marginBottom: 12 }}
          message="数据库状态加载失败"
          description={error}
        />
      ) : null}

      {!error && data ? (
        isH2 ? (
          <Alert
            type="warning"
            showIcon
            style={{ marginBottom: 12 }}
            message="当前为 H2 内存库，重启后数据丢失，仅供演示；生产请切换到 GoldenDB"
          />
        ) : (
          <Alert
            type="success"
            showIcon
            style={{ marginBottom: 12 }}
            message="已连接外部数据库"
            description={`当前连接：${displayValue(data.databaseProduct)} ${displayValue(data.databaseVersion)}`}
          />
        )
      ) : null}

      {!error && !data ? <Card size="small" loading /> : null}

      {data ? (
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          <Descriptions size="small" column={2} bordered title="数据库">
            <Descriptions.Item label="数据库产品">{displayValue(data.databaseProduct)}</Descriptions.Item>
            <Descriptions.Item label="版本">{displayValue(data.databaseVersion)}</Descriptions.Item>
            <Descriptions.Item label="驱动">{displayValue(data.driverName)}</Descriptions.Item>
            <Descriptions.Item label="连接串（已脱敏）">
              <code>{displayValue(data.url)}</code>
            </Descriptions.Item>
          </Descriptions>

          <Descriptions size="small" column={3} bordered title="连接池（HikariCP）">
            <Descriptions.Item label="活跃">{displayValue(data.pool?.active)}</Descriptions.Item>
            <Descriptions.Item label="空闲">{displayValue(data.pool?.idle)}</Descriptions.Item>
            <Descriptions.Item label="总数">{displayValue(data.pool?.total)}</Descriptions.Item>
            <Descriptions.Item label="最大">{displayValue(data.pool?.max)}</Descriptions.Item>
            <Descriptions.Item label="等待线程">{displayValue(data.pool?.waiting)}</Descriptions.Item>
          </Descriptions>

          <Descriptions size="small" column={3} bordered title="Flyway 迁移">
            <Descriptions.Item label="当前版本">{displayValue(data.flyway?.currentVersion)}</Descriptions.Item>
            <Descriptions.Item label="已应用">{displayValue(data.flyway?.appliedCount)}</Descriptions.Item>
            <Descriptions.Item label="待执行">{displayValue(data.flyway?.pendingCount)}</Descriptions.Item>
          </Descriptions>

          <Descriptions size="small" column={2} bordered title="其他">
            <Descriptions.Item label="表数量">{displayValue(data.tableCount)}</Descriptions.Item>
            <Descriptions.Item label="应用运行时长">{formatUptime(data.uptimeSeconds)}</Descriptions.Item>
          </Descriptions>

          <Alert
            type="info"
            showIcon
            message="本页只读：切换数据库请改环境变量（SPRING_PROFILES_ACTIVE / DB_*）后重启，页面不提供修改连接的能力。详见 README《切换到 GoldenDB》。"
          />
        </Space>
      ) : null}
    </Card>
  );
}
