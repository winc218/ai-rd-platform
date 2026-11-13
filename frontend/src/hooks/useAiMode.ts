import { useCallback, useEffect, useRef, useState } from 'react';
import { aiApi } from '../api/ai';
import type { AiRuntimeStatusVO } from '../api/ai';
import type { AiBadgeMode } from '../components/AiModeBadge';

/**
 * 运行时模式轮询间隔。
 *
 * <p>规格 §3.1 要求「切换后无需刷新」——模式由管理员显式切换，不可能实时推送（本版无 SSE），
 * 故按 30s 轮询一次：既满足"不用用户手动刷新"，又不给后端加负担
 * （该接口是纯内存 + 一条配置查询，无落库）。</p>
 */
const POLL_INTERVAL_MS = 30000;

export interface AiModeState {
  /** 后端下发的原始状态（`null` 表示尚未拉到 / 不可用）。 */
  status: AiRuntimeStatusVO | null;
  /** 折算出的徽标三态；`null` = 不渲染徽标（接口不可用）。 */
  badgeMode: AiBadgeMode | null;
  /** 仍为 Mock 的阶段序号（仅 MIXED 有意义，升序）。 */
  mockStageOrders: number[];
  /** 命中的模型名（全真实态文案用）。 */
  modelName: string | null;
  /**
   * 接口不可用（404 / 403 / 网络错误）。
   *
   * <p><b>注意</b>：v1.2 阶段 3 交付后，`404` 属**后端缺陷**而非正常降级——
   * 页面只是不渲染徽标以保证可用，开发/测试需据此排查（见 `console.warn` 的标记）。</p>
   */
  unavailable: boolean;
  /** 不可用的具体原因（HTTP 状态或网络错误），供排障与验收证据使用。 */
  unavailableReason: string | null;
  /** 立即重拉一次（模型配置页保存后调用）。 */
  refresh: () => void;
}

/** 已提示过的降级 key：同一页面只 warn 一次，避免 30s 轮询刷屏。 */
const warned = new Set<string>();

/**
 * 把后端状态折算为徽标三态。
 *
 * <p><b>规则（严格按后端字段，不推断）</b>：</p>
 * <ol>
 *   <li>`mode === 'MOCK'` → 全 Mock（哪怕 `stageSkills` 里个别 `applied=true`，那是脏数据，以 mode 为准）；</li>
 *   <li>`mode === 'REAL'` 且 `stageSkills` 全部 `applied=true` → 全真实；</li>
 *   <li>`mode === 'REAL'` 且至少一个 `applied=false` → 混合态。</li>
 * </ol>
 *
 * <p>阶段列表缺失（旧构建 / 空数组）时按全真实处理——因为 `mode === REAL` 已是后端裁决，
 * 此时不宜凭空造出"部分阶段仍为演示"的编号（那是编造）。</p>
 *
 * @param status 后端状态
 * @returns 徽标态 + 仍为 Mock 的阶段序号
 */
function derive(status: AiRuntimeStatusVO): { mode: AiBadgeMode; mockOrders: number[] } {
  if (status.mode !== 'REAL') {
    return { mode: 'MOCK', mockOrders: [] };
  }
  const stages = status.stageSkills || [];
  const mockOrders: number[] = [];
  stages.forEach((s, idx) => {
    if (s.applied === false) {
      // order 是后端权威序号；缺失时才退化为数组下标（1 起），并在下方兜底排序
      const order = typeof s.order === 'number' && s.order > 0 ? s.order : idx + 1;
      mockOrders.push(order);
    }
  });
  if (mockOrders.length === 0) {
    return { mode: 'REAL', mockOrders: [] };
  }
  mockOrders.sort((a, b) => a - b);
  return { mode: 'MIXED', mockOrders };
}

/**
 * AI 运行时模式（页头徽标数据源）。
 *
 * <p>只在壳层调用一次（`TopBar`），避免每个页面各拉一次。挂载即拉、每 30s 续拉、
 * 窗口重新可见时补拉一次（切回标签页不会看到过期模式）。</p>
 *
 * @param enabled 关闭时不发任何请求（如登录页）
 */
export function useAiMode(enabled: boolean = true): AiModeState {
  const [status, setStatus] = useState<AiRuntimeStatusVO | null>(null);
  const [unavailable, setUnavailable] = useState(false);
  const [unavailableReason, setUnavailableReason] = useState<string | null>(null);
  const [nonce, setNonce] = useState(0);
  const aliveRef = useRef(true);

  useEffect(() => {
    aliveRef.current = true;
    return () => {
      aliveRef.current = false;
    };
  }, []);

  const refresh = useCallback(() => setNonce((n) => n + 1), []);

  useEffect(() => {
    if (!enabled) {
      return undefined;
    }
    let cancelled = false;
    let timer: number | undefined;

    const clear = () => {
      if (timer !== undefined) {
        window.clearTimeout(timer);
        timer = undefined;
      }
    };

    const pull = async () => {
      try {
        const resp = await aiApi.runtimeStatus();
        if (cancelled || !aliveRef.current) {
          return;
        }
        setStatus(resp.data?.data || null);
        setUnavailable(false);
        setUnavailableReason(null);
        warned.delete('ai-mode');
      } catch (err: any) {
        if (cancelled || !aliveRef.current) {
          return;
        }
        const httpStatus = err?.response?.status;
        const reason = httpStatus ? `HTTP ${httpStatus}` : (err?.message || '网络错误');
        setStatus(null);
        setUnavailable(true);
        setUnavailableReason(reason);
        if (!warned.has('ai-mode')) {
          warned.add('ai-mode');
          // eslint-disable-next-line no-console
          console.warn(
            `[ai-mode] 运行时状态不可用（${reason}），页头徽标已隐藏。`
            + 'v1.2 阶段 3 之后此处若仍为 404，属后端路由缺失（缺陷），不是正常降级。',
          );
        }
      } finally {
        if (!cancelled && aliveRef.current) {
          clear();
          timer = window.setTimeout(pull, POLL_INTERVAL_MS);
        }
      }
    };

    pull();

    const onVisible = () => {
      if (document.visibilityState === 'visible') {
        clear();
        pull();
      }
    };
    document.addEventListener('visibilitychange', onVisible);

    return () => {
      cancelled = true;
      clear();
      document.removeEventListener('visibilitychange', onVisible);
    };
  }, [enabled, nonce]);

  const derived = status ? derive(status) : null;

  return {
    status,
    badgeMode: derived ? derived.mode : null,
    mockStageOrders: derived ? derived.mockOrders : [],
    modelName: status?.model?.trim() || null,
    unavailable,
    unavailableReason,
    refresh,
  };
}
