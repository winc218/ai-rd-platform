/**
 * 用量看板「一、需求吞吐」的标题与说明文案。
 *
 * <h3>为什么要动标题（D5）</h3>
 * <p>三个数本身都是对的、算法也照 PRD 做的，但排成一排、标题只写"新建需求 / 完成需求 / 在办存量"，
 * 读者会当场做减法：6 + 2 ≠ 10，于是怀疑"数据不准"。差额来自三件不同的事
 * （已归档、上期创建本期完成、本期创建未归档就完成），**没有一个数字能一次配平**。
 * 所以修法不是补一句"含已归档 2 条"（这个数下个月就错），而是把**时态写进标题**：
 * 两张卡是"这段时间发生了多少"，第三张是"此刻手上还剩多少"。</p>
 *
 * <h3>为什么不能把这句说明塞进 tooltip</h3>
 * <p>做减法发生在扫视阶段，扫视不读浮层。PRD `docs/product/v1.4-用量看板与定时巡检-PRD.md`
 * 的 AC13 已经立过同一条规矩：维度标签必须在**可见文本**里，不许只放 tooltip。
 * 这里是同一条原则的第二次应用。</p>
 *
 * <h3>术语禁令</h3>
 * <p>不写「口径 / 流量 / 存量 / 快照」——业务方一个都不认识；
 * 也不写「三个数不可相加」——那是把设计问题说成读者的理解问题。由契约断言钉住。</p>
 */

/** 四张卡的标识。 */
export type ThroughputCardKey = 'created' | 'completed' | 'inProgress' | 'avgCycleDays';

/** 缺省时间窗（与 Insights 页面的初始筛选一致）。 */
const DEFAULT_WINDOW_DAYS = 30;

/**
 * 卡片标题，带时态。
 *
 * @param key 卡片标识
 * @param windowDays 当前筛选的时间窗天数（可选：接口参数类型里它是可缺省的，
 *   缺省时与页面初始值一致按 30 天算，避免标题出现「近 undefined 天」）
 * @returns 标题中文
 */
export function throughputTitle(key: ThroughputCardKey, windowDays?: number): string {
  const days = windowDays ?? DEFAULT_WINDOW_DAYS;
  switch (key) {
    case 'created':
      return `新建需求（近 ${days} 天）`;
    case 'completed':
      return `完成需求（近 ${days} 天）`;
    case 'inProgress':
      // 快照卡不跟时间窗变：它答的是"今天手上还有多少"
      return '在办需求（此刻）';
    case 'avgCycleDays':
      return `平均交付周期（近 ${days} 天完成的）`;
    default:
      return '';
  }
}

/** 一区标题下那一行说明（只此一行，不要加第二行）。 */
export const THROUGHPUT_NOTE =
  '前两张看这段时间新进来多少、走完多少，第三张看今天手上还有多少。';

/** 在办卡的辅助小字：解释哪些算、哪些不算。 */
export const IN_PROGRESS_HINT = '还没走完的都算在这里，归档的不算。';

/** 完成卡的辅助小字：点名判定依据。 */
export const COMPLETED_HINT = '以测试报告被确认为准。';
