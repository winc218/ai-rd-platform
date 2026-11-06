import React from 'react';
import { Card, Empty, Tag } from 'antd';
import { WarningOutlined } from '@ant-design/icons';

interface ConflictEntry {
  subject?: string;
  conflictWith?: string;
  otherMr?: string | null;
  reason?: string;
}

interface ConflictReport {
  sameFile?: ConflictEntry[];
  sameClass?: ConflictEntry[];
  apiContract?: ConflictEntry[];
  total?: number;
  hasConflict?: boolean;
}

/**
 * 冲突预检报告卡（对齐 08 增量 PRD §4J.4 / §6.6 ConflictReportCard）。
 *
 * <p>提交 MR 前静态分析：① 与他人<b>在途分支</b>修改<b>同一文件</b>；② <b>新增同名类/同名接口</b>；
 * ③ 接口契约冲突（配合跨仓库依赖）。结果由后端写入 <code>conflictReportJson</code> 并注入 MR 描述。</p>
 */
export default function ConflictReportCard({
  reportJson,
  style,
}: {
  reportJson?: string | null;
  style?: React.CSSProperties;
}) {
  let report: ConflictReport = {};
  try {
    report = reportJson ? (JSON.parse(reportJson) as ConflictReport) : {};
  } catch {
    report = {};
  }
  const sameFile = report.sameFile || [];
  const sameClass = report.sameClass || [];
  const apiContract = report.apiContract || [];
  const total = report.total ?? sameFile.length + sameClass.length + apiContract.length;
  const hasConflict = report.hasConflict ?? total > 0;

  const renderEntry = (type: string, e: ConflictEntry, i: number) => (
    <div className="conflict-item" key={`${type}-${i}`}>
      <WarningOutlined style={{ color: '#c88a1a', marginTop: 2 }} />
      <span>
        <b>{type}：</b>
        本需求产物 <span className="ci-file">{e.subject}</span>
        {e.conflictWith ? <> 与 <code>{e.conflictWith}</code></> : null}
        {e.otherMr ? <>（MR {e.otherMr}）</> : null}
        {e.reason ? <> 冲突；{e.reason}</> : null}
      </span>
    </div>
  );

  return (
    <Card
      size="small"
      style={{ borderLeft: '3px solid #e8831a', ...style }}
      title={<span>冲突预检结果（提交前静态分析 · 结果写入 MR 描述）</span>}
      extra={<Tag color={hasConflict ? 'orange' : 'green'}>{hasConflict ? `${total} 项潜在冲突` : '无冲突'}</Tag>}
    >
      <div className="alert-orange-note">
        <b>冲突预检（PRD §4J.4）：</b>提交 MR 前检测 ① 是否与其他<b>在途分支</b>修改<b>同一文件</b>；
        ② 是否<b>新增同名类/同名接口</b>；③ 接口契约冲突（配合跨仓库依赖）。结果写入{' '}
        <code>conflictReportJson</code> → 注入 MR 描述。
      </div>
      {!hasConflict ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="未检测到潜在冲突" style={{ margin: '8px 0' }} />
      ) : (
        <div style={{ marginTop: 8 }}>
          {sameFile.map((e, i) => renderEntry('同文件冲突', e, i))}
          {sameClass.map((e, i) => renderEntry('新增同名类冲突', e, i))}
          {apiContract.map((e, i) => renderEntry('接口契约冲突', e, i))}
        </div>
      )}
    </Card>
  );
}
