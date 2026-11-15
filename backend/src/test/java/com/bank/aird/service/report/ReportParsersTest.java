package com.bank.aird.service.report;

import com.bank.aird.service.CoverageSample;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 报告解析判据：jacoco.xml 的行/分支覆盖率、surefire 的用例统计与通过率。
 *
 * <p>这些数字会直接进 ⑧ 报告的门禁表与 ⑥⑦ 的放行判定（AC-37 同源），
 * 算错一位就等于平台自己在报告里写错数——所以每条都钉到小数点。</p>
 */
class ReportParsersTest {

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** 真实 jacoco.xml 的形状：report 下有 package/class 层级计数，最后才是全量计数。 */
    private static final String JACOCO_REAL_SHAPE = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" "http://www.jacoco.org/jacoco/trunk/coverage/report.dtd">
            <report name="demo">
              <sessioninfo id="host-1" start="1731600000000" dump="1731600060000"/>
              <package name="com/bank/gen">
                <class name="com/bank/gen/FooService" sourcefilename="FooService.java">
                  <method name="a" desc="()V" line="10">
                    <counter type="LINE" missed="2" covered="8"/>
                  </method>
                  <counter type="LINE" missed="5" covered="15"/>
                  <counter type="BRANCH" missed="1" covered="3"/>
                </class>
                <counter type="LINE" missed="5" covered="15"/>
                <counter type="BRANCH" missed="1" covered="3"/>
              </package>
              <counter type="INSTRUCTION" missed="10" covered="90"/>
              <counter type="BRANCH" missed="1" covered="3"/>
              <counter type="LINE" missed="5" covered="15"/>
            </report>
            """;

    // ---------- jacoco ----------

    /**
     * 只认 <b>report 的直接子节点</b> 里的 counter。
     *
     * <p>jacoco 在 class / method / package 层各有一份 counter。若按「遇到 counter 就累加」，
     * 15/5 会被数成 15+15+8+5+... —— 数字看着仍在 0–100 之间，肉眼根本发现不了。</p>
     */
    @Test
    void jacocoUsesOnlyReportLevelCounters() {
        JacocoParser.Totals t = JacocoParser.parse(bytes(JACOCO_REAL_SHAPE));

        CoverageSample line = t.lineSample();
        CoverageSample branch = t.branchSample();
        assertTrue(line.collected(), "行覆盖率应采集到");
        assertTrue(branch.collected(), "分支覆盖率应采集到");
        assertEquals(75.0, line.percent(), 0.001, "15/(15+5)=75%，被嵌套 counter 污染就会变成别的数");
        assertEquals(75.0, branch.percent(), 0.001, "3/(3+1)=75%");
    }

    /** 带 DOCTYPE 的真实文件必须能解析（设计文档「见 DOCTYPE 即拒」会拒掉每一份真 jacoco.xml）。 */
    @Test
    void jacocoWithDoctypeIsAccepted() {
        assertDoesNotThrow(() -> JacocoParser.parse(bytes("""
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" "http://www.jacoco.org/jacoco/trunk/coverage/report.dtd">
                <report name="x"><counter type="LINE" missed="0" covered="10"/></report>
                """)));
    }

    /** 0/0 是「没有可覆盖的行」，不是 0%——分数分母为 0 时一律未采集。 */
    @Test
    void zeroDenominatorIsNotCollectedNotZeroPercent() {
        JacocoParser.Totals t = JacocoParser.parse(bytes("""
                <?xml version="1.0" encoding="UTF-8"?>
                <report name="empty"><counter type="INSTRUCTION" missed="0" covered="0"/></report>
                """));

        assertFalse(t.lineSample().collected(), "没有 LINE 计数时不得当成 0%");
        assertFalse(t.branchSample().collected(), "没有 BRANCH 计数时不得当成 0%");
    }

    /** 两位小数：89.96% 必须被读成 89.96，不能四舍五入成 90.0 混过门禁。 */
    @Test
    void jacocoKeepsTwoDecimals() {
        JacocoParser.Totals t = JacocoParser.parse(bytes("""
                <?xml version="1.0" encoding="UTF-8"?>
                <report name="x"><counter type="LINE" missed="1" covered="2"/></report>
                """));

        assertEquals(66.67, t.lineSample().percent(), 0.001);
    }

    /** 结构看不懂就报错，不许静默返回「未采集」——那会把「文件坏了」说成「没数据」。 */
    @Test
    void nonJacocoDocumentIsRejected() {
        assertThrows(ReportParseException.class,
                () -> JacocoParser.parse(bytes("<html><body>not a report</body></html>")));
    }

    // ---------- surefire ----------

    private static final String SUREFIRE_A = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="com.bank.gen.FooServiceTest" tests="6" skipped="0" failures="1" errors="0" time="0.4">
              <testcase name="testOk" classname="com.bank.gen.FooServiceTest" time="0.1"/>
              <testcase name="testEmptyInput" classname="com.bank.gen.FooServiceTest" time="0.1">
                <failure message="expected 200 but was 500" type="java.lang.AssertionError">stack...</failure>
              </testcase>
            </testsuite>
            """;

