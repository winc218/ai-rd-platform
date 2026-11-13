/**
 * 仓库托管平台（provider）前端接线工具。
 *
 * <p>后端 {@code RepoVO} 已把老数据归一化，{@code provider} 与 {@code providerLabel}
 * <b>永远不会为 null</b>；前端仍做兜底，是为了让「字段还没回来」的中间态不至于渲染成空白。
 * 兜底值与后端、实体默认值、Flyway 迁移默认值三者保持一致：{@code GITLAB}。</p>
 *
 * <p>这里抽成纯函数而不是写在页面里，是因为有两条判断改错一次就出事：
 * ① 编辑回填必须取记录本身的平台（一律填默认值会让 GitHub 仓库一保存就被改回 GitLab）；
 * ② 保存时未改平台就不带 {@code provider} 字段（后端 {@code update} 里 null 表示「不修改」，
 * 但显式传值就会覆盖，所以「没改」必须是真的不带）。</p>
 */

/** 托管平台取值（严格对齐后端 RepoProvider 枚举，不做大小写以外的任何转换）。 */
export type RepoProviderCode = 'GITLAB' | 'GITHUB';

/** 托管平台下拉选项（label 与后端 providerLabel 一致）。 */
export const REPO_PROVIDER_OPTIONS: ReadonlyArray<{ value: RepoProviderCode; label: string }> = [
  { value: 'GITLAB', label: 'GitLab' },
  { value: 'GITHUB', label: 'GitHub' },
];

/** 缺省平台：与实体默认值 / Flyway 迁移默认值 / 路由侧口径一致。 */
export const DEFAULT_REPO_PROVIDER: RepoProviderCode = 'GITLAB';

/** 取平台代码；老数据（null/缺失）兜底 GITLAB。 */
export function providerOf(repo: any): RepoProviderCode {
  const v = repo?.provider;
  return v === 'GITHUB' ? 'GITHUB' : DEFAULT_REPO_PROVIDER;
}

/** 取平台显示名：<b>优先用后端 providerLabel</b>（不在前端自己映射），缺失时才本地兜底。 */
export function providerLabelOf(repo: any): string {
  const label = repo?.providerLabel;
  if (typeof label === 'string' && label.trim() !== '') {
    return label;
  }
  return providerOf(repo) === 'GITHUB' ? 'GitHub' : 'GitLab';
}

/**
 * 由仓库列表建「repoId → 平台」索引。
 *
 * <p>用于那些<b>自己不带 provider</b> 的视图（交付设定的「涉及仓库」「提交身份」两张表、
 * 低权限下拉 `GET /repos/options`）：只要调用方另有一份带 provider 的 `GET /repos`，
 * 就能按 repoId 补上平台。拿不到的仓库不在表里出现——<b>不做任何推测</b>，
 * 宁可这一行不显示平台，也不能把 GitHub 仓库标成 GitLab。</p>
 */
export function providerMapOf(
  repos: any[] | null | undefined,
): Record<number, { provider?: string; providerLabel?: string }> {
  const out: Record<number, { provider?: string; providerLabel?: string }> = {};
  (repos || []).forEach((r) => {
    if (r == null || r.id == null) return;
    if (!r.provider && !r.providerLabel) return;
    out[r.id] = { provider: r.provider, providerLabel: providerLabelOf(r) };
  });
  return out;
}

/**
 * 编辑表单回填用的平台值。
 *
 * <p><b>必须来自记录本身</b>：若一律用 {@link DEFAULT_REPO_PROVIDER}，编辑一个 GitHub 仓库
 * 时表单会显示 GitLab，用户不改这一项直接保存，就会把仓库从 GitHub 改回 GitLab。</p>
 */
export function resolveEditProvider(repo: any): RepoProviderCode {
  return providerOf(repo);
}

/**
 * 计算保存时要合并进 payload 的 provider 片段。
 *
 * @param originalProvider 记录原本的平台（新增时传 undefined）
 * @param formProvider     表单当前选中的平台（可能为 undefined/null）
 * @param isEdit           是否编辑态
 * @returns 编辑态且平台未变 → {@code {}}（不带字段，后端按「不修改」处理）；
 *          新增态 → 显式带上选中的平台（缺省 GITLAB），让后端存的就是界面上看到的值。
 */
export function providerPatchForSave(
  originalProvider: string | undefined,
  formProvider: string | undefined | null,
  isEdit: boolean,
): { provider?: RepoProviderCode } {
  const next: RepoProviderCode = formProvider === 'GITHUB' ? 'GITHUB' : DEFAULT_REPO_PROVIDER;
  if (!isEdit) {
    return { provider: next };
  }
  const original = originalProvider === 'GITHUB' ? 'GITHUB' : DEFAULT_REPO_PROVIDER;
  // 表单值缺失（用户清空了选择）不能当成「改成 GITLAB」，那同样会把 GitHub 仓库悄悄改回 GitLab。
  if (formProvider == null) {
    return {};
  }
  return next === original ? {} : { provider: next };
}
