package com.bank.aird.dto.codegen;

/**
 * 【同步一次】的回执（P0-3 手工同步接口，AC9/AC10/AC11/AC20）。
 *
 * <p><b>六项一个不缺</b>：数字用于页面与运维核对"平台当前看到的是不是全量"，只返回 200 空体
 * 等于什么都没说。{@code skippedSystem} 与 {@code failed} 尤其不能省——前者解释
 * "为什么 GitLab 上有 5 条、平台只多了 3 条"（2 条是系统消息），后者解释
 * "为什么这条意见没进来"（结构异常，已 WARN）。少了它们，用户只能怀疑平台丢数据。</p>
 *
 * <p><b>失败时本对象整体不返回</b>（走 {@code BusinessException} → {@code data:null}），
 * 于是响应里天然没有 {@code syncedAt}：页面据此知道"这次没成功"，而不是"同步成功但 0 条"。
 * 这正是 AC11 的判据，所以<b>不要</b>在失败分支里 new 一个本对象出来填 0。</p>
 *
 * @param fetched       本次从 GitLab 解析出的意见条数（不含系统消息与解析失败）
 * @param inserted      新落库行数
 * @param updated       有变化并刷新了的行数（无变化不写库，也不计数）
 * @param skippedSystem 跳过的系统消息条数
 * @param failed        单条解析失败条数（整批不失败）
 * @param syncedAt      本次同步完成时间（ISO-8601）
 */
public record MrReviewNoteSyncVO(int fetched, int inserted, int updated, int skippedSystem, int failed,
                                 String syncedAt) {
}
