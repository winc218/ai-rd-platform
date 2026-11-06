package com.bank.aird.infra;

import java.util.List;

/**
 * 提交产物到 GitLab 的可替换接口（对齐 07 §4.1 / §11）。
 *
 * <p><b>默认实现</b>为 {@link OkHttpCommitPublisher}（走 GitLab Commits API，不引入 JGit）。
 * T06/T07 落地「JGit 本地构造 commit（路径A/B）」时，替换本接口实现即可，调用方（
 * {@code GitLabSyncService}）无需改动。</p>
 *
 * <p>说明：路径A（牵头人本人凭据 push）push 账号 = author = committer = 牵头人；
 * 路径B（特例）服务账号 push + 注入 author。本接口以 {@code author} 参数承载提交身份。</p>
 */
public interface CommitPublisher {

    /**
     * 将一批文件作为一个 commit 提交到指定分支。
     *
     * @param projectRef GitLab 项目 id / path
     * @param branchName 目标分支
     * @param message    commit message（含 §17 8 字段 Trailer）
     * @param files      文件动作列表（create/update/delete）
     * @param author     提交身份（author；模式A 亦为 committer）
     * @param token      访问凭据（库中不存明文；由调用方经 credentialRef 解析后传入）
     * @return 提交结果
     */
    CommitResult commitFiles(String projectRef, String branchName, String message,
                             List<FileBlob> files, GitAuthor author, String token);

    /** 产物文件动作。action：create / update / delete。 */
    record FileBlob(String action, String filePath, String content) {
    }

    /** 提交身份（author/committer）。 */
    record GitAuthor(String name, String email) {
    }

    /** 提交结果。 */
    record CommitResult(String sha, String commitUrl, int fileCount) {
    }
}
