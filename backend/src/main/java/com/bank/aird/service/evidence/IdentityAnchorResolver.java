package com.bank.aird.service.evidence;

import com.bank.aird.dto.evidence.EvidenceFacts;
import com.bank.aird.enums.EvidenceReasonCode;
import com.bank.aird.enums.IdentityAnchor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 身份锚判定（纯函数，无 I/O）。
 *
 * <p><b>三选一互斥</b>（26 号文 §4.2）：</p>
 * <ul>
 *   <li>{@code identityMatched == TRUE} → A1（<b>仅此一条</b>；{@code git_email_verified} 不参与）；</li>
 *   <li>{@code identityMatched == FALSE} → A0 且带 {@code AUTHOR_EMAIL_MISMATCH}（自述不一致，<b>真问题</b>）；</li>
 *   <li>{@code null} → A0，但必须拆成两句不同的话：</li>
 * </ul>
 * <p>{@code null} 为什么有两种：回查不通过时平台<b>根本没做</b>作者校验
 * （{@code GitLabSyncService} 里 {@code if (passed)} 才校验），此时说「作者不一致」是凭空结论；
 * 而「牵头人未配置 git 邮箱」是做了但做不成。两者对用户的动作完全不同，不能合并。</p>
 *
 * <p><b>永不返回 A2</b>：平台没有 GPG 验签、也没有签发推送凭据。契约测试会钉死这一点。</p>
 */
@Component
public class IdentityAnchorResolver {

    /**
     * 身份锚判定结果。
     *
     * @param anchor  锚（永远不是 A2）
     * @param codes   理由码（按「离结论最近」排序）
     * @param reasons 与 codes 对应的成品文案
     */
    public record AnchorResult(IdentityAnchor anchor, List<EvidenceReasonCode> codes, List<String> reasons) {

        /** 自述不一致（界面必须红）。 */
        public boolean isMismatch() {
            return anchor == IdentityAnchor.A0 && codes.contains(EvidenceReasonCode.AUTHOR_EMAIL_MISMATCH);
        }

        /** 主文案（A1 时带自述人，其它情况是中性一句）。 */
        public String statement(EvidenceFacts facts) {
            if (anchor == IdentityAnchor.A1) {
                String subject = subjectOf(facts);
                return EvidenceReasonCode.anchorStatement(IdentityAnchor.A1, subject);
            }
            return EvidenceReasonCode.anchorStatement(anchor, null);
        }
    }

    /**
     * 判定身份锚。
     *
     * @param facts 事实篮子（可为 null，等价于"什么都没查到"）
     * @return 判定结果（anchor 永不为 null、永不为 A2）
     */
    public AnchorResult resolve(EvidenceFacts facts) {
        List<EvidenceReasonCode> codes = new ArrayList<>();
        List<String> reasons = new ArrayList<>();
        Boolean matched = facts == null ? null : facts.identityMatched();

        if (Boolean.TRUE.equals(matched)) {
            codes.add(EvidenceReasonCode.AUTHOR_EMAIL_MATCHED);
            reasons.add(EvidenceReasonCode.AUTHOR_EMAIL_MATCHED.message(subjectOf(facts)));
            return new AnchorResult(IdentityAnchor.A1, codes, reasons);
        }

        if (Boolean.FALSE.equals(matched)) {
            codes.add(EvidenceReasonCode.AUTHOR_EMAIL_MISMATCH);
            String detail = facts.identityMismatchReason();
            reasons.add(EvidenceReasonCode.AUTHOR_EMAIL_MISMATCH.message(
                    detail == null || detail.isBlank() ? "未记录具体差异" : detail));
            return new AnchorResult(IdentityAnchor.A0, codes, reasons);
        }

        // matched == null：两种完全不同的处境，必须分开说
        if (facts != null && Boolean.FALSE.equals(facts.passed())) {
            codes.add(EvidenceReasonCode.VERIFY_NOT_PASSED);
            reasons.add(EvidenceReasonCode.VERIFY_NOT_PASSED.message());
            return new AnchorResult(IdentityAnchor.A0, codes, reasons);
        }
        String detail = facts == null || facts.identityMismatchReason() == null
                || facts.identityMismatchReason().isBlank()
                ? "未记录原因" : facts.identityMismatchReason();
        codes.add(EvidenceReasonCode.LEADER_UNRESOLVED);
        reasons.add(EvidenceReasonCode.LEADER_UNRESOLVED.message(detail));
        return new AnchorResult(IdentityAnchor.A0, codes, reasons);
    }

    private static String subjectOf(EvidenceFacts facts) {
        if (facts == null) {
            return null;
        }
        String name = facts.authorName() == null ? "" : facts.authorName().trim();
        String email = facts.authorEmail() == null ? "" : facts.authorEmail().trim();
        if (name.isEmpty() && email.isEmpty()) {
            return null;
        }
        return name.isEmpty() ? email : (email.isEmpty() ? name : name + " / " + email);
    }
}
