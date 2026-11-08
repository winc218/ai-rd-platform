import type { ThemeConfig } from 'antd';
import tokensB from '../../../docs/design/v1.1/tokens-B.json';

/**
 * 应用层侧栏 token（非 AntD token）。
 *
 * <p>`tokens-B.json` 的 `sidebar` 块由 UI 维护，`Layout.Sider` / `useSidebarCollapsed`
 * 直接读取；不塞进 `ConfigProvider`（AntD 无该键，会被忽略）。</p>
 */
export const sidebarTokens = tokensB.sidebar;

/**
 * AntD 5 主题（唯一来源：`docs/design/v1.1/tokens-B.json`）。
 *
 * <p>只把 `token` / `components` 交给 `ConfigProvider`；模块级常量，避免每次 render
 * 重建主题导致整棵 AntD 重算。</p>
 */
export const antdTheme: ThemeConfig = {
  token: tokensB.token as ThemeConfig['token'],
  components: tokensB.components as ThemeConfig['components'],
};
