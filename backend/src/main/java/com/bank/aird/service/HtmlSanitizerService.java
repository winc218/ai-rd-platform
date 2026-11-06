package com.bank.aird.service;

import org.owasp.html.HtmlPolicyBuilder;
import org.owasp.html.PolicyFactory;
import org.springframework.stereotype.Service;

/**
 * 富文本 XSS 白名单清洗（owasp-java-html-sanitizer），存储/渲染/导出前必过。
 */
@Service
public class HtmlSanitizerService {

    private static final PolicyFactory POLICY = new HtmlPolicyBuilder()
            .allowElements("h1", "h2", "h3", "h4", "p", "br", "hr", "div", "span",
                    "strong", "b", "em", "i", "u", "s", "blockquote", "pre", "code",
                    "ul", "ol", "li", "table", "thead", "tbody", "tr", "th", "td", "a")
            .allowAttributes("href").onElements("a")
            .allowAttributes("colspan", "rowspan").onElements("th", "td")
            .allowAttributes("style").globally()
            .toFactory();

    public String sanitize(String html) {
        if (html == null) {
            return "";
        }
        return POLICY.sanitize(html);
    }
}
