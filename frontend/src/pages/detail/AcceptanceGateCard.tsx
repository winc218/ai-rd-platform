import React, { useMemo } from 'react';
import { Alert, Card, Collapse, Space, Tag } from 'antd';
import { CheckCircleTwoTone, StopTwoTone } from '@ant-design/icons';
import type { AcceptanceSummaryVO, BlockingAcVO } from '../../api';
import { gateNumbers, isGateCardVisible } from '../../utils/acceptanceGate';

/**
 * ⑧ 前置门禁卡片（需求详情「验收核验」区）。设计 §6 / §4.2 / PRD §4.4.2。
 *
 * <h3>这张卡片回答四个问题</h3>
 * <ol>
 *   <li><b>能不能确认？</b>——右上角只有两种结果：「允许确认」/「拒绝确认」
 *       （PRD §0.3：不用"通过/不通过"，避免与"测试通过"混淆）；</li>
 *   <li><b>各有多少条？</b>——已勾选 / 门禁满足 / 其中带依据 / 待重新验收
 *       **四个数同屏**（只给"验收 x/y"即红，AC22）；</li>
 *   <li><b>具体是哪些？</b>——`blocking` 全量分组折叠（允许折叠，**不允许看不到**，PRD §4.4.2 ③）；</li>
 *   <li><b>为什么旧的没了？</b>——④ 重新生成的三要素（为什么没了 / 旧的还在哪带 `v{N}` / 要做什么）。</li>
 * </ol>
 *
 * <h3>零字面量</h3>
 * <p>分组标题里那些状态字样<b>全部取自 `blocking[].stateLabel`</b>（服务端六态标签），
 * 本文件不做"枚举名 → 中文"的映射；`pendingReason` / `stateLabel` / 各计数同样来自服务端。
 * 本文件出现的字面量只有卡片标题、单位（"条"）与门禁结果这两句话
 * ——改状态文案时**不需要**改这个文件。</p>
 *
 * <h3>关闭态不渲染</h3>
 * <p>由 `isGateCardVisible` 统一判定：开关关闭（或 `/acceptance-summary` 404）时
 * 本组件**返回 null**，而不是渲染一个"验收状态：—"的空壳——后者等于给关闭态新增了展示。</p>
 */

export interface AcceptanceGateCardProps {
  /** `GET /requirements/{id}/acceptance-summary` 的 `data`（404 时调用方不挂本组件）。 */
  summary: AcceptanceSummaryVO | null | undefined;
  /** 是否展开阻断清单（ConfirmBar 预检 / 409 catch 会把它置为 true）。 */
  expanded?: boolean;
  onToggle?: (expanded: boolean) => void;
  /** 指路跳转（迭代详情 / 迭代管理 / 需求详情）。 */
  onNavigate?: (path: string) => void;
}

/** 一个分组：`title` 里的状态字样来自服务端 `stateLabel`，不是前端字面量。 */
interface BlockingGroup {
  key: string;
  title: string;
  rows: BlockingAcVO[];
}

/**
 * 把 `blocking` 分成四组（PRD §4.4.2 ③ 的"四组分别计数与分组呈现"）。
 *
 * <p>第四组（故事不在迭代中）是**横切视图**：它与其他三组有交集，因为"没有验收入口"
 * 是一个独立性事实（PRD §5.3 登记的产品耦合），不是第五种状态。所以同一行可能在两组里
 * 各出现一次，行内都带 `stateLabel`，不构成歧义。</p>
 */
