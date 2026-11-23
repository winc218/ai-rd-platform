import client from './client';

/**
 * 提交身份域 API（批②：用户 Git 身份 / 邮箱域配置 / 提交身份预览 / commit 元数据 / 身份快照）。
 *
 * <p>对齐 07 增量架构 §16（身份解析）、§17（commit 元数据）、§21.1/§21.2/§21.3；08 增量 PRD §4L / §6.7C。
 * 所有写操作权限点由后端 {@code @PreAuthorize} 强校验。</p>
 */

/** 用户 Git 身份更新入参。 */
export interface GitIdentityUpdateParams {
  gitName?: string;
  gitEmail?: string;
  gitAccountRef?: string;
}

/** 邮箱域白/黑名单配置更新入参。 */
export interface GitIdentityConfigParams {
  allowedDomains?: string[];
  blockedDomains?: string[];
}

/**
 * Git 邮箱**后缀白名单**更新入参（运行时配置，落库 `identity_config`）。
 *
 * <p>只含白名单：开关 `app.git-identity.enforce-domain` 属部署配置，本接口**有意**不接收它
 * ——收下来又存不住，就是「看起来改了、重启回默认」那类事故。</p>
 */
export interface IdentityDomainsUpdateParams {
  /** 后缀列表（如 `['abc-bank.com', 'mail.abc-bank.com']`）；空数组表示「启用时不允许任何域」。 */
  allowedDomains: string[];
}

/** 提交身份预览（含每仓库 author/committer/域名/采用路径/阻断提示）。 */
export const identityApi = {
  /**
   * 需求级提交身份预览（聚合各仓库）。
   *
   * @param silent 为 true 时错误不弹全局提示（用于无 codegen:run 权限的只读预览场景）。
   */
  commitIdentityPreview: (reqId: number, silent = false) =>
    client.get(`/requirements/${reqId}/commit-identity/preview`, silent ? ({ silent: true } as any) : undefined),

  /** 用户 Git 身份（gitName/gitEmail/域校验/校验状态）。 */
  gitIdentity: (userId: number) => client.get(`/users/${userId}/git-identity`),

  /** 更新用户 Git 身份（写入时实时域校验：非法域 400；留痕）。 */
  updateGitIdentity: (userId: number, data: GitIdentityUpdateParams) =>
    client.put(`/users/${userId}/git-identity`, data),

  /** 邮箱域白/黑名单配置（仅 system:config）。 */
  gitIdentityConfig: () => client.get('/system/git-identity-config'),

  /** 更新邮箱域配置（仅 system:config）。 */
  updateGitIdentityConfig: (data: GitIdentityConfigParams) =>
    client.put('/system/git-identity-config', data),

  /**
   * 邮箱**后缀白名单**的运行时配置（含开关生效值、来源、时间戳）。
   *
   * <p>与上面的 `gitIdentityConfig` 不是同一个东西：那条是老的域策略只读视图；这条是可写的
   * 白名单，保存后**立即生效**（改完不必重启，也不必改部署脚本）。</p>
   */
  identityConfig: () => client.get('/system/identity-config'),

  /** 保存后缀白名单（仅 system:config；立即生效并落库）。 */
  updateIdentityConfig: (data: IdentityDomainsUpdateParams) =>
    client.put('/system/identity-config', data),

  /** commit message Trailer（8 字段）预览。 */
  commitMetaPreview: (taskId: number) => client.get(`/code-gen/tasks/${taskId}/commit-meta/preview`),

  /** 提交身份快照（提交后固化，只读）。 */
  identitySnapshot: (taskId: number) => client.get(`/code-gen/tasks/${taskId}/identity-snapshot`),
};

/*
 * 这里原本有一份 `IDENTITY_CHECK_LABEL: Record<string, string>`，其中 `OK: '一致'`。
 *
 * 为什么删掉它、而不是改成「从 utils/identityClaim.ts 派生」：
 * `api/` 是前端放「域常量」最自然的位置，谁要展示身份档位，第一反应就是来这里找。
 * 只要这个导出名还在，下一个人就会顺手改它（`OK` 想显得好看 → 改回「一致」），
 * 而改的人不会知道 `utils/identityClaim.ts` 里那条「不许说验证过」的口径。
 * 派生出同名别名 = 保留了那个入口，等于什么也没解决。
 *
 * 所以身份档位的文案/色调/图标一律只有一处：`src/utils/identityClaim.ts`。
 * `scripts/identity-claim-contract.test.mjs` 第 7 组会扫这个文件，
 * 一旦这里重新出现一份标签映射就判失败。
 */

/** 提交身份路径枚举（IdentityPath）展示文案。 */
export const IDENTITY_PATH_OPTIONS = [
  { value: 'AUTO_PATH_A', label: '路径A 牵头人本人凭据（推荐·默认）' },
  { value: 'FORCE_B', label: '路径B 服务账号 + 身份注入（需特例授权）' },
  { value: 'FORCE_C', label: '路径C 半自动 · 本地提交（兜底）' },
];
