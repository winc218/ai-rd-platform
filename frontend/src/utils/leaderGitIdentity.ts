/**
 * 牵头人「Git 身份是否维护好」的展示映射（**唯一真值来源**）。
 *
 * <p><b>这个文件存在的理由</b>：{@code RepoDetail.tsx} 曾经写过
 * {@code <GitVerifiedTag ok={true} />}，触发条件只是「这一行有 leaderId」。
 * 当时 {@code RepoLeaderVO} 连 gitName/gitEmail/gitEmailVerified 都没有返回，
 * 那个绿色 ✓ 是前端凭空造出来的结论——比不显示更坏：不显示时人知道「不知道」，
 * 显示了绿色之后人以为「平台核对过」。</p>
 *
 * <p><b>本文件只负责「怎么说」，「是什么」由后端给</b>：{@code state} 由
 * {@code LeaderGitIdentityResolver} 判定，{@code stateLabel}/{@code hint} 也随 VO 返回。
 * 前端在这里保留一份兜底文案，只为两件事：① 后端字段缺失时界面不空白；
 * ② 后端将来加了新档位时不至于渲染成一个空标签（空白会被读成「没问题」）。
 * 后端文案存在时优先用后端的——同一个语义不许在两处各写一套。</p>
 *
 * <p><b>配色纪律：这里没有 success/green，一个都没有。</b>
 * 绿色在本仓语义里是「平台已核实过这件事」（见 {@code utils/identityClaim.ts} 与
 * {@code docs/product/26-证据分级与平台定位口径.md} §4.2）。而 {@code OK} 这一档
 * 平台只核对了<b>配置</b>（邮箱域在白名单内、被标记已验证），并没有核对提交人是谁——
 * A1 档平台不核实身份。所以 {@code OK} 用中性灰，不是绿色。
 * 想把 OK 变绿的前提是换身份锚点，换之前不要动这里的 tone
 * （由 {@code scripts/leader-git-identity-contract.test.mjs} 守着）。</p>
 */

/**
 * 语义色调。
 *
 * <p>刻意<b>不包含</b> {@code success} / {@code green}：把它写进类型里，
 * 下一个人补档位时就会顺手用上，而绿色在这里是错误语义。
 * 未知档位也必须落到 {@code neutral}，不许空白。</p>
 */
export type LeaderGitTone = 'neutral' | 'danger' | 'warning';

/** 后端 {@code LeaderGitIdentity} 中与展示相关的字段（缺字段时按兜底处理）。 */
export interface LeaderGitIdentityPayload {
  /** NOT_MAINTAINED / DOMAIN_NOT_ALLOWED / EMAIL_UNVERIFIED / OK */
  state?: string | null;
  /** 后端给的标签（优先使用） */
  stateLabel?: string | null;
  /** 后端给的「下一步该做什么」（优先使用） */
  hint?: string | null;
  maintained?: boolean;
  emailVerified?: boolean;
  domainAllowed?: boolean;
}

/** 展示视图。 */
export interface LeaderGitIdentityView {
  label: string;
  tone: LeaderGitTone;
  tooltip: string;
}

/** 未知档位的标签——**不许是空串**，空白会被读成「没问题」。 */
export const UNKNOWN_LEADER_GIT_LABEL = '未知状态';

/** 四个已知档位（后端 {@code LeaderGitState}）→ 色调。 */
const TONE_BY_STATE: Record<string, LeaderGitTone> = {
  NOT_MAINTAINED: 'danger',
  DOMAIN_NOT_ALLOWED: 'warning',
  EMAIL_UNVERIFIED: 'warning',
  // OK 用中性：平台只校验了配置，没验证提交人身份（见文件头）。
  OK: 'neutral',
};

