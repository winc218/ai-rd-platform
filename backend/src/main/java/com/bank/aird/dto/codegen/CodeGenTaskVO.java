package com.bank.aird.dto.codegen;

import com.bank.aird.entity.CodeGenTask;

import java.time.Instant;

/**
 * 代码生成任务视图（对齐 07 §9.5 接口 32/33）。
 */
public record CodeGenTaskVO(
        Long id,
        Long requirementId,
        Long planId,
        String mode,
        String modeLabel,
        String status,
        String statusLabel,
        Long repoId,
        String repoName,
        String branchName,
        String workspacePath,
        String lockKey,
        String conflictReportJson,
        String registeredBy,
        Instant registeredAt,
        boolean gitlabVerified,
        Instant lastVerifyAt,
        String verifyDetailJson,
        String mrIid,
        String mrUrl,
        String commitSha,
        String xrepoGroupId,
        int retryRound,
        Long leaderId,
        String claimStatus,
        boolean claimed,
        Long claimedBy,
        /**
         * 这份产物的归属人（V52）。
         *
         * <p>必须暴露出来：管理员 {@code scope=all} 时看到的是多个人的产物，
         * 没有这一列就分不清哪份是谁的；普通用户也要能确认"这是我那份"。
         * 历史任务可能为 {@code null}（V52 回填也补不上的极少数）。</p>
         */
        Long ownerId,
        String ownerName,
        Instant approvedAt,
        Instant approveWaitingSince,
        Long identitySnapshotId,
        /** 本次失败的原因摘要（原样，不加工）。无失败时为空。 */
        String errorMessage,
        /**
         * 本次任务对应的 AI 执行留痕 id（{@code skill_execution_log.id}），<b>成功与失败都可能有值</b>。
         *
         * <p>前端据此调 {@code GET /api/v1/ai/executions/{id}} 读本次实际生效的 {@code aiMode} /
         * {@code modelName} / token —— 任务表本身没有这两列，{@code skill_execution_log} 也没有反向的
         * 任务外键，所以这个 id 是唯一的通路。</p>
         *
         * <p><b>{@code null} 的含义是「本任务没有可用的留痕行」，不等于「不是 REAL」。</b>
         * Mock 模式同样留痕并返回 id；只有 Mock 留痕写入抛异常（记 WARN 后降级）或模型调用
         * 从未成功到写留痕时才是 null。拿 null 当「非真实模型」的证据会误判纯演示任务。</p>
         *
         * <p>语义在 v1.2 扩过一次：原先是「触发失败的留痕 id」（仅 gate 阻断时写），
         * 现在成功路径也写。按旧语义读（非 null 就以为失败）会读错。</p>
         */
        Long skillRunId,
        /**
         * 本次是否走了强制通道跳过 ⑤ 的前置状态门禁（即绕过 ④ 的人工确认）。
         *
         * <p>{@code null} = 未跳过（或历史任务无从得知）；{@code true} = 跳过了，
         * 跳之前的来源状态见 {@link #stageGateBypassFrom()}。</p>
         */
        Boolean stageGateBypassed,
        /** 强制跳过时进入前的需求状态（{@code RequirementStatus.name()}）；未跳过时为 null。 */
        String stageGateBypassFrom,
        /**
         * 这条任务的「重试」是否还可能成功：{@code "RETRYABLE"} / {@code "TERMINAL"} / {@code "UNKNOWN"}。
         *
         * <p><b>取值来自发布失败分类</b>（{@code codegen_publish_outbox.state}），不是从任务状态猜的：
         * 401/403 这类凭据问题是 {@code TERMINAL}，重试一百次也还是同一堵墙；5xx/429 是
         * {@code RETRYABLE}；<b>查过但没有任何 outbox 行</b>才是 {@code UNKNOWN}。</p>
         *
         * <p><b>本字段为 {@code null} 的含义是「这一层没提供这个事实」</b>，即调用方没有查
         * outbox（见两参工厂 {@link #of(CodeGenTask, String)}）。它与 {@code "UNKNOWN"}
         * （查过、确实没有记录）<b>必须区分</b>：一旦把 null 当成 UNKNOWN 兜底，
         * 「调用方忘了查」和「查了没有」在界面上一模一样，这个字段就变成一个假的默认值。</p>
         *
         * <p>前端据此决定「重试提交」按钮是否可用（{@code CodegenCommitStatusCard.tsx:51}
         * 读的 {@code task.retryable} 此前恒 {@code undefined}，按钮永远画得出来）。</p>
         */
        String retryableState,
        Instant createdAt,
        Instant updatedAt,
        /**
         * 最近一次回查的<b>结论</b>（V36，如「分支不存在：feature/x」「提交作者与登记牵头人不一致
         * （实际：a@x.com / 应为：b@abc-bank.com）」「分支与 commit 真实存在，变更文件数 6」）。
         *
         * <p><b>不加这个字段会怎样</b>：任务行只显示「回查失败阻断」，开发不知道该改什么；
         * 真正的原因只活在那次 verify 的响应体里，关掉页面就没了。所以这里必须返回它。</p>
         *
         * <p>{@code null} = 没有结论（从未回查 / 历史任务 / 本次回查中途抛异常且此前也没有结论），
         * <b>不等于</b>「回查通过」。前端不得用 null 兜底成任何结论文案。</p>
         *
         * <p>追加在末位：本 record 是位置构造，插在中间会静默打乱所有既有调用点的实参顺序。</p>
         */
        String verifyReason,
        /** {@link #verifyReason()} 那条结论的产出时间；与 {@code lastVerifyAt} 同一次回查。 */
        Instant verifyAt,
        /**
         * 这个任务<b>有没有可导出的生成产物</b>（V42 {@code code_gen_file} 里有行），即能否下补丁包。
         *
         * <p><b>为什么必须由后端算，而不能让前端按状态猜</b>：路径C 的任务停在 {@code BLOCKED}
         * （身份阻断），而 {@code BLOCKED} 同时也是模式B 的阻断态——同名不同义。按状态决定是否渲染
         * 下载入口，会在 V42 之前的老任务上画出一个<b>必然 409</b> 的按钮，又可能在真正该出现的场景里
         * 恰好不出现（模式A 的阻断任务走的是另一条渲染分支，压根没有那个面板）。
         * 判据只能是"库里到底有没有产物"。</p>
         *
         * <p>追加在末位：本 record 是位置构造，插在中间会静默打乱所有既有调用点的实参顺序。</p>
         */
        boolean patchBundleAvailable) {

    /**
     * 不查发布分类的工厂：{@link #retryableState()} 留 {@code null}。
     *
     * <p><b>为什么保留这个不查的重载</b>：{@code CodeGenTaskVO.of} 是纯装配函数，本类不该在
     * 里面做 I/O（一次列表查询会触发 N 次 outbox 查询）。宁可让调用方显式选择「我知道，我查过」
     * 还是「这一层不提供这个事实」，也不要让工厂替你决定一个默认值——那正是「值算出来了
     * 但没接上线」的成因：一个看起来合理的默认值会让缺失永远不被发现。</p>
     */
    public static CodeGenTaskVO of(CodeGenTask t, String repoName) {
        return of(t, repoName, null);
    }

    /**
     * 带发布分类的工厂。
     *
     * <p>{@link #patchBundleAvailable()} 在这里恒 {@code false}——这个重载<b>不查</b>产物表。
     * 只有真正的任务详情装配（{@code CodeGenController#toVO}）用 4 参重载把它算出来；
     * 不需要这个事实的调用点（重试门禁等）用本重载。不要在没有产物的地方假装查过。</p>
     *
     * @param retryableState {@link com.bank.aird.service.codegen.CodeGenRetryability} 的三个取值；
     *                       {@code null} = 调用方没查，<b>不会</b>被兜底成 {@code "UNKNOWN"}
     */
    public static CodeGenTaskVO of(CodeGenTask t, String repoName, String retryableState) {
        return of(t, repoName, retryableState, false);
    }

    /**
     * 带发布分类 + 产物可用性的工厂（控制器走这个）。
     *
     * @param retryableState        {@link com.bank.aird.service.codegen.CodeGenRetryability} 的三个取值；
     *                              {@code null} = 调用方没查，<b>不会</b>被兜底成 {@code "UNKNOWN"}
     * @param patchBundleAvailable  该任务有没有落库产物（{@code patchBundleService.hasArtifacts}）
     */
    public static CodeGenTaskVO of(CodeGenTask t, String repoName, String retryableState,
                                   boolean patchBundleAvailable) {
        return new CodeGenTaskVO(
                t.getId(), t.getRequirementId(), t.getPlanId(),
                t.getMode() == null ? null : t.getMode().name(),
                t.getMode() == null ? null : t.getMode().getLabel(),
                t.getStatus() == null ? null : t.getStatus().name(),
                t.getStatus() == null ? null : t.getStatus().getLabel(),
                t.getRepoId(), repoName, t.getBranchName(), t.getWorkspacePath(), t.getLockKey(),
                t.getConflictReportJson(), t.getRegisteredBy(), t.getRegisteredAt(),
                Boolean.TRUE.equals(t.getGitlabVerified()), t.getLastVerifyAt(), t.getVerifyDetailJson(),
                t.getMrIid(), t.getMrUrl(), t.getCommitSha(), t.getXrepoGroupId(),
                t.getRetryRound() == null ? 0 : t.getRetryRound(),
                t.getLeaderId(),
                t.getClaimStatus() == null ? null : t.getClaimStatus().name(),
                Boolean.TRUE.equals(t.getClaimed()), t.getClaimedBy(),
                t.getOwnerId(), t.getOwnerName(),
                t.getApprovedAt(),
                t.getApproveWaitingSince(), t.getIdentitySnapshotId(),
                t.getErrorMessage(), t.getSkillRunId(),
                t.getStageGateBypassed(), t.getStageGateBypassFrom(),
                retryableState,
                t.getCreatedAt(), t.getUpdatedAt(),
                t.getVerifyReason(), t.getVerifyAt(), patchBundleAvailable);
    }
}
