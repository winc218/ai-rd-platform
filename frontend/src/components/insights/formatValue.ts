import type {
  CountCardVO,
  FirstPassRowVO,
  NumberCardVO,
  ThresholdVO,
  AiExecutionVO,
} from '../../api/insights';

/**
 * 看板的**文案决策层** —— 与 React 无关的纯函数集合。
 *
 * <p><b>为什么要有这一层（不是为了好测，是为了正确）</b>：本页最要命的失效形态是
 * "数字看着对但语义错"——空态渲染成 `0`、token 卡在没数据时显示 `0 tokens`、
 * 覆盖率被折进 tooltip。这类错在 JSX 里散着写，既没法验证，也没法被 review 发现。</p>
 *
 * <p>所以本文件承担一条硬约束：**"该显示什么字符串"只在这里决定**，
 * 组件只负责把它摆到位置上。于是 AC2 / AC6 / AC7 的前端半边可以脱离浏览器验证
 * （见 `frontend/scripts/verify-insights-format.mjs`）——用真实浏览器才能验的是
 * "摆在哪、看得见吗"，不是"显示什么"。</p>
 *
 * <p><b>禁止在本文件之外拼文案</b>：`emptyText` / `deltaText` / `waitedText` 全部来自服务端，
 * 前端一律原样输出；只有"数值 → 千分位 / K / M"和"null → 该说什么"在这里做。</p>
 */

/** 卡片里决定"显示什么"的最小输入（`CountCardVO` / `NumberCardVO` 都满足）。 */
export interface CardValueInput {
  value: number | null;
  emptyText: string;
}

/**
 * 数字格式化：1284 → `1,284`，412345 → `412K`，1234567 → `1.2M`。
 *
 * <p>与设计 §5.3 的字面要求一致：千分位与 K/M 缩写由前端做，**口径由服务端给**。</p>
 *
 * @param n 非负整数
 * @returns 展示用字符串
 */
export function formatNumber(n: number): string {
  if (!Number.isFinite(n)) {
    return '—';
  }
  const abs = Math.abs(n);
  if (abs >= 1_000_000) {
    return trimZero((n / 1_000_000).toFixed(1)) + 'M';
  }
  if (abs >= 100_000) {
    return trimZero((n / 1_000).toFixed(0)) + 'K';
  }
  return n.toLocaleString('zh-CN');
}

/** 去掉 `1.0` 末尾的 `.0`。 */
function trimZero(s: string): string {
  return s.endsWith('.0') ? s.slice(0, -2) : s;
}

/**
 * 计数卡主值的显示字符串。
 *
 * <p><b>空态必须只显示 emptyText</b>：`value === null` 时返回 `emptyText`，
 * <b>绝不返回 `'0'`</b>。0 与"没有数据"在业务上是两件事（PRD §4.3 / AC2）。</p>
 *
 * @param card 卡片（CountCardVO / NumberCardVO）
 * @returns 展示字符串
 */
export function formatCardValue(card: CardValueInput): string {
  if (card.value === null || card.value === undefined) {
    return card.emptyText;
  }
  return formatNumber(card.value);
}

/**
 * 卡片当前是不是空态（`value === null`）。
 *
 * @param card 卡片
 * @returns 空态为 true —— 组件据此<b>不渲染数字区</b>、不渲染单位
 */
export function isEmptyCard(card: CardValueInput): boolean {
  return card.value === null || card.value === undefined;
}

/**
 * 环比文案：服务端给的中文短句，原样返回；快照指标（`deltaText === null`）返回 `'快照'`。
 *
 * @param deltaText 服务端短句
 * @param isSnapshot 是否快照指标（在办存量 / 阻断数 / Top5）
 * @returns 展示文案；null 表示不显示
 */
export function formatDelta(deltaText: string | null | undefined, isSnapshot = false): string | null {
  if (isSnapshot) {
    return '快照';
  }
  if (!deltaText) {
    return null;
  }
  return deltaText;
}

/**
 * 一次通过率一行：`75.0% (n=4)`；`rate === null` → `—`。
 *
 * <p><b>`rate === null` 不许显示 0% / 100%</b>（AC3）：分母为 0 时"没有数据"与"通过率 0%"是两件事。</p>
 *
 * @param row M6 的一行
 * @returns 展示字符串
 */
export function formatFirstPass(row: Pick<FirstPassRowVO, 'rate' | 'pairs' | 'firstPass'>): string {
  if (row.rate === null || row.rate === undefined) {
    return '—';
  }
  const pct = (row.rate * 100).toFixed(1);
  return `${pct}% (n=${row.pairs})`;
}

/**
 * 平均天数：`3.2 天`；`value === null` → emptyText。
 *
 * @param card 数值卡
 * @param unit 单位（默认「天」）
 * @returns 展示字符串
 */
export function formatDays(card: CardValueInput, unit = '天'): string {
  if (isEmptyCard(card)) {
    return card.emptyText;
  }
  return `${(card.value as number).toFixed(1)} ${unit}`;
}

