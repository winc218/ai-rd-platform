import React, { useEffect } from 'react';
import { Layout, Menu, Dropdown, Avatar, Tag } from 'antd';
import { Outlet, useLocation, useNavigate } from 'react-router-dom';
import {
  CheckSquareOutlined, FileTextOutlined, FolderOutlined, SendOutlined,
  ClockCircleOutlined, RocketOutlined, AppstoreOutlined, SnippetsOutlined,
  SettingOutlined, UserOutlined, LogoutOutlined, DeploymentUnitOutlined,
} from '@ant-design/icons';
import { MenuNode, useAuthStore } from '../stores/auth';

const { Sider, Header, Content } = Layout;

const ICONS: Record<string, React.ReactNode> = {
  dashboard: <CheckSquareOutlined />,
  'file-text': <FileTextOutlined />,
  folder: <FolderOutlined />,
  send: <SendOutlined />,
  clock: <ClockCircleOutlined />,
  rocket: <RocketOutlined />,
  appstore: <AppstoreOutlined />,
  template: <SnippetsOutlined />,
  setting: <SettingOutlined />,
  repo: <DeploymentUnitOutlined />,
};

const ROLE_LABELS: Record<string, string> = {
  PLATFORM_ADMIN: '平台管理员',
  REQ_MANAGER: '需求管理员',
  DEVELOPER: '开发人员',
  QA: 'QA',
  BUSINESS_OWNER: '业务需求提出人',
};

/**
 * 后端菜单路径 → 前端路由别名映射（P2-2 修复：清理死链、保证菜单与路由一一对应）。
 *
 * <p>历史后端菜单种子中的旧路径（`/repo-manage`）与实际路由（`/repos`）不一致，
 * 且代码生成配置菜单路径为 `/system-manage/codegen`，需统一归一到前端真实路由，
 * 否则点击进入 404 且与注入项重复。</p>
 */
const PATH_ALIAS: Record<string, string> = {
  '/repo-manage': '/repos',
  '/system-manage/codegen': '/codegen-config',
};

/** 菜单组：按后端下发的可见菜单树渲染侧边栏（菜单级权限）。 */
function toMenuItems(nodes: MenuNode[]): any[] {
  const seen = new Set<string>();
  const list = nodes
    .filter((n) => n.visible !== false)
    .map((n) => {
      const rawPath = n.path || '';
      const key = PATH_ALIAS[rawPath] || rawPath || `menu-${n.id}`;
      // 子项可能被 visible 过滤「干净」（如「系统管理」的 6 个子菜单已置 visible=false）：
      // 空的 children 数组在 rc-menu 中仍是 truthy（nodeUtil.parseItems 判 `children || type==='group'`），
      // 会被渲染成「有展开箭头、内容为空」的 SubMenu。故回落 undefined，渲染为普通 MenuItem，
      // 点击即跳转 path（/system-manage），由页面自身归一化到默认页签。
      const children = n.children?.length ? toMenuItems(n.children) : [];
      return {
        key,
        icon: ICONS[n.icon || ''] || <FileTextOutlined />,
        label: n.name,
        children: children.length > 0 ? children : undefined,
      };
    });
  // 去重：同一 key（含归一后）只保留首次出现项，避免重复菜单项。
  return list.filter((it) => {
    if (it.children) return true;
    if (seen.has(it.key)) return false;
    seen.add(it.key);
    return true;
  });
}

/**
 * 合并「仓库管理」菜单项（V5.0 菜单结构：置于「配置」分组，与模板/系统管理同级）。
 *
 * 可见性由权限点 `repo:manage` 控制；后端菜单树若已下发同名项则不再重复注入。
 */
function withRepoMenu(nodes: MenuNode[], canRepo: boolean): any[] {
  const items = toMenuItems(nodes);
  if (!canRepo) return items;
  const repoItem = { key: '/repos', icon: ICONS.repo, label: '仓库管理' };
  const has = (list: any[]): boolean =>
    list.some((it) => it.key === '/repos' || (Array.isArray(it.children) && has(it.children)));
  if (has(items)) return items;
  // NOTE: 以下「分组（children）」分支为 V15 扁平化之前的旧结构兼容逻辑，当前菜单已是纯扁平
  // 列表（groupIdx 恒为 -1，不会命中）；保留以备其他复用场景，勿删。
  const groupIdx = items.findIndex(
    (it) =>
      Array.isArray(it.children) &&
      it.children.some((c: any) => c.key === '/template-manage' || c.key === '/system-manage'),
  );
  if (groupIdx >= 0) {
    const group = items[groupIdx];
    const before = group.children.findIndex(
      (c: any) => c.key === '/template-manage' || c.key === '/system-manage',
    );
    const children = [...group.children];
    children.splice(before, 0, repoItem);
    const next = [...items];
    next[groupIdx] = { ...group, children };
    return next;
  }
  // 扁平结构插入：优先落在「模板管理」之后（与 Skill 管理 / 模板管理这些 AI 生成所需资产归为一组），
  // 其后退化为「系统管理」之前，两者皆无才追加到末尾兜底。
  const templateIdx = items.findIndex((it) => it.key === '/template-manage');
  if (templateIdx >= 0) {
    return [...items.slice(0, templateIdx + 1), repoItem, ...items.slice(templateIdx + 1)];
  }
  const systemIdx = items.findIndex((it) => it.key === '/system-manage');
  if (systemIdx >= 0) {
    return [...items.slice(0, systemIdx), repoItem, ...items.slice(systemIdx)];
  }
  return [...items, repoItem];
}

export default function BasicLayout() {
  const { user, menus, logout, loadPermissions, token, hasPermission } = useAuthStore();
  const navigate = useNavigate();
  const location = useLocation();

  useEffect(() => {
    if (token) {
      loadPermissions().catch(() => undefined);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [token]);

  const selectedKey = '/' + location.pathname.split('/').slice(1, 2).join('/');

  return (
    <Layout style={{ height: '100vh' }}>
      <Sider width={220} className="layout-sider">
        <div className="layout-brand">
          <div className="logo">AI</div>
          <div>
            <div className="t">AI 研发交付平台</div>
            <div className="s">需求端到端 · 内网版</div>
          </div>
        </div>
        <Menu
          theme="dark"
          mode="inline"
          selectedKeys={[location.pathname.startsWith('/requirements/') ? '/requirements' : selectedKey]}
          items={withRepoMenu(menus, hasPermission('repo:manage'))}
          onClick={({ key }) => {
            if (String(key).startsWith('/')) {
              navigate(String(key));
            }
          }}
        />
        <div style={{ padding: 14, fontSize: 11, color: '#5d7894', position: 'absolute', bottom: 0 }}>
          内网部署 · 私有模型接入
          <br />© 2026 需求交付平台 V2.0
        </div>
      </Sider>
      <Layout>
        <Header className="layout-header">
          <div style={{ fontSize: 14, color: '#5d7894' }}>需求端到端 AI 研发交付平台</div>
          <Dropdown
            menu={{
              items: [{ key: 'logout', icon: <LogoutOutlined />, label: '退出登录', onClick: logout }],
            }}
          >
            <div style={{ cursor: 'pointer', display: 'flex', alignItems: 'center', gap: 8 }}>
              <Avatar icon={<UserOutlined />} style={{ background: '#1b4a8b' }} />
              <span>{user?.name}</span>
              <Tag color="blue">{ROLE_LABELS[user?.role || ''] || user?.role}</Tag>
            </div>
          </Dropdown>
        </Header>
        <Content className="layout-content">
          <Outlet />
        </Content>
      </Layout>
    </Layout>
  );
}
