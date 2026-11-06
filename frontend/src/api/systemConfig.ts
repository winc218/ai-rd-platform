import client from './client';

/**
 * 系统运行配置（只读）。
 *
 * 后端接口 `GET /api/v1/system-config` 为**只读白名单**：仅返回 5 组配置的当前生效值
 * （基础设施接入 / 并发控制 / Webhook 配置 / 向量检索 / 仓库索引策略），
 * 敏感项只返回布尔（如 `webhook.secretConfigured`），**不返回任何 secret / password / token / 密钥**。
 *
 * 前端不提供编辑能力（避免与 application.yml / 环境变量双写冲突）。
 */
export const systemConfigApi = {
  /** 读取 5 组只读配置（仅平台管理员，权限点 system:config）。 */
  get: () => client.get('/system-config'),
};
