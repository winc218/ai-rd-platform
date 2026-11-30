import React from 'react';

/**
 * Skill 版本的「内容指纹」行（纯展示组件，无状态、无副作用）。
 *
 * <p><b>为什么要有这一行</b>：装配期校验只能拦住「库里的正文被改过」——管理员改了某个 Skill
 * 的 prompt 后收到 422，打开管理页想核对，看到的是能力和模板正文，**没有任何东西告诉他
 * 这条版本到底有没有采集过正文基线、基线是什么**。后端算得出来（V48 的
 * {@code skill_version.template_sha256}），但这个结果此前没有入口，等于没做。
 * 这一行就是把那个数摆到屏幕上：有基线 → 给一个够短的指纹；没基线 → 明说「未记录」。</p>
 *
 * <p><b>红线（三条，改文案前必读）</b></p>
 * <ol>
 *   <li>不得出现「校验通过」「一致」「已校验」。我们只知道「当时算过一份哈希并存下来了」，
 *       <b>不等于内容被验证过</b>：从来没有第三方拿它比对过，比对只发生在装配那一刻，
 *       而且只在有人改过之后才会失败。写成「一致」等于替一个没发生的动作背书
 *       （PRD §六.4 同口径：只说事实，不承诺未发生的动作）。</li>
 *   <li>不得出现完整 64 位哈希，也不许塞进 {@code title} / {@code aria-label} 里。
 *       那不是给人看的，是给复制粘贴用的；这一屏要的是**一眼能比对**的短指纹。
 *       塞进不可见属性同样是"画了但看不见"，等于没画。</li>
 *   <li>不得出现裸键名 {@code templateSha256} / {@code sha256}，也不得出现
 *       {@code [object Object]}——接口对了但页面只显示一个字段名，正是本项目反复出现的
 *       「算得出来但没有入口」的另一种形态。</li>
 * </ol>
 *
 * <p><b>为什么非 hex 一律按「未记录」</b>：历史种子把标记值写进过这个字段
 * （例如字符串 {@code "builtin"}）。它不是基线，也不能当基线比较——把「标记」画成
 * 「指纹」会让人误以为这条版本已经受校验保护。所以判据是「像不像一份 SHA-256 hex」，
 * 不是「有没有值」。长度不是 64 的 hex 同理（截断/拼接过的东西不能当基线）。</p>
 *
 * <p>样式与现有空态保持一致（12px、#8a9bb0），不新增依赖：这一行只需要一个 div，
 * 引组件库反而要处理主题色覆盖。</p>
 */

export interface SkillFingerprintProps {
  /** 后端 {@code versionsOf} 回吐的 {@code templateSha256}；空/null = 该版本未采集基线。 */
  templateSha256?: string | null;
}

/** 未采集基线时的可见文案（与「已记录」只差一个短指纹，不能让用户误读成"通过"）。 */
const NOT_RECORDED = '内容指纹 未记录';

/** 64 位十六进制：只有这种形态才是一份真哈希，其余（标记值/截断串/对象）都当没有。 */
const SHA256_HEX = /^[0-9a-fA-F]{64}$/;

/** 指纹前缀长度：8 位足够人工比对，又短到能一眼扫完。 */
const PREFIX_LENGTH = 8;

/**
 * 把字段值折成一个可显示的短指纹。
 *
 * @param templateSha256 后端返回的原始值（可能是 null、空串、历史标记值）
 * @returns 8 位短指纹；不是一份完整 hex 哈希时返回 null（调用方渲染「未记录」）
 */
function shortFingerprintOf(templateSha256?: string | null): string | null {
  if (typeof templateSha256 !== 'string') {
    return null;
  }
  const trimmed = templateSha256.trim();
  if (!SHA256_HEX.test(trimmed)) {
    return null;
  }
  return trimmed.slice(0, PREFIX_LENGTH);
}

/**
 * 渲染一个版本的内容指纹行。
 *
 * @param props.templateSha256 该版本的正文基线哈希（空值 = 未采集基线）
 * @returns 一行灰字：`内容指纹 3f9a1c7e…` 或 `内容指纹 未记录`
 */
export function SkillFingerprint({ templateSha256 }: SkillFingerprintProps): React.ReactElement {
  const short = shortFingerprintOf(templateSha256);
  const hasFingerprint = short !== null;
  const text = hasFingerprint ? `内容指纹 ${short}…` : NOT_RECORDED;

  return (
    <div
      data-testid="skill-fingerprint"
      data-recorded={hasFingerprint ? 'true' : 'false'}
      style={{ fontSize: 12, color: '#8a9bb0', marginBottom: 8 }}
    >
      {text}
    </div>
  );
}

export default SkillFingerprint;
