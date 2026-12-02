/**
 * A7「版本运维」（换版 / 版本启停）的文案与常量（单一出处）。
 *
 * <p>为什么单独抽一个文件：这三句文案决定用户<b>敢不敢点</b>，以及点下去之后
 * 知不知道系统会变成什么样。尤其是"停用默认版本"——它会让下一个需求直接跑不动，
 * 而按钮本身只有一个词「停用」。把后果写在确认框里，是这个地方唯一的防线。</p>
 *
 * <p>另一个目的是让契约脚本能断言：动作名必须成对出现、状态不许显示英文原文、
 * 不许出现"已自动换版""已回退"这类<b>替用户做了决定</b>的说法（系统不做这种决定）。</p>
 */

/** 权限码：与 V51 迁移里的 menu.permission_code 必须逐字一致。 */
export const VERSION_OPS_PERMISSION = 'skill:version-ops';

/** 状态文案：数据库里是 ENABLED / DISABLED，页面上不许直接显示英文。 */
export function versionStatusLabel(status?: string | null): string {
  if (status === 'ENABLED') return '启用中';
  if (status === 'DISABLED') return '已停用';
  // 未知状态原样返回并加标记：宁可露出怪值，也不要把它伪装成已知状态
  return status ? `未知状态（${status}）` : '未知状态';
}

/** 按钮文字：单独导出，页面与契约脚本共用，避免文案里写「停用」而按钮写「禁用」。 */
export const VERSION_DISABLE_BUTTON = '停用版本';
export const VERSION_ENABLE_BUTTON = '启用版本';
export const VERSION_SWITCH_BUTTON = '换版';

export const VERSION_DISABLE_CONFIRM_TITLE = '停用这个版本？';
export const VERSION_DISABLE_CONFIRM_BODY = [
  '停用后，这个版本不再参与装配——新发起的生成不会再用到它。',
  '如果它正是当前默认版本，下一个需求会直接停止并提示换版；届时可以用【换版】切到别的版本，或用【启用版本】把它恢复。',
  '至少保留一个启用版本：只剩一个时不允许停用。',
].join('\n');

export const VERSION_ENABLE_CONFIRM_TITLE = '重新启用这个版本？';
export const VERSION_ENABLE_CONFIRM_BODY = '启用后它可以被【换版】选中，也可以重新设为默认版本。';

/**
 * A7 原文要求「换版需确认」——所以换版不是下拉框即时生效，而是一次显式确认。
 *
 * <p>文案必须说清"改的是哪一个 Skill 的默认版本"，因为换版影响的是<b>整条 Skill</b>，
 * 不是某一次生成：改完之后这个阶段的所有新需求都会用新版本。</p>
 */
export const VERSION_SWITCH_CONFIRM_TITLE = (version: string) => `把默认版本换成 v${version}？`;

export const VERSION_SWITCH_CONFIRM_BODY = [
  '换版影响的是整条 Skill：这个阶段之后所有新发起的生成都会用新版本。',
  '已经在跑的任务不受影响，它们用的是发起时选的版本。',
  '本次操作会记入审计日志，保留改前与改后的版本号。',
].join('\n');

/**
 * 停用的正是默认版本时的回执（后端 blockedNextRun=true）。
 *
 * <p>这句话不能说成"已停用"就结束——那会让人以为一切正常。必须当场说明
 * <b>下一次生成会停下来</b>，以及两个真实可用的出路。</p>
 */
export function disabledDefaultWarnsNextRun(version: string): string {
  return `v${version} 已停用。它是当前默认版本，下一个需求会停止并提示换版——`
    + `请用【换版】切到其他启用版本，或用【启用版本】恢复它。`;
}

/** 换版成功回执：带改前版本，让操作者能自己核对"从哪一版换过来"。 */
export function switchDoneCopy(previous?: string | null, current?: string | null): string {
  const from = previous ? `v${previous}` : '未设置';
  return `默认版本已从 ${from} 换到 v${current || '?'}`;
}

/** 追加版本按钮：与上传新 Skill 区分开，否则用户会以为又要建一条。 */
export const VERSION_ADD_BUTTON = '上传新版本';

/**
 * 追加版本成功后的回执。
 *
 * <p>必须说清"还没生效"：上传不等于上线是这里最关键的一条设计。若回执只说"已上传"，
 * 用户会以为新提示词已经在跑，而下一个需求其实还在用旧版本——那时他会怀疑模型不听话。</p>
 */
export function addVersionDoneCopy(version?: string | null, defaultVersion?: string | null): string {
  const still = defaultVersion ? `v${defaultVersion}` : '原版本';
  return `已追加 v${version || '?'}，当前生效的仍是 ${still}。要让它生效，请用【换版】切过去。`;
}

/** 契约脚本的禁用词：这些说法会让用户以为系统替他做了选择。 */
export const VERSION_OPS_FORBIDDEN_WORDS = [
  '已自动换版',
  '已回退',
  '已使用最新版本',
  '自动恢复',
  '无需确认',
];
