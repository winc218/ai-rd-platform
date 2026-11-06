import axios from 'axios';
import { message } from 'antd';

/** Axios 实例：JWT 注入 + 统一错误提示。 */
const client = axios.create({ baseURL: '/api/v1', timeout: 60000 });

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
    const msg = error.response?.data?.message || error.message || '请求失败';
    if (status === 401) {
      localStorage.removeItem('aird_token');
      if (!window.location.pathname.startsWith('/login')) {
        window.location.href = '/login';
      }
    }
    if (!(error.config as any)?.silent) {
      message.error(msg);
    }
    return Promise.reject(error);
  }
);

export default client;
