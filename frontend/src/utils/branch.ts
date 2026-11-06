/**
 * 分支命名工具（对齐 07 增量架构 §4.2：feature/REQ-{planCode}-{seq}）。
 *
 * <p>单独成文件以避免「面板 ↔ 面板」之间的循环导入。</p>
 */

/** 建议分支名：feature/REQ-{planCode}-{seq}（仅提示，不强制）。 */
export function suggestBranch(requirement: any): string {
  const planCode = String(requirement?.planCode || 'PLAN').replace(/^PLAN-?/, '');
  const codeTail = String(requirement?.code || '').split('-').pop();
  const seq = codeTail && /\d/.test(codeTail) ? codeTail : String(requirement?.id ?? '001');
  return `feature/REQ-${planCode}-${seq}`;
}
