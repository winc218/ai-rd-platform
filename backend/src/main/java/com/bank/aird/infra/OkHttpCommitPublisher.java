package com.bank.aird.infra;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * {@link CommitPublisher} 默认实现：走 OkHttp + GitLab Commits API。
 *
 * <p>对齐 07 §4.1：模式A 把容器生成产物按文件提交（GitLab Commits API，可设 author，
 * committer 由 push 账号决定）。<b>本期不引入 JGit</b>；T06/T07 落地 JGit 本地构造 commit 后替换本实现。</p>
 */
@Component
public class OkHttpCommitPublisher implements CommitPublisher {

    private final GitLabApiClient gitLabApiClient;

    public OkHttpCommitPublisher(GitLabApiClient gitLabApiClient) {
        this.gitLabApiClient = gitLabApiClient;
    }

    @Override
    public CommitResult commitFiles(String projectRef, String branchName, String message,
                                    List<FileBlob> files, GitAuthor author, String token) {
        return gitLabApiClient.commitFiles(projectRef, branchName, message, files, author, token);
    }
}
