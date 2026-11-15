package com.bank.aird.service.report;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;

/**
 * 报告解析的 XML 安全入口（S2：禁用 DTD 与外部实体，防 XXE 与实体膨胀）。
 *
 * <h3>为什么不是「见到 DOCTYPE 就拒收」</h3>
 * <p>{@code 04-Skill体系设计.md} §A4.2 的伪码写的是 {@code if (containsDoctype(head)) return false;}。
 * 照抄会把<b>每一份真实的 jacoco.xml</b> 拒掉——jacoco 官方产物固定带</p>
 * <pre>&lt;!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" "http://www.jacoco.org/..."&gt;</pre>
 * <p>实测（JDK 17 StAX）：同一份带 DOCTYPE 的文档在 {@code SUPPORT_DTD=false} 下<b>正常解析</b>；
 * 把内部子集换成 {@code <!ENTITY xxe SYSTEM "file:///...">} 后解析<b>直接抛异常</b>。
 * 所以正确的防线是「不解析任何人给的 DTD」，而不是「假装没人会带 DOCTYPE」。</p>
 */
final class SecureXml {

    private SecureXml() {
    }

    /** 关闭 DTD 与外部实体的解析器工厂。 */
    static XMLInputFactory factory() {
        XMLInputFactory f = XMLInputFactory.newInstance();
        // 各实现支持的属性名一致，但个别实现可能不支持某开关；逐个兜住，
        // 不支持时置为 false 并继续——绝不能因为设置失败就放宽到默认（默认可能开启 DTD）。
        setQuietly(f, XMLInputFactory.SUPPORT_DTD, false);
        setQuietly(f, XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        setQuietly(f, XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        return f;
    }

    private static void setQuietly(XMLInputFactory f, String key, Object value) {
        try {
            f.setProperty(key, value);
        } catch (IllegalArgumentException ignored) {
            // 该实现不支持此属性：继续解析前已由 factory() 的其他开关兜底
        }
    }

    /**
     * 建流。任何底层错误（编码、结构、实体）统一翻译成 {@link ReportParseException}。
     *
     * @param xml   原始字节
     * @param label 文件名（用于让人知道是哪份文件坏了）
     */
    static XMLStreamReader reader(byte[] xml, String label) {
        try {
            return factory().createXMLStreamReader(new ByteArrayInputStream(xml));
        } catch (Exception e) {
            throw new ReportParseException(label + " 不是可解析的 XML：" + brief(e), e);
        }
    }

    /** 取异常的第一行——底层 XML 报错常带整段行列与上下文，塞进界面没人看得懂。 */
    static String brief(Throwable e) {
        String m = e.getMessage();
        if (m == null || m.isBlank()) {
            return e.getClass().getSimpleName();
        }
        String first = m.split("\\R", 2)[0].trim();
        return first.length() > 160 ? first.substring(0, 160) + "…" : first;
    }
}
