package com.bank.aird.repository;

import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.enums.CodeGenStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

/**
 * 代码生成任务仓储。
 */
public interface CodeGenTaskRepository extends JpaRepository<CodeGenTask, Long> {

    List<CodeGenTask> findByRequirementId(Long requirementId);

    /** 同一统一提交组（跨仓库）的全部任务（对齐 07 §8.1）。 */
    List<CodeGenTask> findByXrepoGroupId(String xrepoGroupId);

    Optional<CodeGenTask> findFirstByRequirementIdAndRepoId(Long requirementId, Long repoId);

    /** 按认领子态扫描（轮询兜底仅扫 WAIT_APPROVE，对齐 07 §18.4）。 */
    List<CodeGenTask> findByClaimStatus(ClaimStatus claimStatus);

    /** 按仓库 + MR IID 定位任务（webhook 事件驱动回查，对齐 07 §18.4）。 */
    Optional<CodeGenTask> findFirstByRepoIdAndMrIid(Long repoId, String mrIid);

    /**
     * 该需求最近一次<b>真的产生了 commit</b> 的编码任务。
     *
     * <p>报告归属校验要用它作为「被验 commit」的兜底：上传人没显式声明 commit 时，
     * 平台用自己记录的这次提交去比对 {@code build-info.json}。没有这条记录就只能记
     * {@code UNVERIFIABLE}——「我们不知道验的是哪个提交」不能被当成「验过了」。</p>
     */
    Optional<CodeGenTask> findFirstByRequirementIdAndCommitShaIsNotNullOrderByIdDesc(Long requirementId);

    long countByStatusIn(List<CodeGenStatus> statuses);

    boolean existsByRepoId(Long repoId);

    /**
     * 用量看板 Q-CLAIM：所有<b>进入过认领流程</b>的任务标量投影
     * （四区 M18/M19 + 巡检 P1/P7）。
     *
     * <p><b>为什么谓词只有 {@code claimStatus is not null}</b>：认领是状态机，
     * 看板关心的三种人分别是「还在等 approve」（P1/M19）、「已 approve」（M18 的分母）、
     * 「认领异常」（P7）——它们全部落在"有认领状态"这个集合里。而"
     * 从未进入认领流程"的任务（{@code claim_status} 为空）与这四张卡无关，
     * 放进内存只会白占内存。</p>
     *
     * <p><b>为什么不在这里带时间条件</b>：M19 与 P1 是<b>快照</b>（看"现在还在等多久"），
     * 不是窗口指标；M18 的时间条件是"approvedAt 落在窗口内"，而那是内存判据。
     * 一条不带时间的查询能同时服务三者，代价是扫描全部认领过的行
     * （量级 = 编码任务数，远小于 skill_execution_log）。</p>
     *
     * <p><b>索引</b>：{@code idx_cgt_claim_wait(claim_status, approve_waiting_since)}（V44）。
     * 现有 {@code idx_code_gen_task_status(status, mode)} 覆盖不了 {@code claim_status}。</p>
     *
     * @return 认领投影行
     */
    @Query("select new com.bank.aird.repository.insights.ClaimRow("
            + "t.id, t.requirementId, t.claimStatus, t.approveWaitingSince, t.approvedAt, t.leaderId, t.mrUrl) "
            + "from CodeGenTask t "
            + "where t.claimStatus is not null")
    List<com.bank.aird.repository.insights.ClaimRow> findClaimRows();
}
