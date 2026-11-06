package com.bank.aird.service.parse;

/**
 * AI 修复重试回调（对齐 07 §26.4）。
 *
 * <p>解析链任一级失败（降至 L5）时，将<b>解析错误信息 + 原输出 + Schema</b> 回喂模型，
 * 要求其「严格按 Schema 重新输出、仅输出 JSON」；实现方通常封装一次 AI 重新调用。</p>
 *
 * <p>本批（Mock 网关）下默认不注入回调（{@code null}）——重试仅在真实网关可用时生效；
 * 单测可注入桩实现以验证重试链路。</p>
 */
@FunctionalInterface
public interface AiReinvoker {

    /**
     * 携带错误信息重新调用模型。
     *
     * @param errorHint 解析错误信息（含级别与失败原因，供模型修正）
     * @param attempt   第几次重试（从 1 开始）
     * @return 模型重新输出的原始文本（可空 → 视为重试失败，终止重试）
     */
    String reinvoke(String errorHint, int attempt);
}
