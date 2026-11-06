package com.bank.aird.dto.identity;

import com.bank.aird.service.identity.GitIdentityResolver;

/**
 * 单仓库提交身份预览（对齐 07 §16.2 R7 / §21.2 接口 52 / PRD §6.7C）。
 */
public record RepoIdentityPreviewVO(
        Long repoId,
        String repoKey,
        String repoName,
        boolean blocked,
        String blockReason,
        String checkResult,
        Long leaderId,
        String leaderSource,
        String leaderName,
        String authorName,
        String authorEmail,
        String committerName,
        String committerEmail,
        String domain,
        String path,
        String pathLabel,
        boolean credentialBound,
        boolean injectedByPlatform) {

    public static RepoIdentityPreviewVO of(GitIdentityResolver.IdentityPreview p,
                                           String repoKey, String repoName) {
        return new RepoIdentityPreviewVO(p.repoId(), repoKey, repoName, p.blocked(), p.blockReason(),
                p.checkResult() == null ? null : p.checkResult().name(),
                p.leaderId(), p.leaderSource() == null ? null : p.leaderSource().name(), p.leaderName(),
                p.authorName(), p.authorEmail(), p.committerName(), p.committerEmail(), p.domain(),
                p.path() == null ? null : p.path().name(), p.pathLabel(), p.credentialBound(),
                p.injectedByPlatform());
    }
}
