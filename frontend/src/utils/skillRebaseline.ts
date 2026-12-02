/**
 * P0-2b「重建内容基线」的文案与权限常量（单一出处）。
 *
 * <p>为什么把这些字符串抽出来：这句话是本系统里唯一一处"点一下就把当前内容合法化"的提示。
 * 它必须同时说清三件事——<b>做什么</b>（把当前正文签成基线）、<b>后果</b>（装配期不再拦截它）、
 * <b>前提</b>（你已核对过正文）。少任何一条，用户就可能在不知道自己解除了什么的情况下点下去。</p>
 *
 * <p>同时也为了让契约脚本能断言：这些词<b>必须出现</b>、那些词<b>不许出现</b>（如"自动修复""已修复"
 * —— 那不是这个动作做的事，它不判断内容对错，只承认"现在这份是基线"）。</p>
 */

/** 权限码：与 V50 迁移里的 menu.permission_code 必须逐字一致。 */
export const REBASELINE_PERMISSION = 'skill:rebaseline';

/** 按钮文字。页面与契约脚本共用，不手写第二份。 */
export const REBASELINE_BUTTON = '重建内容基线';

/** 悬停说明：动作性质（显式、留审计、只对管理员开放）。 */
export const REBASELINE_TOOLTIP =
  '把当前库里的正文签成这个版本的新基线。仅平台管理员可执行，操作会记审计（含改前哈希）。';

/**
 * 二次确认文案。
 *
 * <p>刻意写"成为该版本的合法基线"而不是"修复内容"：平台<b>不判断正文对不对</b>，
 * 它只记录"从此刻起以这份为准"。说"修复"会让管理员以为系统校验过内容。</p>
 */
export const REBASELINE_CONFIRM_TITLE = '重建内容基线？';

export const REBASELINE_CONFIRM_BODY = [
  '重建后，当前库里的正文将成为该版本的合法基线，装配期不再拦截它。',
  '这等于承认「现在这份内容是对的」——请先核对正文，再确认。',
  '本次操作会记入审计日志，保留改前与改后的内容指纹。',
].join('\n');

/** 成功回执：带新旧指纹，让管理员能自己核对"改的是哪一版"。 */
export function rebaselineDoneCopy(previous?: string | null, current?: string | null): string {
  const short = (v?: string | null) => (v ? v.slice(0, 8) + '…' : '未记录');
  return `基线已重建：${short(previous)} → ${short(current)}`;
}

/** 已是当前正文时的回执：明确说"没有改动"，避免管理员以为写了一次。 */
export const REBASELINE_UNCHANGED_COPY = '当前正文与基线一致，未做改动。';

/** 契约脚本的禁用词：这些说法会让管理员误以为平台校验/修复了内容。 */
export const REBASELINE_FORBIDDEN_WORDS = [
  '自动修复',
  '已修复',
  '校验通过',
  '内容正确',
  '无需确认',
  '自动重算',
];