/** 四个已知档位的兜底文案（后端文案缺失时才用）。 */
const FALLBACK_BY_STATE: Record<string, { label: string; tooltip: string }> = {
  NOT_MAINTAINED: {
    label: '未维护 Git 身份',
    tooltip: '未填 Git 姓名/邮箱，代码生成会被阻断。请到「用户管理」补 Git 身份（gitName/gitEmail）。',
  },
  DOMAIN_NOT_ALLOWED: {
    label: '邮箱域不在白名单',
    tooltip: '邮箱域不在行内企业域白名单，代码生成会被阻断。请到「用户管理」改为行内企业邮箱。',
  },
  EMAIL_UNVERIFIED: {
    label: '邮箱未标记为已验证',
    tooltip: 'Git 邮箱未标记为已验证，代码生成会被阻断。请到「用户管理」完成邮箱校验并标记「已验证」。',
  },
  OK: {
    label: 'Git 身份已配置',
    tooltip: '邮箱域在白名单内且已验证，可参与代码生成。平台只校验配置，不验证提交人身份。',
  },
};

/** 后端没给状态时（老接口 / 字段缺失）的说明：明确写「不知道」，不猜。 */
const MISSING_TOOLTIP =
  '后端未返回 Git 身份状态，此处不做推断。代码生成前请到「用户管理」核对牵头人的 Git 身份是否可用。';

/**
 * 状态 → 色调。未知值一律中性（不是红、更不是绿）。
 *
 * @param state 后端 {@code state}
 * @returns 色调
 */
export function leaderGitToneOf(state?: string | null): LeaderGitTone {
  if (!state) return 'neutral';
  return TONE_BY_STATE[state] ?? 'neutral';
}

/**
 * 状态 → 标签。优先用后端 {@code stateLabel}；已知档位缺失时用兜底；未知档位显示「未知状态」。
 *
 * @param payload 后端返回的 git 对象（可空）
 * @returns 非空标签
 */
export function leaderGitLabelOf(payload?: LeaderGitIdentityPayload | null): string {
  const state = payload?.state ?? null;
  const backend = payload?.stateLabel;
  if (state && FALLBACK_BY_STATE[state]) {
    return backend && backend.trim() ? backend : FALLBACK_BY_STATE[state].label;
  }
  // 未知档位：即便后端给了 label 也不直接照抄——否则界面会出现一个谁都不认识、
  // 又看起来像结论的词。先说我认不出来，再把后端的原话放进 tooltip。
  return UNKNOWN_LEADER_GIT_LABEL;
}

/**
 * 状态 → Tooltip 文案。优先用后端 {@code hint}（唯一文案来源）。
 *
 * @param payload 后端返回的 git 对象（可空）
 * @returns 非空提示
 */
export function leaderGitTooltipOf(payload?: LeaderGitIdentityPayload | null): string {
  const state = payload?.state ?? null;
  const backendHint = payload?.hint;
  if (state && FALLBACK_BY_STATE[state]) {
    return backendHint && backendHint.trim() ? backendHint : FALLBACK_BY_STATE[state].tooltip;
  }
  if (!state) {
    return MISSING_TOOLTIP;
  }
  const raw = backendHint && backendHint.trim() ? `后端说明：${backendHint}` : '后端未提供说明。';
  return `后端返回了本界面尚不认识的状态「${state}」，这不代表已配置好。${raw}请升级前端版本后重新查看。`;
}

/**
 * 状态 → {@code { label, tone, tooltip }}（页面渲染只走这一个入口）。
 *
 * @param payload 后端返回的 git 对象（可空）
 * @returns 展示视图（三项都非空）
 */
export function leaderGitIdentityOf(payload?: LeaderGitIdentityPayload | null): LeaderGitIdentityView {
  return {
    label: leaderGitLabelOf(payload),
    tone: leaderGitToneOf(payload?.state ?? null),
    tooltip: leaderGitTooltipOf(payload),
  };
}

/**
 * 色调 → antd {@code Tag} 的 color。
 *
 * <p>中性映射到 {@code undefined}（antd 默认灰），刻意不写 {@code 'green'}：
 * 一旦这里出现绿色，界面就会重新开始暗示「平台核实过身份」。</p>
 *
 * @param tone 色调
 * @returns Tag color（undefined 表示默认灰）
 */
export function leaderGitTagColor(tone: LeaderGitTone): string | undefined {
  switch (tone) {
    case 'danger':
      return 'red';
    case 'warning':
      return 'orange';
    default:
      return undefined;
  }
}
