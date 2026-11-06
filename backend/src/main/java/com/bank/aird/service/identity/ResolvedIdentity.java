package com.bank.aird.service.identity;

import com.bank.aird.enums.IdentityPath;
import com.bank.aird.enums.LeaderSource;

/**
 * 提交身份解析结果（对齐 07 §16.2 R7「提交身份预览」+ §16.5 时序）。
 *
 * <p>含每仓库的 author/committer/姓名/邮箱/域名 + 解析来源 + 采用的提交路径 A/B/C；
 * 路径A 时携带 {@link #pushCredential}（本人凭据，内存态，<b>仅内部使用，不得回显</b>）。</p>
 *
 * @param leaderId           解析出的牵头人 {@code User.id}
 * @param leaderSource       牵头人取值来源（STORY / REPO / REQ）
 * @param leaderName         牵头人平台姓名
 * @param authorName         author 真实姓名（= 牵头人 gitName）
 * @param authorEmail        author 真实邮箱（= 牵头人 gitEmail）
 * @param committerName      committer 真实姓名（模式A = author）
 * @param committerEmail     committer 真实邮箱（模式A = author）
 * @param domain             邮箱域名（预览展示）
 * @param path               采用的提交路径
 * @param injectedByPlatform 是否由平台注入身份（路径A=false；路径B=true）
 * @param pushCredential     路径A 的本人凭据（路径B/C 为 null）
 */
public record ResolvedIdentity(
        Long leaderId,
        LeaderSource leaderSource,
        String leaderName,
        String authorName,
        String authorEmail,
        String committerName,
        String committerEmail,
        String domain,
        IdentityPath path,
        boolean injectedByPlatform,
        PushCredential pushCredential) {

    /** author 身份（提交用）。 */
    public CommitIdentity author() {
        return new CommitIdentity(authorName, authorEmail);
    }

    /** 用后即清内存中的明文凭据。 */
    public void clearSecret() {
        if (pushCredential != null) {
            pushCredential.clearSecret();
        }
    }
}
