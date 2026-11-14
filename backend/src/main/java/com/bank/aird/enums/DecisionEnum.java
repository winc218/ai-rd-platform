package com.bank.aird.enums;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.math.BigDecimal;

/**
 * AI 评审三档结论：>=80 开发就绪（绿标） / 60~79 可研发介入 / <60 暂不建议。
 */
public enum DecisionEnum {
    READY("开发就绪"),
    CONDITIONAL("可研发介入"),
    NOT_READY("暂不建议");

    private final String label;

    DecisionEnum(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    /** 按总分判定三档结论（客户口径：80/60 分档）。 */
    public static DecisionEnum fromScore(BigDecimal score) {
        if (score == null) {
            return NOT_READY;
        }
        if (score.compareTo(new BigDecimal("80")) >= 0) {
            return READY;
        }
        if (score.compareTo(new BigDecimal("60")) >= 0) {
            return CONDITIONAL;
        }
        return NOT_READY;
    }

    /**
     * 反序列化入口：同时接受平台词表与 AI 评审 SKILL 词表。
     *
     * <p><b>为什么需要这一层</b>：{@code e2e_requirement_review/SKILL.md} 的结论字段取值是
     * {@code develop_ready} / {@code needs_clarification} / {@code not_recommended}，
     * 而平台枚举只有 {@code READY} / {@code CONDITIONAL} / {@code NOT_READY}。不加映射时
     * Jackson 抛 {@code InvalidFormatException}，会让<b>整条记录绑定失败</b>——连已经读到的
     * {@code score} 一起丢掉，比只丢一个字段更糟。</p>
     *
     * <p><b>映射依据是构造关系，不是偏好</b>：SKILL 自己写明「60–79 分为
     * {@code needs_clarification}」，与 {@link #fromScore} 的 60–79 → {@code CONDITIONAL}
     * 是同一条分带；{@code develop_ready} / {@code not_recommended} 与两端一一对应。
     * {@code score} 与结论不一致时的取舍、以及 P0 未闭环的封顶，都不在这里做——
     * 那需要同时看到分数和计数，放在反序列化器里做（见 {@code ReviewOutputDeserializer}）。</p>
     *
     * @param raw 上游词表（大小写不敏感，允许前后空白）
     * @return 对应档位；无法识别返回 {@code null}（由调用方 warn 并按失败处理，绝不默认通过）
     */
    @JsonCreator
    public static DecisionEnum fromJson(String raw) {
        if (raw == null) {
            return null;
        }
        String v = raw.trim();
        if (v.isEmpty()) {
            return null;
        }
        if (v.equalsIgnoreCase("READY") || v.equalsIgnoreCase("develop_ready")) {
            return READY;
        }
        if (v.equalsIgnoreCase("CONDITIONAL") || v.equalsIgnoreCase("needs_clarification")) {
            return CONDITIONAL;
        }
        if (v.equalsIgnoreCase("NOT_READY") || v.equalsIgnoreCase("not_recommended")) {
            return NOT_READY;
        }
        return null;
    }

    /** 严格程度排序：READY < CONDITIONAL < NOT_READY。取「更严格的一方」时用。 */
    public int strictness() {
        return switch (this) {
            case READY -> 0;
            case CONDITIONAL -> 1;
            case NOT_READY -> 2;
        };
    }

    /**
     * 两个结论里更严格的那个。
     *
     * <p><b>{@code null} 视为「没有给出结论」，不参与比较</b>：任一侧为 null 时直接返回另一侧，
     * 两侧都为 null 时返回 null。<b>这不是「null 最严格」</b>——缺结论与「最不乐观的结论」是两回事，
     * 把 null 当最严格会让<b>一次本来正常的评审</b>因为另一处字段缺失而被压成 NOT_READY，
     * 那是把「数据不全」误报成「业务结论」。</p>
     *
     * <p>缺结论的正确处理在上游：真实路径的绑定门禁要求 {@code decision} 必须能解析出来，
     * 解不出就 fail-closed 报错，不会让 null 流到这里再靠「从严」兜底。</p>
     */
    public static DecisionEnum stricter(DecisionEnum a, DecisionEnum b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.strictness() >= b.strictness() ? a : b;
    }
}
