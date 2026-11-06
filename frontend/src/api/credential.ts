import client from './client';

/**
 * 个人 Git 凭据域 API（批②：我的 Git 凭据 + 凭据加密 / KMS 配置）。
 *
 * <p>对齐 07 增量架构 §16.3.6 / §21.6（接口 65~69）；08 增量 PRD §4L.5 / §6.7D。
 * <b>任何接口不返回凭据明文</b>；前端仅展示脱敏指纹。写操作权限点由后端强校验。</p>
 */

/** 凭据类型。 */
export type GitCredentialTypeValue = 'PAT' | 'OAUTH';

/** 绑定凭据入参（secret 为明文，HTTPS 提交后立即加密，前端不落明文）。 */
export interface GitCredentialBindParams {
  repoId?: number;
  credentialType?: GitCredentialTypeValue;
  secret: string;
  scope?: string;
  expiresAt?: string;
}

/** 凭据加密 / KMS / 三路径开关配置更新入参（null 项不改）。 */
export interface CredentialConfigUpdateParams {
  encryptionMode?: string;
  aesKeyRef?: string;
  kmsKeyId?: string;
  allowServiceAccountImpersonation?: boolean;
  identityPath?: string;
}

/** 个人 Git 凭据（脱敏）+ 凭据加密配置。 */
export const credentialApi = {
  /** 我的 Git 凭据列表（脱敏）。 */
  listMine: () => client.get('/users/me/git-credentials'),
  /** 绑定凭据（PAT/OAuth）。 */
  bind: (data: GitCredentialBindParams) => client.post('/users/me/git-credentials', data),
  /** 校验凭据可用性（测试推送）。 */
  verify: (id: number) => client.post(`/users/me/git-credentials/${id}/verify`),
  /** 解绑凭据。 */
  revoke: (id: number) => client.delete(`/users/me/git-credentials/${id}`),

  /** 凭据加密 / KMS / 三路径开关配置（仅 system:config）。 */
  getConfig: () => client.get('/system/credential-config'),
  /** 更新凭据加密配置（仅 system:config）。 */
  updateConfig: (data: CredentialConfigUpdateParams) => client.put('/system/credential-config', data),
};

/** 凭据状态展示文案（对齐 GitCredentialStatus：ACTIVE/INVALID/EXPIRED/REVOKED）。 */
export const CREDENTIAL_STATUS_LABEL: Record<string, string> = {
  ACTIVE: '✅ 有效',
  INVALID: '❌ 无效',
  EXPIRED: '❌ 已过期',
  REVOKED: '❌ 已撤销',
};
