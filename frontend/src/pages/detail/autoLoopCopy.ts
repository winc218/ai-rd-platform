/**
 * ⑤⑥⑦ 自闭环面板的“这句话是谁说的”文案。
 *
 * <h3>为什么需要它</h3>
 * <p>2026-11-29 真机抓到：一条停在「待确认改动计划」、产物零行、分支都没建的任务，
 * 面板上仍写着「达标故事 7/7 · 阶段结论 全部达标」。那些行是**上一次**执行留下的，
 * 而界面上没有任何一个字说明这一点——读的人会以为这次已经达标了。</p>
 *
 * <p>不显示时间的“达标”是在替旧结果背书。所以这里只做一件事：把记录时间和
 * “这是上一次”说清楚；没有时间就什么都不说（不猜、不编）。</p>
 */

/**
 * 「以上为最近一次执行结果（11-29 14:30）」。
 *
 * @param lastUpdatedAt 后端给的最近一次产物记录时间（ISO 字符串）
 * @returns 有时间才返回这句话；空值或坏时间返回 null，避免编造一个时间
 */
export function freshnessLine(lastUpdatedAt: string | null | undefined): string | null {
  if (!lastUpdatedAt) return null;
  const d = new Date(lastUpdatedAt);
  if (Number.isNaN(d.getTime())) return null;
  const p = (n: number) => String(n).padStart(2, '0');
  return `以上为最近一次执行结果（${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}）`;
}

/** 紧随其后的一句提醒：刚发起新生成时，这里看到的还是上一次。 */
export const FRESHNESS_CAVEAT = '刚发起新生成、还没有产物时，这里显示的仍是上一次的结果。';
