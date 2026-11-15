package com.bank.aird.service;

/**
 * 一次覆盖率聚合的结果：三项覆盖率采样 + 用例统计。
 *
 * <p><b>为什么要有这个类型</b>：聚合逻辑原先只活在 {@code PipelineService.generateTestReport} 里，
 * 于是「报告显示什么」由它算，「阶段放行判什么」完全不算——两套读数互不知道对方存在（AC-37）。
 * 把聚合结果变成一个可传递的值，报告与门禁就能读<b>同一次</b>聚合。</p>
 *
 * <p>未采集用 {@link CoverageSample#notCollected()} 表达，不用 0：0 在下游只能被读成
 * 「测了，结果 0%」。</p>
 *
 * <h3>v3.1 起多出来的两项（用例级结果）</h3>
 * <p>{@code passRate} 与 {@code failedCases} 来自<b>外部 surefire/junit 报告</b>。
 * 在报告接收链路落地之前，平台连「有没有用例失败」都不知道，只能写「未接入」；
 * 现在这条通道存在了，所以：</p>
 * <ul>
 *   <li>采到 → 报告写实测通过率，门禁在 {@code failures > 0} 时判 FAIL；</li>
 *   <li>没采到 → 仍是 {@code notCollected()}，报告写「未采集」，<b>不是</b>「未接入」。</li>
 * </ul>
 *
 * @param line        单元测试行覆盖率
 * @param branch      单元测试分支覆盖率
 * @param api         接口测试覆盖率
 * @param totalCases  测试用例总数
 * @param passRate    用例通过率（仅外部 junit 报告可产出；未收到报告时为未采集）
 * @param failedCases 失败用例数（failures + errors）；只有在 {@code passRate} 采集到时才有意义
 * @param selfDeclared 这批数字是否来自「自证」——即平台<b>没有</b>该需求的提交记录，
 *                    被验 commit 取自上传人声明（见 {@code TestReportIngest.Basis}）。
 *                    它不改判定（自证仍是 VERIFIED），只让报告能在数字旁标出来源：
 *                    没有外部锚点这件事，必须让看报告的人自己看见。
 * @param apiEvidenceUsable ⑦ 阶段是否<b>有可判定的接口用例证据</b>（⑦ 降级后唯一还能判的东西）。
 *                    <p><b>为什么不用 {@code ownership == VERIFIED} 判</b>：解析失败的报告
 *                    {@code ownership} 仍是 VERIFIED（归属确实对上了），但
 *                    {@code receiptState = NOT_VERIFIED}、{@code caseCount} 为 null——它证明
 *                    「这份文件对上提交」，不证明「有可判定的用例结果」。若按 ownership 判，
 *                    开发传一份截断的 {@code TEST-*.xml} 就会出现「⑥ 阻断、⑦ 通过」，
 *                    而 ⑥⑦ 面板那一行明写着「未验证」——面板说未验证、门禁说通过。</p>
 *                    <p>成立需同时满足三条，任一不满足即为 false（= 无可判定证据）：</p>
 *                    <ol>
 *                      <li>该阶段<b>没有</b>最新 {@code test_report_ingest} 行；</li>
 *                      <li>该行 {@code receiptState == NOT_VERIFIED}（解析失败 / 归属不符 / 无法校验）；</li>
 *                      <li>{@code caseCount} 为 null 或 ≤ 0（跑了空集也算没有证据）。</li>
 *                    </ol>
 */
public record CoverageSummary(CoverageSample line, CoverageSample branch, CoverageSample api,
                              int totalCases, CoverageSample passRate, int failedCases,
                              boolean selfDeclared, boolean apiEvidenceUsable) {

    /** 兼容旧调用的四参形态：用例级结果未采集、来源非自证、⑦ 无可判定报告。 */
    public CoverageSummary(CoverageSample line, CoverageSample branch, CoverageSample api, int totalCases) {
        this(line, branch, api, totalCases, CoverageSample.notCollected(), 0, false, false);
    }

    /**
     * 兼容六参形态（R1 之前的调用面）。
     *
     * <p>{@code selfDeclared = false} 是<b>保守</b>的取法：不知道来源时不声称「自证」，
     * 免得把所有报告都打成没有锚点。真正的来源信息由 {@link CoverageAggregator} 从
     * {@code ownership_basis} 读出来传进来。</p>
     */
    public CoverageSummary(CoverageSample line, CoverageSample branch, CoverageSample api,
                           int totalCases, CoverageSample passRate, int failedCases) {
        this(line, branch, api, totalCases, passRate, failedCases, false, false);
    }

    /**
     * 兼容七参形态（R1 的调用面）。
     *
     * <p>{@code apiEvidenceUsable = false} 同样是<b>保守</b>取法：进这道门禁时，没写明「⑦ 有可判定
     * 证据」就按「没有」处理——宁可判 {@code NOT_VERIFIED}，也不能拿缺证据当通过。</p>
     */
    public CoverageSummary(CoverageSample line, CoverageSample branch, CoverageSample api,
                           int totalCases, CoverageSample passRate, int failedCases,
                           boolean selfDeclared) {
        this(line, branch, api, totalCases, passRate, failedCases, selfDeclared, false);
    }

    /** 一条数据都没有时的形态：三项皆未采集、用例数 0、⑦ 无可判定证据。 */
    public static CoverageSummary empty() {
        return new CoverageSummary(CoverageSample.notCollected(), CoverageSample.notCollected(),
                CoverageSample.notCollected(), 0);
    }

    /**
     * 是否有<b>参与判定</b>的覆盖率项没采到。
     *
     * <p>只算行 / 分支：接口覆盖率本期未接入（平台无这条通道），把它算进来会让「未采集」
     * 永远为真——读者会以为再传一份报告就能补上，而事实是等不到。</p>
     */
    public boolean anyNotCollected() {
        return CoverageGate.anyNotCollected(line, branch);
    }

    /** 是否有已确认的失败用例（采到了通过率且失败数 > 0）。 */
    public boolean hasFailedCases() {
        return passRate.collected() && failedCases > 0;
    }
}
