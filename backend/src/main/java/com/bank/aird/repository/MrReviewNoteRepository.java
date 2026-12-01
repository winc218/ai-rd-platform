package com.bank.aird.repository;

import com.bank.aird.entity.MrReviewNote;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Optional;

/**
 * MR 评审意见（V49）。
 *
 * <p><b>全部查询都带 {@code repoId}</b>：关联键是 {@code (repoId, mrIid)}（见 V49 注释二），
 * 单靠 {@code mrIid} 一列在双环境/多 provider 下会串号——两个仓库各自的 MR !7 是两条不同的评审线。</p>
 */
public interface MrReviewNoteRepository extends JpaRepository<MrReviewNote, Long> {

    /**
     * 幂等判定的主路径：这条 note 是否已经在本仓库下收过。
     *
     * <p>用 {@code findFirstBy} 而不是 {@code Optional} 的严格单值语义：唯一键保证不会有多行，
     * 但读的一侧不该为了"理论上不会发生的事"抛异常——真出现多行时也要能读出第一行而不是 500。</p>
     */
    Optional<MrReviewNote> findFirstByRepoIdAndGitlabNoteId(Long repoId, Long gitlabNoteId);

    /**
     * 任务详情页的列表（按 GitLab 侧创建时间升序 + id 兜底，保证分页稳定）。
     *
     * <p>为什么排序键是 {@code gitlabCreatedAt} 而不是 {@code fetchedAt}：评审讨论的阅读顺序是
     * GitLab 上的时间顺序；补收进来的老意见若按入库时间排在最后，讨论就断了上下文。</p>
     */
    Page<MrReviewNote> findByRepoIdAndMrIidOrderByGitlabCreatedAtAscIdAsc(Long repoId, Integer mrIid,
                                                                        Pageable pageable);

    /** 该 MR 已收意见总数（页面"总 M"）。 */
    long countByRepoIdAndMrIid(Long repoId, Integer mrIid);

    /** 其中 GitLab 侧已标记 resolved=true 的条数（页面"已解决 N"）。 */
    long countByRepoIdAndMrIidAndResolvedTrue(Long repoId, Integer mrIid);

    /**
     * 该 MR 最后一次被写入的时间（面板恒定显示的「最近同步」）。
     *
     * <p><b>为什么必须是一条聚合查询</b>：上一版用 {@code Pageable.unpaged()} 把该 MR 的全量行
     * 水合出来只为取一个最大值——单 MR 上限 5000 行（50 页 × 100），翻第 2/3 页还会再来一次。
     * 取一个标量不该付出把整表读进内存的代价。</p>
     *
     * <p>返回 {@code null} = 该 MR 一行都没有（从未同步过），页面据此显示"还没有同步过"，
     * 而不是编一个时间。</p>
     */
    @Query("select max(n.updatedAt) from MrReviewNote n where n.repoId = ?1 and n.mrIid = ?2")
    Instant findLastWrittenAt(Long repoId, Integer mrIid);

    /**
     * 最后一次被写入的那一行（只为拿它的 {@code source}）。
     *
     * <p>只取 1 行（{@code findFirst}），不再水合全量。同一时刻被写多行时取其一——它们的来源
     * 必然相同（一次同步只用一个 source），所以取哪一行都不影响结论。</p>
     */
    Optional<MrReviewNote> findFirstByRepoIdAndMrIidOrderByUpdatedAtDesc(Long repoId, Integer mrIid);
}
