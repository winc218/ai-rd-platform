package com.bank.aird.ai;

/**
 * OpenAI 兼容 chat/completions 请求（只放必要字段，多一个都可能被网关拒收）。
 *
 * @param model        模型名（如 {@code deepseek-v4.1-flash}）
 * @param systemPrompt system 消息（Skill prompt + 输出契约）
 * @param userContent  user 消息（输入数据块）
 * @param temperature  温度
 * @param maxTokens    最大输出 token
 * @param jsonMode     是否要求上游返回 JSON 对象（Markdown 阶段必须 false）
 */
public record AiRequest(String model, String systemPrompt, String userContent,
                        double temperature, int maxTokens, boolean jsonMode) {

    /** 判断是否为空内容（防呆：空 prompt 发出去只会浪费一次调用）。 */
    public boolean hasContent() {
        return (systemPrompt != null && !systemPrompt.isBlank())
                || (userContent != null && !userContent.isBlank());
    }
}
