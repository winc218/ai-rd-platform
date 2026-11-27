import React, { useEffect, useMemo } from 'react';
import { Layout } from 'antd';
import { Outlet, useLocation, useNavigate } from 'react-router-dom';
import {
  CheckSquareOutlined, FileTextOutlined, FolderOutlined, SendOutlined,
  ClockCircleOutlined, RocketOutlined, AppstoreOutlined, SnippetsOutlined,
  SettingOutlined, DeploymentUnitOutlined,
} from '@ant-design/icons';
import { MenuNode, useAuthStore } from '../stores/auth';
import SidebarNav from './SidebarNav';
import TopBar from './TopBar';
import { useSidebarCollapsed } from '../hooks/useSidebarCollapsed';
import { insightsEnabledSnapshot, useInsightsEnabled } from '../hooks/useInsightsEnabled';

const { Content } = Layout;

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
      // v1.4 看板开关降级（设计 §5.2.1①）：`app.insights.enabled=false` 时后端会让
      // /insights/summary 返回 404，但菜单**不能真隐藏**（那要改 RbacService.menuTreeOf，
      // 它是所有页面菜单的唯一出口，本轮不授权动）。退而求其次：菜单照旧在，但文案标
      // 「（已关闭）」+ 图标置灰，让人点进去之前就知道为什么用不了。
      // ⚠ 只作用在 /insights 这一个分支，不改任何其它菜单的渲染逻辑。
      const insightsDisabled = rawPath === '/insights' && !insightsEnabledSnapshot();
      return {
        key,
        icon: insightsDisabled
          ? <span style={{ color: '#bfbfbf' }}>{ICONS[n.icon || ''] || <FileTextOutlined />}</span>
          : (ICONS[n.icon || ''] || <FileTextOutlined />),
        label: insightsDisabled ? `${n.name}（已关闭）` : n.name,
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

/**
 * 应用壳（ARCH-v1.1 §2.1）：只做组合 —— 折叠状态 + 菜单 + 顶栏 + `Outlet`。
 *
 * <p>不直接写菜单/品牌/用户下拉；路由切换不会卸载壳，折叠状态与页面状态均保留。</p>
 */
export default function BasicLayout() {
  const { user, menus, logout, loadPermissions, token, hasPermission } = useAuthStore();
  const navigate = useNavigate();
  const location = useLocation();
  const { collapsed, autoCollapsed, toggle } = useSidebarCollapsed();

  useEffect(() => {
    if (token) {
      loadPermissions().catch(() => undefined);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [token]);

  const canRepo = hasPermission('repo:manage');
  /**
   * 看板开关探针：调用它只为在探针回来后触发一次重渲染 ——
   * `toMenuItems()` 是纯函数，从 `insightsEnabledSnapshot()` 读快照，
   * 没有这次重渲染，菜单文案会一直停在"加载中=开着"的那一版。
   */
  const insightsEnabled = useInsightsEnabled();
  const items = useMemo(
    () => withRepoMenu(menus, canRepo),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [menus, canRepo, insightsEnabled],
  );
  const selectedKey = '/' + location.pathname.split('/').slice(1, 2).join('/');
  const menuSelected = location.pathname.startsWith('/requirements/') ? '/requirements' : selectedKey;

  return (
    <Layout style={{ height: '100vh' }} data-sider={collapsed ? 'collapsed' : 'expanded'}>
      <SidebarNav
        collapsed={collapsed}
        autoCollapsed={autoCollapsed}
        onToggle={toggle}
        items={items}
        selectedKey={menuSelected}
        onSelect={(key) => navigate(key)}
      />
      <Layout>
        <TopBar user={user} onLogout={logout} />
        <Content className="layout-content" data-testid="app-content">
          {/* 2K：≥2560 时内层壳限宽 1920 居中；padding 统一由 .layout-content 承担 */}
          <div className="content-shell">
            <Outlet />
          </div>
        </Content>
      </Layout>
    </Layout>
  );
}
