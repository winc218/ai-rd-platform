package com.bank.aird.service.report;

import com.bank.aird.service.CoverageSample;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * surefire / JUnit XML 解析器：用例总数、失败数、错误数、跳过数、失败用例名。
 *
 * <h3>通过率的分母是「真正执行过的」</h3>
 * <pre>passRate = (tests - skipped - failures - errors) / (tests - skipped)</pre>
 * <p>把 skipped 留在分母里，等于把「跳过」算成「通过」——一个跳掉一半用例的构建会显示
 * 50% 通过率，而实际执行的那一半可能全过。反过来漏掉分母里的 skipped 又会让
 * 「跳过 1 条」看起来像「失败 1 条」。两种错法都会让人对同一个构建得出相反结论。</p>
 *
 * <h3>为什么要把失败用例名带出来</h3>
 * <p>报告里只写「有 1 条失败」，等于把定位工作全丢回给用户——他得回 CI 里翻日志才知道
 * 是哪条。名字来自 {@code <testcase name classname>}，是报告里现成的信息，不额外采集。</p>
 */
public final class SurefireParser {

    /** 失败用例清单最多保留多少个名字（避免一份巨型报告把审计字段撑爆）。 */
    private static final int MAX_FAILED_CASE_NAMES = 50;

    private SurefireParser() {
    }

    /** 多个 TEST-*.xml 的汇总。 */
    public record Totals(int tests, int failures, int errors, int skipped, List<String> failedCases) {

        public Totals {
            failedCases = List.copyOf(failedCases);
        }

        /** 真正执行过的用例数（不含跳过）。 */
        public int executed() {
            return Math.max(0, tests - skipped);
        }

        /** 失败用例数（failure + error 都算失败：对门禁而言两者都是「没过」）。 */
        public int failed() {
            return failures + errors;
        }

        /** 通过率；一条都没执行时为未采集。 */
        public CoverageSample passRateSample() {
            int executedCount = executed();
            if (executedCount <= 0) {
                return CoverageSample.notCollected();
            }
            int passed = Math.max(0, executedCount - failed());
            double raw = passed * 100.0 / executedCount;
            return CoverageSample.of(Math.round(raw * 100.0) / 100.0);
        }
    }

    /**
     * 解析一组 surefire / junit 报告。
     *
     * @param files 每份文件的字节（{@code TEST-*.xml} 或聚合 {@code junit.xml}）
     * @throws ReportParseException 无任何 {@code <testsuite>}、XML 损坏、含外部实体
     */
    public static Totals parse(List<byte[]> files) {
        if (files == null || files.isEmpty()) {
            throw new ReportParseException("未提供 surefire/junit 报告文件");
        }
        int tests = 0;
        int failures = 0;
        int errors = 0;
        int skipped = 0;
        int suites = 0;
        List<String> failedCases = new ArrayList<>();

        for (byte[] file : files) {
            XMLStreamReader r = SecureXml.reader(file, "junit 报告");
            try {
                // 当前 testcase 名：<failure>/<error> 出现在它内部时据此归因
                String currentCase = null;
                while (r.hasNext()) {
                    int event = r.next();
                    if (event == XMLStreamConstants.START_ELEMENT) {
                        String name = r.getLocalName();
                        if ("testsuite".equals(name)) {
                            suites++;
                            tests += intAttr(r, "tests");
                            failures += intAttr(r, "failures");
                            errors += intAttr(r, "errors");
                            skipped += intAttr(r, "skipped");
                        } else if ("testcase".equals(name)) {
                            currentCase = caseName(r);
                        } else if (("failure".equals(name) || "error".equals(name)) && currentCase != null) {
                            // 同一用例可能同时有 failure 与 error，只记一次
                            if (!failedCases.contains(currentCase)
                                    && failedCases.size() < MAX_FAILED_CASE_NAMES) {
                                failedCases.add(currentCase);
                            }
                        }
                    } else if (event == XMLStreamConstants.END_ELEMENT
                            && "testcase".equals(r.getLocalName())) {
                        currentCase = null;
                    }
                }
            } catch (Exception e) {
                throw new ReportParseException("junit 报告解析失败：" + SecureXml.brief(e), e);
            } finally {
                try {
                    r.close();
                } catch (Exception ignored) {
                    // 关闭失败不影响已解析结果
                }
            }
        }

        if (suites == 0) {
            throw new ReportParseException(
                    "不是 surefire/junit 报告：未找到任何 <testsuite>（一份空报告不能当作「0 失败 100% 通过」）");
        }
        return new Totals(tests, failures, errors, skipped, failedCases);
    }

    private static String caseName(XMLStreamReader r) {
        String cls = r.getAttributeValue(null, "classname");
        String name = r.getAttributeValue(null, "name");
        if (cls == null || cls.isBlank()) {
            return name == null ? "（未命名用例）" : name;
        }
        return cls + "#" + (name == null ? "（未命名）" : name);
    }

    private static int intAttr(XMLStreamReader r, String name) {
        String v = r.getAttributeValue(null, name);
        if (v == null || v.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new ReportParseException("junit 报告的 " + name + " 不是整数：" + v);
        }
    }
}
