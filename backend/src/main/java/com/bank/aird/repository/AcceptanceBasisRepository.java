package com.bank.aird.repository;

import com.bank.aird.entity.AcceptanceBasis;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 验收依据仓储（<b>只追加</b>；唯一的写后修改是 {@link #voidRound} 的失效标记）。
 *
 * <p>方法名里的 {@code VoidedByUnacceptFalse} 不是冗余：当前有效依据 = 本轮 ∧ 未作废。
 * 漏掉后半个条件就会把上一轮的作废行算成"有依据"，那正是 lead 发现 2 要堵的口子。</p>
 */
public interface AcceptanceBasisRepository extends JpaRepository<AcceptanceBasis, Long> {

    /** 当前轮的有效依据（展示、计数、判定都用它）。 */
    List<AcceptanceBasis> findByAcIdAndAcceptRoundAndVoidedByUnacceptFalseOrderBySeqAsc(
            Long acId, Integer acceptRound);

    /** 批量取一批 AC 的<b>当前有效</b>依据（防 N+1；调用方按 acId 分组）。 */
    List<AcceptanceBasis> findByAcIdInAndVoidedByUnacceptFalseOrderByAcIdAscSeqAsc(Collection<Long> acIds);

    /**
     * 该 AC 的全部依据行（<b>含作废</b>）。
     *
     * <p>审计与「撤销后行数不减」的断言专用——这条查询不参与任何"有没有依据"的判定。</p>
     */
    List<AcceptanceBasis> findByAcIdOrderBySeqAsc(Long acId);

    /** 一批 AC 的全部依据行（含作废），供 {@code ?includeVoided=true} 的审计对照视图使用。 */
    List<AcceptanceBasis> findByAcIdInOrderByAcIdAscSeqAsc(Collection<Long> acIds);

    /** 下一个 seq 的取号依据（= 历史最大 seq + 1；作废行也占号，不重用）。 */
    Optional<AcceptanceBasis> findFirstByAcIdOrderBySeqDesc(Long acId);

    /** 该 AC 全部行数（含作废），行数不减断言的唯一读数。 */
    long countByAcId(Long acId);

    /**
     * 作废<b>某一轮</b>的全部未作废依据（撤销验收时调用）。
     *
     * <p><b>{@code accept_round} 条件不能去掉</b>：写成"作废该 AC 全部未作废行"在当前调用顺序下
     * 结果相同，但那是靠巧合，不是靠约束——先补挂再撤销、或并发 accept 时立刻错。
     * 返回受影响行数，供审计的 {@code voidedBasisCount} 使用。</p>
     *
     * <p><b>为什么必须 {@code clearAutomatically = true}</b>（实测踩到）：批量 UPDATE 绕过一级缓存，
     * 同一事务里<b>之前已经装载</b>的依据实体仍是旧值。症状是「撤销成功、库里已置 TRUE，
     * 但紧接着 toVO 返回的依据仍显示未失效」——而撤销接口正好在同一个事务里回组装 VO。
     * {@code flushAutomatically} 保证先把待写变更刷出去，避免"先清缓存再丢写"。</p>
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update AcceptanceBasis b set b.voidedByUnaccept = true, b.voidedAt = :at "
            + "where b.acId = :acId and b.acceptRound = :round and b.voidedByUnaccept = false")
    int voidRound(@Param("acId") Long acId, @Param("round") Integer round, @Param("at") Instant at);

    /** 删故事 / 清需求时的级联清理（否则依据成孤儿）。 */
    void deleteByAcIdIn(Collection<Long> acIds);
}
