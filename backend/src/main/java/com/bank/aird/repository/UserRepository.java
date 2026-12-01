package com.bank.aird.repository;

import com.bank.aird.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByUsername(String username);
    boolean existsByUsername(String username);

    /** 按主角色查用户（催办抄送管理员用）。 */
    List<User> findByRole(String role);

    /**
     * 某个 GitLab 账号名（{@code users.git_account_ref}）是否已登记为平台用户。
     *
     * <p><b>只用于展示标记</b>（{@code mr_review_note.author_is_platform_user}，PRD U5）：
     * 让页面能注明「该账号未在平台登记」。<b>任何地方不得据此授权</b>——
     * 这一列可空且<b>非唯一</b>（V11:357），两行同值是合法的，凭一个不唯一的字符串放行
     * 等于把"作者是谁"当成权限凭据。要做认领/指派，得先解决账号映射的唯一性（第二段的事）。</p>
     */
    boolean existsByGitAccountRef(String gitAccountRef);
}
