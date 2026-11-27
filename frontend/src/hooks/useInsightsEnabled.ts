import { useEffect, useState } from 'react';
import { insightsApi } from '../api/insights';

/**
 * 看板开关探针（`GET /api/v1/insights/status`）的**模块级单例缓存**。
 *
 * <p><b>为什么需要它</b>：设计 §5.2.1 的降级方案要求菜单项在 `enabled=false` 时显示「（已关闭）」。
 * 菜单是应用壳的一部分（`layouts/BasicLayout.tsx`），每次路由切换都会重渲染；
 * 若在组件内直接请求，一次会话里会打几十次同一个只返回一个布尔的接口。
 * 所以缓存放在模块作用域：**全应用只请求一次**。</p>
 *
 * <p><b>失败为什么按 `true` 处理（这是本文件最重要的一条）</b>：</p>
 * <ul>
 *   <li>把一次网络抖动/后端重启渲染成「功能已关闭」，会让人去改配置白折腾——
 *       而真正的病因（网络）反而没人查；</li>
 *   <li>更坏的是它有<b>记忆性</b>：用户看到「已关闭」就会去改 `app.insights.enabled`，
 *       改完重启才发现本来是开的，于是多了一次无谓的变更；</li>
 *   <li>宁可让他点进去落 404（那时页面会明确说"已在配置中关闭"），也不要在菜单上先撒谎。</li>
 * </ul>
 * 同理，无权限用户（开发人员）拿 403 时也按 `true` 处理——他本来也看不到这个菜单项。</p>
 *
 * <p><b>不缓存失败</b>：失败那次不写 `loaded`，下一次挂载会重试。否则一次抖动会把
 * 「探针失败」永久固化成「功能开着」。</p>
 *
 * <p><b>为什么模块级还要暴露 {@link insightsEnabledSnapshot}</b>：
 * `BasicLayout.toMenuItems()` 是纯函数（不接 React 上下文），它要读这个值只能靠快照。
 * 本轮给它加参数等于重构菜单映射函数——设计 §5.2.1① 明确要求「改动只落在 `/insights`
 * 这一个分支，不改既有任何菜单的渲染逻辑」，所以走快照 + 组件层 `useInsightsEnabled()` 触发重渲染。</p>
 */

/** 已解析状态：`loaded=false` 表示还没拿到答案，此时按「开着」处理。 */
interface ProbeState {
  enabled: boolean;
  loaded: boolean;
}

/** 初值 = 「开着且未加载」，与"失败按 true"同向，避免首帧闪一行「（已关闭）」。 */
let state: ProbeState = { enabled: true, loaded: false };

/** 进行中的请求（去重：多个组件同时挂载只发一次）。 */
let inflight: Promise<boolean> | null = null;

/** 订阅者（`useInsightsEnabled` 的 setState 回调用）。 */
const listeners = new Set<() => void>();

/**
 * 同步读快照 —— 供纯函数（菜单映射）使用。
 *
 * <p>在 `enabled` 尚未解析出来时返回 `true`：菜单先按正常文案渲染，
 * 探针回来后再改。**不要**把它当成"配置的真值"用于业务判断，
 * 业务判断一律在后端（前端只负责显示）。</p>
 *
 * @returns 当前已知的开关值（未加载时为 `true`）
 */
export function insightsEnabledSnapshot(): boolean {
  return state.enabled;
}

/**
 * 发起（或复用）探针请求。
 *
 * @returns 解析出来的开关值
 */
function ensureLoaded(): Promise<boolean> {
  if (state.loaded) {
    return Promise.resolve(state.enabled);
  }
  if (inflight) {
    return inflight;
  }
  inflight = insightsApi
    .status()
    // 只把显式的 `enabled === false` 当成关闭；字段缺失/结构变化一律按开着处理
    .then((resp) => resp.data?.data?.enabled !== false)
    // silent 已在 api 层设置，这里仍兜一层：任何失败都按 true
    .catch(() => true)
    .then((enabled) => {
      state = { enabled, loaded: true };
      inflight = null;
      listeners.forEach((notify) => notify());
      return enabled;
    });
  return inflight;
}

/**
 * 订阅看板开关值（模块级单例缓存，全应用只请求一次）。
 *
 * @returns `false` 表示后端已明确报告「已关闭」；解析中或请求失败均为 `true`
 */
export function useInsightsEnabled(): boolean {
  const [enabled, setEnabled] = useState<boolean>(state.enabled);

  useEffect(() => {
    let alive = true;
    const notify = () => {
      if (alive) {
        setEnabled(state.enabled);
      }
    };
    listeners.add(notify);
    ensureLoaded().then(notify).catch(() => undefined);
    return () => {
      alive = false;
      listeners.delete(notify);
    };
  }, []);

  return enabled;
}

/**
 * 清空缓存（仅用于「后端开关被改过、用户手动刷新页面后仍想重新探测」的场景）。
 *
 * <p>当前没有调用方：浏览器整页刷新本来就会重建模块作用域。保留它是为了让
 * "缓存没有外部复位手段"这件事不成为以后加"重新探测"按钮时的坑。</p>
 */
export function resetInsightsEnabledCache(): void {
  state = { enabled: true, loaded: false };
  inflight = null;
  listeners.forEach((notify) => notify());
}
