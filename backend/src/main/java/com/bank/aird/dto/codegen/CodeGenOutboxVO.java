package com.bank.aird.dto.codegen;

import com.bank.aird.service.codegen.PublishOutboxService;

import java.util.List;

/**
 * 发布记录的只读视图（{@code GET /api/v1/code-gen/tasks/{id}/outbox}）。
 *
 * <p><b>为什么要有这个端点</b>：在此之前，外人无法从任何接口看到「平台到底打算提交哪些文件、
 * 每个文件的内容哈希是什么」。Step 8 的判据①原本只能靠「任务有个 commitSha」去推断提交内容对得上，
 * 而那是推断，不是判据。把 outbox 的期望文件集和分支现状摊开来，判据才成立。</p>
 *
 * <p><b>它是查询，不是判定</b>：本端点的实现不允许改任何状态、不允许写 outbox、不允许写任务行。
 * 分支上的内容与期望不一致时，它如实报 {@code MISMATCH}——但那个词在这里只表示
 * <b>「此刻分支上的内容不是那一批」</b>，不表示任务失败。⑤ 成功之后开发人员本就会继续往这条分支
 * push 自己的代码，那时 {@code MISMATCH} 是<b>正常</b>的。若把这种查询做成一次判定，
 * 就会把完全正常的任务标成失败，这也正是 {@code verify-commit} 保留短路的原因。</p>
 *
 * @param taskId       任务 id
 * @param state        outbox 状态（{@code PENDING}/{@code SENDING}/{@code COMMITTED}/失败态）
 * @param step         outbox 步骤（{@code BRANCH_READY}/{@code COMMITTED}/{@code MR_PENDING}/{@code MR_CREATED}）
 * @param repoId       仓库 id
 * @param branchName   分支名
 * @param commitSha    outbox 已认领的 commit sha；未认领为 {@code null}
 * @param conclusion   本次比对的结论，取值 {@link #CONCLUSION_*} 之一
 * @param expected     期望文件集（来自 outbox，平台当初打算提交的那一批）
 * @param files        逐文件比对明细（顺序与 {@code expected} 一致）
 * @param matched      内容哈希一致的文件数
 * @param different    文件存在但内容不同
 * @param missing      文件在分支上取不到
 * @param expectedCount 期望文件总数
 */
public record CodeGenOutboxVO(
        Long taskId,
        String state,
        String step,
        Long repoId,
        String branchName,
        String commitSha,
        String conclusion,
        List<ExpectedFileVO> expected,
        List<FileComparisonVO> files,
        int matched,
        int different,
        int missing,
        int expectedCount) {

    /** 期望文件全部对得上。 */
    public static final String CONCLUSION_MATCHED = "MATCHED";
    /** 有文件存在但内容不同。不是失败，只表示「此刻分支上不是那一批」。 */
    public static final String CONCLUSION_MISMATCH = "MISMATCH";
    /** 期望文件一个都没落在分支上。 */
    public static final String CONCLUSION_NOT_LANDED = "NOT_LANDED";
    /** 分支不存在。 */
    public static final String CONCLUSION_BRANCH_MISSING = "BRANCH_MISSING";
    /** outbox 里没有可比对的期望内容。 */
    public static final String CONCLUSION_NO_EXPECTED_FILES = "NO_EXPECTED_FILES";

    /** outbox 里记的一个期望文件。 */
    public record ExpectedFileVO(String path, String contentSha256, String action) {
    }

    /**
     * 逐文件比对结果。
     *
     * @param path   文件路径
     * @param status {@link #STATUS_MATCHED}/{@link #STATUS_DIFFERENT}/{@link #STATUS_MISSING}
     * @param actualSha256 分支上实际内容的哈希；{@code null} 表示<b>取不到</b>（不是空文件）
     */
    public record FileComparisonVO(String path, String status, String expectedSha256,
                                   String actualSha256) {

        /** 内容哈希一致。 */
        public static final String STATUS_MATCHED = "MATCHED";
        /** 文件在分支上存在，但内容与期望不同。 */
        public static final String STATUS_DIFFERENT = "DIFFERENT";
        /**
         * 取不到这个文件。
         *
         * <p>刻意与 {@code DIFFERENT} 分开：{@code getFileContent} 返回 {@code null} 的意思是
         * 「拿不到」，可能是文件真不存在，也可能是读取失败。<b>读不到不等于不匹配</b>——
         * 把两者合成一个数，就等于把「我们不知道」当成「我们已经知道它是错的」。</p>
         */
        public static final String STATUS_MISSING = "MISSING";
    }

    /**
     * 由 outbox 的期望文件集与分支现状装配。
     *
     * @param expected outbox 里解析出的期望文件（可能为空）
     * @param actual   与 {@code expected} 同序的实际内容；元素为 {@code null} 表示取不到
     * @param branchExists 分支是否存在
     */
    public static CodeGenOutboxVO of(Long taskId, String state, String step, Long repoId,
                                     String branchName, String commitSha,
                                     List<PublishOutboxService.OutboxFile> expected,
                                     List<String> actual, boolean branchExists) {
        List<ExpectedFileVO> expectedVos = new java.util.ArrayList<>();
        List<FileComparisonVO> comparisonVos = new java.util.ArrayList<>();
        int matched = 0;
        int different = 0;
        int missing = 0;
        if (expected != null) {
            for (int i = 0; i < expected.size(); i++) {
                PublishOutboxService.OutboxFile f = expected.get(i);
                expectedVos.add(new ExpectedFileVO(f.path(), f.contentSha256(), f.action()));
                String content = actual != null && i < actual.size() ? actual.get(i) : null;
                if (content == null) {
                    missing++;
                    comparisonVos.add(new FileComparisonVO(f.path(),
                            FileComparisonVO.STATUS_MISSING, f.contentSha256(), null));
                    continue;
                }
                String actualSha = PublishOutboxService.OutboxFile.sha256(content);
                if (actualSha.equalsIgnoreCase(f.contentSha256())) {
                    matched++;
                    comparisonVos.add(new FileComparisonVO(f.path(),
                            FileComparisonVO.STATUS_MATCHED, f.contentSha256(), actualSha));
                } else {
                    different++;
                    comparisonVos.add(new FileComparisonVO(f.path(),
                            FileComparisonVO.STATUS_DIFFERENT, f.contentSha256(), actualSha));
                }
            }
        }
        int total = expectedVos.size();
        String conclusion;
        if (total == 0) {
            conclusion = CONCLUSION_NO_EXPECTED_FILES;
        } else if (!branchExists) {
            conclusion = CONCLUSION_BRANCH_MISSING;
        } else if (matched == total) {
            conclusion = CONCLUSION_MATCHED;
        } else if (different == 0) {
            // 一个都没取到内容上的差异：那批文件压根不在分支上。
            conclusion = CONCLUSION_NOT_LANDED;
        } else {
            conclusion = CONCLUSION_MISMATCH;
        }
        return new CodeGenOutboxVO(taskId, state, step, repoId, branchName, commitSha,
                conclusion, expectedVos, comparisonVos, matched, different, missing, total);
    }
}
