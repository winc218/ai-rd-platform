package com.bank.aird.dto.insights;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * {@code GET /api/v1/insights/patrol} 的响应 data。
 *
 * <p><b>只报不处置</b>：巡检不写任何表、不改变任何单据状态。{@code readOnlyNotice} 是页面顶部
 * 固定展示的文案，服务端下发而不是前端写死——两者分叉时以服务端为准，
 * 也保证这句承诺和实际实现（本类背后的 service 没有任何 save/update）在同一个仓库里。</p>
 *
 * @param asOf                本次巡检的截至时刻（所有等待时长都以它为终点）
 * @param readOnlyNotice      固定文案：「只做发现与提示，不代为提交、不自动改变任何单据状态…」
 * @param effectiveThresholds 本次实际生效的阈值（渲染成页面上的「判定口径」一行）
 * @param summary             合计与按 P 码分布
 * @param items               命中项（按 severity 降序、再按 waitedMillis 降序）
 */
public record PatrolVO(
        Instant asOf,
        String readOnlyNotice,
        List<ThresholdVO> effectiveThresholds,
        Summary summary,
        List<PatrolItemVO> items) {

    /**
     * 合计。
     *
     * @param total  命中总数
     * @param byCode 键为 P1..P7，值为该类的命中数（没有命中的类也要给 0，否则前端要判空）
     */
    public record Summary(long total, Map<String, Long> byCode) {
    }
}
