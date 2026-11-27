import React from 'react';
import type { ThresholdVO } from '../../api/insights';
import { describeThreshold } from './formatValue';

/**
 * 「判定口径」一行：把本次巡检**实际生效**的 7 条阈值摆出来。
 *
 * <p><b>为什么这条必须有</b>：巡检报出来的每一条都带「阈值 N 天」，但如果运维不知道
 * 这个 N 是可以调的、该改哪个键，那么"巡检说卡了 3 天"就只是一个无法反驳也无法改进的结论。
 * 这一行把「哪条规则 / 现在多少 / 改哪个配置」摆在同一屏，运维自己能查、能改。</p>
 *
 * <p><b>P2/P7 没有配置键</b>：它们的 {@code configKey} 是 null，说明走 {@code configKeyNote}。
 * 这里绝不拼"改 app.xxx"——那是把一个不存在的键指给人看（review 已驳回一次）。</p>
 *
 * @param props 阈值列表
 */
export default function ThresholdLine({ thresholds }: { thresholds: ThresholdVO[] }) {
  if (!thresholds || thresholds.length === 0) {
    return null;
  }
  return (
    <div className="insights-threshold-line">
      <span className="insights-threshold-title">判定口径</span>
      <ul>
        {thresholds.map((t) => (
          <li key={t.code} title={t.configKey ?? t.configKeyNote ?? ''}>
            {describeThreshold(t)}
          </li>
        ))}
      </ul>
    </div>
  );
}
