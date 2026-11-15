package com.bank.aird.service.report;

/**
 * 报告解析失败。
 *
 * <p><b>为什么要有这个异常，而不是返回 null / 空结果</b>：解析失败与「报告里没有这项数据」
 * 是两件事。前者说明<b>文件坏了或不是这个格式</b>，后者说明<b>这份报告确实没采这一项</b>。
 * 把它们压成同一个返回值，界面就只能显示「未采集」——用户会以为是自己的 CI 没产出，
 * 于是反复重传同一份坏文件。</p>
 *
 * <p>本异常一律由 {@code TestReportIngestService} 翻译成 {@code NOT_VERIFIED} + 明确原因，
 * <b>不判失败</b>：文件坏了不等于测试没过。</p>
 */
public class ReportParseException extends RuntimeException {

    public ReportParseException(String message) {
        super(message);
    }

    public ReportParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
