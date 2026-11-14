import React from 'react';
import { Tag, Tooltip } from 'antd';
import { CloseCircleFilled, MinusCircleFilled } from '@ant-design/icons';
import {
  IDENTITY_OK_TOOLTIP,
  IDENTITY_SELF_DECLARED_NOTE,
  identityClaimIcon,
  identityClaimLabel,
  identityClaimTone,
} from '../utils/identityClaim';

/**
 * 提交身份标签（对齐 IdentityCheckResult）。
 *
 * <p><b>这里最有价值的一条纪律</b>：{@code OK} 档<b>不用绿色、不用对勾</b>，
 * 文案是「作者自述一致」而不是「一致」。</p>
 *
 * <p>原因：{@code OK} 实际只证明 {@code git commit --author} 那个字符串写得跟登记的牵头人一样。
 * author 是提交者本地随便填的（{@code git commit --author="任何人 <任意邮箱>"} 一条命令就能伪造），
 * 所以它证明「他会打字」，不证明「平台验证过他」。绿色 + 对勾 + 「一致」在审计视角
 * 等于「平台已验证过这个人」，比不校验更危险——不校验时人知道不能依赖它，校验后反而让人以为验过了。</p>
 *
 * <p>{@code MISMATCH} 保留红色是**真结论**：那是「查出来不对」，核对动作确实发生过，
 * 结论方向是坏的但结论本身是真的。绿色在本组件里一档都没有，颜色只表达语义、不表达验证强度。</p>
 *
 * <p>语义真值在 {@code utils/identityClaim.ts}，由 {@code scripts/identity-claim-contract.test.mjs} 守着。
 * 想把 OK 变绿的前提是换身份锚点（GPG 签名 commit 且平台验签通过，或平台发 token 推送），换之前不要动。</p>
 */
export default function IdentityMatchTag({ result }: { result?: string | null }) {
  const label = identityClaimLabel(result);
  const tone = identityClaimTone(result);
  const icon = identityClaimIcon(result);

  // 图标只给「查出问题」的档位；OK 不配图标，避免任何形式的「已确认」视觉暗示
  const iconNode =
    icon === 'close' ? <CloseCircleFilled /> : icon === 'minus' ? <MinusCircleFilled /> : undefined;

  const tag = (
    <Tag
      color={tone === 'danger' ? 'red' : tone === 'warning' ? 'orange' : undefined}
      icon={iconNode}
      style={{ fontSize: 11 }}
    >
      {label}
    </Tag>
  );

  // 只有 OK 档需要额外解释「这不是验证」——其余档位的文案已经自明
  if (result === 'OK') {
    return <Tooltip title={IDENTITY_OK_TOOLTIP}>{tag}</Tooltip>;
  }
  if (result === 'NOT_MAINTAINED') {
    return (
      <Tooltip title="牵头人未维护 gitName/gitEmail（到「用户管理」维护 Git 身份）">
        {tag}
      </Tooltip>
    );
  }
  if (result === 'CREDENTIAL_MISSING' || result === 'CREDENTIAL_INVALID') {
    return (
      <Tooltip title="牵头人个人 Git 凭据缺失或失效（到「我的 Git 凭据」重新绑定）">
        {tag}
      </Tooltip>
    );
  }
  return tag;
}

/**
 * 面板上那一行「作者自述：…」的完整说明。
 *
 * <p>单独抽出来是因为标题 + 标签 + 说明必须一起改：只把标签改成中性色、
 * 标题仍写「身份一致性」，读者还是会以为平台核验过身份。</p>
 *
 * <p>尾部那句「（自述，非平台验证）」只跟 `OK` 档走——`OK` 才是「填的和登记的一样」。
 * 「未校验」「凭据缺失」说「自述」是错的：那几档压根没有可比对的作者字段。</p>
 */
export function IdentityClaimLine({ result }: { result?: string | null }) {
  const label = identityClaimLabel(result);
  if (result !== 'OK') {
    return <span style={{ fontSize: 12 }}>{label}</span>;
  }
  return (
    <Tooltip title={IDENTITY_SELF_DECLARED_NOTE}>
      <span style={{ fontSize: 12, borderBottom: '1px dashed currentColor', cursor: 'help' }}>
        {label}（自述，非平台验证）
      </span>
    </Tooltip>
  );
}
