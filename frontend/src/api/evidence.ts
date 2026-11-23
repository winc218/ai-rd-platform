import client from './client';

/**
 * 证据等级（E0~E5）× 身份锚（A0~A2）API（26 号文 §3 / 设计 §5.2）。
 *
 * <p><b>这份文件只做"搬运"</b>：等级说明、身份说明、「为什么不是上一档」三句话全部由后端下发。
 * 前端**不许**再写一份文案——同一句话在两处各写一遍，迟早分叉，而这里每一句都是对客口径。
 * 契约脚本 `scripts/evidence-copy-contract.test.mjs` 会扫源码，出现那几句文案即判失败。</p>
 */

/** 证据等级。 */
export type EvidenceLevelCode = 'E0' | 'E1' | 'E2' | 'E3' | 'E4' | 'E5';

/** 身份锚。 */
export type IdentityAnchorCode = 'A0' | 'A1' | 'A2';

/** 单阶段评估（字段名与后端 `EvidenceAssessment` 对齐）。 */
export interface EvidenceAssessment {
  stage: string;
  level: EvidenceLevelCode;
  anchor: IdentityAnchorCode;
  reasonCodes: string[];
  reasons: string[];
  levelStatement: string;
  anchorStatement: string;
  nextLevelBlockerCode: string;
  nextLevelBlockerText: string;
  facts: Record<string, string>;
  /**
   * 祖先关系的成品文案（V41，后端下发）。
   *
   * <p><b>不要用 `facts.ancestryState` 自己翻译</b>：那是枚举名（`UNSUPPORTED` 等）。
   * 前端翻一遍中文，就多了一份对客文案，而且 GitLab 那档很容易被写成「未知」——
   * 「未知」读起来像「这次没查到」，实际是「这个平台没有这项能力」。</p>
   */
  ancestryStatement: string;
}

export const evidenceApi = {
  /** 需求下 8 个阶段的证据等级（只读；后端保证零外部调用、零写入）。 */
  of: (requirementId: number) => client.get(`/requirements/${requirementId}/evidence`, { silent: true } as any),

  /** 审计导出下载地址（CSV 带 BOM；JSON 同源）。 */
  exportUrl: (requirementId: number, format: 'csv' | 'json' = 'csv') =>
    `/api/v1/requirements/${requirementId}/evidence/export?format=${format}`,
};

/**
 * 等级 → 视觉色调。
 *
 * <p><b>结构上没有绿色</b>：E3/E4 也只是"平台核实到了哪一步"，不是"质量达标"。
 * 一旦这里出现 success/green，页面就会被读成"这份东西已经验证过了"——那是把留痕偷换成质量背书。</p>
 */
export function levelTone(level: EvidenceLevelCode): 'default' | 'processing' | 'warning' {
  switch (level) {
    case 'E0':
    case 'E1':
      return 'default';
    case 'E2':
    case 'E3':
    case 'E4':
      return 'processing';
    default:
      return 'warning';
  }
}

/**
 * 身份锚 → 视觉色调。
 *
 * <p>A1 必须是中性色：它只证明"作者邮箱与登记邮箱两处填的一样"，不证明"这个邮箱是你的"。</p>
 */
export function anchorTone(anchor: IdentityAnchorCode, mismatch: boolean): 'default' | 'error' | 'processing' {
  if (anchor === 'A0') {
    return mismatch ? 'error' : 'default';
  }
  if (anchor === 'A1') {
    return 'default';
  }
  return 'processing';
}
