package com.bank.aird.service.report;

import com.bank.aird.service.CoverageSample;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;

/**
 * jacoco.xml 解析器：只取<b>行</b>与<b>分支</b>覆盖率总量。
 *
 * <h3>只认 {@code <report>} 的直接子节点</h3>
 * <p>jacoco 在 method / class / package / report 四层各写一份 {@code <counter>}。
 * 按「遇到 counter 就累加」会把同一批行数四遍——结果仍落在 0–100 之间，
 * 肉眼发现不了，而门禁就会拿一个假数去放行或阻断。</p>
 *
 * <h3>0/0 不是 0%</h3>
 * <p>分母为 0 表示「没有可覆盖的单元」，返回
 * {@link CoverageSample#notCollected()}。落成 0% 会让一个没写测试但也没有可测代码的
 * 模块被判成「覆盖率 0，不达标」——把「没有对象」说成「考了 0 分」。</p>
 */
public final class JacocoParser {

    private JacocoParser() {
    }

    /** jacoco 总量。数值保留原始计数，百分比在 {@link #lineSample()} 处算。 */
    public record Totals(int lineCovered, int lineMissed, int branchCovered, int branchMissed) {

        public CoverageSample lineSample() {
            return percent(lineCovered, lineMissed);
        }

        public CoverageSample branchSample() {
            return percent(branchCovered, branchMissed);
        }

        /** {@code covered/(covered+missed)*100}，两位小数；分母 0 → 未采集。 */
        private static CoverageSample percent(int covered, int missed) {
            long total = (long) covered + missed;
            if (total <= 0) {
                return CoverageSample.notCollected();
            }
            double raw = covered * 100.0 / total;
            return CoverageSample.of(Math.round(raw * 100.0) / 100.0);
        }
    }

    /**
     * 解析一份 jacoco.xml。
     *
     * @param xml 文件字节
     * @throws ReportParseException 不是 jacoco 报告 / XML 损坏 / 含外部实体
     */
    public static Totals parse(byte[] xml) {
        XMLStreamReader r = SecureXml.reader(xml, "jacoco.xml");
        try {
            int depth = 0;
            boolean seenReport = false;
            int lineCovered = 0;
            int lineMissed = 0;
            int branchCovered = 0;
            int branchMissed = 0;
            boolean sawLine = false;
            boolean sawBranch = false;

            while (r.hasNext()) {
                int event = r.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    depth++;
                    if (depth == 1) {
                        // 根节点必须是 report：把一份 surefire 或 HTML 误传进来要明确报错，
                        // 而不是「解析成功、各项未采集」——后者会被读成「这份报告没有覆盖率数据」。
                        if (!"report".equals(r.getLocalName())) {
                            throw new ReportParseException(
                                    "不是 jacoco 报告：根节点为 <" + r.getLocalName() + ">，应为 <report>");
                        }
                        seenReport = true;
                        continue;
                    }
                    // 只取 <report> 的直接子节点（depth==2）
                    if (depth == 2 && "counter".equals(r.getLocalName())) {
                        String type = attr(r, "type");
                        int covered = intAttr(r, "covered");
                        int missed = intAttr(r, "missed");
                        if ("LINE".equals(type)) {
                            lineCovered += covered;
                            lineMissed += missed;
                            sawLine = true;
                        } else if ("BRANCH".equals(type)) {
                            branchCovered += covered;
                            branchMissed += missed;
                            sawBranch = true;
                        }
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    depth--;
                }
            }
            if (!seenReport) {
                throw new ReportParseException("jacoco.xml 为空或缺少 <report> 根节点");
            }
            // 没有 LINE / BRANCH 计数是合法的（例如只统计指令的项目），按未采集处理，
            // 但要在 Totals 里体现出来，由调用方决定是否「不判通过」。
            return new Totals(sawLine ? lineCovered : 0, sawLine ? lineMissed : 0,
                    sawBranch ? branchCovered : 0, sawBranch ? branchMissed : 0);
        } catch (ReportParseException e) {
            throw e;
        } catch (Exception e) {
            throw new ReportParseException("jacoco.xml 解析失败：" + SecureXml.brief(e), e);
        } finally {
            try {
                r.close();
            } catch (Exception ignored) {
                // 关闭失败不影响已解析结果
            }
        }
    }

    private static String attr(XMLStreamReader r, String name) {
        return r.getAttributeValue(null, name);
    }

    /** 缺属性按 0 处理：jacoco 的 counter 一定有 covered/missed，缺了说明结构异常。 */
    private static int intAttr(XMLStreamReader r, String name) {
        String v = attr(r, name);
        if (v == null || v.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new ReportParseException("jacoco.xml 的 " + name + " 不是整数：" + v);
        }
    }
}
