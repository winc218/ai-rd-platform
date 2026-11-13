package com.bank.aird.ai;

import java.util.regex.Pattern;

/**
 * 错误信息脱敏：任何可能落到日志/响应里的上游文本，都必须先过这一层。
 *
 * <p><b>为什么必须脱敏</b>：OkHttp 的异常 message 会带完整 URL；上游 4xx 响应体常回显请求头或
 * 部分 key；<c>IOException</c> 有时把 header 拼进消息。一条漏网的日志就等于 key 泄露。</p>
 *
 * <p>规则（对齐方案 §11）：</p>
 * <ul>
 *   <li>{@code sk-[A-Za-z0-9_-]{8,}} → {@code [REDACTED_KEY]}</li>
 *   <li>{@code Bearer <任意非空白>} → {@code Bearer [REDACTED]}</li>
 *   <li>{@code api_key=xxx} / {@code apiKey":"xxx"} 形式的键值对 → 值被打码</li>
 *   <li>超长文本截断（防止把整个响应体塞进日志）</li>
 * </ul>
 */
public final class AiErrorSanitizer {

    /** 常见 key 形态：sk-... / sk-proj-... */
    private static final Pattern SK_TOKEN = Pattern.compile("sk-[A-Za-z0-9_-]{8,}");

    /** Authorization: Bearer xxx */
    private static final Pattern BEARER = Pattern.compile("(?i)(Bearer\\s+)[^\\s,;\"'}]+");

    /** api_key / apiKey / api-key 的键值对（JSON 或 query 形式）。 */
    private static final Pattern API_KEY_KV =
            Pattern.compile("(?i)(\"?api[_-]?key\"?\\s*[=:]\\s*\"?)([^\"\\s,;}]+)");

    /** 日志里保留的最大字符数。 */
    private static final int MAX_LEN = 1200;

    private AiErrorSanitizer() {
    }

    /** 脱敏 + 截断。{@code null} 原样返回。 */
    public static String sanitize(String raw) {
        if (raw == null) {
            return null;
        }
        String s = SK_TOKEN.matcher(raw).replaceAll("[REDACTED_KEY]");
        s = BEARER.matcher(s).replaceAll("$1[REDACTED]");
        s = API_KEY_KV.matcher(s).replaceAll("$1[REDACTED]");
        if (s.length() > MAX_LEN) {
            s = s.substring(0, MAX_LEN) + "…[truncated]";
        }
        return s;
    }

    /** 带前缀的脱敏（便于日志定位来源）。 */
    public static String sanitize(String label, String raw) {
        return label + ": " + sanitize(raw);
    }

    /** 判定文本里是否仍残留明显 key 痕迹（供自测断言用）。 */
    public static boolean containsSecret(String text) {
        if (text == null) {
            return false;
        }
        return SK_TOKEN.matcher(text).find()
                || hasUnredactedBearer(text)
                || hasUnredactedApiKey(text);
    }

    /**
     * {@code Bearer <值>} 里是否仍残留<b>未被替换</b>的值。
     *
     * <p>脱敏后文本形如 {@code Bearer [REDACTED]}，结构仍在；直接匹配会把"已脱敏"误判成"仍有密钥"。
     * 注意 {@link #BEARER} 只有 1 个捕获组（前缀），值要按整体减去前缀取。</p>
     */
    private static boolean hasUnredactedBearer(String text) {
        var m = BEARER.matcher(text);
        while (m.find()) {
            String whole = m.group();          // 形如 "Bearer xxxx"
            String prefix = m.group(1);        // 形如 "Bearer "
            String value = whole.substring(prefix.length()).trim();
            if (!value.isEmpty() && !value.contains("[REDACTED]")) {
                return true;
            }
        }
        return false;
    }

    /**
     * api_key 键值对里是否仍残留<b>未被替换</b>的值。
     *
     * <p>为什么不能直接用 {@link #API_KEY_KV} 判定：打码后的文本形如
     * {@code api_key=[REDACTED]}，键值对结构还在，直接匹配会把"已脱敏"误判成"仍有密钥"。</p>
     */
    private static boolean hasUnredactedApiKey(String text) {
        var m = API_KEY_KV.matcher(text);
        while (m.find()) {
            String value = m.group(2);
            if (value != null && !value.contains("[REDACTED]")) {
                return true;
            }
        }
        return false;
    }
}
