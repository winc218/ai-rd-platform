import React from 'react';
import { Layout, Menu, Tooltip } from 'antd';
import { InfoCircleOutlined } from '@ant-design/icons';
import { sidebarTokens } from '../theme/antdTheme';

/**
 * 侧边栏：品牌 / 菜单 / 底部切换按钮（ARCH-v1.1 §2.1 / UI 交互规格 §4~§6）。
 *
 * <p>只接收状态与菜单数据，不自己读 auth，便于截图/单测。折叠态显示 64px 图标栏，
 * 菜单 tooltip 由 AntD `Menu inlineCollapsed` 自带；切换按钮是真实 `<button>`，
 * 具备 `aria-expanded` / `aria-label` / `aria-controls`，Tab 可达。</p>
 */
export default function SidebarNav({
  collapsed,
  autoCollapsed,
  onToggle,
  items,
  selectedKey,
  onSelect,
}: {
  collapsed: boolean;
  autoCollapsed: boolean;
  onToggle: () => void;
  items: any[];
  selectedKey: string;
  onSelect: (key: string) => void;
}) {
  const { Sider } = Layout;
  const { tooltip } = sidebarTokens;
  return (
    <Sider
      width={sidebarTokens.expandedWidth}
      collapsedWidth={sidebarTokens.collapsedWidth}
      collapsed={collapsed}
      trigger={null}
      className="layout-sider"
      data-testid="app-sider"
      data-collapsed={collapsed ? '1' : '0'}
      style={{ transition: `width ${sidebarTokens.transitionMs}ms ${sidebarTokens.easing}` }}
    >
      <div className="layout-brand">
        <div className="logo">AI</div>
        {!collapsed && (
          <div className="brand-text">
            <div className="t">AI 研发交付平台</div>
            <div className="s">需求端到端 · 内网版</div>
          </div>
        )}
      </div>

      <div id="app-sider-menu" className="layout-menu">
        <Menu
          mode="inline"
          inlineCollapsed={collapsed}
          selectedKeys={[selectedKey]}
          items={items}
          onClick={({ key }) => {
            if (String(key).startsWith('/')) {
              onSelect(String(key));
            }
          }}
        />
        {autoCollapsed && (
          <div className="sider-auto-hint">
            <Tooltip title="窗口过窄，已自动收起" placement="right">
              <InfoCircleOutlined aria-label="窗口过窄，已自动收起" />
            </Tooltip>
          </div>
        )}
      </div>

      <div className="layout-sider-foot">
        {!autoCollapsed && (
          <Tooltip
            title={collapsed ? '展开菜单' : '收起菜单'}
            placement={tooltip.placement as 'right'}
            mouseEnterDelay={tooltip.delayMs / 1000}
          >
            <button
              type="button"
              className={`sider-toggle${collapsed ? ' is-collapsed' : ''}`}
              data-testid="sider-toggle"
              aria-label={collapsed ? '展开菜单' : '收起菜单'}
              aria-expanded={!collapsed}
              aria-controls="app-sider-menu"
              onClick={onToggle}
            >
              {collapsed ? <span className="chev">»</span> : (<><span className="chev">«</span><span>收起菜单</span></>)}
            </button>
          </Tooltip>
        )}
        {!collapsed && <div className="sider-version">内网部署 · 私有模型接入<br />© 2026 需求交付平台</div>}
      </div>
    </Sider>
  );
}