    private static final String SUREFIRE_B = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="com.bank.gen.FooControllerTest" tests="4" skipped="1" failures="0" errors="1" time="0.2">
              <testcase name="testList" classname="com.bank.gen.FooControllerTest" time="0.1"/>
              <testcase name="testTimeout" classname="com.bank.gen.FooControllerTest" time="0.1">
                <error message="timeout" type="java.lang.RuntimeException">stack...</error>
              </testcase>
            </testsuite>
            """;

    /** 多个 TEST-*.xml 必须求和；只读第一个会漏掉一半用例。 */
    @Test
    void surefireSumsAllFiles() {
        SurefireParser.Totals t = SurefireParser.parse(List.of(bytes(SUREFIRE_A), bytes(SUREFIRE_B)));

        assertEquals(10, t.tests());
        assertEquals(1, t.failures());
        assertEquals(1, t.errors());
        assertEquals(1, t.skipped());
    }

    /**
     * 通过率分母是「真正执行过的」（tests - skipped），不是 tests。
     *
     * <p>把 skipped 计入分母会让「跳过的用例」变成「通过的用例」，
     * 也会让「跳过一半」看起来像「失败一半」。</p>
     */
    @Test
    void passRateExcludesSkippedFromDenominator() {
        // tests=10 skipped=1 failures=1 errors=1 → executed=9, passed=7 → 77.78%
        SurefireParser.Totals t = SurefireParser.parse(List.of(bytes(SUREFIRE_A), bytes(SUREFIRE_B)));

        CoverageSample rate = t.passRateSample();
        assertTrue(rate.collected());
        assertEquals(77.78, rate.percent(), 0.001);
    }

    /** 失败用例名要带出来：报告里只写「有 1 条失败」等于让人自己回去翻 CI。 */
    @Test
    void failedCaseNamesAreCollected() {
        SurefireParser.Totals t = SurefireParser.parse(List.of(bytes(SUREFIRE_A), bytes(SUREFIRE_B)));

        assertEquals(2, t.failedCases().size(), "failure + error 都算失败用例");
        assertTrue(t.failedCases().get(0).contains("testEmptyInput"), t.failedCases().toString());
        assertTrue(t.failedCases().get(1).contains("testTimeout"), t.failedCases().toString());
    }

    /** 聚合式 junit.xml（根节点 testsuites，内含多个 testsuite）也要能读。 */
    @Test
    void surefireHandlesTestsuitesRoot() {
        SurefireParser.Totals t = SurefireParser.parse(List.of(bytes("""
                <?xml version="1.0" encoding="UTF-8"?>
                <testsuites>
                  <testsuite name="A" tests="2" failures="0" errors="0" skipped="0"/>
                  <testsuite name="B" tests="3" failures="0" errors="0" skipped="0"/>
                </testsuites>
                """)));

        assertEquals(5, t.tests());
        assertEquals(100.0, t.passRateSample().percent(), 0.001);
    }

    /** 一个 testsuite 都没有 → 拒收（不是「0 个用例、100% 通过」）。 */
    @Test
    void documentWithoutTestsuiteIsRejected() {
        assertThrows(ReportParseException.class,
                () -> SurefireParser.parse(List.of(bytes("<report><x/></report>"))));
    }

    // ---------- 安全（S2） ----------

    /** XXE：外部实体不得被解析；解析失败即拒收，绝不「读到什么算什么」。 */
    @Test
    void xxePayloadIsRejected() {
        String xxe = """
                <?xml version="1.0"?>
                <!DOCTYPE report [<!ENTITY xxe SYSTEM "file:///C:/Windows/win.ini">]>
                <report name="&xxe;"><counter type="LINE" missed="0" covered="1"/></report>
                """;

        assertThrows(ReportParseException.class, () -> JacocoParser.parse(bytes(xxe)));
    }

    @Test
    void xxePayloadIsRejectedBySurefireToo() {
        String xxe = """
                <?xml version="1.0"?>
                <!DOCTYPE testsuite [<!ENTITY xxe SYSTEM "file:///C:/Windows/win.ini">]>
                <testsuite name="&xxe;" tests="1" failures="0" errors="0" skipped="0"/>
                """;

        assertThrows(ReportParseException.class, () -> SurefireParser.parse(List.of(bytes(xxe))));
    }

    /** 非 XML（比如把 .zip 改名成 jacoco.xml）要明确拒，而不是抛底层空指针。 */
    @Test
    void binaryGarbageIsRejected() {
        byte[] garbage = new byte[]{0x50, 0x4B, 0x03, 0x04, 0x00, 0x01, 0x02};
        assertThrows(ReportParseException.class, () -> JacocoParser.parse(garbage));
    }
}
