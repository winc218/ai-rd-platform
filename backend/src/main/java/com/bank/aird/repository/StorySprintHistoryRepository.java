package com.bank.aird.repository;

import com.bank.aird.entity.StorySprintHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface StorySprintHistoryRepository extends JpaRepository<StorySprintHistory, Long> {

    /**
     * 按操作时间倒序取故事迁移留痕（<b>保留用于兼容</b>）。
     *
     * <p><b>排序不唯一</b>：{@code operateTime} 是 {@code Instant.now()}，同一毫秒内连续两次挂载/迁移
     * 会得到<b>完全相等</b>的时间戳，SQL 对相等值的返回顺序不确定 —— 取 {@code get(0)} 可能拿到旧记录。
     * 新代码请用 {@link #findHistoryDesc(Long)}。</p>
     *
     * @deprecated 改用 {@link #findHistoryDesc(Long)}（带 {@code id DESC} 二级键，相等时间下顺序确定）
     */
    @Deprecated
    List<StorySprintHistory> findByUserStoryIdOrderByOperateTimeDesc(Long userStoryId);

    /**
     * 故事迁移留痕（<b>确定性排序</b>）：{@code operateTime DESC, id DESC}。
     *
     * <p><b>为什么必须加 {@code id DESC}</b>：{@code operateTime} 精度是毫秒级 {@code Instant},
     * 两次写入落在同一毫秒时时间相等；只按时间排序，数据库对相等值的顺序不作保证，
     * "最新一条"就会随机变成旧记录（表现为迁移留痕的 {@code fromSprintId} 为 {@code null}）。
     * 加 {@code id DESC} 后，时间相等时 id 大的（后写入）恒在前，排序确定。</p>
     *
     * <p>用显式 {@code @Query} 而不是方法名派生：派生方法名 {@code ...OrderByOperateTimeDescIdDesc}
     * 也可以，但显式 SQL 让"为什么要二级键"这件事在代码里一目了然，且能按 {@code id} 与
     * 数据库实现无关地保持稳定。</p>
     */
    @Query("select h from StorySprintHistory h where h.userStoryId = :userStoryId "
            + "order by h.operateTime desc, h.id desc")
    List<StorySprintHistory> findHistoryDesc(@Param("userStoryId") Long userStoryId);
}
