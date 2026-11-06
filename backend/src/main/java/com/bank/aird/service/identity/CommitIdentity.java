package com.bank.aird.service.identity;

/**
 * 提交身份（author = committer，对齐 07 §16.2 R2）。
 *
 * <p>取值为牵头人真实 Git 身份（真实姓名 + 真实企业邮箱）；AI 生成信息<b>不进</b>本对象，
 * 统一落 commit message Trailer（§17）。</p>
 *
 * @param name  真实姓名（{@code User.gitName}）
 * @param email 真实企业邮箱（{@code User.gitEmail}）
 */
public record CommitIdentity(String name, String email) {
}
