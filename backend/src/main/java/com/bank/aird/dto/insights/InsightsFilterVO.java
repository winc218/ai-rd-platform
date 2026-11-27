package com.bank.aird.dto.insights;

import java.util.List;

/**
 * 筛选下拉的可选项。
 *
 * <p><b>{@code plans} / {@code models} 来自本次窗口内实际出现的值</b>（不是全库选项）：
 * 提供一个"选了之后一定为空"的选项是负体验，也会让人以为数据丢了。
 * <b>{@code stages} / {@code skillStages} 是固定全集</b>：它们是维度声明，
 * 少一行会让读者以为这个阶段不参与统计。</p>
 *
 * @param plans       窗口内出现过的计划（一区/二区/三区筛选用）
 * @param stages      8 阶段固定全集（按 order 升序）
 * @param skillStages 11 Skill 阶段固定全集（按 order 升序）
 * @param models      窗口内出现过的 {@code model_name}；<b>不含 null</b>（null 在页面上叫"未记录"，不是一个模型）
 * @param aiModes     固定 {@code ["REAL","MOCK","UNKNOWN"]}
 */
public record InsightsFilterVO(
        List<PlanOptionVO> plans,
        List<StageOptionVO> stages,
        List<StageOptionVO> skillStages,
        List<String> models,
        List<String> aiModes) {

    /**
     * 计划选项。
     *
     * @param id   计划 ID
     * @param code 计划编号
     * @param name 计划名称
     */
    public record PlanOptionVO(Long id, String code, String name) {
    }

    /**
     * 阶段选项。
     *
     * @param name  枚举名（提交给后端的就是它）
     * @param label 中文名（页面显示）
     * @param order 序号（页面排序用）
     */
    public record StageOptionVO(String name, String label, int order) {
    }
}
