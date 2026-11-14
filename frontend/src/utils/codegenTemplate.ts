/**
 * ⑤ 代码生成「占位模板」相关文案的唯一来源。
 *
 * <p><b>为什么单独抽一个文件</b>：这段事实（模式A 提交进仓库的是模板，不是 AI 生成的业务代码）
 * 要在面板 Alert、交互 toast、面板标识三处出现。散着写，改一处漏两处，
 * 就会出现「面板说占位模板、保存时弹『已生成代码』」这种自相矛盾的界面。</p>
 *
 * <p>对外口径：<b>「分支是真的，里面的代码还是占位模板」</b>。</p>
 *
 * <p>TODO(后端接通真实落仓后删除)：当前一律按「占位模板」呈现，是因为后端
 * `PlatformGenCoordinator` 的 `SkillMeta` 仍是 `template-local`，产出的是空方法体类骨架。
 * 等后端把管线产物真正落到仓库、并在任务 VO 里返回「是否占位模板」之后，
 * 这里要改成按后端字段渲染，而不是写死。**不要因为「看起来不像模板」就提前删掉这段提示。**</p>
 */

/** Alert 的语义类型（限定为 AntD Alert 支持的类型子集）。 */
export type CodegenTemplateAlertType = 'warning' | 'info';

/** 面板 Alert 的可渲染结构。 */
export interface CodegenTemplateAlert {
  type: CodegenTemplateAlertType;
  /** 主句：必须把结论放在最前面，不能让人读到第三行才知道。 */
  headline: string;
  /** 细节：保留原有技术口径（分布式锁 / 需求级工作区 / 代码不持久化）。 */
  detail: string;
}

/** 面板标识（挂在 codegen 面板上的演示态标签）。 */
export const CODEGEN_TEMPLATE_BADGE_TEXT = '占位模板 · 分支真实推送，代码为类骨架';

/**
 * ⑤ 模式面板的说明 Alert。
 *
 * @param mode `PLATFORM`（模式A，平台自动生成并推送）或 `LOCAL`（模式B，本地 Agent 生成后登记分支）
 * @returns 模式A 是「警示 + 占位模板」；模式B 是「中性 + 平台不产出代码」。
 *          两者不能共用一句，否则会把「用户自己在本地生成的代码」也诬告成模板。
 */
export function codegenTemplateAlert(mode: 'PLATFORM' | 'LOCAL' = 'PLATFORM'): CodegenTemplateAlert {
  if (mode === 'LOCAL') {
    return {
      type: 'info',
      headline:
        '模式B：平台不产出代码，代码由你在本地 Agent 生成后登记分支，平台只做回查与认领校验。',
      detail:
        '平台不会向仓库推送任何内容，因此不存在「模板代码」问题；'
        + '回查（分支是否存在、commit 是否带 Trailer、MR 是否关联）才是本模式下平台的责任边界。',
    };
  }
  return {
    type: 'warning',
    headline:
      '模式A 提交的是占位模板（类骨架，无业务逻辑），不是 AI 生成的业务代码；'
      + '真实模型产出的代码落仓功能尚未上线。',
    detail:
      '保留下述既有技术口径：生成过程加需求级分布式锁（按 reqCode）+ 分配需求级工作区'
      + ' {planCode}/{reqCode}，代码不持久化在容器。'
      + '但请注意区分——「分支推送成功」是真的，「分支里的代码是 AI 写的」不是。',
  };
}

/**
 * 选择模式A 后的成功提示。
 *
 * <p>原有文案只写「已选择模式A 平台自动生成」，用户会以为接下来产出的是真实代码。
 * 限定语必须跟在同一句里，不能靠旁边的 Alert 补。</p>
 */
export function codegenModeAToast(): string {
  return '已选择模式A 平台自动生成（注意：提交的是占位模板，非 AI 生成业务代码）';
}