/**
 * 数值卡的样本数说明：`n=3`；`sampleSize` 为 null/0 时返回 null（不显示）。
 *
 * <p>均值脱离样本数没有意义——"平均 3.2 天"若是 1 个样本算出来的，读者必须能看见。</p>
 *
 * @param card 数值卡
 * @returns 展示字符串或 null
 */
export function formatSampleSize(card: NumberCardVO): string | null {
  if (card.sampleSize === null || card.sampleSize === undefined || card.sampleSize === 0) {
    return null;
  }
  return `n=${card.sampleSize}`;
}

/**
 * token 卡主行（**AC6 / AC7 的逐字断言点**）。
 *
 * <p>空态（`emptyState === true`）→ 只返回 `emptyText`，<b>一个数字都不带</b>。
 * 否则必须同句给出覆盖率：`412K tokens（覆盖 279/312 次调用 · 仅真实模型）`。</p>
 *
 * @param realToken 三区的 token 卡
 * @returns 展示字符串
 */
export function formatTokenMain(realToken: AiExecutionVO['realToken']): string {
  if (realToken.emptyState || realToken.totalTokens === null || realToken.totalTokens === undefined) {
    return realToken.emptyText;
  }
  return `${formatNumber(realToken.totalTokens)} tokens（覆盖 ${realToken.coveredCalls}/${realToken.totalRealCalls} 次调用 · 仅真实模型）`;
}

/**
 * token 卡副行：`prompt 318K · completion 94K`；空态返回 null（不显示副行）。
 *
 * @param realToken 三区的 token 卡
 * @returns 展示字符串或 null
 */
export function formatTokenSub(realToken: AiExecutionVO['realToken']): string | null {
  if (realToken.emptyState || realToken.promptTokens === null) {
    return null;
  }
  const prompt = formatNumber(realToken.promptTokens ?? 0);
  const completion = formatNumber(realToken.completionTokens ?? 0);
  return `prompt ${prompt} · completion ${completion}`;
}

/**
 * 覆盖率不足 95% 时的追认一行（PRD §8 Q1 的硬要求）。
 *
 * @param realToken 三区的 token 卡
 * @returns `'实际用量更高'` 或 null
 */
export function tokenCoverageWarn(realToken: AiExecutionVO['realToken']): string | null {
  if (realToken.emptyState || realToken.coverageRate === null) {
    return null;
  }
  return realToken.coverageRate < 0.95 ? '实际用量更高' : null;
}

/**
 * 「判定口径」一行里单条阈值的说明。
 *
 * <p><b>`configKey === null` 走 `configKeyNote`，绝不拼"改 xxx"</b>：P2/P7 是状态类判据，
 * 没有配置键。把中文塞进 configKey 已被 review 驳回，所以这里也必须按 null 分支处理。
 * `unit === null` 同理——不输出单位，也不输出破折号。</p>
 *
 * @param t 一条阈值
 * @returns 展示字符串，例如 `P1 未认领超时 · 2 天 · app.insights.patrol.claim-timeout-days（对齐 app.claim.remind-days=2）`
 */
export function describeThreshold(t: ThresholdVO): string {
  const head = `${t.code} ${t.label}`;
  if (t.configKey === null || t.configKey === undefined) {
    return `${head} · ${t.configKeyNote ?? '无阈值'}`;
  }
  const valuePart = t.unit === null || t.unit === undefined ? '—' : `${t.value} ${t.unit}`;
  const cross = t.crossCheckKey
    ? `（对齐 ${t.crossCheckKey}=${t.crossCheckValue ?? '?'}）`
    : '';
  return `${head} · ${valuePart} · ${t.configKey}${cross}`;
}

/**
 * 「数据截至」的展示文案。
 *
 * <p>时区固定 {@code Asia/Shanghai}：这个字符串与后端 {@code asOf} 是同一个语义单位，
 * 用浏览器本地时区会让两处显示不一致（设计 D3）。</p>
 *
 * @param asOf ISO-8601 瞬时
 * @returns 例如 `2026-11-26 10:00:00`
 */
export function formatAsOf(asOf: string): string {
  const date = new Date(asOf);
  if (Number.isNaN(date.getTime())) {
    return asOf;
  }
  const parts = new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  }).formatToParts(date);
  const get = (type: string) => parts.find((p) => p.type === type)?.value ?? '';
  return `${get('year')}-${get('month')}-${get('day')} ${get('hour')}:${get('minute')}:${get('second')}`;
}

/**
 * 慢查询提示的展示文案。
 *
 * <p><b>必须出现在页面上，不能只在 JSON 里</b>（T05 判据 10）：客户需要知道
 * "该归档哪张表 / 该缩短时间窗"，否则这条 warning 等于没写。</p>
 *
 * @param scanStats 扫描统计
 * @returns 展示文案；不慢时返回 null
 */
export function slowWarningText(scanStats: { slowWarning: boolean; slowWarningText: string | null }): string | null {
  if (!scanStats.slowWarning) {
    return null;
  }
  return scanStats.slowWarningText ?? '数据量大，本页查询可能变慢；建议缩短时间范围。';
}
