import axios from 'axios';
import { message } from 'antd';

/** Axios 实例：JWT 注入 + 统一错误提示。 */
const client = axios.create({ baseURL: '/api/v1', timeout: 60000 });

/**
 * 超时类错误的用户文案（v1.2 §4.4 H6-b）。
 *
 * <p><b>为什么必须换掉</b>：真实模型下单次生成十几秒到几十秒，确认链路若被顶到
 * 60s 超时，用户看到的是 axios 原文 `timeout of 60000ms exceeded`——而<b>后端可能已经成功、
 * 数据已落库</b>。用户会以为失败并重复点击，产生重复生成或状态错乱，产品判为不通过。</p>
 *
 * <p>产品规定的精确文案是「请求超时，正在确认任务状态…」：先查真实状态，再决定是展示成功
 * 还是给重试按钮，<b>绝不直接给重试</b>。状态查询由调用方（生成状态轮询 / 页面 reload）完成。</p>
 */
export const TIMEOUT_MESSAGE = '请求超时，正在确认任务状态…';

/**
 * 判断是否超时/连接中断类错误（axios `ECONNABORTED`、`ETIMEDOUT`，或浏览器断连）。
 *
 * @param error axios 错误
 */
export function isTimeoutError(error: any): boolean {
  const code = error?.code || error?.response?.data?.code;
  if (code === 'ECONNABORTED' || code === 'ETIMEDOUT') {
    return true;
  }
  // 浏览器层断连：请求可能已在服务端成功，同样不能当"失败"展示
  return code === 'ERR_NETWORK' || code === 'ERR_CANCELED';
}

client.interceptors.request.use((config) => {
  const token = localStorage.getItem('aird_token');
  if (token) {
    config.headers.Authorization = `Bearer ${token}`;
    // 备用鉴权头：部分企业反向代理 / 平台分享网关会用自己的令牌覆盖 Authorization，
    // 此时后端优先读 X-Aird-Token。内网直连时该头同样被发送，后端解析结果一致。
    config.headers['X-Aird-Token'] = token;
  }
  return config;
});

client.interceptors.response.use(
  (resp) => resp,
  (error) => {
    const status = error.response?.status;
    const silent = (error.config as any)?.silent;
    const msg = error.response?.data?.message || error.message || '请求失败';
    /**
     * 401 统一处理（v1.2 Bug 1）。
     *
     * <p><b>为什么必须在这里做</b>：后端重启后（8080 是 H2 内存库，重启即丢会话）token 立刻失效，
     * 但页面顶栏仍显示「安平台 / 平台管理员」——用户完全看不出登录态已丢。
     * 若某个列表页把 401 当成"空数据"（`data || []`），用户会以为系统里一条数据都没有。</p>
     *
     * <p>清 token + 跳登录页 + 明确文案；用 `location.replace` 避免用户点返回又回到失效页面。</p>
     */
    if (status === 401) {
      const wasLoggedIn = Boolean(localStorage.getItem('aird_token'));
      localStorage.removeItem('aird_token');
      localStorage.removeItem('aird_user');
      localStorage.removeItem('aird_permissions');
      localStorage.removeItem('aird_menus');
      if (!window.location.pathname.startsWith('/login')) {
        if (wasLoggedIn && !silent) {
          message.warning('登录已过期，请重新登录');
        }
        // 带上原地址，登录后可回跳
        const back = encodeURIComponent(window.location.pathname + window.location.search);
        window.location.replace(`/login?expired=1&redirect=${back}`);
      }
    }
    if (!silent && status !== 401) {
      // H6-b：超时/断连一律换成人话，绝不把 axios 原文抛给用户
      message.error(isTimeoutError(error) ? TIMEOUT_MESSAGE : msg);
    }
    // 供页面判断"是否需要先查状态再决定重试"（H6-c）
    (error as any).__airdTimeout = isTimeoutError(error);
    (error as any).__airdUnauthorized = status === 401;
    return Promise.reject(error);
  }
);

export default client;