import { useCallback, useEffect, useState } from 'react';
import { sidebarTokens } from '../theme/antdTheme';

/**
 * 侧边栏折叠状态机（ARCH-v1.1 §2.3 / UI 交互规格 §3）。
 *
 * <ul>
 *   <li>默认展开；记忆键 `sidebar.storageKey`（`'1'` 收起 / `'0'` 展开，非法值按展开）；</li>
 *   <li>仅用户点击切换按钮时写 localStorage；窄屏（`innerWidth ≤ autoCollapseBelow`）
 *       强制收起但<b>不写</b>记忆值，回到宽屏恢复用户选择；</li>
 *   <li>多标签页监听 `storage` 同步；首帧状态由 `index.html` 引导脚本写 `data-sider` 防跳。</li>
 * </ul>
 */
export function useSidebarCollapsed() {
  const storageKey = sidebarTokens.storageKey;
  const autoCollapseBelow = sidebarTokens.autoCollapseBelow;

  const readStored = (): boolean => {
    try {
      const v = localStorage.getItem(storageKey);
      if (v === '1') return true;
      if (v === '0') return false;
      // 非法值按默认处理并回写，避免下次仍读脏值
      if (v !== null) localStorage.setItem(storageKey, sidebarTokens.defaultCollapsed ? '1' : '0');
      return !!sidebarTokens.defaultCollapsed;
    } catch {
      return false;
    }
  };
  const isNarrow = () => typeof window !== 'undefined' && window.innerWidth <= autoCollapseBelow;

  const [userCollapsed, setUserCollapsed] = useState<boolean>(readStored);
  const [autoCollapsed, setAutoCollapsed] = useState<boolean>(isNarrow);
  const [announce, setAnnounce] = useState('');

  useEffect(() => {
    const onResize = () => setAutoCollapsed(isNarrow());
    window.addEventListener('resize', onResize);
    const onStorage = (e: StorageEvent) => {
      if (e.key === storageKey) setUserCollapsed(e.newValue === '1');
    };
    window.addEventListener('storage', onStorage);
    return () => {
      window.removeEventListener('resize', onResize);
      window.removeEventListener('storage', onStorage);
    };
  }, [storageKey, autoCollapseBelow]);

  const collapsed = autoCollapsed || userCollapsed;

  const toggle = useCallback(() => {
    setUserCollapsed((prev) => {
      const next = !prev;
      try {
        localStorage.setItem(storageKey, next ? '1' : '0');
      } catch {
        /* 隐私模式/配额满：只改内存 */
      }
      setAnnounce(next ? '菜单已收起' : '菜单已展开');
      return next;
    });
  }, [storageKey]);

  // 首帧后同步 data-sider，供壳层 CSS / 截图断言使用
  useEffect(() => {
    document.documentElement.setAttribute('data-sider', collapsed ? 'collapsed' : 'expanded');
  }, [collapsed]);

  return { collapsed, autoCollapsed, userCollapsed, toggle, announce };
}
