package com.bank.aird.dto.acceptance;

/**
 * 一条阻断门禁的 AC（{@code acceptance-summary.blocking[]} 的元素）。设计 §4.2。
 *
 * <p><b>全量返回、不截断</b>：前端自己折叠（PRD §4.4.2 第③项允许折叠，不允许看不到）。
 * 409 文案里才截前 5 条 —— 那是"提示"，这里是"清单"。</p>
 *
 * @param acId           AC 主键
 * @param acCode         AC 编号（形如 {@code AC-US-REQ001-01-01}，四段）
 * @param storyId        所属故事主键
 * @param storyCode      故事编号（形如 {@code US-REQ001-01}）
 * @param state          六态枚举名
 * @param stateLabel     六态中文短标签（<b>必须由后端给</b>：前端零字面量，且 409 文案与页面要同一句话）
 * @param sprintId       所属故事的迭代；null = 未入迭代 → 界面上没有验收入口
 * @param hasAcceptEntry = ({@code sprintId != null})：验收入口只在迭代详情（PRD §5.3 已登记的产品耦合）
 */
public record BlockingAc(
        Long acId,
        String acCode,
        Long storyId,
        String storyCode,
        String state,
        String stateLabel,
        Long sprintId,
        boolean hasAcceptEntry) {
}
