/**
 * Git 邮箱**后缀白名单**的展示/校验口径（后端 `GET/PUT /api/v1/system/identity-config`）。
 *
 * <p><b>为什么把口径抽到这里</b>：同一句话在页面里写三遍（生效摘要、保存提示、开关说明）时，
 * 三处一定会漂。这三处又恰好是「运维照着它改配置」的唯一依据，漂一句就够出事。所以：
 * 文案、来源标签、条目归一化与条目校验都只有这里一份，页面只做渲染。</p>
 *
 * <p><b>为什么前端还要再校验一遍条目</b>：后端会整单 400 并指出第几项（那是权威）。前端这一层
 * 只为了<b>在点保存之前</b>就把「第 2 项是空格」这种问题指出来，并且<b>用同一套编号</b>
 * （1 基、按用户看到的顺序）——否则用户会看到前端说「第 3 项」、后端说「第 2 项」，
 * 然后开始怀疑是不是保存没生效。</p>
 *
 * <p><b>匹配语义是「后缀」不是「全等」</b>：条目 `abc-bank.com` 命中 `a@abc-bank.com`，
 * 也命中 `a@mail.abc-bank.com`。这与后端 `GitIdentityValidator.isDomainAllowed` 一致；
 * 摘要里必须写出来，否则运维会疑惑「我只填了一条，为什么子域也过了」。</p>
 */

/** 白名单来源（后端枚举：库里的运营配置 / application.yml 默认值）。 */
export type IdentityConfigSource = 'DB' | 'YML_DEFAULT' | string;

/** 后端 `IdentityConfigVO` 的前端视图（字段名与报文一致，便于对照排查）。 */
export interface IdentityConfigView {
  enforceDomain: boolean;
  enforceDomainKey?: string;
  allowedDomains: string[];
  allowedDomainsSource: IdentityConfigSource;
  allowedDomainsSourceLabel?: string;
  loadedFromDb: boolean;
  updatedAt?: string | null;
  updatedBy?: number | null;
  effectiveNote?: string;
}

/** 单条后缀的校验错误（`index` 为 1 基，与后端消息里的「第 N 项」同一套编号）。 */
export interface DomainEntryError {
  index: number;
  message: string;
}

/** 合法条目：字母/数字/连字符/点，每段不以连字符开头或结尾；允许单段（内网 `local`）。 */
const ENTRY_PATTERN = /^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$/;

/**
 * 条目归一化：去空白 → 去前导 `@` → 转小写。
 *
 * <p>与后端 `IdentityConfigService.normalizeEntries` 同一顺序。`@ABC-Bank.com` 与
 * `abc-bank.com` 是同一个后缀，界面上不该让用户为此纠结。</p>
 *
 * @param raw 用户输入
 * @returns 归一化后的条目（可能为空串，表示这一项没填）
 */
export function normalizeDomainEntry(raw: string | null | undefined): string {
  const trimmed = (raw ?? '').trim();
  const withoutAt = trimmed.startsWith('@') ? trimmed.slice(1) : trimmed;
  return withoutAt.trim().toLowerCase();
}

/**
 * 校验并归一化一组条目（整单要么全过、要么指出所有问题项）。
 *
 * @param raw 用户输入的原始条目（允许含空行）
 * @returns `entries` 为归一化去重后的列表（仅在 `ok` 时有意义）；`errors` 为 1 基编号的逐项错误
 */
export function validateDomainEntries(raw: string[]): {
  ok: boolean;
  entries: string[];
  errors: DomainEntryError[];
} {
  const entries: string[] = [];
  const errors: DomainEntryError[] = [];
  (raw ?? []).forEach((item, i) => {
    const index = i + 1;
    const value = normalizeDomainEntry(item);
    if (!value) {
      errors.push({ index, message: `第 ${index} 项为空：每个条目都必须是一个邮箱后缀（如 abc-bank.com）` });
      return;
    }
    if (!ENTRY_PATTERN.test(value)) {
      errors.push({
        index,
        message: `第 ${index} 项不是合法域名：「${item}」（只允许字母/数字/连字符/点，不能有空格或多余 @）`,
      });
      return;
    }
    if (!entries.includes(value)) {
      entries.push(value);
    }
  });
  return { ok: errors.length === 0, entries, errors };
}

/**
 * 来源的中文标签（界面直接展示）。
 *
 * @param source 后端返回的 `allowedDomainsSource`
 * @returns `DB` → 「数据库」；`YML_DEFAULT` → 「配置文件」；未知值原样返回（不猜）
 */
