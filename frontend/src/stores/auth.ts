import { create } from 'zustand';
import client from '../api/client';

export interface UserInfo {
  id: number;
  username: string;
  name: string;
  role: string;
  department?: string;
  roles?: string[];
}

export interface MenuNode {
  id: number;
  parentId?: number | null;
  name: string;
  path?: string;
  icon?: string;
  sort: number;
  visible?: boolean;
  children: MenuNode[];
}

interface AuthState {
  token: string | null;
  user: UserInfo | null;
  permissions: string[];
  menus: MenuNode[];
  /**
   * 权限点是否已「真正加载过一次」。
   *
   * <p>D1 修复：{@code permissions} 初值来自 localStorage 缓存，为 `[]` 时<b>无法区分</b>
   * 「确实没有任何权限」与「权限接口还没返回」。依赖该标志做收敛判断的页面（如系统管理页签
   * 归一化）必须先等它变 true，否则会在权限未就绪时误把 URL 改写并钳制到默认页签。</p>
   */
  permissionsLoaded: boolean;
  login: (username: string, password: string) => Promise<void>;
  loadPermissions: () => Promise<void>;
  logout: () => void;
  hasPermission: (code: string) => boolean;
  hasRole: (...roles: string[]) => boolean;
}

export const useAuthStore = create<AuthState>((set, get) => ({
  token: localStorage.getItem('aird_token'),
  user: JSON.parse(localStorage.getItem('aird_user') || 'null'),
  permissions: JSON.parse(localStorage.getItem('aird_permissions') || '[]'),
  menus: JSON.parse(localStorage.getItem('aird_menus') || '[]'),
  // 缓存命中也不代表「本次会话已确认」——必须由 loadPermissions() 置 true
  permissionsLoaded: false,

  /** 登录并加载权限点。 */
  async login(username, password) {
    const resp = await client.post('/auth/login', { username, password });
    const { token, user } = resp.data.data;
    localStorage.setItem('aird_token', token);
    localStorage.setItem('aird_user', JSON.stringify(user));
    // 登录瞬间的权限数组是空的，先标记「未加载」，等接口回来再置 true
    set({ token, user, permissionsLoaded: false });
    await get().loadPermissions();
  },

  /** 权限点下发（角色切换后刷新即时生效）。 */
  async loadPermissions() {
    try {
      const resp = await client.get('/auth/permissions');
      const { user, permissions, menus } = resp.data.data;
      localStorage.setItem('aird_user', JSON.stringify(user));
      localStorage.setItem('aird_permissions', JSON.stringify(permissions));
      localStorage.setItem('aird_menus', JSON.stringify(menus));
      set({ user, permissions, menus });
    } finally {
      // 成功或失败都算「本次已尝试加载完毕」，避免页面永久卡在骨架态
      set({ permissionsLoaded: true });
    }
  },

  logout() {
    localStorage.removeItem('aird_token');
    localStorage.removeItem('aird_user');
    localStorage.removeItem('aird_permissions');
    localStorage.removeItem('aird_menus');
    set({ token: null, user: null, permissions: [], menus: [], permissionsLoaded: false });
    window.location.href = '/login';
  },

  hasPermission(code) {
    return get().permissions.includes(code);
  },

  hasRole(...roles) {
    const user = get().user;
    if (!user) return false;
    const owned = new Set([user.role, ...(user.roles || [])]);
    return roles.some((r) => owned.has(r));
  },
}));

/** 权限点 Hook（按钮隐藏/置灰）。 */
export function usePermission(code: string): boolean {
  return useAuthStore((s) => s.permissions.includes(code));
}
