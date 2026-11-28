import type { ChangePlanItemVO, ChangePlanVO } from '../api/codeGen';

/**
 * 改动计划（P0-1）的**展示判定唯一真值来源**。
 *
 * <p>与 `utils/fileRetry.ts` 同一条理由：本文件只放纯函数，不碰 React / axios / DOM。
 * 因为下面这几条红线**肉眼验不了**——要造"计划为空"、"意图为 null"、"确认中"，
 * 抽成纯函数后 `scripts/change-plan-contract.test.mjs` 能直接断言。</p>
 *
 * <h3>红线清单（每条都对应一个真实会犯的错）</h3>
 * <ol>
 *   <li><b>没有计划时整块不渲染</b>：开关关闭 / 模式B 返回 null，是正常形态。画一个空面板
 *       会让人以为"平台让我确认一个空白计划"。</li>
 *   <li><b>一个都不保留时不能确认</b>：那等于放弃。允许点，服务端会 400，
 *       而用户会读成"系统坏了"。按钮直接禁用，并在旁边说明该用「放弃」。</li>
 *   <li><b>意图为 null 显示"未说明"</b>：<b>不许用路径反推</b>。反推出来的那句话出自平台，
 *       人却会当成模型的分析结果。</li>
 *   <li><b>文案里不许出现"已生成 / 产物"</b>：此刻一个文件都还没有。说"产物"会让人
 *       去补丁包里找不存在的东西。</li>
 * </ol>
 */

/** 计划状态字面量（与后端 `CodeGenChangePlan` 常量一致）。 */
export const PLAN_PENDING = 'PENDING';
export const PLAN_CONFIRMED = 'CONFIRMED';
export const PLAN_ABANDONED = 'ABANDONED';

/** 意图缺省时的展示文案。<b>唯一的"未说明"出口</b>，避免各处自己拼。 */
export const INTENT_UNSPECIFIED = '未说明';

/**
 * 要不要渲染整块计划面板。
 *
 * <p>只有"读到了计划"才渲染。null / undefined 表示该任务没有计划（正常形态）。
 */
export function canShowPlan(plan?: ChangePlanVO | null): boolean {
  return !!plan && typeof plan.id === 'number' && Array.isArray(plan.items);
}

/** 这份计划是否还等着人确认（只有这一态可以确认/放弃）。 */
export function isPending(plan?: ChangePlanVO | null): boolean {
  return canShowPlan(plan) && plan!.status === PLAN_PENDING;
}

/** 当前被勾选（`kept !== false`）的路径。缺省视为保留——与后端 `kept DEFAULT TRUE` 一致。 */
export function keptPaths(items?: ChangePlanItemVO[] | null): string[] {
  if (!Array.isArray(items)) {
    return [];
  }
  const out: string[] = [];
  for (const item of items) {
    const path = typeof item?.path === 'string' ? item.path.trim() : '';
    if (path && item.kept !== false && !out.includes(path)) {
      out.push(path);
    }
  }
  return out;
}

/**
 * 确认按钮能不能点。
 *
 * <p>三条：计划在待确认态、<b>当前勾选集合非空</b>、当前没有正在提交。</p>
 *
 * <p><b>为什么必须传 {@code selected} 而不是从 {@code plan.items} 里数</b>：
 * 勾选框改的是界面的 `selected`，`plan.items[].kept` 只有确认时才落库。
 * 从 items 数会得到一个"永远等于初始值"的数字——真实页面上就出现过
 * "取消了 2 个，底部仍写已保留 21 个"。这类 bug 单测很容易漏：
 * 如果夹具构造的是 {@code kept=false}，断言会全绿，而交互路径根本没被覆盖。</p>
 */
export function canConfirm(plan?: ChangePlanVO | null, selected?: string[] | null, submitting = false): boolean {
  const kept = Array.isArray(selected) ? selected.filter((p) => typeof p === 'string' && p.trim()).length : 0;
  return isPending(plan) && !submitting && kept > 0;
}

/** 意图展示：null / 空白 → "未说明"，**绝不反推**。 */
export function formatIntent(intent?: string | null): string {
  const text = typeof intent === 'string' ? intent.trim() : '';
  return text || INTENT_UNSPECIFIED;
}

/** 计划概要（给确认后的只读回显用）。 */
export interface PlanSummary {
  tone: 'pending' | 'confirmed' | 'abandoned';
  lines: string[];
}

/**
 * 把计划翻成"该说什么"。
 *
 * <p>三态分开：待确认 / 已确认 / 已放弃。**不合并成一句"计划已处理"**——
 * 三者的下一步动作完全不同（确认 / 等生成 / 重新发起）。</p>
 */
export function summarizePlan(plan?: ChangePlanVO | null): PlanSummary {
  if (!canShowPlan(plan)) {
    return { tone: 'pending', lines: [] };
  }
  const total = plan!.items.length;
  const kept = keptPaths(plan!.items).length;
  const extra = typeof plan!.extraDiscarded === 'string' ? plan!.extraDiscarded.trim() : '';

  if (plan!.status === PLAN_ABANDONED) {
    return {
      tone: 'abandoned',
      lines: [
        '这次改动计划已放弃，本次没有任何生成动作（一个文件都没产出）。',
        `计划共 ${total} 个文件，全部作废；需要重来时请重新发起代码生成。`,
      ],
    };
  }
  if (plan!.status === PLAN_CONFIRMED) {
    const lines = [
      `这次改动计划已确认：保留 ${kept} 个 / 共 ${total} 个文件。`,
      '确认之后才真正调用模型生成——计划里没保留的文件，即使模型产出了也会被丢弃、不落库。',
    ];
    if (extra) {
      lines.push(`模型多改、已被丢弃的路径：${extra}`);
    }
    return { tone: 'confirmed', lines };
  }
  return {
    tone: 'pending',
    lines: [
      `模型给出了 ${total} 个要改的文件，勾选你认可的部分，确认后才会真正生成。`,
      '勾选的文件会被生成；取消勾选的文件即使模型产出了，也会被丢弃、不落库。',
    ],
  };
}
