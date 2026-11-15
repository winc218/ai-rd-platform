package com.bank.aird.service.report;

import org.slf4j.Logger;

/**
 * 「自证」报告的处理策略：{@code ACCEPT}（默认）或 {@code BLOCK}。
 *
 * <h3>为什么单独抽一个小类</h3>
 * <p>这个字符串要被两处读：{@link TestReportIngestService} 用它判报告成不成立，
 * {@code SystemConfigService} 用它把<b>生效值</b>暴露到运行时配置透视里。各写一份解析，
 * 就会出现「页面显示 BLOCK、实际按 ACCEPT 跑」这种最难查的错——运维以为收紧了，其实没有。</p>
 *
 * <h3>为什么默认是 ACCEPT</h3>
 * <p>{@code BLOCK} 会让「客户 CICD、平台没有该需求提交记录」的场景在 ⑥⑦ 全卡死（连证据都进不了门禁）。
 * 要不要收紧是客户的选择，不该由我们默认替他做；默认保持现网行为，收紧由部署方显式配置。</p>
 *
 * <h3>为什么非法值回落到 ACCEPT 而不是抛错</h3>
 * <p>配置写错时最坏的结果是「仍按现网行为跑」，不是「服务起不来」也不是「把所有报告判死」。
 * 但**必须留日志**：最常见的错不是值写错，而是<b>环境变量名拼错</b>——那样连「值写错」都算不上，
 * 静默回落就等于让运维以为已收紧、实际没有。{@link #warnIfUnrecognized} 就是为这个存在的。</p>
 */
public final class SelfDeclaredPolicy {

    /** 配置键（部署侧可用环境变量 {@code REPORT_SELF_DECLARED_POLICY} 覆盖）。 */
    public static final String KEY = "app.report.self-declared-policy";

    /** 采信自证报告（默认，保持现网行为）。 */
    public static final String ACCEPT = "ACCEPT";

    /**
     * 默认生效值。
     *
     * <p>**所有读这个键的地方都必须用这个常量兜底**（`@Value` 的 {@code :ACCEPT}、
     * {@code Environment.getProperty(key, DEFAULT)}）。各处各写一个字面量默认值，迟早会漂。</p>
     */
    public static final String DEFAULT = ACCEPT;

    /** 不采信：自证报告判为未验证，不参与放行。 */
    public static final String BLOCK = "BLOCK";

    private SelfDeclaredPolicy() {
    }

    /** 配置值是否被识别（null / 空 / 拼错都不算）。 */
    public static boolean recognized(String raw) {
        if (raw == null) {
            return false;
        }
        String v = raw.trim();
        return ACCEPT.equalsIgnoreCase(v) || BLOCK.equalsIgnoreCase(v);
    }

    /**
     * 归一化后的<b>生效值</b>：只可能是 {@link #ACCEPT} 或 {@link #BLOCK}。
     *
     * <p>不可识别的值一律返回 {@link #ACCEPT}（见类注释）。</p>
     */
    public static String effective(String raw) {
        return blocked(raw) ? BLOCK : ACCEPT;
    }

    /** 是否拒绝采信自证报告（只有明确配 {@code BLOCK} 才为真）。 */
    public static boolean blocked(String raw) {
        return raw != null && BLOCK.equalsIgnoreCase(raw.trim());
    }

    /**
     * 配置值不可识别时告警一次（由持有配置的调用方在启动时调用）。
     *
     * <p>只告警不抛错：见类注释「非法值回落」的理由。</p>
     *
     * <p><b>前提</b>：{@code raw == null} 也算「不可识别」，这依赖部署侧一定给这个键配了默认值
     * （{@code application.yml} 里的 {@code ${REPORT_SELF_DECLARED_POLICY:ACCEPT}}，以及
     * {@link #DEFAULT} 作为代码侧兜底）。若哪天把 yml 的默认值去掉，未配置的实例会在启动时
     * 打出一条假告警——那时应改成「null 不告警」，而不是把告警删掉。</p>
     */
    public static void warnIfUnrecognized(Logger log, String raw) {
        if (!recognized(raw)) {
            log.warn("无法识别的 {}={}，已回落 {}（自证报告仍会被采信）。"
                    + "若本意是收紧，请检查环境变量名是否拼对（应为 REPORT_SELF_DECLARED_POLICY）",
                    KEY, raw, ACCEPT);
        }
    }
}
