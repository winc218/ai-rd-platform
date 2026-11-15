package com.bank.aird.repository;

import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.enums.ClaimStatus;
import com.bank.aird.enums.CodeGenStatus;
import org.springframework.data.jpa.repository.JpaRepository;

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
}
