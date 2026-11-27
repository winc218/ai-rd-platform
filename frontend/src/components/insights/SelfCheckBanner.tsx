import React from 'react';
import { Alert } from 'antd';
import type { InsightsBannersVO, WindowScanVO } from '../../api/insights';
import { formatAsOf, slowWarningText } from './formatValue';

/**
 * 页面级横幅（场景 B 空库 / 场景 D 疑似清除 / 慢查询提示）+ 自检小卡。
 *
 * <p><b>前端不判业务</b>：三个布尔全是服务端算好的（`purgeSuspected` 的判据在
 * `PurgeDetector`，四种计数组合有 8 条纯单测）。这里只决定"显示哪一条"。
 * 一旦把判据搬进页面，服务端改判据页面不会跟着变，而且没法在接口层断言。</p>
 *
 * <p><b>场景 D 必须同屏给出三个计数</b>（AC8）：用户看到"疑似清过库"的第一反应是
 * "那我还剩什么"。需求数回答业务数据在不在、审批数回答流程留痕在不在、
 * 审计数回答"我凭什么这么判断"。</p>
 *
 * @param props 横幅数据与扫描统计
 */
export default function SelfCheckBanner({
  banners,
  scanStats,
}: {
  banners: InsightsBannersVO | null;
  scanStats: WindowScanVO | null;
}) {
  const slow = scanStats ? slowWarningText(scanStats) : null;

  return (
    <>
      {slow ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message="数据量大，本页查询可能变慢"
          description={slow}
        />
      ) : null}

      {banners?.purgeSuspected ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message="疑似清除过数据，历史趋势已不可恢复"
          description={
            <div>
              <div>
                当前库内：需求 {banners.purgeCounts.requirement} 条 · 审批留痕{' '}
                {banners.purgeCounts.stageApproval} 条 · 审计 {banners.purgeCounts.auditLog} 条。
              </div>
              {banners.auditPurgeDetectedAt ? (
                <div>清除动作发生于 {formatAsOf(banners.auditPurgeDetectedAt)}（北京时间）。</div>
              ) : null}
              <div>清除后的统计是完整的，缺的只是清除前的趋势；本次判断的依据见「数据自检」。</div>
            </div>
          }
        />
      ) : null}

      {banners?.emptyDatabase ? (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message="库里还没有任何业务数据"
          description="先走一遍需求流程（提交需求 → 评审 → 生成 → 测试报告确认），这些卡片才会有数据。"
        />
      ) : null}
    </>
  );
}