function buildGroups(summary: AcceptanceSummaryVO | null | undefined): BlockingGroup[] {
  const rows = Array.isArray(summary?.blocking) ? summary!.blocking : [];
  /** 取该组出现过的服务端标签（去重），拼成"标签 + 条数"。 */
  const titleOf = (subset: BlockingAcVO[]): string => {
    const labels = Array.from(new Set(subset.map((row) => row.stateLabel).filter(Boolean)));
    return `${labels.join(' / ')} ${subset.length} 条`;
  };
  const pick = (states: string[]) => rows.filter((row) => states.includes(row.state));

  const groups: BlockingGroup[] = [];
  const a = pick(['A_NOT_CLARIFIED']);
  if (a.length > 0) {
    groups.push({ key: 'A', title: titleOf(a), rows: a });
  }
  const b = pick(['B_CLARIFIED_NOT_ACCEPTED']);
  if (b.length > 0) {
    groups.push({ key: 'B', title: titleOf(b), rows: b });
  }
  // E 与 F 给用户合并成一组（PRD 禁令 2：两者要做的事完全相同），但标签仍是服务端各自给的
  const redo = pick(['E_ACCEPTED_GATE_OFF', 'F_ACCEPTED_BEFORE_MECHANISM']);
  if (redo.length > 0) {
    groups.push({ key: 'REDO', title: titleOf(redo), rows: redo });
  }
  const guard = pick(['INCONSISTENT']);
  if (guard.length > 0) {
    groups.push({ key: 'INCONSISTENT', title: titleOf(guard), rows: guard });
  }
  const noEntry = rows.filter((row) => row.hasAcceptEntry === false);
  if (noEntry.length > 0) {
    groups.push({
      key: 'NO_ENTRY',
      title: `故事不在迭代中，当前没有验收入口 ${noEntry.length} 条`,
      rows: noEntry,
    });
  }
  return groups;
}

