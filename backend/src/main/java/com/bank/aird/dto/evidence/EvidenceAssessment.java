package com.bank.aird.dto.evidence;

import com.bank.aird.enums.EvidenceLevel;
import com.bank.aird.enums.EvidenceReasonCode;
import com.bank.aird.enums.IdentityAnchor;
import com.bank.aird.enums.MergedStageEnum;

import java.util.List;
import java.util.Map;

/**
 * 单个阶段的判定结论（不可变，纯数据）。
 *
 * <p><b>两个维度不合并</b>：{@code level} 与 {@code anchor} 各自独立，本 record 里没有、
 * 也不许加「综合分/星级/可信度」这类字段——把两个正交维度合成一个数，正是 26 号文 §3 明令禁止的。</p>
 *
 * <p><b>文案全部由后端下发</b>：{@code levelStatement} / {@code anchorStatement} /
 * {@code reasons} 都已是成品中文；前端只做 {@code level → 色调} 映射，不许再写一份真值。</p>
 *
 * @param stage               阶段
 * @param level               证据等级（最低 E0，永不为 null）
 * @param anchor              身份锚（最低 A0，本期永不为 A2）
 * @param reasonCodes         支撑本次结论的理由码（已按「离结论最近」排序）
 * @param reasons             与 {@code reasonCodes} 一一对应的成品文案
 * @param levelStatement      26 号文 §4「平台能说」原句
 * @param anchorStatement     26 号文 §4.2「界面必须写」原句
 * @param nextLevelBlockerCode 「为什么不是上一档」的码（{@link EvidenceReasonCode.Blocker#name()}）
 * @param nextLevelBlockerText 对应的成品文案
 * @param facts               事实快照（导出件「判定依据」列用，键名固定，见设计 §6.3）
 * @param ancestryStatement    祖先关系的成品文案（V41）。<b>由后端下发</b>而不是让前端拿
 *                             {@code facts.ancestryState} 的枚举名自己翻译——枚举名翻中文这件事
 *                             一旦在前端写一份，就出现了第二份对客文案
 */
public record EvidenceAssessment(
        MergedStageEnum stage,
        EvidenceLevel level,
        IdentityAnchor anchor,
        List<EvidenceReasonCode> reasonCodes,
        List<String> reasons,
        String levelStatement,
        String anchorStatement,
        String nextLevelBlockerCode,
        String nextLevelBlockerText,
        Map<String, String> facts,
        String ancestryStatement) {

    /**
     * 规整内部集合（对外不可变）。
     *
     * <p>record 不会替你防御 {@code null} 列表：构造后再被塞进可变集合，会让"结论"随调用方变化。
     * 在紧凑构造器里一次性固化成不可变副本。</p>
     */
    public EvidenceAssessment {
        reasonCodes = reasonCodes == null ? List.of() : List.copyOf(reasonCodes);
        reasons = reasons == null ? List.of() : List.copyOf(reasons);
        facts = facts == null ? Map.of() : Map.copyOf(facts);
    }

    /**
     * 身份锚是否是「自述不一致」这种<b>真问题</b>（界面必须红）。
     *
     * <p>UI 需要区分两种 A0：{@code false}（自述不一致，是真问题，红）与 {@code null}
     * （未校验/无法校验，中性）。把它们渲染成同一种颜色，等于把"人填错了"和"没查"混为一谈。</p>
     *
     * @return true = 自述不一致
     */
    public boolean isAuthorMismatch() {
        return anchor == IdentityAnchor.A0 && reasonCodes.contains(EvidenceReasonCode.AUTHOR_EMAIL_MISMATCH);
    }
}
