import { CODEGEN_STATUS_LABEL } from '../api/codeGen';

/**
 * ⑤ 页面上「模式 / 状态」这两个位置的中文与技术标识。
 *
 * <h3>为什么要单独成文件</h3>
 * <p>巡检 D4（2026-11-28）抓到的问题是：<b>中文已经有了，后端枚举名又拼在正文里</b>
 * （"模式A 平台自动生成 CodeGenMode.PLATFORM"、"状态 `CodeGenStatus.PLAN_PENDING`"）。
 * 枚举名在这些位置不增加任何信息，只会让需求方与质控读到"这页还没做完"。
 * 但也不能直接删掉——报障的人要靠它跟厂商/运维对齐。</p>
 *
 * <p>所以拆成两组函数：{@link statusLabel} / {@link modeLabel} 给正文（用户读的），
 * {@link statusTech} / {@link modeTech} 给浮层（要报障的人 hover 才看到）。
 * 「正文不许出现枚举名」由 `scripts/visible-copy-contract.test.mjs` 钉住。</p>
 *
 * <h3>未知状态为什么写"状态待确认"</h3>
 * <p>后端加了新状态、前端词表还没跟上时，最容易发生的写法是"就把枚举值显示出来吧"——
 * 那正好把技术标识漏进正文。宁可显示一句人话，也别漏枚举名；真实值仍在浮层里。</p>
 */

/** 未知状态的兜底中文。 */
const UNKNOWN_STATUS_LABEL = '状态待确认';

/** 状态 → 业务可见中文。空值/未知一律兜底，绝不回显枚举值。 */
export function statusLabel(status?: string | null): string {
  if (!status) {
    return UNKNOWN_STATUS_LABEL;
  }
  return CODEGEN_STATUS_LABEL[status] ?? UNKNOWN_STATUS_LABEL;
}

/** 状态的技术标识（只给浮层用）。 */
export function statusTech(status?: string | null): string {
  return `CodeGenStatus.${status || 'UNKNOWN'}`;
}

/** 生成模式 → 业务可见中文。 */
export function modeLabel(isPlatform: boolean): string {
  return isPlatform ? '模式A 平台自动生成' : '模式B 本地 Agent 生成';
}

/** 生成模式的技术标识（只给浮层用）。 */
export function modeTech(isPlatform: boolean): string {
  return isPlatform ? 'CodeGenMode.PLATFORM' : 'CodeGenMode.LOCAL';
}

/**
 * 这些状态下**根本还没推送过分支**，所以"回查未通过"这个说法不成立。
 *
 * <p>2026-11-29 真机上抓到：一条停在「待确认改动计划」的任务（产物零行、分支名都没有），
 * 任务表的「回查」列写着**未通过**。读者会理解成"推上去查过、查不过"，
 * 而事实是"还没到那一步"。这和"报告缺失 ≠ 测试没通过"是同一条纪律。</p>
 */
const NOT_PUSHED_YET: ReadonlySet<string> = new Set([
  'PENDING',
  'MODE_SELECTED',
  'GENERATING',
  'GENERATED',
  'PLAN_PENDING',
  'PLAN_CONFIRMED',
  // 模式B 的阻断就停在"等你登记分支"这一步，分支名都还没有，谈不上回查
  'BLOCKED',
]);

/**
 * 任务表「回查」列的文案：三态，不许把"还没查"压成"没通过"。
 *
 * @param verified 后端 `gitlabVerified`
 * @param status 任务状态
 * @returns 「已通过」/「未通过」/「—」（— 表示还没到回查这一步）
 */
export function verifyColumnLabel(verified: boolean | null | undefined, status?: string | null): string {
  if (verified) {
    return '已通过';
  }
  if (status && NOT_PUSHED_YET.has(status)) {
    return '—';
  }
  return '未通过';
}
