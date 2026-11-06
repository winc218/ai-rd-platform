import { useCallback, useEffect, useRef, useState } from 'react';
import { requirementApi } from '../api';
import type { GenerationStatusVO } from '../api/reject';

/** 服务端未下发 `pollAfterMs` 时的默认轮询间隔（附录 B：1500ms，取 2000ms 保守值）。 */
const DEFAULT_POLL_MS = 2000;

/** 间隔下限，避免后端返回 0/负数导致热循环。 */
const MIN_POLL_MS = 800;

/** 非 404 类网络错误后的重试间隔。 */
const ERROR_RETRY_MS = 5000;

/** 已提示过「接口不可用」的 key 集合：保证同一页面同一阶段只提示一次，不刷屏。 */
const warnedKeys = new Set<string>();

export interface GenerationPollingResult {
  /** 最近一次成功拉取到的生成状态（首次拉取前为 null）。 */
  status: GenerationStatusVO | null;
  /** 是否仍有进行中的生成任务（服务端 `running`）。 */
  running: boolean;
  /** 接口不可用（404/未实现）→ 已停用轮询、页面优雅降级。 */
  unavailable: boolean;
  /** 最近一次失败原因（非 404，例如 500/网络错误）。 */
  errorText: string | null;
  /** 立即重新拉取一次（打回成功 / 重试 / 手动刷新后调用）。 */
  refresh: () => void;
}

/**
 * 生成状态轮询（§3.3 / T04 验收标准 ③）。
 *
 * <p>行为约定：</p>
 * <ol>
 *   <li>挂载即拉一次（页面刷新时若正处于 `*_GENERATING`，可立刻恢复轮询态）；</li>
 *   <li>仅当 `running=true` 时按服务端下发的 `pollAfterMs` 续轮询，`running=false` 自动停止；</li>
 *   <li>页面隐藏（`document.visibilityState === 'hidden'`）时暂停续轮询，恢复可见立刻补一次；</li>
 *   <li>接口 404 → `unavailable=true` 并停止（后端未就绪时的优雅降级），仅 `console.warn` 一次；</li>
 *   <li>其它错误 → 记 `errorText`，`ERROR_RETRY_MS` 后重试，不弹全局错误提示。</li>
 * </ol>
 *
 * @param requirementId 需求 id
 * @param stageKey      打回/生成接口用的阶段键（REQ_REVIEW / SPEC_REVIEW / FEATURE_STORY / TEST_REPORT）
 * @param enabled       是否启用（关闭时不发任何请求，并清理定时器）
 */
export function useGenerationPolling(
  requirementId: number,
  stageKey: string | undefined,
  enabled: boolean = true,
): GenerationPollingResult {
  const [status, setStatus] = useState<GenerationStatusVO | null>(null);
  const [unavailable, setUnavailable] = useState(false);
  const [errorText, setErrorText] = useState<string | null>(null);
  const [nonce, setNonce] = useState(0);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const refresh = useCallback(() => setNonce((n) => n + 1), []);

  useEffect(() => {
    if (!enabled || !requirementId || !stageKey) {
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

    const schedule = (delay: number) => {
      clear();
      // 页面隐藏时不再排期，由 visibilitychange 恢复
      if (document.visibilityState === 'hidden') return;
      timer = window.setTimeout(run, Math.max(delay, MIN_POLL_MS));
    };

    const run = async () => {
      if (cancelled) return;
      try {
        const resp = await requirementApi.generationStatus(requirementId, stageKey);
        if (cancelled || !mountedRef.current) return;
        const data = (resp.data?.data || null) as GenerationStatusVO | null;
        setStatus(data);
        setUnavailable(false);
        setErrorText(null);
        if (data && data.running) {
          schedule(typeof data.pollAfterMs === 'number' ? data.pollAfterMs : DEFAULT_POLL_MS);
        }
      } catch (err: any) {
        if (cancelled || !mountedRef.current) return;
        const httpStatus = err?.response?.status;
        if (httpStatus === 404 || httpStatus === 400 || httpStatus === 501) {
          // 后端接口尚未就绪：停止轮询，页面走空态降级
          setUnavailable(true);
          setStatus(null);
          const key = `${requirementId}:${stageKey}`;
          if (!warnedKeys.has(key)) {
            warnedKeys.add(key);
            // eslint-disable-next-line no-console
            console.warn(
              `[generation-status] 接口不可用（HTTP ${httpStatus}），已停用生成轮询并降级为空态：`
              + `requirement=${requirementId}, stage=${stageKey}`,
            );
          }
          return;
        }
        setErrorText(err?.response?.data?.message || err?.message || '生成状态查询失败');
        schedule(ERROR_RETRY_MS);
      }
    };

    const onVisibilityChange = () => {
      if (document.visibilityState === 'visible') {
        clear();
        run();
      }
    };

    run();
    document.addEventListener('visibilitychange', onVisibilityChange);
    return () => {
      cancelled = true;
      clear();
      document.removeEventListener('visibilitychange', onVisibilityChange);
    };
  }, [enabled, requirementId, stageKey, nonce]);

  // 切换需求/阶段时清空上一份状态，避免串台展示
  useEffect(() => {
    setStatus(null);
    setUnavailable(false);
    setErrorText(null);
  }, [requirementId, stageKey]);

  return {
    status,
    running: Boolean(status?.running),
    unavailable,
    errorText,
    refresh,
  };
}

export default useGenerationPolling;
