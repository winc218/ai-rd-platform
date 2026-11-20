/**
 * 提交身份「自述」与「已验证」的语义边界（单一真值来源）。
 *
 * <p><b>这个文件存在的唯一理由</b>：`OK` 这一档实际只证明了一件事——
 * `git commit --author="张开发 <zhang@bank.com>"` 这个字符串，写得跟登记的牵头人一样。
 * 而 author 是提交者本地随便填的，`git commit --author="任何人 <任意邮箱>"` 一条命令就能伪造。</p>
 *
 * <p>所以它证明的是「他会打字」，不证明「平台验证过他」。
 * 之前的绿色对勾 + 「一致」，在审计视角读起来是<b>平台已验证过这个人</b>——
 * 比不校验更危险：不校验时人知道不能依赖它，校验后反而让人以为验过了。</p>
 *
 * <p><b>配色纪律</b>：绿色只留给「平台确实核实过的事」。本文件里没有任何一档是 green，
 * 这不是审美偏好，是语义约束——由 `scripts/identity-claim-contract.test.mjs` 守着。</p>
 *
 * <p><b>将来什么时候可以把 OK 变绿</b>：当身份锚点从「author 自述」换成真正能证明身份的东西
 * （GPG 签名 commit 且平台验签通过，或平台发 token 推送因而平台知道谁用了它）时，
 * 那一档才可以绿。换锚点前不要动这里的 tone。</p>
 */

/** 语义色调：只表达「这是结论」还是「这是提示」，不代表任何验证强度。 */
export type IdentityClaimTone = 'neutral' | 'danger' | 'warning';

/** 身份标签的图标语义；null 表示不配图标（避免凭空给出「已确认」的视觉暗示）。 */
export type IdentityClaimIcon = 'close' | 'minus' | null;

/**
 * 各档位的展示文案。
 *
 * <p>注意 `OK` 不叫「一致」，叫「作者自述一致」——「一致」两个字单独出现时，
 * 读者会默认有一个核对动作发生过。</p>
 *
 * <p><b>`MISMATCH` 也带「自述」，这不是对称强迫症</b>：`OK` 已经叫「作者自述一致」，
 * 若 `MISMATCH` 只说「作者不一致」，同一组两档一档带「自述」一档不带，读者会以为
 * 「不一致」这件事是平台核验出来的结论。恰恰相反——它和 `OK` 一样，只是把
 * commit 里的 author 字段跟登记值做了字符串比对，只不过比出来的结果不好看。
 * 两档的可信度完全相同，措辞就不能一个弱一个强。</p>
 */
export function identityClaimLabel(result?: string | null): string {
  switch (result) {
    case 'OK':
      return '作者自述一致';
    case 'MISMATCH':
      return '作者自述不一致';
    case 'NOT_MAINTAINED':
      return '未维护身份';
    case 'CREDENTIAL_MISSING':
      return '凭据缺失';
    case 'CREDENTIAL_INVALID':
      return '凭据失效';
    default:
      return result ? result : '未校验';
  }
}

/**
 * 档位 → 色调。
 *
 * <p>`MISMATCH` 用红是**真结论**：那是「查出来不对」，核对动作确实发生过，方向是坏的但结论是真的。
 * `OK` 用中性灰，因为核对的对象（author 字符串）本身不具备证明力。</p>
 */
export function identityClaimTone(result?: string | null): IdentityClaimTone {
  switch (result) {
    case 'MISMATCH':
      return 'danger';
    case 'CREDENTIAL_MISSING':
    case 'CREDENTIAL_INVALID':
      return 'warning';
    default:
      return 'neutral';
  }
}

/** 档位 → 图标。只有「查出问题」的档位配图标；OK 不配，避免绿色系视觉暗示的等价物。 */
export function identityClaimIcon(result?: string | null): IdentityClaimIcon {
  switch (result) {
    case 'MISMATCH':
      return 'close';
    case 'NOT_MAINTAINED':
      return 'minus';
    default:
      return null;
  }
}

/**
 * 面板上的标题文案。
 *
 * <p>原标题「身份一致性」本身就暗示存在一次身份核验——但那件事没有发生过。
 * 改成「作者自述」，读者看到标题就知道这是在陈述提交里填了什么，而不是平台认定了什么。</p>
 */
export const IDENTITY_CLAIM_HEADING = '作者自述';

/**
 * 悬停提示：把「能证明什么 / 不能证明什么」直接写出来。
 *
 * <p>不写这段的话，用户只能靠标题猜测，而「一致」这个词太容易让人往强的方向读。</p>
 */
export const IDENTITY_SELF_DECLARED_NOTE =
  'commit 的 author 名字与邮箱是提交者在本地填写的，可以随意伪造（git commit --author=…）。'
  + '这里只表示「填的和登记的牵头人一样」，不证明提交人真的是他，也不代表平台做过任何身份验证。';

/** OK 档专用的补充说明（挂在标签的 Tooltip 上）。 */
export const IDENTITY_OK_TOOLTIP =
  '作者字段与登记牵头人一致 —— 这是提交者的自述，不是平台核验过的身份。'
  + '要真正证明身份，需要 GPG 签名 commit 或平台签发 token 推送。';

/**
 * 后端 `identityMatched` 三态 → 展示用的结果码。
 *
 * <p><b>这个函数存在，是因为一次真实的缺陷</b>：调用点原来写
 * `identityMatched ? 'OK' : 'MISMATCH'`。`null` 是 falsy，于是
 * <b>「无法校验」被渲染成「不一致」</b>——从「灰的、看不清」恶化成「红的、指名道姓说他不一致」。</p>
 *
 * <p>三态的真实含义（见 `GitLabSyncService.verifyBranchAndCommit`）：</p>
 * <ul>
 *   <li>{@code true}  —— 校验过，author 与登记牵头人一致 → `OK`（仍是自述，不升级为「已验证」）</li>
 *   <li>{@code false} —— 校验过，不一致 → `MISMATCH`（真结论，红色）</li>
 *   <li>{@code null}/{@code undefined} —— <b>无法校验</b>（牵头人未解析 / 用户不存在 / 未配 gitEmail）
 *       → `null`，走「未校验」中性兜底，<b>绝不能压成 MISMATCH</b></li>
 * </ul>
 *
 * <p>有断言钉住这条：`scripts/identity-claim-contract.test.mjs` 第 6 组。</p>
 */
export function identityResultOf(identityMatched?: boolean | null): 'OK' | 'MISMATCH' | null {
  if (identityMatched === true) return 'OK';
  if (identityMatched === false) return 'MISMATCH';
  return null;
}