export default function AcceptanceGateCard({
  summary,
  expanded = false,
  onToggle,
  onNavigate,
}: AcceptanceGateCardProps) {
  const blockingCount = Array.isArray(summary?.blocking) ? summary!.blocking.length : 0;
  const visible = isGateCardVisible(summary?.gateEnabled, blockingCount);
  const numbers = useMemo(() => gateNumbers(summary), [summary]);
  const groups = useMemo(() => buildGroups(summary), [summary]);

  // 关闭态 / 数据未到：**整块不渲染**（不是渲染成空壳）
  if (!visible || !summary) {
    return null;
  }

  const rejected = blockingCount > 0;
  const hadAccepted = summary.previousVersionHadAccepted;
  // 「上一版 v{N}」只有服务端一个来源（`acceptance-summary.previousVersion`，设计 §8.6 口径）。
  // 组件内不再接受调用方推导后传入：同一口径两份实现，分叉时不会报错，
  // 只会把一个不是上一版的版本号印在「上一版 v{N}」这句话里。
  const version = typeof summary.previousVersion === 'number' ? summary.previousVersion : null;

  return (
    <Card
      size="small"
      data-testid="acceptance-gate-card"
      style={{ marginBottom: 12 }}
      title={(
        <Space size={8}>
          <span>验收核验（⑧ 测试报告确认前）</span>
          {rejected ? (
            <Tag icon={<StopTwoTone twoToneColor="#d4380d" />} color="error">拒绝确认</Tag>
          ) : (
            <Tag icon={<CheckCircleTwoTone twoToneColor="#389e0d" />} color="success">允许确认</Tag>
          )}
        </Space>
      )}
      extra={onToggle && (
        <a onClick={() => onToggle(!expanded)}>{expanded ? '收起阻断清单' : '展开阻断清单'}</a>
      )}
    >
      {/* 四个数必须同屏（AC22 / A10）：只给"验收 x/y"的实现要红。
          ★ 「门禁满足」必须当场拆成两个不重叠的词（lead 裁决）：
            「带依据」只指 C（真的指了依据）、「声明免证」只指 D。
          两者之和恒等于门禁满足，审计问"这 8 条是怎么满足的"时能逐项拆开回答。 */}
      <Space wrap size={16} style={{ fontSize: 13 }}>
        <span>
          已勾选 <b>{numbers.accepted}</b>/{numbers.total}
        </span>
        <span>
          门禁满足 <b>{numbers.gateSatisfied}</b>
          {' = '}带依据 <b>{numbers.withBasis}</b>
          {' + '}声明免证 <b>{numbers.exempt}</b>
        </span>
        <span>
          待重新验收 <b>{numbers.prior}</b> 条
        </span>
        {rejected && <span>阻断 <b>{blockingCount}</b> 条</span>}
      </Space>

      {/* C 态再拆两类（PRD §4.0 禁令 1：禁止只给一个"有依据"的布尔值）。
          总数取 counts[C]（与上面「带依据」同一个数），拆分取 cBasisSplit —— 都是服务端字段，
          两者之和由服务端保证（`AcceptanceQueryService` 里 factual/manual 就是 C 态的两类逐条累加）。 */}
      {numbers.withBasis > 0 && (
        <div style={{ fontSize: 12, color: '#5a6b7f', marginTop: 6 }}>
          带依据的 {numbers.withBasis} 条里：能点开原记录核对的 {numbers.factual} 条、由人工书写指认的 {numbers.manual} 条。
        </div>
      )}

      {/* 无 AC 的故事：不阻断，但要能看见（PRD §4.4.2 第 4 项） */}
      {numbers.storiesWithoutAc > 0 && (
        <div style={{ fontSize: 12, color: '#8a9bb0', marginTop: 6 }}>
          另有 {numbers.storiesWithoutAc} 个故事没有验收条件（不计入阻断）。
        </div>
      )}

      {!rejected && (
        <div style={{ fontSize: 12, color: '#5a6b7f', marginTop: 6 }}>
          全部验收条件均满足门禁，可以直接确认。
        </div>
      )}

      {/* ④ 重新生成三要素：为什么没了 / 旧的还在哪（必须带 v{N}） / 要做什么 */}
      {hadAccepted != null && (
        <Alert
          type={hadAccepted ? 'warning' : 'info'}
          showIcon
          style={{ marginTop: 10 }}
          message="本版的验收记录与上一版的关系"
          description={(
            <div style={{ fontSize: 12 }}>
              {hadAccepted === true && (
                <>
                  <div>本版由 ④ 重新生成产生，验收记录不会继承（内容可能已变，把上一版的验收当成本版验过并不成立）。</div>
                  {version != null && (
                    <div>上一版 v{version} 的记录可在「特性与故事」的版本选择器里切到历史版本查看。</div>
                  )}
                </>
              )}
              <div>需要重新验收（澄清状态已继承，无需重新澄清）。</div>
            </div>
          )}
        />
      )}

      {rejected && (
        <div style={{ marginTop: 10 }}>
          {expanded ? (
            <Collapse
              size="small"
              items={groups.map((group) => ({
                key: group.key,
                label: group.title,
                children: (
                  <Space direction="vertical" size={4} style={{ width: '100%' }}>
                    {group.rows.map((row) => (
                      <div
                        key={`${group.key}-${row.acId}`}
                        style={{ display: 'flex', gap: 8, alignItems: 'center', fontSize: 12 }}
                      >
                        <code style={{ fontSize: 12 }}>{row.acCode}</code>
                        <span style={{ color: '#8a9bb0' }}>{row.storyCode || '-'}</span>
                        <Tag>{row.stateLabel}</Tag>
                        {row.hasAcceptEntry ? (
                          <a onClick={() => onNavigate?.(`/sprints/${row.sprintId}`)}>去迭代详情逐条验收</a>
                        ) : (
                          <a onClick={() => onNavigate?.('/sprints')}>先去迭代管理纳入迭代</a>
                        )}
                      </div>
                    ))}
                  </Space>
                ),
              }))}
            />
          ) : (
            <div style={{ fontSize: 12, color: '#8a9bb0' }}>
              阻断 {blockingCount} 条（共 {groups.length} 组）。展开可看全量清单——允许折叠，不允许看不到。
            </div>
          )}
        </div>
      )}
    </Card>
  );
}