export function sourceLabel(source: IdentityConfigSource | undefined): string {
  if (source === 'DB') {
    return '数据库';
  }
  if (source === 'YML_DEFAULT') {
    return '配置文件';
  }
  return source ? String(source) : '未知';
}

/**
 * 一行「当前生效」摘要（界面红/黄/绿之外的唯一措辞来源）。
 *
 * <p>三种状态各有各的坑，所以必须分开说：</p>
 * <ol>
 *   <li><b>未启用</b>：别让人以为「白名单里那两条在起作用」——开关关着，一条都不校验；</li>
 *   <li><b>启用 + 有后缀</b>：说清条数与来源，并点明「后缀匹配」；</li>
 *   <li><b>启用 + 空</b>：这是<b>配置错误</b>，任何域都会被拒，不是「全部放行」。</li>
 * </ol>
 *
 * @param vo 生效配置视图（未加载到时为 null）
 */
export function effectiveSummary(vo: IdentityConfigView | null | undefined): string {
  if (!vo) {
    return '当前生效：未知（配置读取失败，请刷新重试）';
  }
  const source = sourceLabel(vo.allowedDomainsSource);
  const count = (vo.allowedDomains || []).length;
  if (!vo.enforceDomain) {
    return `当前生效：未启用，不校验邮箱域（来源：${source}）`;
  }
  if (count === 0) {
    return `当前生效：启用，但后缀白名单为空——任何邮箱域都会被拒绝（来源：${source}）`;
  }
  return `当前生效：启用，允许后缀 ${count} 条（来源：${source}）`;
}

/**
 * 摘要下的补充说明（把「后缀匹配」和「开关归谁」讲清楚）。
 *
 * @param vo 生效配置视图
 */
export function effectiveDetail(vo: IdentityConfigView | null | undefined): string {
  if (!vo) {
    return '';
  }
  if (!vo.enforceDomain) {
    return `开关 ${vo.enforceDomainKey || 'app.git-identity.enforce-domain'} = false：白名单保存了也暂不参与校验；`
      + '开关属部署配置，改它需要改部署配置并重启。';
  }
  return '后缀匹配：abc-bank.com 同时命中 a@abc-bank.com 与 a@mail.abc-bank.com（不会命中 notabc-bank.com）。'
    + `开关属部署配置（${vo.enforceDomainKey || 'app.git-identity.enforce-domain'}），本页只读显示。`;
}

/**
 * 保存成功的提示文案。
 *
 * <p>口径：说清「已经生效」与「保存到哪」。写库失败时后端会给 500 并明说
 * 「本次已生效、重启会回默认」，那条消息前端必须原样透出（见 {@link saveFailureMessage}）。</p>
 *
 * @param vo 保存后返回的生效配置
 */
export function saveSuccessMessage(vo: IdentityConfigView | null | undefined): string {
  if (!vo) {
    return '已保存';
  }
  const count = (vo.allowedDomains || []).length;
  const base = `已保存并立即生效：${count} 条后缀（来源：${sourceLabel(vo.allowedDomainsSource)}）`;
  return vo.enforceDomain ? base : `${base}。注意：开关未启用，白名单暂不参与校验`;
}

/**
 * 保存失败的提示文案（**不许吞掉后端那句「本次已生效、重启会回默认」**）。
 *
 * <p>本仓的事故形态：后端已经在内存里生效、写库失败并明确告知「重启会回默认」，
 * 而前端统一弹一句「保存失败」，运维据此以为没生效，于是<b>什么都没做</b>——直到某次重启后
 * 配置悄悄回到默认。所以这里优先原样返回后端 message。</p>
 *
 * @param err axios 错误（可空）
 */
export function saveFailureMessage(err: any): string {
  const backend = err?.response?.data?.message;
  if (typeof backend === 'string' && backend.trim()) {
    return backend;
  }
  return '保存失败：请求未到达后端或响应无法解析，请查看浏览器网络面板后重试';
}

/**
 * 是否应当提示「保存了但当前不生效」（开关关着）。
 *
 * @param vo 生效配置视图
 */
export function isWhitelistInactive(vo: IdentityConfigView | null | undefined): boolean {
  return !!vo && !vo.enforceDomain;
}

/**
 * 把后端返回的白名单转成编辑器行（空列表给一行空输入，免得用户面对一个没有输入框的空卡）。
 *
 * @param vo 生效配置视图
 */
export function toEditorRows(vo: IdentityConfigView | null | undefined): string[] {
  const domains = vo?.allowedDomains || [];
  return domains.length > 0 ? [...domains] : [''];
}
